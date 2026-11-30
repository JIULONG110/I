package com.iproxy.app.data.repository

import android.content.Context
import com.iproxy.app.core.util.DnsVerdict
import com.iproxy.app.core.util.LeakVerdict
import com.iproxy.app.data.local.AppStorage
import com.iproxy.app.data.model.AppSettings
import com.iproxy.app.data.model.RoutingMode
import com.sun.net.httpserver.HttpServer
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.concurrent.Executors

/**
 * 泄漏自检的仓库级测试：不依赖外网。
 *
 * 两个本地假 ip-api 服务器（直连基线一个、出口一个）+ 一个最小 SOCKS5 桩
 * （只处理 CONNECT，转发到 127.0.0.1，其他一律快速拒绝），通过 runLeakCheck
 * 的可选参数指向它们。
 *
 * 测试 IP 均取自文档保留段（RFC 5737），不会和真实地址撞上。
 */
class AppRepositoryLeakCheckTest {

    companion object {
        const val DIRECT_IP = "198.51.100.20"
        const val EXIT_IP = "203.0.113.10"
    }

    private lateinit var directServer: HttpServer
    private lateinit var proxiedServer: HttpServer
    private lateinit var socks: Socks5Stub
    private lateinit var dns: FakeDnsServer
    private lateinit var repository: AppRepository

    private fun directUrl(server: HttpServer) =
        "http://127.0.0.1:${server.address.port}/json"

    private fun settings(socksPort: Int, routingMode: RoutingMode = RoutingMode.RULE_BYPASS_CN) =
        AppSettings(socksPort = socksPort, remoteDns = "1.1.1.1", routingMode = routingMode)

    @BeforeEach
    fun setUp() {
        directServer = fakeIpApi(DIRECT_IP)
        proxiedServer = fakeIpApi(EXIT_IP)
        socks = Socks5Stub()
        dns = FakeDnsServer(whoamiIp = EXIT_IP)
        val storage = mockk<AppStorage>()
        every { storage.readSettingsSnapshotSync() } returns settings(socks.port)
        // AppRepository 构造时就会读这四个 Flow（nodesFlow 等），不桩会抛 MockKException。
        every { storage.nodesFlow } returns MutableStateFlow(emptyList())
        every { storage.subscriptionsFlow } returns MutableStateFlow(emptyList())
        every { storage.selectedNodeIdFlow } returns MutableStateFlow(null)
        every { storage.settingsFlow } returns MutableStateFlow(settings(socks.port))
        repository = AppRepository(mockk<Context>(), storage)
    }

    @AfterEach
    fun tearDown() {
        directServer.stop(0)
        proxiedServer.stop(0)
        socks.stop()
        dns.stop()
    }

    @Test
    fun `对照组_出口不同于直连基线_报未泄漏不误报`() = runBlocking {
        val result = repository.runLeakCheck(
            ipApiUrl = directUrl(proxiedServer),
            directIpApiUrl = directUrl(directServer),
            socksPort = socks.port,
            dnsSocksPort = socks.port,
            dnsResolverHost = "127.0.0.1",
            dnsResolverPort = dns.port
        )
        assertTrue(result.isSuccess, "自检本身应成功，失败原因：${result.exceptionOrNull()}")
        val check = result.getOrThrow()
        assertEquals(LeakVerdict.NOT_LEAKED, check.verdict)
        assertEquals(EXIT_IP, check.publicIp)
        assertEquals(DIRECT_IP, check.directIp)
        assertEquals(DnsVerdict.NOT_LEAKED, check.dnsVerdict)
        assertEquals(EXIT_IP, check.dnsResolverIp)
        assertEquals(true, check.dnsMeasured)
        assertEquals("test-pop", check.dnsServerId)
    }

    @Test
    fun `隧道已死_SOCKS端口关闭_报泄漏而不是失败`() = runBlocking {
        val result = repository.runLeakCheck(
            ipApiUrl = directUrl(proxiedServer),
            directIpApiUrl = directUrl(directServer),
            socksPort = closedPort(),
            dnsSocksPort = closedPort(),
        )
        assertTrue(result.isSuccess, "隧道已死时也必须返回成功结果带结论，而不是失败")
        val check = result.getOrThrow()
        assertEquals(LeakVerdict.LEAK_DETECTED, check.verdict)
        assertEquals("SOCKS 隧道不可达", check.verdictReason)
        assertEquals(DIRECT_IP, check.directIp)
    }

    @Test
    fun `分流切直连_出口等于直连基线_报泄漏`() = runBlocking {
        val bypassServer = fakeIpApi(DIRECT_IP)
        try {
            val result = repository.runLeakCheck(
                ipApiUrl = directUrl(bypassServer),
                directIpApiUrl = directUrl(directServer),
                socksPort = socks.port,
                dnsSocksPort = socks.port
            )
            assertTrue(result.isSuccess)
            val check = result.getOrThrow()
            assertEquals(LeakVerdict.LEAK_DETECTED, check.verdict)
            assertEquals(DIRECT_IP, check.publicIp)
        } finally {
            bypassServer.stop(0)
        }
    }

    @Test
    fun `直连基线拿不到_报无法判断而不是未泄漏`() = runBlocking {
        val result = repository.runLeakCheck(
            ipApiUrl = directUrl(proxiedServer),
            directIpApiUrl = "http://127.0.0.1:${closedPort()}/json",
            socksPort = socks.port,
            dnsSocksPort = socks.port
        )
        assertTrue(result.isSuccess)
        assertEquals(LeakVerdict.UNKNOWN, result.getOrThrow().verdict)
    }

    @Test
    fun `直连模式_出口等于直连_报无法判断而不是泄漏`() = runBlocking {
        val storage = mockk<AppStorage>()
        every { storage.readSettingsSnapshotSync() } returns
            settings(socks.port, RoutingMode.DIRECT)
        // 和 setUp 里一样：AppRepository 构造时就读这四个 Flow，不桩会抛 MockKException。
        every { storage.nodesFlow } returns MutableStateFlow(emptyList())
        every { storage.subscriptionsFlow } returns MutableStateFlow(emptyList())
        every { storage.selectedNodeIdFlow } returns MutableStateFlow(null)
        every { storage.settingsFlow } returns MutableStateFlow(settings(socks.port, RoutingMode.DIRECT))
        val directRepo = AppRepository(mockk<Context>(), storage)
        val result = directRepo.runLeakCheck(
            ipApiUrl = directUrl(proxiedServer),
            directIpApiUrl = directUrl(directServer),
            socksPort = socks.port,
            dnsSocksPort = socks.port
        )
        assertTrue(result.isSuccess)
        assertEquals(LeakVerdict.UNKNOWN, result.getOrThrow().verdict)
    }

    @Test
    fun `ip-api返回业务失败_仍走失败分支而不是结论`() = runBlocking {
        val failingServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") { ex ->
                val body = """{"status":"fail","message":"invalid query"}""".toByteArray()
                ex.responseHeaders.set("Content-Type", "application/json")
                ex.sendResponseHeaders(200, body.size.toLong())
                ex.responseBody.use { it.write(body) }
            }
            executor = Executors.newCachedThreadPool { r -> Thread(r).apply { isDaemon = true } }
            start()
        }
        try {
            val result = repository.runLeakCheck(
                ipApiUrl = directUrl(failingServer),
                directIpApiUrl = directUrl(directServer),
                socksPort = socks.port,
                dnsSocksPort = socks.port
            )
            assertTrue(result.isFailure, "业务失败应走失败分支，不应给出结论")
        } finally {
            failingServer.stop(0)
        }
    }

    /** 返回写死 IP 的假 ip-api：只认 status=success，其余字段填固定值。 */
    private fun fakeIpApi(ip: String): HttpServer {
        return HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") { ex ->
                val body = (
                    """{"status":"success","country":"United States","regionName":"California",""" +
                        """"city":"Los Angeles","isp":"Test ISP","org":"Test ISP","as":"AS12345 Test","query":"$ip","hosting":false,"proxy":false}"""
                    ).toByteArray()
                ex.responseHeaders.set("Content-Type", "application/json")
                ex.sendResponseHeaders(200, body.size.toLong())
                ex.responseBody.use { it.write(body) }
            }
            executor = Executors.newCachedThreadPool { r -> Thread(r).apply { isDaemon = true } }
            start()
        }
    }

    /** 拿一个当前关闭的端口（先占后放，测试内使用）。 */
    private fun closedPort(): Int {
        ServerSocket(0).use { return it.localPort }
    }
}
