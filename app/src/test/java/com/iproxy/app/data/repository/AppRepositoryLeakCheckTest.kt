package com.iproxy.app.data.repository

import android.content.Context
import com.iproxy.app.core.util.AiRiskLevel
import com.iproxy.app.core.util.AiShieldPolicy
import com.iproxy.app.core.util.DnsVerdict
import com.iproxy.app.core.util.IpPurity
import com.iproxy.app.core.util.LeakVerdict
import com.iproxy.app.data.local.AppStorage
import com.iproxy.app.data.model.AppSettings
import com.iproxy.app.data.model.ProtocolType
import com.iproxy.app.data.model.ProxyCore
import com.iproxy.app.data.model.RoutingMode
import com.iproxy.app.data.model.ServerNode
import com.sun.net.httpserver.HttpServer
import io.mockk.coEvery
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
import java.util.concurrent.atomic.AtomicInteger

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
    fun `隧道已死_SOCKS端口关闭_报告无法验证而不是失败`() = runBlocking {
        val result = repository.runLeakCheck(
            ipApiUrl = directUrl(proxiedServer),
            directIpApiUrl = directUrl(directServer),
            socksPort = closedPort(),
            dnsSocksPort = closedPort(),
        )
        assertTrue(result.isSuccess, "隧道已死时也必须返回成功结果带结论，而不是失败")
        val check = result.getOrThrow()
        assertEquals(LeakVerdict.UNKNOWN, check.verdict)
        assertTrue(check.verdictReason.contains("无法验证"))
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

    @Test
    fun `误设国内remoteDns时自检识别DNS风险并附带实测节点元数据`() = runBlocking {
        val storage = mockk<AppStorage>()
        val node = ServerNode(
            id = "node-hk",
            name = "香港高速",
            protocol = ProtocolType.VLESS,
            server = "203.0.113.10",
            port = 443
        )
        val badDnsSettings = AppSettings(
            socksPort = socks.port,
            remoteDns = "223.5.5.5",
            routingMode = RoutingMode.RULE_BYPASS_CN
        )
        every { storage.readSettingsSnapshotSync() } returns badDnsSettings
        every { storage.nodesFlow } returns MutableStateFlow(listOf(node))
        every { storage.subscriptionsFlow } returns MutableStateFlow(emptyList())
        every { storage.selectedNodeIdFlow } returns MutableStateFlow("node-hk")
        every { storage.settingsFlow } returns MutableStateFlow(badDnsSettings)

        val repo = AppRepository(mockk<Context>(), storage)
        val result = repo.runLeakCheck(
            ipApiUrl = directUrl(proxiedServer),
            directIpApiUrl = directUrl(directServer),
            socksPort = socks.port,
            dnsSocksPort = socks.port,
            dnsResolverHost = "127.0.0.1",
            dnsResolverPort = dns.port
        )
        assertTrue(result.isSuccess)
        val check = result.getOrThrow()
        assertEquals(LeakVerdict.NOT_LEAKED, check.verdict)
        assertEquals(DnsVerdict.NOT_MEASURED, check.dnsVerdict)
        assertEquals("香港高速", check.testedNodeName)
        assertEquals(RoutingMode.RULE_BYPASS_CN, check.routingMode)
        assertTrue(check.dnsModuleSummary.contains("223.5.5.5"))
    }

    @Test
    fun `备用GeoIP与纯IP解析器兼容ipwho与ipsb格式`() {
        val ipWho = AppRepository.parseIpWhoIsGeoInfo(
            """{"ip":"203.0.113.8","success":true,"country":"Japan","country_code":"JP","region":"Tokyo","city":"Tokyo","timezone":{"id":"Asia/Tokyo"},"connection":{"asn":24940,"isp":"Example ISP"}}"""
        )
        assertEquals("203.0.113.8", ipWho?.publicIp)
        assertEquals("Japan", ipWho?.country)
        assertEquals("JP", ipWho?.countryCode)
        assertEquals("Asia/Tokyo", ipWho?.timezone)
        assertEquals("AS24940", ipWho?.asn)
        assertEquals("Example ISP", ipWho?.isp)

        val ipSb = AppRepository.parseIpSbGeoInfo(
            """{"ip":"203.0.113.9","country":"Singapore","country_code":"SG","region":"Singapore","city":"Singapore","timezone":"Asia/Singapore","organization":"Cloud Co","asn":13335}"""
        )
        assertEquals("203.0.113.9", ipSb?.publicIp)
        assertEquals("SG", ipSb?.countryCode)
        assertEquals("Asia/Singapore", ipSb?.timezone)
        assertEquals("AS13335", ipSb?.asn)
        assertEquals("Cloud Co", ipSb?.isp)

        val plain = AppRepository.parsePlainIpGeoInfo("  203.0.113.10\n")
        assertEquals("203.0.113.10", plain?.publicIp)
    }

    @Test
    fun `AI防封护盾自检自动基线化出口IP并在IP漂移或禁用地区时触发硬熔断`() = runBlocking {
        val settingsState = MutableStateFlow(
            AppSettings(
                socksPort = socks.port,
                routingMode = RoutingMode.RULE_BYPASS_CN,
                aiShieldEnabled = true,
                aiHardFailClosed = true
            )
        )
        val storage = mockk<AppStorage>()
        every { storage.readSettingsSnapshotSync() } answers { settingsState.value }
        every { storage.nodesFlow } returns MutableStateFlow(emptyList())
        every { storage.subscriptionsFlow } returns MutableStateFlow(emptyList())
        every { storage.selectedNodeIdFlow } returns MutableStateFlow(null)
        every { storage.settingsFlow } returns settingsState
        coEvery { storage.updateSettings(any()) } coAnswers {
            val transform = firstArg<(AppSettings) -> AppSettings>()
            settingsState.value = transform(settingsState.value).sanitized()
        }

        val repo = AppRepository(mockk<Context>(), storage)

        // 1. 首次合规检测写入基线 IP
        val firstCheck = repo.runLeakCheck(
            ipApiUrl = directUrl(proxiedServer),
            directIpApiUrl = directUrl(directServer),
            socksPort = socks.port,
            dnsSocksPort = socks.port,
            dnsResolverHost = "127.0.0.1",
            dnsResolverPort = dns.port
        )
        assertTrue(firstCheck.isSuccess)
        assertEquals(EXIT_IP, settingsState.value.aiPinnedExitIp)
        assertEquals(false, settingsState.value.aiCircuitTripped)

        // 2. 切换专属节点会清空旧基线并复位熔断
        val driftedServer = fakeIpApi("203.0.113.77")
        try {
            val driftCheck = repo.runLeakCheck(
                ipApiUrl = directUrl(driftedServer),
                directIpApiUrl = directUrl(directServer),
                socksPort = socks.port,
                dnsSocksPort = socks.port,
                dnsResolverHost = "127.0.0.1",
                dnsResolverPort = dns.port
            )
            assertTrue(driftCheck.isSuccess)
            assertEquals(true, settingsState.value.aiCircuitTripped)
            assertTrue(settingsState.value.aiCircuitTrippedReason.contains("AI 出口 IP 发生漂移"))

            repo.setAiDedicatedNode("us-dedicated-2")
            assertEquals("us-dedicated-2", settingsState.value.aiDedicatedNodeId)
            assertEquals("", settingsState.value.aiPinnedExitIp)
            assertEquals(false, settingsState.value.aiCircuitTripped)
        } finally {
            driftedServer.stop(0)
        }
    }

    @Test
    fun `主出口在香港但AI专属出口在韩国时独立实测ai-proxy不触发港澳熔断且记录韩国基线IP`() = runBlocking {
        val hkMain = ServerNode(
            id = "hk-main",
            name = "香港高速",
            protocol = ProtocolType.VLESS,
            server = "203.0.113.10",
            port = 443
        )
        val krAi = ServerNode(
            id = "kr-y01",
            name = "韩国Y01",
            protocol = ProtocolType.VLESS,
            server = "203.0.113.88",
            port = 443
        )
        val settingsState = MutableStateFlow(
            AppSettings(
                socksPort = socks.port,
                routingMode = RoutingMode.RULE_BYPASS_CN,
                aiShieldEnabled = true,
                aiDedicatedNodeId = "kr-y01",
                aiHardFailClosed = true
            )
        )
        val storage = mockk<AppStorage>()
        every { storage.readSettingsSnapshotSync() } answers { settingsState.value }
        every { storage.nodesFlow } returns MutableStateFlow(listOf(hkMain, krAi))
        every { storage.subscriptionsFlow } returns MutableStateFlow(emptyList())
        every { storage.selectedNodeIdFlow } returns MutableStateFlow("hk-main")
        every { storage.settingsFlow } returns settingsState
        coEvery { storage.updateSettings(any()) } coAnswers {
            val transform = firstArg<(AppSettings) -> AppSettings>()
            settingsState.value = transform(settingsState.value).sanitized()
        }

        val hkServer = fakeIpApiWithGeo(
            ip = "203.0.113.10",
            country = "Hong Kong",
            countryCode = "HK",
            region = "Hong Kong",
            city = "Hong Kong",
            timezone = "Asia/Hong_Kong"
        )
        val krServer = fakeIpApiWithGeo(
            ip = "203.0.113.88",
            country = "South Korea",
            countryCode = "KR",
            region = "Seoul",
            city = "Seoul",
            timezone = "Asia/Seoul"
        )
        val aiSocks = Socks5Stub()
        val repo = AppRepository(mockk<Context>(relaxed = true), storage)
        try {
            val result = repo.runLeakCheck(
                ipApiUrl = directUrl(hkServer),
                directIpApiUrl = directUrl(directServer),
                socksPort = socks.port,
                dnsSocksPort = socks.port,
                dnsResolverHost = "127.0.0.1",
                dnsResolverPort = dns.port,
                aiSocksPort = aiSocks.port,
                aiIpApiUrl = directUrl(krServer)
            )
            assertTrue(result.isSuccess, "自检应成功: ${result.exceptionOrNull()}")
            val check = result.getOrThrow()
            assertEquals("Hong Kong", check.country)
            assertEquals("Asia/Hong_Kong", check.exitTimezone)
            assertTrue(check.aiExitMeasured)
            assertEquals("韩国Y01", check.aiExitNodeName)
            assertEquals("203.0.113.88", check.aiPublicIp)
            assertEquals("South Korea", check.aiCountry)
            assertEquals("KR", check.aiCountryCode)
            assertEquals("Seoul", check.aiCity)
            assertEquals("Asia/Seoul", check.aiTimezone)
            assertEquals(IpPurity.RESIDENTIAL, check.aiIpPurity)

            // 关键：主节点在香港不得触发 AI 熔断，且基线记录为韩国 AI 出口 IP
            assertEquals(false, settingsState.value.aiCircuitTripped)
            assertEquals("203.0.113.88", settingsState.value.aiPinnedExitIp)

            // AI 专属出口发生漂移或切到澳门等禁用地区时，应以 ai-proxy 实测结果触发熔断
            val moAiServer = fakeIpApiWithGeo(
                ip = "203.0.113.99",
                country = "Macao",
                countryCode = "MO",
                region = "Macao",
                city = "Macao",
                timezone = "Asia/Macau"
            )
            try {
                val trippedCheck = repo.runLeakCheck(
                    ipApiUrl = directUrl(hkServer),
                    directIpApiUrl = directUrl(directServer),
                    socksPort = socks.port,
                    dnsSocksPort = socks.port,
                    dnsResolverHost = "127.0.0.1",
                    dnsResolverPort = dns.port,
                    aiSocksPort = aiSocks.port,
                    aiIpApiUrl = directUrl(moAiServer)
                )
                assertTrue(trippedCheck.isSuccess)
                assertEquals(true, settingsState.value.aiCircuitTripped)
                assertTrue(settingsState.value.aiCircuitTrippedReason.contains("受限地区"))
            } finally {
                moAiServer.stop(0)
            }
        } finally {
            hkServer.stop(0)
            krServer.stop(0)
            aiSocks.stop()
        }
    }

    @Test
    fun `主节点与AI专属节点不同且主通道DNS失败但AI通道DNS正常时aiDnsVerdict仍为NOT_LEAKED`() = runBlocking {
        val hkMain = ServerNode(
            id = "hk-main",
            name = "香港高速",
            protocol = ProtocolType.VLESS,
            server = "203.0.113.10",
            port = 443
        )
        val krAi = ServerNode(
            id = "kr-y01",
            name = "韩国Y01",
            protocol = ProtocolType.VLESS,
            server = "203.0.113.88",
            port = 443
        )
        val settingsState = MutableStateFlow(
            AppSettings(
                socksPort = socks.port,
                routingMode = RoutingMode.RULE_BYPASS_CN,
                aiShieldEnabled = true,
                aiDedicatedNodeId = "kr-y01",
                aiHardFailClosed = true
            )
        )
        val storage = mockk<AppStorage>()
        every { storage.readSettingsSnapshotSync() } answers { settingsState.value }
        every { storage.nodesFlow } returns MutableStateFlow(listOf(hkMain, krAi))
        every { storage.subscriptionsFlow } returns MutableStateFlow(emptyList())
        every { storage.selectedNodeIdFlow } returns MutableStateFlow("hk-main")
        every { storage.settingsFlow } returns settingsState
        coEvery { storage.updateSettings(any()) } coAnswers {
            val transform = firstArg<(AppSettings) -> AppSettings>()
            settingsState.value = transform(settingsState.value).sanitized()
        }

        val hkServer = fakeIpApiWithGeo(
            ip = "203.0.113.10",
            country = "Hong Kong",
            countryCode = "HK",
            region = "Hong Kong",
            city = "Hong Kong",
            timezone = "Asia/Hong_Kong"
        )
        val krServer = fakeIpApiWithGeo(
            ip = "203.0.113.88",
            country = "South Korea",
            countryCode = "KR",
            region = "Seoul",
            city = "Seoul",
            timezone = "Asia/Seoul"
        )
        val krDns = FakeDnsServer(whoamiIp = "203.0.113.88")
        val aiSocks = Socks5Stub()
        val repo = AppRepository(mockk<Context>(relaxed = true), storage)
        try {
            val result = repo.runLeakCheck(
                ipApiUrl = directUrl(hkServer),
                directIpApiUrl = directUrl(directServer),
                socksPort = socks.port,
                // 模拟主节点不支持 TCP/53 导致主通道 DNS 探测失败
                dnsSocksPort = closedPort(),
                dnsResolverHost = "127.0.0.1",
                dnsResolverPort = krDns.port,
                aiSocksPort = aiSocks.port,
                aiIpApiUrl = directUrl(krServer)
            )
            assertTrue(result.isSuccess, "自检应成功: ${result.exceptionOrNull()}")
            val check = result.getOrThrow()
            assertEquals(DnsVerdict.NOT_MEASURED, check.dnsVerdict)
            assertEquals(false, check.dnsMeasured)
            assertEquals("", check.dnsResolverIp)
            assertTrue(check.aiExitMeasured)
            assertEquals(DnsVerdict.NOT_LEAKED, check.aiDnsVerdict)
            assertEquals("203.0.113.88", check.aiDnsResolverIp)

            val aiRisk = AiShieldPolicy.evaluateExitRisk(
                country = check.aiCountry,
                ipPurity = check.aiIpPurity,
                ipTrustScore = check.aiIpTrustScore,
                dnsVerdict = check.aiDnsVerdict,
                leakVerdict = check.verdict
            )
            assertEquals(AiRiskLevel.SAFE, aiRisk.level)
        } finally {
            hkServer.stop(0)
            krServer.stop(0)
            krDns.stop()
            aiSocks.stop()
        }
    }

    @Test
    fun `主节点与AI专属节点为同一节点时复用主出口实测且不向ip-api发重复请求`() = runBlocking {
        val sharedKrNode = ServerNode(
            id = "kr-y01",
            name = "韩国Y01",
            protocol = ProtocolType.VLESS,
            server = "203.0.113.88",
            port = 443
        )
        val settingsState = MutableStateFlow(
            AppSettings(
                socksPort = socks.port,
                routingMode = RoutingMode.RULE_BYPASS_CN,
                aiShieldEnabled = true,
                aiDedicatedNodeId = "kr-y01",
                aiHardFailClosed = true
            )
        )
        val storage = mockk<AppStorage>()
        every { storage.readSettingsSnapshotSync() } answers { settingsState.value }
        every { storage.nodesFlow } returns MutableStateFlow(listOf(sharedKrNode))
        every { storage.subscriptionsFlow } returns MutableStateFlow(emptyList())
        every { storage.selectedNodeIdFlow } returns MutableStateFlow("kr-y01")
        every { storage.settingsFlow } returns settingsState
        coEvery { storage.updateSettings(any()) } coAnswers {
            val transform = firstArg<(AppSettings) -> AppSettings>()
            settingsState.value = transform(settingsState.value).sanitized()
        }

        val ipApiHits = AtomicInteger(0)
        val krServer = fakeIpApiWithGeo(
            ip = "203.0.113.88",
            country = "South Korea",
            countryCode = "KR",
            region = "Seoul",
            city = "Seoul",
            timezone = "Asia/Seoul",
            requestCounter = ipApiHits
        )
        val krDns = FakeDnsServer(whoamiIp = "203.0.113.88")
        val repo = AppRepository(mockk<Context>(relaxed = true), storage)
        try {
            val result = repo.runLeakCheck(
                ipApiUrl = directUrl(krServer),
                directIpApiUrl = directUrl(directServer),
                socksPort = socks.port,
                dnsSocksPort = socks.port,
                dnsResolverHost = "127.0.0.1",
                dnsResolverPort = krDns.port
            )
            assertTrue(result.isSuccess, "自检应成功: ${result.exceptionOrNull()}")
            val check = result.getOrThrow()
            // 主出口与 AI 专属节点相同时仅请求 1 次 ip-api
            assertEquals(1, ipApiHits.get())
            assertTrue(check.aiExitMeasured)
            assertEquals("韩国Y01", check.aiExitNodeName)
            assertEquals(check.publicIp, check.aiPublicIp)
            assertEquals(check.country, check.aiCountry)
            assertEquals(check.countryCode, check.aiCountryCode)
            assertEquals(check.region, check.aiRegion)
            assertEquals(check.city, check.aiCity)
            assertEquals(check.isp, check.aiIsp)
            assertEquals(check.ipAsn, check.aiAsn)
            assertEquals(check.exitTimezone, check.aiTimezone)
            assertEquals(check.ipPurity, check.aiIpPurity)
            assertEquals(check.ipTrustScore, check.aiIpTrustScore)
            assertEquals(check.dnsVerdict, check.aiDnsVerdict)
            assertEquals(check.dnsResolverIp, check.aiDnsResolverIp)
            assertEquals(DnsVerdict.NOT_LEAKED, check.aiDnsVerdict)
            assertEquals("203.0.113.88", settingsState.value.aiPinnedExitIp)
            assertEquals(false, settingsState.value.aiCircuitTripped)
        } finally {
            krServer.stop(0)
            krDns.stop()
        }
    }

    @Test
    fun `SING_BOX 内核开启 AI 防封护盾与专属固定出口时同样独立实测 ai-proxy 与 aiDnsVerdict`() = runBlocking {
        val hkMain = ServerNode(
            id = "hk-main",
            name = "香港高速",
            protocol = ProtocolType.VLESS,
            server = "203.0.113.10",
            port = 443
        )
        val krAi = ServerNode(
            id = "kr-y01",
            name = "韩国Y01",
            protocol = ProtocolType.VLESS,
            server = "203.0.113.88",
            port = 443
        )
        val settingsState = MutableStateFlow(
            AppSettings(
                proxyCore = ProxyCore.SING_BOX,
                socksPort = socks.port,
                routingMode = RoutingMode.RULE_BYPASS_CN,
                aiShieldEnabled = true,
                aiDedicatedNodeId = "kr-y01",
                aiHardFailClosed = true
            )
        )
        val storage = mockk<AppStorage>()
        every { storage.readSettingsSnapshotSync() } answers { settingsState.value }
        every { storage.nodesFlow } returns MutableStateFlow(listOf(hkMain, krAi))
        every { storage.subscriptionsFlow } returns MutableStateFlow(emptyList())
        every { storage.selectedNodeIdFlow } returns MutableStateFlow("hk-main")
        every { storage.settingsFlow } returns settingsState
        coEvery { storage.updateSettings(any()) } coAnswers {
            val transform = firstArg<(AppSettings) -> AppSettings>()
            settingsState.value = transform(settingsState.value).sanitized()
        }

        val hkServer = fakeIpApiWithGeo(
            ip = "203.0.113.10",
            country = "Hong Kong",
            countryCode = "HK",
            region = "Hong Kong",
            city = "Hong Kong",
            timezone = "Asia/Hong_Kong"
        )
        val krServer = fakeIpApiWithGeo(
            ip = "203.0.113.88",
            country = "South Korea",
            countryCode = "KR",
            region = "Seoul",
            city = "Seoul",
            timezone = "Asia/Seoul"
        )
        val krDns = FakeDnsServer(whoamiIp = "203.0.113.88")
        val aiSocks = Socks5Stub()
        val repo = AppRepository(mockk<Context>(relaxed = true), storage)
        try {
            val result = repo.runLeakCheck(
                ipApiUrl = directUrl(hkServer),
                directIpApiUrl = directUrl(directServer),
                socksPort = socks.port,
                dnsSocksPort = closedPort(),
                dnsResolverHost = "127.0.0.1",
                dnsResolverPort = krDns.port,
                aiSocksPort = aiSocks.port,
                aiIpApiUrl = directUrl(krServer)
            )
            assertTrue(result.isSuccess, "sing-box 下 AI 独立自检应成功: ${result.exceptionOrNull()}")
            val check = result.getOrThrow()
            assertTrue(check.aiExitMeasured)
            assertEquals("韩国Y01", check.aiExitNodeName)
            assertEquals("South Korea", check.aiCountry)
            assertEquals("203.0.113.88", check.aiPublicIp)
            assertEquals(DnsVerdict.NOT_LEAKED, check.aiDnsVerdict)
            assertEquals("203.0.113.88", check.aiDnsResolverIp)
            assertEquals(false, settingsState.value.aiCircuitTripped)
            assertEquals("203.0.113.88", settingsState.value.aiPinnedExitIp)
        } finally {
            hkServer.stop(0)
            krServer.stop(0)
            krDns.stop()
            aiSocks.stop()
        }
    }

    /** 返回写死 IP 的假 ip-api：只认 status=success，其余字段填固定值。 */
    private fun fakeIpApi(ip: String): HttpServer =
        fakeIpApiWithGeo(
            ip = ip,
            country = "United States",
            countryCode = "US",
            region = "California",
            city = "Los Angeles",
            timezone = "America/Los_Angeles"
        )

    private fun fakeIpApiWithGeo(
        ip: String,
        country: String,
        countryCode: String,
        region: String,
        city: String,
        timezone: String,
        requestCounter: AtomicInteger? = null
    ): HttpServer {
        return HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") { ex ->
                requestCounter?.incrementAndGet()
                val body = (
                    """{"status":"success","country":"$country","countryCode":"$countryCode","regionName":"$region",""" +
                        """"city":"$city","timezone":"$timezone","isp":"Test ISP","org":"Test ISP","as":"AS12345 Test","query":"$ip","hosting":false,"proxy":false}"""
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
