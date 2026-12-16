package com.iproxy.app.core.util

import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Base64
import java.util.Locale
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * SAF `.json` 配置备份文件编解码与安全校验工具：
 * 1. 生成带本地时间戳的默认备份文件名（`i-proxy-backup-YYYYMMDD-HHmm.json`）；
 * 2. 有界读取 UTF-8 输入流，防止超大或畸形文件导致内存溢出；
 * 3. 轻量校验备份 JSON 根节点对象与 `nodes` / `subscriptions` / `settings` 结构；
 * 4. 可选口令保护信封加密（PBKDF2WithHmacSHA256 + AES-256-GCM）与防篡改解密。
 */
object BackupFileCodec {

    const val MAX_BACKUP_BYTES: Long = 16L * 1024 * 1024
    const val MIME_TYPE_JSON: String = "application/json"
    const val ENCRYPTED_FORMAT_ID: String = "i-proxy-backup-enc"
    const val ENCRYPTED_FORMAT_VERSION: Int = 1

    private const val DEFAULT_FILE_PREFIX = "i-proxy-backup-"
    private const val DEFAULT_BUFFER_SIZE_BYTES = 16 * 1024
    private const val KDF_ALGORITHM = "PBKDF2WithHmacSHA256"
    private const val DEFAULT_KDF_ITERATIONS = 120_000
    private const val MIN_KDF_ITERATIONS = 10_000
    private const val MAX_KDF_ITERATIONS = 1_000_000
    private const val SALT_BYTES = 16
    private const val GCM_IV_BYTES = 12
    private const val GCM_TAG_BITS = 128
    private const val AES_KEY_BITS = 256
    private val ENVELOPE_AAD = "i-proxy-backup-enc:v1".toByteArray(StandardCharsets.UTF_8)

    private val FILE_TIMESTAMP_FORMATTER: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyyMMdd-HHmm", Locale.ROOT)

    /**
     * 生成默认 SAF 导出文件名，例如 `i-proxy-backup-20261202-2153.json`。
     */
    fun defaultBackupFileName(
        nowMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): String {
        val timestamp = Instant.ofEpochMilli(nowMs)
            .atZone(zoneId)
            .format(FILE_TIMESTAMP_FORMATTER)
        return "$DEFAULT_FILE_PREFIX$timestamp.json"
    }

    /**
     * 有界读取输入流并按 UTF-8 解码（自动剥离 UTF-8 BOM）。
     * 若文件为空白或体积超过 [maxBytes]，抛出带明确提示的 [IllegalArgumentException]。
     */
    fun readBoundedUtf8(
        input: InputStream,
        maxBytes: Long = MAX_BACKUP_BYTES
    ): String {
        require(maxBytes > 0L) { "备份大小上限必须大于 0" }
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE_BYTES)
        val out = ByteArrayOutputStream()
        var total = 0L
        input.use { stream ->
            while (true) {
                val remaining = maxBytes - total
                // 仅在接近上限时限制单次读取为 remaining + 1，既高效分块又能立即拦截超限文件
                val toRead = if (remaining >= buffer.size) buffer.size else (remaining + 1L).toInt()
                val read = stream.read(buffer, 0, toRead)
                if (read < 0) break
                if (read == 0) continue
                total += read
                if (total > maxBytes) {
                    throw IllegalArgumentException(
                        "备份文件过大，超过大小上限（${formatSizeLimit(maxBytes)}）"
                    )
                }
                out.write(buffer, 0, read)
            }
        }
        val text = out.toString(StandardCharsets.UTF_8.name()).removePrefix("\uFEFF")
        if (text.isBlank()) {
            throw IllegalArgumentException("备份文件内容为空")
        }
        return text
    }

    /**
     * 判断输入文本是否为加密备份信封格式。
     */
    fun isEncryptedBackup(rawJson: String): Boolean {
        val trimmed = rawJson.trim().removePrefix("\uFEFF").trim()
        if (!trimmed.startsWith("{")) return false
        val obj = runCatching { JsonParser.parseString(trimmed) }
            .getOrNull()
            ?.takeIf { it.isJsonObject }
            ?.asJsonObject
            ?: return false
        val format = obj.get("format")
            ?.takeIf { it.isJsonPrimitive }
            ?.asString
        return format == ENCRYPTED_FORMAT_ID
    }

    /**
     * 使用口令（PBKDF2WithHmacSHA256 + AES-256-GCM）将合法备份 JSON 封装为加密信封。
     */
    fun encryptBackupJson(plainJson: String, password: String): String {
        require(password.isNotEmpty()) { "加密密码不能为空" }
        val normalizedPlain = validateBackupJson(plainJson).getOrThrow()

        val random = SecureRandom()
        val salt = ByteArray(SALT_BYTES).also { random.nextBytes(it) }
        val iv = ByteArray(GCM_IV_BYTES).also { random.nextBytes(it) }

        val keyBytes = deriveAesKey(password, salt, DEFAULT_KDF_ITERATIONS)
        val ciphertext = try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.ENCRYPT_MODE,
                SecretKeySpec(keyBytes, "AES"),
                GCMParameterSpec(GCM_TAG_BITS, iv)
            )
            cipher.updateAAD(ENVELOPE_AAD)
            cipher.doFinal(normalizedPlain.toByteArray(StandardCharsets.UTF_8))
        } finally {
            keyBytes.fill(0)
        }

        val b64 = Base64.getEncoder()
        return JsonObject().apply {
            addProperty("format", ENCRYPTED_FORMAT_ID)
            addProperty("version", ENCRYPTED_FORMAT_VERSION)
            addProperty("kdf", KDF_ALGORITHM)
            addProperty("iterations", DEFAULT_KDF_ITERATIONS)
            addProperty("salt", b64.encodeToString(salt))
            addProperty("iv", b64.encodeToString(iv))
            addProperty("ciphertext", b64.encodeToString(ciphertext))
        }.toString()
    }

    /**
     * 解密加密备份信封并校验内部备份 JSON 结构；密码错误时返回明确提示。
     */
    fun decryptBackupJson(envelopeJson: String, password: String): Result<String> {
        if (password.isEmpty()) {
            return Result.failure(IllegalArgumentException("请输入解密密码"))
        }
        val trimmed = envelopeJson.trim().removePrefix("\uFEFF").trim()
        if (trimmed.isEmpty()) {
            return Result.failure(IllegalArgumentException("备份文件内容为空"))
        }
        val obj = try {
            JsonParser.parseString(trimmed).takeIf { it.isJsonObject }?.asJsonObject
                ?: return Result.failure(IllegalArgumentException("加密备份格式无效：根节点必须是 JSON 对象"))
        } catch (e: JsonParseException) {
            return Result.failure(IllegalArgumentException("备份文件不是有效的 JSON 格式", e))
        }

        val format = obj.get("format")?.takeIf { it.isJsonPrimitive }?.asString
        if (format != ENCRYPTED_FORMAT_ID) {
            return Result.failure(IllegalArgumentException("不支持的加密备份格式"))
        }
        val version = obj.get("version")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asInt
        if (version != ENCRYPTED_FORMAT_VERSION) {
            return Result.failure(IllegalArgumentException("不支持的加密备份版本（${version ?: "未知"}）"))
        }
        val kdf = obj.get("kdf")?.takeIf { it.isJsonPrimitive }?.asString
        if (kdf != KDF_ALGORITHM) {
            return Result.failure(IllegalArgumentException("不支持的密钥派生算法"))
        }
        val iterations = obj.get("iterations")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asInt
            ?: return Result.failure(IllegalArgumentException("加密备份缺少迭代次数"))
        if (iterations !in MIN_KDF_ITERATIONS..MAX_KDF_ITERATIONS) {
            return Result.failure(IllegalArgumentException("加密备份参数超出安全范围"))
        }

        val b64 = Base64.getDecoder()
        val salt = obj.get("salt")?.takeIf { it.isJsonPrimitive }?.asString
            ?.let { runCatching { b64.decode(it) }.getOrNull() }
            ?.takeIf { it.size >= 8 }
            ?: return Result.failure(IllegalArgumentException("加密备份盐值格式无效"))
        val iv = obj.get("iv")?.takeIf { it.isJsonPrimitive }?.asString
            ?.let { runCatching { b64.decode(it) }.getOrNull() }
            ?.takeIf { it.size == GCM_IV_BYTES }
            ?: return Result.failure(IllegalArgumentException("加密备份 IV 格式无效"))
        val ciphertext = obj.get("ciphertext")?.takeIf { it.isJsonPrimitive }?.asString
            ?.let { runCatching { b64.decode(it) }.getOrNull() }
            ?.takeIf { it.size > GCM_TAG_BITS / 8 }
            ?: return Result.failure(IllegalArgumentException("加密备份密文格式无效"))

        val keyBytes = deriveAesKey(password, salt, iterations)
        val plainText = try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE,
                SecretKeySpec(keyBytes, "AES"),
                GCMParameterSpec(GCM_TAG_BITS, iv)
            )
            cipher.updateAAD(ENVELOPE_AAD)
            String(cipher.doFinal(ciphertext), StandardCharsets.UTF_8)
        } catch (e: AEADBadTagException) {
            return Result.failure(IllegalArgumentException("密码错误或备份文件已被篡改", e))
        } catch (e: Exception) {
            return Result.failure(IllegalArgumentException("解密备份失败：${e.message ?: "数据损坏"}", e))
        } finally {
            keyBytes.fill(0)
        }

        return validateBackupJson(plainText)
    }

    /**
     * 轻量校验备份 JSON 结构：根节点必须为 JSON 对象，且至少包含一个有效的
     * `nodes`（节点对象数组）、`subscriptions`（订阅对象数组）或 `settings`（配置对象）字段。
     */
    fun validateBackupJson(rawJson: String): Result<String> {
        val trimmed = rawJson.trim().removePrefix("\uFEFF").trim()
        if (trimmed.isEmpty()) {
            return Result.failure(IllegalArgumentException("备份文件内容为空"))
        }
        val element = try {
            JsonParser.parseString(trimmed)
        } catch (e: JsonParseException) {
            return Result.failure(IllegalArgumentException("备份文件不是有效的 JSON 格式", e))
        }
        if (!element.isJsonObject) {
            return Result.failure(IllegalArgumentException("备份格式无效：根节点必须是 JSON 对象"))
        }
        val root = element.asJsonObject
        val nodesElem = root.get("nodes")?.takeUnless { it.isJsonNull }
        val subsElem = root.get("subscriptions")?.takeUnless { it.isJsonNull }
        val settingsElem = root.get("settings")?.takeUnless { it.isJsonNull }

        if (nodesElem == null && subsElem == null && settingsElem == null) {
            return Result.failure(
                IllegalArgumentException("备份格式无效：缺少 nodes、subscriptions 或 settings 字段")
            )
        }
        if (nodesElem != null && (!nodesElem.isJsonArray || nodesElem.asJsonArray.any { !it.isJsonObject })) {
            return Result.failure(
                IllegalArgumentException("备份格式无效：nodes 字段必须是节点对象数组")
            )
        }
        if (subsElem != null && (!subsElem.isJsonArray || subsElem.asJsonArray.any { !it.isJsonObject })) {
            return Result.failure(
                IllegalArgumentException("备份格式无效：subscriptions 字段必须是订阅对象数组")
            )
        }
        if (settingsElem != null && !settingsElem.isJsonObject) {
            return Result.failure(
                IllegalArgumentException("备份格式无效：settings 字段必须是 JSON 对象")
            )
        }
        return Result.success(trimmed)
    }

    /**
     * 有界读取输入流并执行 JSON 结构预校验，返回规范化后的备份 JSON 文本。
     */
    fun readAndValidateBackup(
        input: InputStream,
        maxBytes: Long = MAX_BACKUP_BYTES
    ): Result<String> = runCatching {
        val raw = readBoundedUtf8(input, maxBytes)
        validateBackupJson(raw).getOrThrow()
    }

    private fun deriveAesKey(password: String, salt: ByteArray, iterations: Int): ByteArray {
        val chars = password.toCharArray()
        val spec = PBEKeySpec(chars, salt, iterations, AES_KEY_BITS)
        return try {
            SecretKeyFactory.getInstance(KDF_ALGORITHM).generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
            chars.fill('\u0000')
        }
    }

    private fun formatSizeLimit(maxBytes: Long): String {
        val mb = 1024L * 1024L
        val kb = 1024L
        return when {
            maxBytes >= mb && maxBytes % mb == 0L -> "${maxBytes / mb} MB"
            maxBytes >= kb && maxBytes % kb == 0L -> "${maxBytes / kb} KB"
            else -> "$maxBytes B"
        }
    }
}
