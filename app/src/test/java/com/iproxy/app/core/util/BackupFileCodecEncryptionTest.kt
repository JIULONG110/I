package com.iproxy.app.core.util

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class BackupFileCodecEncryptionTest {

    private val samplePlainBackup = """
        {
          "nodes": [
            { "id": "n1", "name": "KR", "protocol": "VLESS", "server": "203.0.113.10", "port": 443 }
          ],
          "subscriptions": [],
          "settings": { "routingMode": "RULE_BYPASS_CN" }
        }
    """.trimIndent()

    @Test
    fun `encryptBackupJson produces AES-GCM envelope and round-trips to validated backup JSON`() {
        assertFalse(BackupFileCodec.isEncryptedBackup(samplePlainBackup))

        val envelope = BackupFileCodec.encryptBackupJson(samplePlainBackup, "StrongPass#2026")
        assertTrue(BackupFileCodec.isEncryptedBackup(envelope))
        assertFalse(envelope.contains("203.0.113.10"), "密文信封中不得泄露任何节点明文地址")

        val decrypted = BackupFileCodec.decryptBackupJson(envelope, "StrongPass#2026").getOrThrow()
        assertTrue(BackupFileCodec.validateBackupJson(decrypted).isSuccess)
        assertTrue(decrypted.contains("203.0.113.10"))
    }

    @Test
    fun `decryptBackupJson distinguishes wrong password clearly and rejects tampered ciphertext`() {
        val envelope = BackupFileCodec.encryptBackupJson(samplePlainBackup, "Correct#123")

        val wrongPwdResult = BackupFileCodec.decryptBackupJson(envelope, "Wrong#123")
        assertTrue(wrongPwdResult.isFailure)
        val msg = wrongPwdResult.exceptionOrNull()?.message.orEmpty()
        assertTrue(msg.contains("密码错误"), "错误密码应给出明确的密码错误提示，实际：$msg")
        assertFalse(msg.contains("格式无效"), "错误密码不得模糊报错为格式无效：$msg")

        // 篡改密文末尾字符后（改变 AAD/Tag）必须拦截拒绝
        val tampered = envelope.replace("\"ciphertext\":\"", "\"ciphertext\":\"AA")
        val tamperedResult = BackupFileCodec.decryptBackupJson(tampered, "Correct#123")
        assertTrue(tamperedResult.isFailure)
    }
}
