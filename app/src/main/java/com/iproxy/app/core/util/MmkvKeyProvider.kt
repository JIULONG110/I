package com.iproxy.app.core.util

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.security.KeyStore
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * MMKV 加密密钥管理器：
 * 使用 Android Keystore（AES-256-GCM）包裹随机生成的 24 字节（Base64 后满 32 字节 UTF-8）数据加密密钥，
 * 并通过文件锁 + 进程内互斥保证 UI 主进程与 `:vpn` 子进程并发读取到完全一致的密钥。
 *
 * 严格 fail-closed：Keystore 不可用或密钥密文被篡改时直接抛异常，绝不静默降级为明文或固定口令。
 */
internal object MmkvKeyProvider {

    private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
    private const val KEY_ALIAS = "iproxy_mmkv_master_key_v1"
    private const val CIPHER_TRANSFORMATION = "AES/GCM/NoPadding"
    private const val GCM_TAG_BITS = 128
    private const val GCM_IV_BYTES = 12
    private const val RAW_ENTROPY_BYTES = 24 // Base64 编码后恰好 32 个 ASCII 字符（32 字节），适配 MMKV AES-256
    private const val BLOB_MAGIC = 0x49504D4B // "IPMK"
    private const val BLOB_VERSION = 1
    private const val KEY_BLOB_FILE_NAME = "mmkv_master_key_v1.bin"
    private const val KEY_LOCK_FILE_NAME = "mmkv_master_key_v1.lock"

    private val processLock = Any()

    internal interface KeyWrapBackend {
        fun wrap(plainBytes: ByteArray): ByteArray
        fun unwrap(blobBytes: ByteArray): ByteArray
    }

    internal object AndroidKeystoreBackend : KeyWrapBackend {
        private fun getOrCreateMasterKey(): SecretKey {
            val keyStore = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
            val existing = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
            if (existing != null) return existing

            val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
            val spec = KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .build()
            generator.init(spec)
            return generator.generateKey()
        }

        override fun wrap(plainBytes: ByteArray): ByteArray {
            val masterKey = getOrCreateMasterKey()
            val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, masterKey)
            val iv = cipher.iv ?: error("Android Keystore 未返回 GCM IV")
            require(iv.size == GCM_IV_BYTES) { "非法 GCM IV 长度: ${iv.size}" }
            val encrypted = cipher.doFinal(plainBytes)
            return encodeBlob(iv, encrypted)
        }

        override fun unwrap(blobBytes: ByteArray): ByteArray {
            val (iv, ciphertext) = decodeBlob(blobBytes)
            val keyStore = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
            val masterKey = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
                ?: error("Android Keystore 缺少主密钥 $KEY_ALIAS，拒绝降级读取")
            val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, masterKey, GCMParameterSpec(GCM_TAG_BITS, iv))
            return cipher.doFinal(ciphertext)
        }
    }

    fun getOrCreateCryptKey(context: Context): String {
        val dir = context.applicationContext.filesDir
        return getOrCreateCryptKey(
            storageDir = dir,
            backend = AndroidKeystoreBackend
        )
    }

    internal fun getOrCreateCryptKey(
        storageDir: File,
        backend: KeyWrapBackend,
        random: SecureRandom = SecureRandom()
    ): String {
        if (!storageDir.exists()) {
            storageDir.mkdirs()
        }
        val blobFile = File(storageDir, KEY_BLOB_FILE_NAME)
        val lockFile = File(storageDir, KEY_LOCK_FILE_NAME)

        synchronized(processLock) {
            RandomAccessFile(lockFile, "rw").use { raf ->
                raf.channel.lock().use {
                    if (blobFile.isFile) {
                        val existingBlob = blobFile.readBytes()
                        if (existingBlob.isEmpty()) {
                            error("MMKV 密钥文件为空或已损坏，拒绝降级为明文")
                        }
                        val unwrapped = runCatching { backend.unwrap(existingBlob) }
                            .getOrElse { err ->
                                throw IllegalStateException("Android Keystore 解包 MMKV 密钥失败，拒绝降级", err)
                            }
                        return formatAndValidateRawKey(unwrapped)
                    }

                    val rawBytes = ByteArray(RAW_ENTROPY_BYTES).also { random.nextBytes(it) }
                    val wrapped = runCatching { backend.wrap(rawBytes) }
                        .getOrElse { err ->
                            rawBytes.fill(0)
                            throw IllegalStateException("Android Keystore 封装 MMKV 密钥失败，拒绝明文落盘", err)
                        }
                    val tmpFile = File(storageDir, "$KEY_BLOB_FILE_NAME.tmp.${System.nanoTime()}")
                    try {
                        tmpFile.writeBytes(wrapped)
                        if (!tmpFile.renameTo(blobFile)) {
                            blobFile.writeBytes(wrapped)
                            tmpFile.delete()
                        }
                    } finally {
                        if (tmpFile.exists()) tmpFile.delete()
                    }
                    return formatAndValidateRawKey(rawBytes)
                }
            }
        }
    }

    internal fun encodeBlob(iv: ByteArray, ciphertext: ByteArray): ByteArray {
        require(iv.size == GCM_IV_BYTES) { "IV 长度必须为 $GCM_IV_BYTES 字节" }
        require(ciphertext.isNotEmpty()) { "密文不能为空" }
        val baos = ByteArrayOutputStream(16 + iv.size + ciphertext.size)
        DataOutputStream(baos).use { out ->
            out.writeInt(BLOB_MAGIC)
            out.writeInt(BLOB_VERSION)
            out.writeInt(iv.size)
            out.write(iv)
            out.writeInt(ciphertext.size)
            out.write(ciphertext)
        }
        return baos.toByteArray()
    }

    internal fun decodeBlob(blobBytes: ByteArray): Pair<ByteArray, ByteArray> {
        require(blobBytes.size > 16) { "密钥密文格式无效" }
        DataInputStream(ByteArrayInputStream(blobBytes)).use { inp ->
            val magic = inp.readInt()
            require(magic == BLOB_MAGIC) { "密钥密文魔数校验失败" }
            val version = inp.readInt()
            require(version == BLOB_VERSION) { "不支持的密钥密文版本: $version" }
            val ivLen = inp.readInt()
            require(ivLen == GCM_IV_BYTES) { "非法 IV 长度: $ivLen" }
            val iv = ByteArray(ivLen).also { inp.readFully(it) }
            val cipherLen = inp.readInt()
            require(cipherLen in 17..4096) { "非法密文长度: $cipherLen" }
            val cipher = ByteArray(cipherLen).also { inp.readFully(it) }
            require(inp.available() == 0) { "密钥密文存在未预期尾部数据" }
            return iv to cipher
        }
    }

    private fun formatAndValidateRawKey(rawBytes: ByteArray): String {
        return try {
            require(rawBytes.size == RAW_ENTROPY_BYTES) {
                "解包后的 MMKV 密钥长度异常: ${rawBytes.size}"
            }
            Base64.getEncoder().encodeToString(rawBytes)
        } finally {
            rawBytes.fill(0)
        }
    }
}
