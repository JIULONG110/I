package com.iproxy.app.core.util

import android.content.Context
import com.iproxy.app.core.util.HttpSecurity.hardenHttpsRedirects
import com.iproxy.app.data.local.AppStorage
import com.iproxy.app.data.model.AppSettings
import com.iproxy.app.data.model.Subscription
import com.iproxy.app.data.repository.AppRepository
import com.iproxy.app.data.repository.GeoDbFile
import com.sun.net.httpserver.HttpServer
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.security.MessageDigest

class SecurityHardeningTest {

    @TempDir
    lateinit var tempDir: File

    @BeforeEach
    fun setUp() {
        CoreLogBuffer.clear()
    }

    @AfterEach
    fun tearDown() {
        CoreLogBuffer.clear()
    }

    @Test
    fun `FormatUtils masks hostnames IPs URLs and CoreLogBuffer redacts secrets`() {
        assertEquals("198.51.*.*", FormatUtils.maskHostForLog("198.51.100.77"))
        assertEquals("2001:db8:***", FormatUtils.maskHostForLog("2001:db8:85a3::1"))
        assertEquals("ed***.com", FormatUtils.maskHostForLog("edge1.secretairport.com"))
        assertEquals(
            "https://sub.example.com/***",
            FormatUtils.maskUrlForLog("https://user:pass@sub.example.com/api/v1/sub?token=abc123")
        )

        CoreLogBuffer.i(
            "Test",
            "导入 vless://secret-uuid@host.com:443?sni=x.com 订阅 https://u:p@sub.com/path?token=xyz " +
                "uuid=12345678-1234-5678-9abc-1234567890ab"
        )
        val exported = CoreLogBuffer.exportAsText()
        assertFalse(exported.contains("secret-uuid"))
        assertFalse(exported.contains("token=xyz"))
        assertFalse(exported.contains("12345678-1234-5678-9abc-1234567890ab"))
        assertTrue(exported.contains("vless://[redacted]"))
        assertTrue(exported.contains("https://***@sub.com/path?***"))
        assertTrue(exported.contains("12345678-****"))
    }

    @Test
    fun `HttpSecurity blocks HTTPS downgrade redirects and bounds huge responses`() {
        val client = OkHttpClient.Builder().hardenHttpsRedirects().build()
        val downgradeInterceptor = client.interceptors.last()

        val httpsReq = Request.Builder().url("https://github.com/JIULONG110/I/releases/latest").build()
        val chain = mockk<okhttp3.Interceptor.Chain>()
        every { chain.request() } returns httpsReq
        every { chain.proceed(httpsReq) } returns Response.Builder()
            .request(httpsReq)
            .protocol(Protocol.HTTP_1_1)
            .code(302)
            .message("Found")
            .header("Location", "http://evil.example.com/malicious.apk")
            .body("".toResponseBody())
            .build()

        assertThrows(IOException::class.java) {
            downgradeInterceptor.intercept(chain)
        }

        val smallResp = Response.Builder()
            .request(httpsReq)
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .body("12345678901".toResponseBody())
            .build()
        assertThrows(IllegalStateException::class.java) {
            HttpSecurity.readBoundedString(smallResp, maxBytes = 8L)
        }
    }

    @Test
    fun `parseSha256Sum parses valid files and rejects HTML error pages or wrong filenames`() {
        val hash = "9dc8e7de8db8300ce27b606f4a30632265713d2f33bcc568c0d2c44c825c8687"
        assertEquals(hash, AppRepository.parseSha256Sum("$hash  geoip.dat\n", "geoip.dat"))
        assertEquals(hash.lowercase(), AppRepository.parseSha256Sum("${hash.uppercase()} *geosite.dat\n", "geosite.dat"))
        assertNull(AppRepository.parseSha256Sum("$hash  geosite.dat\n", "geoip.dat"))
        assertNull(AppRepository.parseSha256Sum("<html>404 Not Found</html>", "geoip.dat"))
    }

    @Test
    fun `GeoDB update verifies SHA256 rejects tampered mirrors and preserves old files`() = runBlocking {
        val validBytes = byteArrayOf(0x0A, 0x10, 0x20, 0x30, 0x40, 0x50)
        val validSha = sha256(validBytes)
        val tamperedBytes = byteArrayOf(0x0A, 0x99.toByte(), 0x88.toByte(), 0x77, 0x66, 0x55)
        val tamperedSha = sha256(tamperedBytes)

        val targetDir = File(tempDir, "assets").apply { mkdirs() }
        val existingGeoIp = File(targetDir, "geoip.dat").apply { writeBytes(byteArrayOf(0x0A, 0x01, 0x02, 0x03)) }
        val existingGeoSite = File(targetDir, "geosite.dat").apply { writeBytes(byteArrayOf(0x0A, 0x04, 0x05, 0x06)) }

        val storage = mockStorage()
        val repo = AppRepository(mockk<Context>(), storage)
        val testFiles = listOf(GeoDbFile("geoip.dat", 4L), GeoDbFile("geosite.dat", 4L))

        // 场景 1：API 给出上游 digest，即使唯一可达的镜像站同时篡改二进制与其自身的 .sha256sum，依然被拦截且旧文件不受损
        val evilMirror = startGeoServer(
            filePayloads = mapOf(
                "/Loyalsoldier/v2ray-rules-dat/releases/download/v20261202/geoip.dat" to tamperedBytes,
                "/Loyalsoldier/v2ray-rules-dat/releases/download/v20261202/geosite.dat" to validBytes,
                "/Loyalsoldier/v2ray-rules-dat/releases/download/v20261202/geoip.dat.sha256sum" to "$tamperedSha  geoip.dat\n".toByteArray(),
                "/Loyalsoldier/v2ray-rules-dat/releases/download/v20261202/geosite.dat.sha256sum" to "$validSha  geosite.dat\n".toByteArray()
            )
        )
        val apiServer = startGeoServer(
            apiJson = """
                {
                  "tag_name": "v20261202",
                  "assets": [
                    { "name": "geoip.dat", "digest": "sha256:$validSha" },
                    { "name": "geosite.dat", "digest": "sha256:$validSha" }
                  ]
                }
            """.trimIndent()
        )
        try {
            val blocked = repo.updateGeoDatabasesFromSources(
                baseDownloadUrls = listOf("http://127.0.0.1:${evilMirror.address.port}"),
                apiLatestUrl = "http://127.0.0.1:${apiServer.address.port}/api",
                files = testFiles,
                targetDirOverride = targetDir
            )
            assertTrue(blocked.isFailure, "镜像返回被篡改且不匹配上游 digest 的文件必须被拒绝")
            assertEquals(listOf<Byte>(0x0A, 0x01, 0x02, 0x03), existingGeoIp.readBytes().toList())
            assertEquals(listOf<Byte>(0x0A, 0x04, 0x05, 0x06), existingGeoSite.readBytes().toList())
            assertFalse(File(targetDir, "geoip.dat.tmp").exists())
        } finally {
            evilMirror.stop(0)
            apiServer.stop(0)
        }

        // 场景 2：上游不可达、两镜像均无恶意时（多源 .sha256sum 一致 + 摘要匹配），原子替换成功
        val goodMirror1 = startGeoServer(
            filePayloads = mapOf(
                "/Loyalsoldier/v2ray-rules-dat/releases/latest/download/geoip.dat" to validBytes,
                "/Loyalsoldier/v2ray-rules-dat/releases/latest/download/geosite.dat" to validBytes,
                "/Loyalsoldier/v2ray-rules-dat/releases/latest/download/geoip.dat.sha256sum" to "$validSha  geoip.dat\n".toByteArray(),
                "/Loyalsoldier/v2ray-rules-dat/releases/latest/download/geosite.dat.sha256sum" to "$validSha  geosite.dat\n".toByteArray()
            )
        )
        val goodMirror2 = startGeoServer(
            filePayloads = mapOf(
                "/Loyalsoldier/v2ray-rules-dat/releases/latest/download/geoip.dat.sha256sum" to "$validSha  geoip.dat\n".toByteArray(),
                "/Loyalsoldier/v2ray-rules-dat/releases/latest/download/geosite.dat.sha256sum" to "$validSha  geosite.dat\n".toByteArray()
            )
        )
        try {
            val closedPort = java.net.ServerSocket(0).use { it.localPort }
            val ok = repo.updateGeoDatabasesFromSources(
                baseDownloadUrls = listOf(
                    "http://127.0.0.1:$closedPort",
                    "http://127.0.0.1:${goodMirror1.address.port}",
                    "http://127.0.0.1:${goodMirror2.address.port}"
                ),
                apiLatestUrl = "http://127.0.0.1:$closedPort/api",
                files = testFiles,
                targetDirOverride = targetDir
            )
            assertTrue(ok.isSuccess, "一致的 SHA-256 校验通过后应更新成功: ${ok.exceptionOrNull()}")
            assertEquals(validBytes.toList(), existingGeoIp.readBytes().toList())
            assertEquals(validBytes.toList(), existingGeoSite.readBytes().toList())

            // 场景 3：无上游 digest 且镜像缺少 .sha256sum 文件（fail-closed）-> 必须拒绝更新
            val noChecksumMirror = startGeoServer(
                filePayloads = mapOf(
                    "/Loyalsoldier/v2ray-rules-dat/releases/latest/download/geoip.dat" to tamperedBytes,
                    "/Loyalsoldier/v2ray-rules-dat/releases/latest/download/geosite.dat" to tamperedBytes
                )
            )
            try {
                val missingSum = repo.updateGeoDatabasesFromSources(
                    baseDownloadUrls = listOf(
                        "http://127.0.0.1:$closedPort",
                        "http://127.0.0.1:${noChecksumMirror.address.port}"
                    ),
                    apiLatestUrl = "http://127.0.0.1:$closedPort/api",
                    files = testFiles,
                    targetDirOverride = targetDir
                )
                assertTrue(missingSum.isFailure, "缺少 .sha256sum 校验文件时必须安全失败")
                assertEquals(validBytes.toList(), existingGeoIp.readBytes().toList())
            } finally {
                noChecksumMirror.stop(0)
            }
        } finally {
            goodMirror1.stop(0)
            goodMirror2.stop(0)
        }
    }

    @Test
    fun `refreshSubscription redacts subscription URL secrets from error state and logs`() = runBlocking {
        val secretUrl = "https://127.0.0.1:${java.net.ServerSocket(0).use { it.localPort }}/api/sub?token=SUPERSECRET999"
        val sub = Subscription(id = "sub-1", name = "测试订阅", url = secretUrl)
        val savedSubs = mutableListOf(sub)
        val storage = mockk<AppStorage>(relaxed = true)
        every { storage.nodesFlow } returns MutableStateFlow(emptyList())
        every { storage.subscriptionsFlow } returns MutableStateFlow(savedSubs)
        every { storage.selectedNodeIdFlow } returns MutableStateFlow(null)
        every { storage.settingsFlow } returns MutableStateFlow(AppSettings())
        every { storage.readSubscriptionsSync() } answers { savedSubs.toList() }
        every { storage.saveSubscriptionsSync(any()) } answers {
            savedSubs.clear()
            savedSubs.addAll(firstArg())
        }

        val repo = AppRepository(mockk<Context>(), storage)
        val res = repo.refreshSubscription(sub.id)
        assertTrue(res.isFailure)
        val recordedErr = savedSubs.first().lastError.orEmpty()
        assertFalse(recordedErr.contains("SUPERSECRET999"), "订阅错误状态不得包含真实 token: $recordedErr")
        assertFalse(CoreLogBuffer.exportAsText().contains("SUPERSECRET999"))
    }

    private fun mockStorage(): AppStorage {
        val storage = mockk<AppStorage>(relaxed = true)
        every { storage.nodesFlow } returns MutableStateFlow(emptyList())
        every { storage.subscriptionsFlow } returns MutableStateFlow(emptyList())
        every { storage.selectedNodeIdFlow } returns MutableStateFlow(null)
        every { storage.settingsFlow } returns MutableStateFlow(AppSettings())
        return storage
    }

    private fun startGeoServer(
        filePayloads: Map<String, ByteArray> = emptyMap(),
        apiJson: String? = null
    ): HttpServer {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex ->
            val path = ex.requestURI.path
            when {
                apiJson != null && path == "/api" -> {
                    val bytes = apiJson.toByteArray()
                    ex.sendResponseHeaders(200, bytes.size.toLong())
                    ex.responseBody.use { it.write(bytes) }
                }
                filePayloads.containsKey(path) -> {
                    val bytes = filePayloads.getValue(path)
                    if (ex.requestMethod.equals("HEAD", ignoreCase = true)) {
                        ex.sendResponseHeaders(200, -1)
                    } else {
                        ex.sendResponseHeaders(200, bytes.size.toLong())
                        ex.responseBody.use { it.write(bytes) }
                    }
                }
                else -> {
                    ex.sendResponseHeaders(404, -1)
                }
            }
            ex.close()
        }
        server.start()
        return server
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
