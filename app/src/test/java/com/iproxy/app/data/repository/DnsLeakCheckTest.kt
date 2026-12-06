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
 * 真实 DNS 检测的仓库级测试：不依赖外网。
 *
 * 两个本地假 ip-api 服务器（直连基线一个、出口一个）+ 一个最小 SOCKS5 桩 +
 * 一个假 DNS-over-TCP 服务器（FakeDnsServer，ns3 的 A 记录指向自己，
 * whoami TXT 返回可配置的 IP），通过 runLeakCheck 的可选参数指向它们。
 *
 * 测试 IP 均取自文档保留段（RFC 5737），不会和真实地址撞上。
 */
class DnsLeakCheckTest {

    companion object {
        const val DIRECT_IP = "198.51.100.20"
        const val EXIT_IP = "203.0.113.10"
        const val THIRD_IP = "192.0.2.55"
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
    fun `对照组_DNS查到的IP等于出口_报DNS未泄漏`() = runBlocking {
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
        assertEquals(DnsVerdict.NOT_LEAKED, check.dnsVerdict)
        assertEquals(EXIT_IP, check.dnsResolverIp)
        assertEquals(true, check.dnsMeasured)
        assertEquals("test-pop", check.dnsServerId)
    }

    @Test
    fun `ns3首个IP不可达_换下一个IP仍能测出DNS未泄漏`() = runBlocking {
        // ns3 有多个 A 记录；第一个是不可达的保留段 IP（SOCKS 桩直接拒绝），
        // 探测应换下一个 IP（假 DNS 自己）继续问 whoami，而不是整个未测出。
        val fallbackDns = FakeDnsServer(ns3Ips = listOf("192.0.2.1", "127.0.0.1"), whoamiIp = EXIT_IP)
        try {
            val result = repository.runLeakCheck(
                ipApiUrl = directUrl(proxiedServer),
                directIpApiUrl = directUrl(directServer),
                socksPort = socks.port,
                dnsSocksPort = socks.port,
                dnsResolverHost = "127.0.0.1",
                dnsResolverPort = fallbackDns.port
            )
            assertTrue(result.isSuccess)
            val check = result.getOrThrow()
            assertEquals(DnsVerdict.NOT_LEAKED, check.dnsVerdict)
            assertEquals(EXIT_IP, check.dnsResolverIp)
            assertEquals(true, check.dnsMeasured)
        } finally {
            fallbackDns.stop()
        }
    }

    @Test
    fun `分流切直连_DNS查到的IP等于直连基线_报DNS泄漏`() = runBlocking {
        dns.whoamiIp = DIRECT_IP
        val result = repository.runLeakCheck(
            ipApiUrl = directUrl(proxiedServer),
            directIpApiUrl = directUrl(directServer),
            socksPort = socks.port,
            dnsSocksPort = socks.port,
            dnsResolverHost = "127.0.0.1",
            dnsResolverPort = dns.port
        )
        assertTrue(result.isSuccess)
        val check = result.getOrThrow()
        assertEquals(DnsVerdict.LEAK_DETECTED, check.dnsVerdict)
        assertEquals(DIRECT_IP, check.dnsResolverIp)
        assertEquals(true, check.dnsMeasured)
    }

    @Test
    fun `DNS查到的IP既不是出口也不是直连_报DNS泄漏`() = runBlocking {
        dns.whoamiIp = THIRD_IP
        val result = repository.runLeakCheck(
            ipApiUrl = directUrl(proxiedServer),
            directIpApiUrl = directUrl(directServer),
            socksPort = socks.port,
            dnsSocksPort = socks.port,
            dnsResolverHost = "127.0.0.1",
            dnsResolverPort = dns.port
        )
        assertTrue(result.isSuccess)
        val check = result.getOrThrow()
        assertEquals(DnsVerdict.LEAK_DETECTED, check.dnsVerdict)
        assertEquals(THIRD_IP, check.dnsResolverIp)
    }

    @Test
    fun `DNS服务器不可达_DNS未测出但隧道结论不受影响`() = runBlocking {
        val result = repository.runLeakCheck(
            ipApiUrl = directUrl(proxiedServer),
            directIpApiUrl = directUrl(directServer),
            socksPort = socks.port,
            dnsSocksPort = socks.port,
            dnsResolverHost = "127.0.0.1",
            dnsResolverPort = closedPort()
        )
        assertTrue(result.isSuccess, "DNS 查不到时自检本身仍应成功，失败原因：${result.exceptionOrNull()}")
        val check = result.getOrThrow()
        assertEquals(LeakVerdict.NOT_LEAKED, check.verdict)
        assertEquals(DnsVerdict.NOT_MEASURED, check.dnsVerdict)
        assertEquals("", check.dnsResolverIp)
        assertEquals(false, check.dnsMeasured)
        assertTrue(check.dnsVerdictReason.contains("不能据此判断泄漏"))
    }

    @Test
    fun `隧道已死_DNS未测出`() = runBlocking {
        val result = repository.runLeakCheck(
            ipApiUrl = directUrl(proxiedServer),
            directIpApiUrl = directUrl(directServer),
            socksPort = closedPort(),
            dnsSocksPort = closedPort(),
            dnsResolverHost = "127.0.0.1",
            dnsResolverPort = dns.port
        )
        assertTrue(result.isSuccess)
        val check = result.getOrThrow()
        assertEquals(LeakVerdict.LEAK_DETECTED, check.verdict)
        assertEquals(DnsVerdict.NOT_MEASURED, check.dnsVerdict)
        assertEquals("", check.dnsResolverIp)
    }

    /** 返回写死 IP 的假 ip-api：只认 status=success，其余字段填固定值。 */
    private fun fakeIpApi(ip: String): HttpServer {
        return HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") { ex ->
                val body = (
                    """{"status":"success","country":"United States","regionName":"California",""" +
                        """"city":"Los Angeles","isp":"Test ISP","org":"Test ISP","as":"AS12345 Test","query":"$ip"}"""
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
