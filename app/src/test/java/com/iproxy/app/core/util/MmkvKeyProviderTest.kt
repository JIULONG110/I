package com.iproxy.app.core.util

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Path
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class MmkvKeyProviderTest {

    private class InMemoryAesGcmBackend : MmkvKeyProvider.KeyWrapBackend {
        private val masterKey: SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

        override fun wrap(plainBytes: ByteArray): ByteArray {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, masterKey)
            val iv = cipher.iv
            val encrypted = cipher.doFinal(plainBytes)
            return MmkvKeyProvider.encodeBlob(iv, encrypted)
        }

        override fun unwrap(blobBytes: ByteArray): ByteArray {
            val (iv, encrypted) = MmkvKeyProvider.decodeBlob(blobBytes)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, masterKey, GCMParameterSpec(128, iv))
            return cipher.doFinal(encrypted)
        }
    }

    @Test
    fun `getOrCreateCryptKey persists wrapped 32-byte ASCII key and reloads identically`(@TempDir tempDir: Path) {
        val dir = tempDir.toFile()
        val backend = InMemoryAesGcmBackend()

        val firstKey = MmkvKeyProvider.getOrCreateCryptKey(dir, backend, SecureRandom())
        assertEquals(32, firstKey.length)
        assertTrue(firstKey.all { it.code in 0x20..0x7E }, "MMKV cryptKey 必须是纯 ASCII 字符")

        val blobFile = File(dir, "mmkv_master_key_v1.bin")
        assertTrue(blobFile.isFile && blobFile.length() > 32L)

        val secondKey = MmkvKeyProvider.getOrCreateCryptKey(dir, backend, SecureRandom())
        assertEquals(firstKey, secondKey)
    }

    @Test
    fun `tampered key blob or missing keystore entry fails closed without overwriting`(@TempDir tempDir: Path) {
        val dir = tempDir.toFile()
        val backend = InMemoryAesGcmBackend()
        val firstKey = MmkvKeyProvider.getOrCreateCryptKey(dir, backend, SecureRandom())

        val blobFile = File(dir, "mmkv_master_key_v1.bin")
        val bytes = blobFile.readBytes()
        bytes[bytes.size - 1] = (bytes[bytes.size - 1].toInt() xor 0xFF).toByte()
        blobFile.writeBytes(bytes)

        assertThrows(IllegalStateException::class.java) {
            MmkvKeyProvider.getOrCreateCryptKey(dir, backend, SecureRandom())
        }

        // 未绑定相同 masterKey 的新后端同样必须 fail-closed
        val emptyBackend = InMemoryAesGcmBackend()
        assertNotEquals("", firstKey)
        assertThrows(IllegalStateException::class.java) {
            MmkvKeyProvider.getOrCreateCryptKey(dir, emptyBackend, SecureRandom())
        }
    }

    @Test
    fun `wrap failure aborts fail-closed without leaving key blob on disk`(@TempDir tempDir: Path) {
        val dir = tempDir.toFile()
        val brokenBackend = object : MmkvKeyProvider.KeyWrapBackend {
            override fun wrap(plainBytes: ByteArray): ByteArray = error("Keystore unavailable")
            override fun unwrap(blobBytes: ByteArray): ByteArray = error("Keystore unavailable")
        }

        assertThrows(IllegalStateException::class.java) {
            MmkvKeyProvider.getOrCreateCryptKey(dir, brokenBackend, SecureRandom())
        }
        assertEquals(false, File(dir, "mmkv_master_key_v1.bin").exists())
    }
}
