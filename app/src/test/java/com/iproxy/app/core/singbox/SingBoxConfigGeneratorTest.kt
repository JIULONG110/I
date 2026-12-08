package com.iproxy.app.core.singbox

import com.google.gson.JsonParser
import com.iproxy.app.core.util.AiShieldPolicy
import com.iproxy.app.core.util.DnsLeakCheck
import com.iproxy.app.data.repository.FakeDnsServer
import com.iproxy.app.data.repository.Socks5Stub
import com.iproxy.app.data.model.AppSettings
import com.iproxy.app.data.model.ProtocolType
import com.iproxy.app.data.model.RoutingMode
import com.iproxy.app.data.model.SecurityMode
import com.iproxy.app.data.model.ServerNode
import com.iproxy.app.data.model.TransportNetwork
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.net.ServerSocket
import java.net.Socket

class SingBoxConfigGeneratorTest {
    @TempDir lateinit var rules: File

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
        val settings = AppSettings(socksPort = socksPort, httpPort = httpPort)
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
            routingMode = RoutingMode.GLOBAL_PROXY, blockAds = false)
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
            routingMode = RoutingMode.GLOBAL_PROXY, blockAds = false)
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
    fun `ai shield leak port blocks and ipv6 reject rules match sing-box 1_14 schema and reject dedicated ai node`() {
        val node = ServerNode(
            name = "hy2", protocol = ProtocolType.HYSTERIA2,
            server = "hy.example", port = 443, passwordOrUuid = "secret"
        )
        assertThrows(IllegalArgumentException::class.java) {
            SingBoxConfigGenerator.generate(
                node,
                AppSettings(
                    routingMode = RoutingMode.GLOBAL_PROXY,
                    blockAds = false,
                    aiShieldEnabled = true,
                    aiDedicatedNodeId = "us-dedicated"
                )
            )
        }

        val generated = JsonParser.parseString(
            SingBoxConfigGenerator.generate(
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
        ).asJsonObject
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
}
