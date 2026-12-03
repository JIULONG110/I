package com.iproxy.app.core.util

import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * SAF `.json` 配置备份文件编解码与安全校验工具：
 * 1. 生成带本地时间戳的默认备份文件名（`i-proxy-backup-YYYYMMDD-HHmm.json`）；
 * 2. 有界读取 UTF-8 输入流，防止超大或畸形文件导致内存溢出；
 * 3. 轻量校验备份 JSON 根节点对象与 `nodes` / `subscriptions` / `settings` 结构。
 */
object BackupFileCodec {

    const val MAX_BACKUP_BYTES: Long = 16L * 1024 * 1024
    const val MIME_TYPE_JSON: String = "application/json"

    private const val DEFAULT_FILE_PREFIX = "i-proxy-backup-"
    private const val DEFAULT_BUFFER_SIZE_BYTES = 16 * 1024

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
