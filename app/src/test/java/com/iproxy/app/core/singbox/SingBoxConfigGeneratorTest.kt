package com.iproxy.app.core.singbox

import com.google.gson.JsonParser
import com.iproxy.app.core.util.AiShieldPolicy
import com.iproxy.app.core.util.CoreNodeEligibility
import com.iproxy.app.core.util.DnsLeakCheck
import com.iproxy.app.core.xray.XrayConfigGenerator
import com.iproxy.app.data.repository.FakeDnsServer
import com.iproxy.app.data.repository.Socks5Stub
import com.iproxy.app.data.model.AppSettings
import com.iproxy.app.data.model.ProtocolType
import com.iproxy.app.data.model.ProxyCore
import com.iproxy.app.data.model.RoutingMode
import com.iproxy.app.data.model.SecurityMode
import com.iproxy.app.data.model.ServerNode
import com.iproxy.app.data.model.TransportNetwork
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.net.ServerSocket
import java.net.Socket

class SingBoxConfigGeneratorTest {
    @TempDir lateinit var rules: File

    private fun bundledRuleDir(): File =
        listOf(File("src/main/assets/singbox"), File("app/src/main/assets/singbox"))
            .first(File::isDirectory)

    private fun assertValidWithOfficialSingBoxCheck(configJson: String, fileName: String) {
        val binary = System.getenv("SING_BOX_CHECK_BINARY") ?: return
        val configFile = File(rules, fileName).apply { writeText(configJson) }
        val process = ProcessBuilder(binary, "check", "-c", configFile.absolutePath)
            .redirectErrorStream(true)
            .start()
        val output = process.inputStream.bufferedReader().readText()
        assertEquals(0, process.waitFor(), "$fileName 未通过 sing-box check：\n$output")
    }

    @Test
    fun `global mode sends public traffic through proxy and protects local networks`() {
        val node = ServerNode(
            name = "Netflix", protocol = ProtocolType.VLESS, server = "edge.example",
            port = 443, passwordOrUuid = "c7a1e454-56c4-4093-a90c-a124b699cc0d",
            security = SecurityMode.REALITY, sni = "stream.example",
            realityPublicKey = "testPublicKey", realityShortId = "aabb",
            network = TransportNetwork.WS, path = "/ws", host = "stream.example"
        )
        val config = JsonParser.parseString(SingBoxConfigGenerator.generate(
            node, AppSettings(routingMode = RoutingMode.GLOBAL_PROXY, blockAds = false),
            mapOf("edge.example" to listOf("198.51.100.10"))
        )).asJsonObject
        val proxy = config.getAsJsonArray("outbounds")[0].asJsonObject
        assertEquals("198.51.100.10", proxy.get("server").asString)
        assertEquals("stream.example", proxy.getAsJsonObject("tls").get("server_name").asString)
        assertEquals("ws", proxy.getAsJsonObject("transport").get("type").asString)
        val route = config.getAsJsonObject("route")
        assertEquals("proxy", route.get("final").asString)
        assertTrue(route.getAsJsonArray("rules").any { it.asJsonObject.get("ip_is_private")?.asBoolean == true })
        assertEquals("mixed", config.getAsJsonArray("inbounds")[0].asJsonObject.get("type").asString)
        val probeInbound = config.getAsJsonArray("inbounds")[2].asJsonObject
        assertEquals("dns-probe-in", probeInbound.get("tag").asString)
        assertEquals("127.0.0.1", probeInbound.get("listen").asString)
        assertEquals(DnsLeakCheck.probeSocksPort(AppSettings()), probeInbound.get("listen_port").asInt)
        val probeRule = route.getAsJsonArray("rules")[1].asJsonObject
        assertEquals("dns-probe-in", probeRule.getAsJsonArray("inbound")[0].asString)
        assertEquals("proxy", probeRule.get("outbound").asString)
    }

    @Test
    fun `rule mode loads pinned local rule sets`() {
        listOf("geoip-cn.srs", "geosite-cn.srs", "geosite-category-ads-all.srs").forEach {
            File(rules, it).writeBytes(ByteArray(120))
        }
        val node = ServerNode(name = "hy2", protocol = ProtocolType.HYSTERIA2,
            server = "hy.example", port = 443, passwordOrUuid = "secret")
        val config = JsonParser.parseString(SingBoxConfigGenerator.generate(node, AppSettings(), ruleDir = rules)).asJsonObject
        assertEquals(3, config.getAsJsonObject("route").getAsJsonArray("rule_set").size())
        assertEquals("sniff", config.getAsJsonObject("route").getAsJsonArray("rules")[0].asJsonObject.get("action").asString)
        assertEquals("hysteria2", config.getAsJsonArray("outbounds")[0].asJsonObject.get("type").asString)
    }

    @Test
    fun `direct DNS transports do not detour to the empty direct outbound`() {
        listOf("geoip-cn.srs", "geosite-cn.srs", "geosite-category-ads-all.srs").forEach {
            File(rules, it).writeBytes(ByteArray(120))
        }
        val node = ServerNode(name = "socks", protocol = ProtocolType.SOCKS,
            server = "198.51.100.20", port = 1080)
        val config = JsonParser.parseString(SingBoxConfigGenerator.generate(node, AppSettings(), ruleDir = rules)).asJsonObject
        val servers = config.getAsJsonObject("dns").getAsJsonArray("servers")
        assertTrue(servers[0].asJsonObject.get("detour") == null)
        assertEquals("proxy", servers[1].asJsonObject.get("detour").asString)
        assertTrue(servers[2].asJsonObject.get("detour") == null)
    }

    @Test
    fun `official sing-box starts default configuration and accepts SOCKS handshake when CLI is available`() {
        val binary = System.getenv("SING_BOX_CHECK_BINARY") ?: return
        val bundledRules = listOf(File("src/main/assets/singbox"), File("app/src/main/assets/singbox"))
            .first(File::isDirectory)
        fun freePort() = ServerSocket(0).use { it.localPort }
        val socksPort = freePort()
        val httpPort = freePort()
        val settings = AppSettings(socksPort = socksPort, httpPort = httpPort, proxyOnlyMode = true)
        val probePort = DnsLeakCheck.probeSocksPort(settings)
        val node = ServerNode(name = "socks", protocol = ProtocolType.SOCKS,
            server = "198.51.100.20", port = 1080)
        val config = File(rules, "startup.json").apply {
            writeText(SingBoxConfigGenerator.generate(node,
                settings, ruleDir = bundledRules))
        }
        val output = File(rules, "startup.log")
        val process = ProcessBuilder(binary, "run", "-c", config.absolutePath)
            .redirectErrorStream(true).redirectOutput(output).start()
        try {
            var ready = false
            val deadline = System.nanoTime() + 5_000_000_000L
            while (System.nanoTime() < deadline && process.isAlive && !ready) {
                ready = runCatching {
                    Socket("127.0.0.1", socksPort).use { socket ->
                        socket.soTimeout = 500
                        socket.getOutputStream().write(byteArrayOf(5, 1, 0))
                        socket.getInputStream().readNBytes(2).contentEquals(byteArrayOf(5, 0))
                    }
                }.getOrDefault(false)
                if (!ready) Thread.sleep(50)
            }
            assertTrue(ready, "sing-box did not accept SOCKS handshake: ${output.readText()}")
            Socket("127.0.0.1", probePort).use { socket ->
                socket.soTimeout = 500
                socket.getOutputStream().write(byteArrayOf(5, 1, 0))
                assertTrue(socket.getInputStream().readNBytes(2).contentEquals(byteArrayOf(5, 0)),
                    "sing-box DNS probe SOCKS inbound rejected handshake: ${output.readText()}")
            }
        } finally {
            process.destroy()
            if (!process.waitFor(3, java.util.concurrent.TimeUnit.SECONDS)) process.destroyForcibly()
        }
    }

    @Test
    fun `official sing-box forwards DNS probe through dedicated proxy inbound when CLI is available`() {
        val binary = System.getenv("SING_BOX_CHECK_BINARY") ?: return
        fun freePort() = ServerSocket(0).use { it.localPort }
        val upstream = Socks5Stub()
        val dns = FakeDnsServer(whoamiIp = "203.0.113.10")
        val settings = AppSettings(socksPort = freePort(), httpPort = freePort(),
            routingMode = RoutingMode.GLOBAL_PROXY, blockAds = false, proxyOnlyMode = true)
        val config = File(rules, "dns-probe.json").apply {
            writeText(SingBoxConfigGenerator.generate(
                ServerNode(name = "local-upstream", protocol = ProtocolType.SOCKS,
                    server = "127.0.0.1", port = upstream.port), settings))
        }
        val output = File(rules, "dns-probe.log")
        val process = ProcessBuilder(binary, "run", "-c", config.absolutePath)
            .redirectErrorStream(true).redirectOutput(output).start()
        try {
            val probePort = DnsLeakCheck.probeSocksPort(settings)
            var result: DnsLeakCheck.RealDnsResult? = null
            val deadline = System.nanoTime() + 5_000_000_000L
            while (System.nanoTime() < deadline && process.isAlive && result == null) {
                result = runCatching {
                    DnsLeakCheck.probeRealDns("127.0.0.1", probePort, "127.0.0.1", dns.port, 1_000)
                }.getOrNull()
                if (result == null) Thread.sleep(50)
            }
            assertEquals("203.0.113.10", result?.whoamiIp, output.readText())
        } finally {
            process.destroy()
            if (!process.waitFor(3, java.util.concurrent.TimeUnit.SECONDS)) process.destroyForcibly()
            upstream.stop()
            dns.stop()
        }
    }

    @Test
    fun `official sing-box hijacks DNS query on main inbound when CLI is available`() {
        val binary = System.getenv("SING_BOX_CHECK_BINARY") ?: return
        fun freePort() = ServerSocket(0).use { it.localPort }
        val upstream = Socks5Stub()
        val dns = FakeDnsServer()
        val settings = AppSettings(socksPort = freePort(), httpPort = freePort(),
            routingMode = RoutingMode.GLOBAL_PROXY, blockAds = false, proxyOnlyMode = true)
        val node = ServerNode(name = "local-upstream", protocol = ProtocolType.SOCKS,
            server = "127.0.0.1", port = upstream.port)
        val config = JsonParser.parseString(SingBoxConfigGenerator.generate(node, settings)).asJsonObject
        val remoteDns = config.getAsJsonObject("dns").getAsJsonArray("servers")[1].asJsonObject
        remoteDns.addProperty("type", "tcp")
        remoteDns.addProperty("server", "127.0.0.1")
        remoteDns.addProperty("server_port", dns.port)
        val configFile = File(rules, "main-dns-probe.json").apply { writeText(config.toString()) }
        val output = File(rules, "main-dns-probe.log")
        val process = ProcessBuilder(binary, "run", "-c", configFile.absolutePath)
            .redirectErrorStream(true).redirectOutput(output).start()
        try {
            var result: DnsLeakCheck.DnsModuleProbeResult? = null
            val deadline = System.nanoTime() + 5_000_000_000L
            while (System.nanoTime() < deadline && process.isAlive && result?.status != DnsLeakCheck.DnsModuleStatus.OK) {
                result = DnsLeakCheck.probeDnsModuleViaMainSocks(
                    socksHost = "127.0.0.1", mainSocksPort = settings.socksPort,
                    remoteDns = "127.0.0.1", expectFakeDns = false, timeoutMs = 1_000
                )
                if (result?.status != DnsLeakCheck.DnsModuleStatus.OK) Thread.sleep(50)
            }
            assertEquals(DnsLeakCheck.DnsModuleStatus.OK, result?.status, output.readText() + "\n$result")
            assertEquals(listOf("1.1.1.1"), result?.resolvedIps)
        } finally {
            process.destroy()
            if (!process.waitFor(3, java.util.concurrent.TimeUnit.SECONDS)) process.destroyForcibly()
            upstream.stop()
            dns.stop()
        }
    }

    @Test
    fun `unsupported Xray node fails before VPN starts`() {
        val node = ServerNode(name = "custom", protocol = ProtocolType.CUSTOM_JSON,
            server = "placeholder", port = 443)
        val error = assertThrows(IllegalStateException::class.java) {
            SingBoxConfigGenerator.generate(node, AppSettings(routingMode = RoutingMode.GLOBAL_PROXY, blockAds = false))
        }
        assertTrue(error.message.orEmpty().contains("Xray"))
    }

    @Test
    fun `ai shield leak port blocks and ipv6 reject rules match sing-box 1_14 schema`() {
        val node = ServerNode(
            name = "hy2", protocol = ProtocolType.HYSTERIA2,
            server = "hy.example", port = 443, passwordOrUuid = "secret"
        )
        val generatedJson = SingBoxConfigGenerator.generate(
            node,
            AppSettings(
                routingMode = RoutingMode.GLOBAL_PROXY,
                blockAds = false,
                enableIpv6 = false,
                aiShieldEnabled = true,
                aiHardFailClosed = true,
                aiCircuitTripped = true
            )
        )
        assertValidWithOfficialSingBoxCheck(generatedJson, "ai-shield-basic.json")
        val generated = JsonParser.parseString(generatedJson).asJsonObject
        val rulesArr = generated.getAsJsonObject("route").getAsJsonArray("rules")
        assertTrue(rulesArr.any { rule ->
            val obj = rule.asJsonObject
            obj.get("ip_cidr")?.asJsonArray?.any { it.asString == "::/0" } == true &&
                obj.get("action")?.asString == "reject"
        })
        assertTrue(rulesArr.any { rule ->
            val obj = rule.asJsonObject
            obj.get("network")?.asString == "udp" &&
                obj.get("port")?.asJsonArray?.map { it.asInt } == AiShieldPolicy.BLOCKED_UDP_PORTS &&
                obj.get("action")?.asString == "reject"
        })
        assertTrue(rulesArr.any { rule ->
            val obj = rule.asJsonObject
            obj.get("network")?.asString == "tcp" &&
                obj.get("port")?.asJsonArray?.map { it.asInt } == AiShieldPolicy.BLOCKED_TCP_PORTS &&
                obj.get("action")?.asString == "reject"
        })
        assertTrue(rulesArr.any { rule ->
            val obj = rule.asJsonObject
            obj.get("domain_suffix")?.asJsonArray?.any { it.asString == "claude.ai" } == true &&
                obj.get("action")?.asString == "reject"
        })
    }

    @Test
    fun `原生 tun-in 在 VPN 模式启用且遵循 1_14 标准并在纯代理模式下省略`() {
        val node = ServerNode(
            name = "vless-main",
            protocol = ProtocolType.VLESS,
            server = "198.51.100.20",
            port = 443,
            passwordOrUuid = "c7a1e454-56c4-4093-a90c-a124b699cc0d",
            security = SecurityMode.TLS,
            sni = "edge.example"
        )
        val vpnJson = SingBoxConfigGenerator.generate(
            node = node,
            settings = AppSettings(
                routingMode = RoutingMode.RULE_BYPASS_CN,
                proxyOnlyMode = false,
                enableIpv6 = false,
                vpnMtu = 1420
            ),
            ruleDir = bundledRuleDir()
        )
        assertValidWithOfficialSingBoxCheck(vpnJson, "native-tun-vpn.json")
        val vpnRoot = JsonParser.parseString(vpnJson).asJsonObject
        val tunInbound = vpnRoot.getAsJsonArray("inbounds")
            .map { it.asJsonObject }
            .firstOrNull { it.get("tag")?.asString == "tun-in" }
        assertTrue(tunInbound != null, "VPN 模式应生成 tun-in 入站")
        assertEquals("tun", tunInbound!!.get("type").asString)
        assertEquals(1420, tunInbound.get("mtu").asInt)
        assertTrue(tunInbound.get("auto_route").asBoolean)
        assertTrue(tunInbound.get("strict_route").asBoolean)
        assertEquals("gvisor", tunInbound.get("stack").asString)
        assertNull(tunInbound.get("inet4_address"), "不得使用已废弃的 inet4_address 字段")
        assertEquals(
            listOf("10.0.0.2/30", "fd00::2/126"),
            tunInbound.getAsJsonArray("address").map { it.asString }
        )

        val directV4Json = SingBoxConfigGenerator.generate(
            node = node,
            settings = AppSettings(
                routingMode = RoutingMode.DIRECT,
                proxyOnlyMode = false,
                enableIpv6 = false
            )
        )
        assertValidWithOfficialSingBoxCheck(directV4Json, "native-tun-direct-v4.json")
        val directTun = JsonParser.parseString(directV4Json).asJsonObject
            .getAsJsonArray("inbounds").map { it.asJsonObject }.first { it.get("tag")?.asString == "tun-in" }
        assertEquals(listOf("10.0.0.2/30"), directTun.getAsJsonArray("address").map { it.asString })

        val proxyOnlyJson = SingBoxConfigGenerator.generate(
            node = node,
            settings = AppSettings(
                routingMode = RoutingMode.RULE_BYPASS_CN,
                proxyOnlyMode = true
            ),
            ruleDir = bundledRuleDir()
        )
        assertValidWithOfficialSingBoxCheck(proxyOnlyJson, "proxy-only-no-tun.json")
        val proxyOnlyInbounds = JsonParser.parseString(proxyOnlyJson).asJsonObject
            .getAsJsonArray("inbounds").map { it.asJsonObject }
        assertFalse(proxyOnlyInbounds.any { it.get("type")?.asString == "tun" || it.get("tag")?.asString == "tun-in" })
    }

    @Test
    fun `AI 防封护盾生成独立 ai-proxy ai-dns socks-ai-probe 与硬熔断 reject 并通过校验`() {
        val hkMain = ServerNode(
            id = "hk-main",
            name = "香港高速",
            protocol = ProtocolType.VLESS,
            server = "198.51.100.10",
            port = 443,
            passwordOrUuid = "c7a1e454-56c4-4093-a90c-a124b699cc0d",
            security = SecurityMode.TLS,
            sni = "hk.example"
        )
        val krAi = ServerNode(
            id = "kr-ai",
            name = "韩国静态",
            protocol = ProtocolType.TROJAN,
            server = "203.0.113.88",
            port = 443,
            passwordOrUuid = "ai-secret",
            security = SecurityMode.TLS,
            sni = "kr.example"
        )
        val settings = AppSettings(
            socksPort = 10808,
            httpPort = 10809,
            routingMode = RoutingMode.RULE_BYPASS_CN,
            aiShieldEnabled = true,
            aiDedicatedNodeId = "kr-ai",
            aiIncludeGoogleAuthDomains = true,
            enableFakeDns = true
        )
        val json = SingBoxConfigGenerator.generate(
            node = hkMain,
            settings = settings,
            ruleDir = bundledRuleDir(),
            allNodes = listOf(hkMain, krAi)
        )
        assertValidWithOfficialSingBoxCheck(json, "ai-dedicated-normal.json")
        val root = JsonParser.parseString(json).asJsonObject

        val aiProbeInbound = root.getAsJsonArray("inbounds").map { it.asJsonObject }
            .firstOrNull { it.get("tag")?.asString == "socks-ai-probe" }
        assertTrue(aiProbeInbound != null)
        assertEquals("socks", aiProbeInbound!!.get("type").asString)
        assertEquals("127.0.0.1", aiProbeInbound.get("listen").asString)
        assertEquals(XrayConfigGenerator.aiProbeSocksPort(settings), aiProbeInbound.get("listen_port").asInt)

        val outTags = root.getAsJsonArray("outbounds").map { it.asJsonObject.get("tag").asString }
        assertTrue("proxy" in outTags)
        assertTrue("ai-proxy" in outTags)

        val dnsObj = root.getAsJsonObject("dns")
        val aiDns = dnsObj.getAsJsonArray("servers").map { it.asJsonObject }.first { it.get("tag")?.asString == "ai-dns" }
        assertEquals("ai-proxy", aiDns.get("detour").asString)

        val dnsRules = dnsObj.getAsJsonArray("rules").map { it.asJsonObject }
        assertEquals("ai-dns", dnsRules[0].get("server").asString)
        assertTrue(dnsRules[0].getAsJsonArray("domain_suffix").any { it.asString == "claude.ai" })
        assertTrue(dnsRules[0].getAsJsonArray("domain_suffix").any { it.asString == "accounts.google.com" })
        assertEquals("direct-dns", dnsRules[1].get("server").asString)
        assertEquals("fakeip", dnsRules[2].get("server").asString)

        val routeRules = root.getAsJsonObject("route").getAsJsonArray("rules").map { it.asJsonObject }
        assertEquals("sniff", routeRules[0].get("action").asString)
        assertEquals("socks-ai-probe", routeRules[1].getAsJsonArray("inbound")[0].asString)
        assertEquals("ai-proxy", routeRules[1].get("outbound").asString)
        assertEquals("dns-probe-in", routeRules[2].getAsJsonArray("inbound")[0].asString)
        assertEquals("hijack-dns", routeRules[3].get("action").asString)
        val aiRouteRule = routeRules.first {
            it.get("outbound")?.asString == "ai-proxy" && it.has("domain_suffix")
        }
        assertTrue(aiRouteRule.getAsJsonArray("domain_suffix").any { it.asString == "claude.ai" })

        val trippedJson = SingBoxConfigGenerator.generate(
            node = hkMain,
            settings = settings.copy(aiHardFailClosed = true, aiCircuitTripped = true),
            ruleDir = bundledRuleDir(),
            allNodes = listOf(hkMain, krAi)
        )
        assertValidWithOfficialSingBoxCheck(trippedJson, "ai-dedicated-tripped.json")
        val trippedRules = JsonParser.parseString(trippedJson).asJsonObject
            .getAsJsonObject("route").getAsJsonArray("rules").map { it.asJsonObject }
        // 即使熔断开启，socks-ai-probe 仍放行直通 ai-proxy 以便自检核实
        assertEquals("socks-ai-probe", trippedRules[1].getAsJsonArray("inbound")[0].asString)
        assertEquals("ai-proxy", trippedRules[1].get("outbound").asString)
        assertTrue(trippedRules.any {
            it.get("domain_suffix")?.asJsonArray?.any { d -> d.asString == "claude.ai" } == true &&
                it.get("action")?.asString == "reject"
        })
    }

    @Test
    fun `PROXY_CHAIN 链式代理使用 detour 串接主节点与 AI 专属出口并通过校验`() {
        val mainRelay = ServerNode(
            id = "relay-1", name = "中转1", protocol = ProtocolType.VLESS,
            server = "198.51.100.11", port = 443,
            passwordOrUuid = "c7a1e454-56c4-4093-a90c-a124b699cc0d",
            security = SecurityMode.TLS, sni = "relay1.example"
        )
        val mainExit = ServerNode(
            id = "exit-1", name = "落地1", protocol = ProtocolType.SOCKS,
            server = "198.51.100.12", port = 1080
        )
        val mainChain = ServerNode(
            id = "chain-main", name = "主链式", protocol = ProtocolType.PROXY_CHAIN,
            server = "chain", port = 0, childNodeIds = listOf("relay-1", "exit-1")
        )

        val aiRelay = ServerNode(
            id = "ai-relay", name = "AI中转", protocol = ProtocolType.HYSTERIA2,
            server = "203.0.113.21", port = 443, passwordOrUuid = "hy-pw",
            security = SecurityMode.TLS, sni = "ai-relay.example"
        )
        val aiLanding = ServerNode(
            id = "ai-exit", name = "美国家宽", protocol = ProtocolType.SOCKS,
            server = "203.0.113.22", port = 1080
        )
        val aiChain = ServerNode(
            id = "chain-ai", name = "AI链式", protocol = ProtocolType.PROXY_CHAIN,
            server = "chain", port = 0, childNodeIds = listOf("ai-relay", "ai-exit")
        )

        val allNodes = listOf(mainRelay, mainExit, mainChain, aiRelay, aiLanding, aiChain)
        assertTrue(CoreNodeEligibility.supports(mainChain, ProxyCore.SING_BOX, allNodes))

        val settings = AppSettings(
            routingMode = RoutingMode.RULE_BYPASS_CN,
            aiShieldEnabled = true,
            aiDedicatedNodeId = "chain-ai"
        )
        val json = SingBoxConfigGenerator.generate(
            node = mainChain,
            settings = settings,
            ruleDir = bundledRuleDir(),
            allNodes = allNodes
        )
        assertValidWithOfficialSingBoxCheck(json, "proxy-chain-main-and-ai.json")

        val outbounds = JsonParser.parseString(json).asJsonObject.getAsJsonArray("outbounds")
            .map { it.asJsonObject }
            .associateBy { it.get("tag").asString }

        assertEquals("chain-proxy-1", outbounds["proxy"]?.get("detour")?.asString)
        assertEquals("198.51.100.12", outbounds["proxy"]?.get("server")?.asString)
        assertNull(outbounds["chain-proxy-1"]?.get("detour"))
        assertEquals("198.51.100.11", outbounds["chain-proxy-1"]?.get("server")?.asString)

        assertEquals("chain-ai-proxy-1", outbounds["ai-proxy"]?.get("detour")?.asString)
        assertEquals("203.0.113.22", outbounds["ai-proxy"]?.get("server")?.asString)
        assertNull(outbounds["chain-ai-proxy-1"]?.get("detour"))
        assertEquals("203.0.113.21", outbounds["chain-ai-proxy-1"]?.get("server")?.asString)
    }

    @Test
    fun `自定义规则与原生 fakeip FakeDNS 组合配置符合优先级并通过校验`() {
        val node = ServerNode(
            name = "vless-main",
            protocol = ProtocolType.VLESS,
            server = "198.51.100.30",
            port = 443,
            passwordOrUuid = "c7a1e454-56c4-4093-a90c-a124b699cc0d",
            security = SecurityMode.TLS,
            sni = "main.example"
        )
        val settings = AppSettings(
            routingMode = RoutingMode.RULE_BYPASS_CN,
            enableIpv6 = true,
            enableFakeDns = true,
            blockAds = true,
            customBlockRules = """
                # 注释应被忽略
                full:exact-block.example.com, block-suffix.example.com
                keyword:track-ad
                203.0.113.66
                regexp:[unsupported-should-skip
            """.trimIndent(),
            customDirectRules = "corp.direct.example, 192.168.88.0/24, geosite:cn",
            customProxyRules = "force-proxy.example.com, domain:ai-helper.org, geoip:cn, geosite:google@!cn"
        )
        val json = SingBoxConfigGenerator.generate(
            node = node,
            settings = settings,
            ruleDir = bundledRuleDir()
        )
        assertValidWithOfficialSingBoxCheck(json, "custom-rules-fakeip.json")
        val root = JsonParser.parseString(json).asJsonObject

        val dnsObj = root.getAsJsonObject("dns")
        val fakeIpServer = dnsObj.getAsJsonArray("servers").map { it.asJsonObject }
            .firstOrNull { it.get("tag")?.asString == "fakeip" }
        assertTrue(fakeIpServer != null)
        assertEquals("fakeip", fakeIpServer!!.get("type").asString)
        assertEquals("198.18.0.0/15", fakeIpServer.get("inet4_range").asString)
        assertEquals("fc00::/18", fakeIpServer.get("inet6_range").asString)

        val routeObj = root.getAsJsonObject("route")
        val ruleSetTags = routeObj.getAsJsonArray("rule_set").map { it.asJsonObject.get("tag").asString }
        assertEquals(ruleSetTags.distinct(), ruleSetTags, "rule_set 标签必须去重")

        val rulesArr = routeObj.getAsJsonArray("rules").map { it.asJsonObject }
        val blockExactIdx = rulesArr.indexOfFirst {
            it.get("action")?.asString == "reject" &&
                it.get("domain")?.asJsonArray?.any { d -> d.asString == "exact-block.example.com" } == true
        }
        val adsIdx = rulesArr.indexOfFirst {
            it.get("action")?.asString == "reject" &&
                it.get("rule_set")?.asJsonArray?.any { rs -> rs.asString == "ads" } == true
        }
        val directIdx = rulesArr.indexOfFirst {
            it.get("outbound")?.asString == "direct" &&
                it.get("domain_suffix")?.asJsonArray?.any { d -> d.asString == "corp.direct.example" } == true
        }
        val proxyIdx = rulesArr.indexOfFirst {
            it.get("outbound")?.asString == "proxy" &&
                it.get("domain_suffix")?.asJsonArray?.any { d -> d.asString == "ai-helper.org" } == true
        }
        val privateIdx = rulesArr.indexOfFirst { it.get("ip_is_private")?.asBoolean == true }
        val cnIdx = rulesArr.indexOfFirst {
            it.get("outbound")?.asString == "direct" &&
                it.get("rule_set")?.asJsonArray?.map { rs -> rs.asString } == listOf("geosite-cn", "geoip-cn")
        }
        assertTrue(blockExactIdx in 0 until adsIdx)
        assertTrue(adsIdx in 0 until directIdx)
        assertTrue(directIdx in 0 until proxyIdx)
        assertTrue(proxyIdx in 0 until privateIdx)
        assertTrue(privateIdx in 0 until cnIdx)
    }

    @Test
    fun `official sing-box returns FakeIP on main inbound DNS query when CLI is available`() {
        val binary = System.getenv("SING_BOX_CHECK_BINARY") ?: return
        fun freePort() = ServerSocket(0).use { it.localPort }
        val upstream = Socks5Stub()
        val settings = AppSettings(
            socksPort = freePort(),
            httpPort = freePort(),
            routingMode = RoutingMode.GLOBAL_PROXY,
            blockAds = false,
            enableFakeDns = true,
            proxyOnlyMode = true
        )
        val node = ServerNode(
            name = "local-upstream",
            protocol = ProtocolType.SOCKS,
            server = "127.0.0.1",
            port = upstream.port
        )
        val configFile = File(rules, "fakeip-run.json").apply {
            writeText(SingBoxConfigGenerator.generate(node, settings))
        }
        val output = File(rules, "fakeip-run.log")
        val process = ProcessBuilder(binary, "run", "-c", configFile.absolutePath)
            .redirectErrorStream(true).redirectOutput(output).start()
        try {
            var result: DnsLeakCheck.DnsModuleProbeResult? = null
            val deadline = System.nanoTime() + 5_000_000_000L
            while (System.nanoTime() < deadline && process.isAlive && result?.status != DnsLeakCheck.DnsModuleStatus.FAKEDNS_ACTIVE) {
                result = DnsLeakCheck.probeDnsModuleViaMainSocks(
                    socksHost = "127.0.0.1",
                    mainSocksPort = settings.socksPort,
                    remoteDns = "127.0.0.1",
                    expectFakeDns = true,
                    timeoutMs = 1_000
                )
                if (result.status != DnsLeakCheck.DnsModuleStatus.FAKEDNS_ACTIVE) Thread.sleep(50)
            }
            assertEquals(DnsLeakCheck.DnsModuleStatus.FAKEDNS_ACTIVE, result?.status, output.readText() + "\n$result")
            assertTrue(result?.resolvedIps?.any { DnsLeakCheck.isFakeDnsIp(it) } == true)
        } finally {
            process.destroy()
            if (!process.waitFor(3, java.util.concurrent.TimeUnit.SECONDS)) process.destroyForcibly()
            upstream.stop()
        }
    }

    @Test
    fun `official sing-box validates generated DNS and outbound schema when CLI is available`() {
        val binary = System.getenv("SING_BOX_CHECK_BINARY") ?: return
        val bundledRules = listOf(File("src/main/assets/singbox"), File("app/src/main/assets/singbox"))
            .first(File::isDirectory)
        val credentials = "c7a1e454-56c4-4093-a90c-a124b699cc0d"
        val nodes = listOf(
            ServerNode(name = "vless", protocol = ProtocolType.VLESS, server = "198.51.100.20", port = 443,
                passwordOrUuid = credentials, security = SecurityMode.TLS, sni = "edge.example"),
            ServerNode(name = "vmess", protocol = ProtocolType.VMESS, server = "198.51.100.20", port = 443,
                passwordOrUuid = credentials),
            ServerNode(name = "trojan", protocol = ProtocolType.TROJAN, server = "198.51.100.20", port = 443,
                passwordOrUuid = "secret", security = SecurityMode.TLS, sni = "edge.example"),
            ServerNode(name = "ss", protocol = ProtocolType.SHADOWSOCKS, server = "198.51.100.20", port = 443,
                passwordOrUuid = "secret"),
            ServerNode(name = "hy2", protocol = ProtocolType.HYSTERIA2, server = "198.51.100.20", port = 443,
                passwordOrUuid = "secret", security = SecurityMode.TLS, sni = "hy.example"),
            ServerNode(name = "socks", protocol = ProtocolType.SOCKS, server = "198.51.100.20", port = 1080),
            ServerNode(name = "http", protocol = ProtocolType.HTTP, server = "198.51.100.20", port = 8080)
        )
        val cases = nodes.map { node -> node to AppSettings(routingMode = RoutingMode.GLOBAL_PROXY,
            blockAds = false, remoteDns = "https://dns.google/dns-query") } +
            (nodes[4] to AppSettings(routingMode = RoutingMode.RULE_BYPASS_CN)) +
            (nodes[0] to AppSettings(
                routingMode = RoutingMode.RULE_BYPASS_CN,
                enableIpv6 = false,
                aiShieldEnabled = true,
                blockQuicAndLeakPorts = true,
                aiHardFailClosed = true,
                aiCircuitTripped = true
            ))
        cases.forEachIndexed { index, (node, settings) ->
            val configFile = File(rules, "config-$index.json")
            configFile.writeText(SingBoxConfigGenerator.generate(node, settings, ruleDir = bundledRules))
            val process = ProcessBuilder(binary, "check", "-c", configFile.absolutePath)
                .redirectErrorStream(true).start()
            val output = process.inputStream.bufferedReader().readText()
            assertEquals(0, process.waitFor(), output)
        }
    }

    @Test
    fun `pinSha256 nodes fail closed on sing-box core and eligibility check`() {
        val pinnedNode = ServerNode(
            id = "pinned-1",
            name = "Pinned VLESS",
            protocol = ProtocolType.VLESS,
            server = "203.0.113.55",
            port = 443,
            passwordOrUuid = "c7a1e454-56c4-4093-a90c-a124b699cc0d",
            security = SecurityMode.TLS,
            sni = "pinned.example.com",
            pinSha256 = "abcdef0123456789abcdef0123456789abcdef0123456789abcdef0123456789"
        )
        org.junit.jupiter.api.Assertions.assertFalse(
            CoreNodeEligibility.supports(pinnedNode, ProxyCore.SING_BOX)
        )
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException::class.java) {
            SingBoxConfigGenerator.generate(
                node = pinnedNode,
                settings = AppSettings(proxyCore = ProxyCore.SING_BOX)
            )
        }
    }
}
