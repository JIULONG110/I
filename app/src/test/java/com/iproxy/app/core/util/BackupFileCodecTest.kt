package com.iproxy.app.core.util

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.ByteArrayInputStream
import java.io.FilterInputStream
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.ZoneId

class BackupFileCodecTest {

    @Test
    fun `defaultBackupFileName formats zero-padded timestamp in requested zone`() {
        val instantMs = Instant.parse("2026-12-02T13:53:45Z").toEpochMilli()
        assertEquals(
            "i-proxy-backup-20261202-1353.json",
            BackupFileCodec.defaultBackupFileName(instantMs, ZoneId.of("UTC"))
        )
        assertEquals(
            "i-proxy-backup-20261202-2153.json",
            BackupFileCodec.defaultBackupFileName(instantMs, ZoneId.of("Asia/Shanghai"))
        )

        val paddedMs = Instant.parse("2026-01-05T04:07:00Z").toEpochMilli()
        assertEquals(
            "i-proxy-backup-20260105-0407.json",
            BackupFileCodec.defaultBackupFileName(paddedMs, ZoneId.of("UTC"))
        )

        val currentName = BackupFileCodec.defaultBackupFileName()
        assertTrue(Regex("""^i-proxy-backup-\d{8}-\d{4}\.json$""").matches(currentName))
    }

    @Test
    fun `readBoundedUtf8 reads exact limit multi-byte UTF-8 and strips BOM`() {
        val repeatedChinese = "香港节点-".repeat(4_000) // > 16 KB, multi-byte UTF-8 across chunks
        val payload = "{\"nodes\":[{\"name\":\"$repeatedChinese\"}]}"
        val bomPrefixedBytes = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) +
            payload.toByteArray(StandardCharsets.UTF_8)

        var closedOnSuccess = false
        val trackedStream = object : FilterInputStream(ByteArrayInputStream(bomPrefixedBytes)) {
            override fun close() {
                closedOnSuccess = true
                super.close()
            }
        }

        val read = BackupFileCodec.readBoundedUtf8(
            input = trackedStream,
            maxBytes = bomPrefixedBytes.size.toLong()
        )
        assertEquals(payload, read)
        assertTrue(closedOnSuccess)
    }

    @Test
    fun `readBoundedUtf8 rejects oversized empty whitespace and invalid bounds`() {
        val content = "12345678901".toByteArray(StandardCharsets.UTF_8)
        var closedOnOversize = false
        val oversizeStream = object : FilterInputStream(ByteArrayInputStream(content)) {
            override fun close() {
                closedOnOversize = true
                super.close()
            }
        }

        val oversizeError = assertThrows(IllegalArgumentException::class.java) {
            BackupFileCodec.readBoundedUtf8(oversizeStream, maxBytes = 10L)
        }
        assertTrue(oversizeError.message.orEmpty().contains("过大"))
        assertTrue(closedOnOversize)

        val emptyError = assertThrows(IllegalArgumentException::class.java) {
            BackupFileCodec.readBoundedUtf8(ByteArrayInputStream(ByteArray(0)))
        }
        assertTrue(emptyError.message.orEmpty().contains("为空"))

        val whitespaceError = assertThrows(IllegalArgumentException::class.java) {
            BackupFileCodec.readBoundedUtf8(ByteArrayInputStream("  \n\t ".toByteArray(StandardCharsets.UTF_8)))
        }
        assertTrue(whitespaceError.message.orEmpty().contains("为空"))

        val bomOnlyError = assertThrows(IllegalArgumentException::class.java) {
            BackupFileCodec.readBoundedUtf8(
                ByteArrayInputStream("\uFEFF  \n".toByteArray(StandardCharsets.UTF_8))
            )
        }
        assertTrue(bomOnlyError.message.orEmpty().contains("为空"))

        assertThrows(IllegalArgumentException::class.java) {
            BackupFileCodec.readBoundedUtf8(ByteArrayInputStream(content), maxBytes = 0L)
        }
    }

    @Test
    fun `validateBackupJson accepts valid full and partial backup shapes`() {
        val fullJson = """
            {
              "nodes": [
                { "id": "n1", "name": "Tokyo", "protocol": "VLESS", "server": "1.2.3.4", "port": 443 }
              ],
              "subscriptions": [
                { "id": "s1", "name": "Main", "url": "https://example.com/sub" }
              ],
              "settings": {
                "routingMode": "RULE_BYPASS_CN",
                "socksPort": 10808
              }
            }
        """
        val fullResult = BackupFileCodec.validateBackupJson(fullJson)
        assertTrue(fullResult.isSuccess)
        assertEquals(fullJson.trim(), fullResult.getOrThrow())

        assertTrue(BackupFileCodec.validateBackupJson("""{"nodes":[]}""").isSuccess)
        assertTrue(BackupFileCodec.validateBackupJson("""{"subscriptions":[]}""").isSuccess)
        assertTrue(BackupFileCodec.validateBackupJson("""{"settings":{"socksPort":10808}}""").isSuccess)
        assertTrue(
            BackupFileCodec.validateBackupJson("""{"nodes":null,"subscriptions":[],"settings":{}}""").isSuccess
        )
    }

    @Test
    fun `validateBackupJson rejects malformed non-object empty or mismatched shapes`() {
        val invalidInputs = listOf(
            "",
            "   \n",
            "{not valid json",
            """{"nodes":[]} trailing""",
            "[]",
            "\"just a string\"",
            "123",
            "null",
            "{}",
            """{"outbounds":[{"protocol":"freedom"}]}""",
            """{"nodes":null,"subscriptions":null,"settings":null}""",
            """{"nodes":"not-an-array"}""",
            """{"nodes":[123]}""",
            """{"subscriptions":{}}""",
            """{"subscriptions":["https://example.com"]}""",
            """{"settings":[]}""",
            """{"settings":"bad"}"""
        )

        invalidInputs.forEach { sample ->
            val result = BackupFileCodec.validateBackupJson(sample)
            assertFalse(result.isSuccess, "Expected rejection for: $sample")
        }
    }

    @Test
    fun `readAndValidateBackup combines bounded read and structural JSON validation`() {
        val validBytes = "\uFEFF  {\"nodes\":[{\"name\":\"SG\"}],\"settings\":{\"vpnMtu\":1500}}  "
            .toByteArray(StandardCharsets.UTF_8)
        val okResult = BackupFileCodec.readAndValidateBackup(ByteArrayInputStream(validBytes))
        assertTrue(okResult.isSuccess)
        assertEquals(
            "{\"nodes\":[{\"name\":\"SG\"}],\"settings\":{\"vpnMtu\":1500}}",
            okResult.getOrThrow()
        )

        val badJsonResult = BackupFileCodec.readAndValidateBackup(
            ByteArrayInputStream("""{"inbounds":[]}""".toByteArray(StandardCharsets.UTF_8))
        )
        assertTrue(badJsonResult.isFailure)

        val oversizedResult = BackupFileCodec.readAndValidateBackup(
            ByteArrayInputStream("""{"nodes":[{"name":"abcdef"}]}""".toByteArray(StandardCharsets.UTF_8)),
            maxBytes = 10L
        )
        assertTrue(oversizedResult.isFailure)
    }
}
