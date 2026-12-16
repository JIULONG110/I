package com.iproxy.app.data.repository

import android.content.Context
import com.iproxy.app.core.parser.SubscriptionParser
import com.iproxy.app.core.util.IpPurity
import com.iproxy.app.data.local.AppStorage
import com.iproxy.app.data.model.AppSettings
import com.iproxy.app.data.model.ProtocolType
import com.iproxy.app.data.model.ServerNode
import com.iproxy.app.data.model.Subscription
import com.sun.net.httpserver.HttpServer
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress

class AppRepositoryHttpsAndSsrfTest {

    @Test
    fun `parseIpLocateGeoInfo extracts privacy hosting and proxy signals over HTTPS schema`() {
        val hostingJson = """
            {
              "ip": "198.51.100.88",
              "country": "South Korea",
              "country_code": "KR",
              "subdivision": "Seoul",
              "city": "Seoul",
              "time_zone": "Asia/Seoul",
              "asn": { "asn": "45102", "name": "Cloud Provider Ltd" },
              "company": { "name": "Cloud IDC" },
              "privacy": {
                "is_hosting": true,
                "is_datacenter": true,
                "is_proxy": false,
                "is_vpn": false,
                "is_tor": false
              }
            }
        """.trimIndent()
        val hostingGeo = IpPurityChecker.parseIpLocateGeoInfo(hostingJson)
        assertNotNull(hostingGeo)
        assertEquals("KR", hostingGeo!!.countryCode)
        assertEquals("Asia/Seoul", hostingGeo.timezone)
        assertEquals(true, hostingGeo.hosting)
        assertEquals(false, hostingGeo.proxy)
        assertEquals("AS45102 Cloud Provider Ltd", hostingGeo.asn)

        val residentialJson = """
            {
              "ip": "203.0.113.99",
              "country": "United States",
              "country_code": "US",
              "city": "Los Angeles",
              "time_zone": "America/Los_Angeles",
              "asn": { "asn": "AS7922", "name": "Comcast" },
              "privacy": {
                "is_hosting": false,
                "is_datacenter": false,
                "is_proxy": false,
                "is_vpn": false,
                "is_tor": false
              }
            }
        """.trimIndent()
        val resGeo = IpPurityChecker.parseIpLocateGeoInfo(residentialJson)
        assertNotNull(resGeo)
        assertEquals(false, resGeo!!.hosting)
        assertEquals(false, resGeo.proxy)

        val evaluatedRes = IpPurity.decide(resGeo.hosting, resGeo.proxy)
        assertEquals(IpPurity.RESIDENTIAL, evaluatedRes.purity)
        assertEquals(IpPurity.DATACENTER, IpPurity.decide(hostingGeo.hosting, hostingGeo.proxy).purity)
    }

    @Test
    fun `SubscriptionRepository blocks loopback app ports, metadata IPs, and LAN ranges against SSRF`() {
        val settings = AppSettings(socksPort = 10808, httpPort = 10809)

        assertNotNull(SubscriptionRepository.validateSubscriptionUrlReason("http://127.0.0.1:10808/sub", settings))
        assertNotNull(SubscriptionRepository.validateSubscriptionUrlReason("http://localhost:10809/sub", settings))
        assertNotNull(SubscriptionRepository.validateSubscriptionUrlReason("http://127.0.0.1:10810/sub", settings))
        assertNotNull(SubscriptionRepository.validateSubscriptionUrlReason("http://127.0.0.1:10811/sub", settings))
        assertNotNull(SubscriptionRepository.validateSubscriptionUrlReason("http://169.254.169.254/latest/meta-data/", settings))
        assertNotNull(SubscriptionRepository.validateSubscriptionUrlReason("http://192.168.1.1/sub", settings))
        assertNotNull(SubscriptionRepository.validateSubscriptionUrlReason("http://10.0.0.1/sub", settings))

        assertNull(SubscriptionRepository.validateSubscriptionUrlReason("https://sub.example.com/feed", settings))
        assertNull(SubscriptionRepository.validateSubscriptionUrlReason("http://127.0.0.1:48999/test-sub", settings))
    }

    @Test
    fun `SubscriptionParser caps oversized node payloads gracefully`() {
        val bulk = buildString {
            repeat(2050) { idx ->
                append("vless://11111111-2222-3333-4444-555555555555@203.0.113.10:443#Node-$idx\n")
            }
        }
        val parsed = SubscriptionParser.parseContent(bulk)
        assertEquals(SubscriptionParser.MAX_PARSED_NODES, parsed.nodes.size)
        assertTrue(parsed.warnings.any { it.contains("上限") })
    }

    @Test
    fun `IpPurityChecker uses ipwho_is schema cleanly with UNKNOWN fallback when no iplocate key`() = runBlocking {
        val storage = mockk<AppStorage>(relaxed = true)
        val settings = AppSettings(iplocateApiKey = "")
        val nodes = listOf(ServerNode(id = "n1", name = "Test", protocol = ProtocolType.SOCKS, server = "203.0.113.10", port = 1080))
        every { storage.readSettingsSnapshotSync() } returns settings
        every { storage.readNodesSync() } returns nodes
        every { storage.readSubscriptionsSync() } returns emptyList<Subscription>()
        every { storage.getSelectedNodeIdSync() } returns "n1"
        every { storage.nodesFlow } returns MutableStateFlow(nodes)
        every { storage.subscriptionsFlow } returns MutableStateFlow(emptyList())
        every { storage.selectedNodeIdFlow } returns MutableStateFlow("n1")
        every { storage.settingsFlow } returns MutableStateFlow(settings)
        coEvery { storage.getSettingsOnce() } returns settings

        val checker = IpPurityChecker(okhttp3.OkHttpClient())
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/geo") { ex ->
                val payload = """{"query":"203.0.113.10","country":"Japan","countryCode":"JP","city":"Tokyo","timezone":"Asia/Tokyo","isp":"ISP"}""".toByteArray()
                ex.sendResponseHeaders(200, payload.size.toLong())
                ex.responseBody.use { it.write(payload) }
            }
            start()
        }
        try {
            val geo = checker.fetchExitGeoInfo(okhttp3.OkHttpClient(), "http://127.0.0.1:${server.address.port}/geo")
            val evaluated = checker.evaluatePurity(geo, hasPersonalKey = false)
            assertEquals(IpPurity.UNKNOWN, evaluated.purity)
            assertTrue(evaluated.reason.contains("iplocate.io"))
        } finally {
            server.stop(0)
        }
    }
}
