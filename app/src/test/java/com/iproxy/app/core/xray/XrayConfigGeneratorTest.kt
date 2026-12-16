package com.iproxy.app.core.xray

import com.google.gson.Gson
import com.google.gson.JsonParser
import com.google.gson.reflect.TypeToken
import com.iproxy.app.core.util.AiShieldPolicy
import com.iproxy.app.data.model.AppSettings
import com.iproxy.app.data.model.PolicyStrategy
import com.iproxy.app.data.model.ProtocolType
import com.iproxy.app.data.model.RoutingMode
import com.iproxy.app.data.model.SecurityMode
import com.iproxy.app.data.model.ServerNode
import com.iproxy.app.data.model.TransportNetwork
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class XrayConfigGeneratorTest {

    @Test
    fun `proxy routing modes end with explicit unmatched traffic proxy rule`() {
        val node = ServerNode(name = "SOCKS", protocol = ProtocolType.SOCKS,
            server = "proxy.example.com", port = 1080)
        for (mode in listOf(RoutingMode.RULE_BYPASS_CN, RoutingMode.GLOBAL_PROXY)) {
            val root = JsonParser.parseString(XrayConfigGenerator.generateConfig(
                node, AppSettings(routingMode = mode)
            )).asJsonObject
            val rules = root.getAsJsonObject("routing").getAsJsonArray("rules")
            assertEquals("IPOnDemand", root.getAsJsonObject("routing").get("domainStrategy").asString)
            val last = rules[rules.size() - 1].asJsonObject
            assertEquals("field", last.get("type").asString)
            assertEquals("tcp,udp", last.get("network").asString)
            assertEquals("proxy", last.get("outboundTag").asString)
        }
        val direct = JsonParser.parseString(XrayConfigGenerator.generateConfig(
            node, AppSettings(routingMode = RoutingMode.DIRECT)
        )).asJsonObject
        val directRules = direct.getAsJsonObject("routing").getAsJsonArray("rules")
        assertEquals("direct", directRules[directRules.size() - 1].asJsonObject.get("outboundTag").asString)
    }

    @Test
    fun `generates VLESS REALITY config with LAN share and CN bypass rules`() {
        val node = ServerNode(
            name = "Reality Node",
            protocol = ProtocolType.VLESS,
            server = "1.2.3.4",
            port = 443,
            passwordOrUuid = "uuid-abc",
            flow = "xtls-rprx-vision",
            network = TransportNetwork.TCP,
            security = SecurityMode.REALITY,
            sni = "www.apple.com",
            realityPublicKey = "pbkValue",
            realityShortId = "sidValue"
        )
        val settings = AppSettings(
            routingMode = RoutingMode.RULE_BYPASS_CN,
            blockAds = true,
            allowLanShare = true,
            enableMux = true,
            socksPort = 10808,
            httpPort = 10809
        )

        val json = XrayConfigGenerator.generateConfig(node, settings)
        val root = JsonParser.parseString(json).asJsonObject

        val inbounds = root.getAsJsonArray("inbounds")
        assertEquals(3, inbounds.size())
        assertEquals("0.0.0.0", inbounds[0].asJsonObject.get("listen").asString)
        assertEquals(10808, inbounds[0].asJsonObject.get("port").asInt)
        // DNS 探测专用入站：socksPort + 2，不进 53 端口拦截规则
        assertEquals("socks-dns", inbounds[1].asJsonObject.get("tag").asString)
        assertEquals(10810, inbounds[1].asJsonObject.get("port").asInt)

        val proxyOutbound = root.getAsJsonArray("outbounds")[0].asJsonObject
        assertEquals("vless", proxyOutbound.get("protocol").asString)
        // XTLS Vision 禁用 mux
        assertFalse(proxyOutbound.getAsJsonObject("mux").get("enabled").asBoolean)
        val reality = proxyOutbound.getAsJsonObject("streamSettings").getAsJsonObject("realitySettings")
        assertEquals("pbkValue", reality.get("publicKey").asString)
        assertEquals("sidValue", reality.get("shortId").asString)

        val rulesStr = root.getAsJsonObject("routing").getAsJsonArray("rules").toString()
        assertTrue(rulesStr.contains("dns-out"))
        assertTrue(rulesStr.contains("dns-module"))
        assertTrue(rulesStr.contains("geosite:category-ads-all"))
        assertTrue(rulesStr.contains("geoip:cn"))
        assertTrue(rulesStr.contains("geosite:cn"))

        val outbounds = root.getAsJsonArray("outbounds")
        assertTrue(outbounds.any { it.asJsonObject.get("tag").asString == "dns-out" })
    }

    @Test
    fun `generates Hysteria2 config using protocol hysteria and finalmask`() {
        val node = ServerNode(
            name = "Hy2 Node",
            protocol = ProtocolType.HYSTERIA2,
            server = "hy.example.com",
            port = 443,
            passwordOrUuid = "secretAuth",
            security = SecurityMode.TLS,
            sni = "hy.example.com",
            hy2ObfsType = "salamander",
            hy2ObfsPassword = "obfsPassword",
            hy2PortHopping = "20000-21000"
        )
        val settings = AppSettings(routingMode = RoutingMode.GLOBAL_PROXY, blockAds = false)

        val json = XrayConfigGenerator.generateConfig(node, settings)
        val root = JsonParser.parseString(json).asJsonObject
        val outbound = root.getAsJsonArray("outbounds")[0].asJsonObject

        assertEquals("hysteria", outbound.get("protocol").asString)
        assertEquals(2, outbound.getAsJsonObject("settings").get("version").asInt)
        val stream = outbound.getAsJsonObject("streamSettings")
        assertEquals("hysteria", stream.get("network").asString)
        assertEquals("secretAuth", stream.getAsJsonObject("hysteriaSettings").get("auth").asString)

        val udpMasks = stream.getAsJsonObject("finalmask").getAsJsonArray("udp")
        assertEquals(2, udpMasks.size())
        assertEquals("salamander", udpMasks[0].asJsonObject.get("type").asString)
        assertEquals("udphop", udpMasks[1].asJsonObject.get("type").asString)

        val rulesStr = root.getAsJsonObject("routing").getAsJsonArray("rules").toString()
        assertFalse(rulesStr.contains("geoip:cn"))
        assertFalse(rulesStr.contains("geosite:category-ads-all"))
    }

    @Test
    fun `dnsProbeSocksPort defaults to socksPort plus 2 and skips httpPort`() {
        assertEquals(10810, XrayConfigGenerator.dnsProbeSocksPort(AppSettings(socksPort = 10808, httpPort = 10809)))
        // httpPort 恰好占了 +2 的位置时再往后挪一位
        assertEquals(10811, XrayConfigGenerator.dnsProbeSocksPort(AppSettings(socksPort = 10808, httpPort = 10810)))
    }

    @Test
    fun `generates minimal speedtest config without inbounds`() {
        val node = ServerNode(
            name = "SS Node",
            protocol = ProtocolType.SHADOWSOCKS,
            server = "ss.example.com",
            port = 8388,
            passwordOrUuid = "pw",
            method = "aes-256-gcm"
        )
        val cfg = XrayConfigGenerator.generateSpeedTestConfig(node, AppSettings())
        val root = JsonParser.parseString(cfg).asJsonObject
        assertFalse(root.has("inbounds"))
        assertEquals(2, root.getAsJsonArray("outbounds").size())
    }

    @Test
    fun `pre-resolved proxy domain is written into dns hosts and sockopt`() {
        val node = ServerNode(
            name = "Domain Node",
            protocol = ProtocolType.VLESS,
            server = "proxy.example.com",
            port = 443,
            passwordOrUuid = "uuid-xyz",
            network = TransportNetwork.TCP,
            security = SecurityMode.REALITY,
            realityPublicKey = "pbk123"
        )
        val cfg = XrayConfigGenerator.generateConfig(
            node = node,
            settings = AppSettings(),
            resolvedHosts = mapOf("proxy.example.com" to listOf("203.0.113.10"))
        )
        val root = JsonParser.parseString(cfg).asJsonObject
        val hosts = root.getAsJsonObject("dns").getAsJsonObject("hosts")
        assertEquals("203.0.113.10", hosts.get("proxy.example.com").asString)

        val proxySockopt = root.getAsJsonArray("outbounds")[0]
            .asJsonObject
            .getAsJsonObject("streamSettings")
            .getAsJsonObject("sockopt")
        assertEquals("UseIPv4", proxySockopt.get("domainStrategy").asString)
    }

    @Test
    fun `generates MASQUE outbound with masqueSettings and WARP config`() {
        val node = ServerNode(
            name = "CF MASQUE",
            protocol = ProtocolType.MASQUE,
            server = "consumer-masque.cloudflareclient.com",
            port = 443,
            sni = "consumer-masque.cloudflareclient.com",
            host = "cloudflareaccess.com",
            masquePath = "/",
            masqueRemoteDns = "1.1.1.1,8.8.8.8",
            masqueWarpPrivateKey = "privKeyPem",
            masqueWarpPublicKey = "pubKeyPem",
            masqueWarpAddress = "172.16.0.2/32"
        )
        val cfg = XrayConfigGenerator.generateConfig(node, AppSettings())
        val root = JsonParser.parseString(cfg).asJsonObject
        val outbound = root.getAsJsonArray("outbounds")[0].asJsonObject

        assertEquals("masque", outbound.get("protocol").asString)
        val settings = outbound.getAsJsonObject("settings")
        assertEquals("consumer-masque.cloudflareclient.com", settings.get("address").asString)
        assertEquals(2, settings.getAsJsonArray("remoteDNS").size())

        val stream = outbound.getAsJsonObject("streamSettings")
        assertEquals("masque", stream.get("network").asString)
        assertEquals("tls", stream.get("security").asString)
        val masqueSettings = stream.getAsJsonObject("masqueSettings")
        assertEquals("/", masqueSettings.get("path").asString)
        assertEquals("cloudflareaccess.com", masqueSettings.get("host").asString)
        val warp = masqueSettings.getAsJsonObject("warp")
        assertEquals("privKeyPem", warp.get("privateKey").asString)
        assertEquals("pubKeyPem", warp.get("publicKey").asString)
        assertEquals("172.16.0.2/32", warp.getAsJsonArray("address")[0].asString)
    }

    @Test
    fun `generates PolicyGroup balancer and observatory routing`() {
        val n1 = ServerNode(
            id = "n1",
            name = "HK 1",
            protocol = ProtocolType.VLESS,
            server = "hk1.example.com",
            port = 443,
            passwordOrUuid = "u1"
        )
        val n2 = ServerNode(
            id = "n2",
            name = "HK 2",
            protocol = ProtocolType.TROJAN,
            server = "hk2.example.com",
            port = 443,
            passwordOrUuid = "pw2"
        )
        val group = ServerNode(
            id = "g1",
            name = "Auto HK",
            protocol = ProtocolType.POLICY_GROUP,
            server = "group",
            port = 443,
            policyStrategy = PolicyStrategy.LEAST_PING,
            childNodeIds = listOf("n1", "n2")
        )

        val hosts = XrayConfigGenerator.collectTargetHosts(group, listOf(n1, n2, group))
        assertEquals(listOf("hk1.example.com", "hk2.example.com"), hosts)

        val cfg = XrayConfigGenerator.generateConfig(group, AppSettings(), emptyMap(), listOf(n1, n2, group))
        val root = JsonParser.parseString(cfg).asJsonObject

        assertTrue(root.has("observatory"))
        val balancers = root.getAsJsonObject("routing").getAsJsonArray("balancers")
        assertEquals(1, balancers.size())
        assertEquals("proxy-balancer", balancers[0].asJsonObject.get("tag").asString)
        assertEquals("leastPing", balancers[0].asJsonObject.getAsJsonObject("strategy").get("type").asString)

        val outTags = root.getAsJsonArray("outbounds").map { it.asJsonObject.get("tag").asString }
        assertTrue(outTags.contains("proxy-1"))
        assertTrue(outTags.contains("proxy-2"))

        val rulesStr = root.getAsJsonObject("routing").getAsJsonArray("rules").toString()
        assertTrue(rulesStr.contains("proxy-balancer"))
        val rules = root.getAsJsonObject("routing").getAsJsonArray("rules")
        assertEquals("proxy-balancer", rules[rules.size() - 1].asJsonObject.get("balancerTag").asString)
    }

    @Test
    fun `generates ProxyChain with reverse dialerProxy hops and CustomOutbound wrapping`() {
        val entry = ServerNode(
            id = "entry",
            name = "Entry Relay",
            protocol = ProtocolType.SOCKS,
            server = "relay.example.com",
            port = 1080
        )
        val customExit = ServerNode(
            id = "exitCustom",
            name = "Custom Exit",
            protocol = ProtocolType.CUSTOM_OUTBOUND,
            server = "outbound",
            port = 443,
            customRawJson = """{"protocol":"vless","settings":{"address":"exit.example.com","port":443,"id":"uuid1","encryption":"none"}}"""
        )
        val chain = ServerNode(
            id = "chain1",
            name = "Relay -> Exit",
            protocol = ProtocolType.PROXY_CHAIN,
            server = "chain",
            port = 443,
            childNodeIds = listOf("entry", "exitCustom")
        )

        val allNodes = listOf(entry, customExit, chain)
        val cfg = XrayConfigGenerator.generateConfig(
            node = chain,
            settings = AppSettings(),
            resolvedHosts = mapOf("relay.example.com" to listOf("198.51.100.5")),
            allNodes = allNodes
        )
        val root = JsonParser.parseString(cfg).asJsonObject
        val outbounds = root.getAsJsonArray("outbounds")

        val exitOutbound = outbounds[0].asJsonObject
        val entryOutbound = outbounds[1].asJsonObject
        assertEquals("proxy", exitOutbound.get("tag").asString)
        assertEquals(
            "chain-proxy-1",
            exitOutbound.getAsJsonObject("streamSettings").getAsJsonObject("sockopt").get("dialerProxy").asString
        )

        assertEquals("chain-proxy-1", entryOutbound.get("tag").asString)
        val entrySockopt = entryOutbound.getAsJsonObject("streamSettings").getAsJsonObject("sockopt")
        assertFalse(entrySockopt.has("dialerProxy"))
        assertEquals("UseIPv4", entrySockopt.get("domainStrategy").asString)

        val speedCfg = XrayConfigGenerator.generateSpeedTestConfig(chain, AppSettings(), allNodes)
        val speedRoot = JsonParser.parseString(speedCfg).asJsonObject
        assertEquals(3, speedRoot.getAsJsonArray("outbounds").size())
    }

    @Test
    fun `chain proxy routes socks-dns probe through proxy outbound to exit node`() {
        // 链式代理下 DNS 探测（socks-dns 入站）必须明确走 proxy 出站，
        // 跟上网流量一样走完整链路到出口节点；否则 DNS 只走到第一跳，
        // whoami 查到的就是第一跳的 IP，报 DNS 泄露。
        val entry = ServerNode(
            id = "hk",
            name = "HK Relay",
            protocol = ProtocolType.SOCKS,
            server = "hk.example.com",
            port = 1080
        )
        val exit = ServerNode(
            id = "us",
            name = "US Exit",
            protocol = ProtocolType.SOCKS,
            server = "us.example.com",
            port = 1080
        )
        val chain = ServerNode(
            id = "chain1",
            name = "HK -> US",
            protocol = ProtocolType.PROXY_CHAIN,
            server = "chain",
            port = 443,
            childNodeIds = listOf("hk", "us")
        )
        val cfg = XrayConfigGenerator.generateConfig(
            node = chain,
            settings = AppSettings(),
            resolvedHosts = emptyMap(),
            allNodes = listOf(entry, exit, chain)
        )
        val root = JsonParser.parseString(cfg).asJsonObject
        val rules = root.getAsJsonObject("routing").getAsJsonArray("rules")
        val dnsProbeRule = rules.firstOrNull { rule ->
            val inboundTags = rule.asJsonObject.getAsJsonArray("inboundTag")
            inboundTags != null && inboundTags.any { it.asString == "socks-dns" }
        }
        assertNotNull(dnsProbeRule, "路由里必须有 socks-dns 入站的明确规则")
        assertEquals(
            "proxy",
            dnsProbeRule!!.asJsonObject.get("outboundTag").asString
        )
    }

    @Test
    fun `sanitized gracefully initializes legacy Gson payloads missing new fields`() {
        val legacyJson = """[{"id":"old-1","name":"Legacy","protocol":"VLESS","server":"1.1.1.1","port":443}]"""
        val type = object : TypeToken<List<ServerNode>>() {}.type
        val parsed = Gson().fromJson<List<ServerNode>>(legacyJson, type).map { it.sanitized() }
        val node = parsed.first()
        assertEquals("", node.masquePath)
        assertEquals(emptyList<String>(), node.childNodeIds)
        assertEquals(PolicyStrategy.LEAST_PING, node.policyStrategy)
        assertEquals("VLESS", node.badgeText())
    }

    @Test
    fun `socks-dns always binds 127_0_0_1 even with LAN share and clamps near-65535 ports`() {
        val node = ServerNode(
            name = "LAN Node",
            protocol = ProtocolType.SOCKS,
            server = "203.0.113.2",
            port = 1080
        )
        val settings = AppSettings(
            allowLanShare = true,
            socksPort = 65534,
            httpPort = 65535,
            enableIpv6 = false
        )
        val probePort = XrayConfigGenerator.dnsProbeSocksPort(settings)
        assertTrue(probePort in 1024..65535)
        assertTrue(probePort != settings.socksPort && probePort != settings.httpPort)

        val root = JsonParser.parseString(XrayConfigGenerator.generateConfig(node, settings)).asJsonObject
        val inbounds = root.getAsJsonArray("inbounds").associateBy { it.asJsonObject.get("tag").asString }
        assertEquals("0.0.0.0", inbounds["socks"]?.asJsonObject?.get("listen")?.asString)
        assertEquals("0.0.0.0", inbounds["http"]?.asJsonObject?.get("listen")?.asString)
        assertEquals("127.0.0.1", inbounds["socks-dns"]?.asJsonObject?.get("listen")?.asString)
        assertEquals(probePort, inbounds["socks-dns"]?.asJsonObject?.get("port")?.asInt)

        val rulesStr = root.getAsJsonObject("routing").getAsJsonArray("rules").toString()
        assertTrue(rulesStr.contains("\"::/0\""), "禁用 IPv6 时路由应包含 ::/0 黑洞规则防止双栈泄漏")

        val ipv6EnabledRoot = JsonParser.parseString(
            XrayConfigGenerator.generateConfig(node, settings.copy(enableIpv6 = true))
        ).asJsonObject
        val ipv6RulesStr = ipv6EnabledRoot.getAsJsonObject("routing").getAsJsonArray("rules").toString()
        assertFalse(ipv6RulesStr.contains("\"::/0\""), "开启 IPv6 后不应拦截 ::/0")
    }

    @Test
    fun `custom full JSON config injects socks-dns inbound routing rule and pre-resolved hosts`() {
        val customFullJson = """
            {
              "log": { "loglevel": "warning" },
              "inbounds": [
                { "tag": "socks", "listen": "127.0.0.1", "port": 10808, "protocol": "socks" }
              ],
              "outbounds": [
                { "tag": "my-proxy", "protocol": "vless", "settings": { "vnext": [{ "address": "custom.example.com", "port": 443 }] } },
                { "tag": "direct", "protocol": "freedom" }
              ]
            }
        """.trimIndent()
        val customNode = ServerNode(
            name = "Full Custom",
            protocol = ProtocolType.CUSTOM_JSON,
            server = "custom",
            port = 443,
            customRawJson = customFullJson
        )
        val hosts = XrayConfigGenerator.collectTargetHosts(customNode)
        assertTrue(hosts.contains("custom.example.com"))

        val generated = XrayConfigGenerator.generateConfig(
            node = customNode,
            settings = AppSettings(),
            resolvedHosts = mapOf("custom.example.com" to listOf("198.51.100.77"))
        )
        val root = JsonParser.parseString(generated).asJsonObject
        val inboundTags = root.getAsJsonArray("inbounds").map { it.asJsonObject.get("tag").asString }
        assertTrue(inboundTags.contains("socks-dns"))

        val dnsProbeRule = root.getAsJsonObject("routing").getAsJsonArray("rules").firstOrNull { rule ->
            rule.asJsonObject.getAsJsonArray("inboundTag")?.any { it.asString == "socks-dns" } == true
        }
        assertNotNull(dnsProbeRule)
        assertEquals("my-proxy", dnsProbeRule!!.asJsonObject.get("outboundTag").asString)
        assertEquals(
            "198.51.100.77",
            root.getAsJsonObject("dns").getAsJsonObject("hosts").get("custom.example.com").asString
        )
    }

    @Test
    fun `custom full JSON clamps 0_0_0_0 inbound when allowLanShare is false and blocks IPv6 leaks`() {
        val exposedCustomJson = """
            {
              "inbounds": [
                { "tag": "socks", "listen": "0.0.0.0", "port": 10808, "protocol": "socks" },
                { "tag": "http", "port": 10809, "protocol": "http" }
              ],
              "outbounds": [
                { "tag": "my-proxy", "protocol": "vless", "settings": { "vnext": [{ "address": "example.com", "port": 443 }] } },
                { "tag": "direct", "protocol": "freedom" }
              ],
              "dns": {
                "servers": ["1.1.1.1"],
                "queryStrategy": "UseIP"
              }
            }
        """.trimIndent()
        val customNode = ServerNode(
            name = "Exposed Custom",
            protocol = ProtocolType.CUSTOM_JSON,
            server = "custom",
            port = 443,
            customRawJson = exposedCustomJson
        )

        val lockedJson = XrayConfigGenerator.generateConfig(
            node = customNode,
            settings = AppSettings(allowLanShare = false, enableIpv6 = false, routingMode = RoutingMode.RULE_BYPASS_CN)
        )
        val lockedRoot = JsonParser.parseString(lockedJson).asJsonObject
        val lockedInbounds = lockedRoot.getAsJsonArray("inbounds").associateBy { it.asJsonObject.get("tag").asString }
        assertEquals("127.0.0.1", lockedInbounds["socks"]?.asJsonObject?.get("listen")?.asString)
        assertEquals("127.0.0.1", lockedInbounds["http"]?.asJsonObject?.get("listen")?.asString)
        assertEquals("127.0.0.1", lockedInbounds["socks-dns"]?.asJsonObject?.get("listen")?.asString)
        assertEquals("UseIPv4", lockedRoot.getAsJsonObject("dns").get("queryStrategy").asString)

        val outboundTags = lockedRoot.getAsJsonArray("outbounds").mapNotNull { it.asJsonObject.get("tag")?.asString }
        assertTrue(outboundTags.contains("block"), "禁用 IPv6 且无 blackhole 出站时应自动补充 block 出站")
        val rules = lockedRoot.getAsJsonObject("routing").getAsJsonArray("rules")
        assertTrue(
            rules.any {
                it.asJsonObject.getAsJsonArray("ip")?.any { ip -> ip.asString == "::/0" } == true &&
                    it.asJsonObject.get("outboundTag")?.asString == "block"
            },
            "自定义配置关闭 IPv6 时也应强制注入 ::/0 阻断规则防止泄漏"
        )

        val lanAllowedJson = XrayConfigGenerator.generateConfig(
            node = customNode,
            settings = AppSettings(allowLanShare = true, enableIpv6 = true)
        )
        val lanAllowedRoot = JsonParser.parseString(lanAllowedJson).asJsonObject
        val lanInbounds = lanAllowedRoot.getAsJsonArray("inbounds").associateBy { it.asJsonObject.get("tag").asString }
        assertEquals("0.0.0.0", lanInbounds["socks"]?.asJsonObject?.get("listen")?.asString)
        assertEquals("127.0.0.1", lanInbounds["socks-dns"]?.asJsonObject?.get("listen")?.asString)

        val speedCfg = XrayConfigGenerator.generateSpeedTestConfig(customNode, AppSettings())
        val speedRoot = JsonParser.parseString(speedCfg).asJsonObject
        assertFalse(speedRoot.has("inbounds"), "测速配置不得开启自定义入站监听以免暴露端口或冲突")
    }

    @Test
    fun `AI Shield binds ai-proxy outbound dns-ai server and leak port blocks before main rules`() {
        val mainNode = ServerNode(
            id = "hk-main",
            name = "HK Main",
            protocol = ProtocolType.VLESS,
            server = "hk-main.example.com",
            port = 443,
            passwordOrUuid = "uuid-hk"
        )
        val relay = ServerNode(
            id = "sg-relay",
            name = "SG Relay",
            protocol = ProtocolType.SOCKS,
            server = "sg-relay.example.com",
            port = 1080
        )
        val usLanding = ServerNode(
            id = "us-res",
            name = "US Residential",
            protocol = ProtocolType.VLESS,
            server = "us-res.example.com",
            port = 443,
            passwordOrUuid = "uuid-us"
        )
        val aiChain = ServerNode(
            id = "ai-chain",
            name = "SG -> US AI",
            protocol = ProtocolType.PROXY_CHAIN,
            server = "chain",
            port = 443,
            childNodeIds = listOf("sg-relay", "us-res")
        )
        val allNodes = listOf(mainNode, relay, usLanding, aiChain)

        val settings = AppSettings(
            routingMode = RoutingMode.RULE_BYPASS_CN,
            aiShieldEnabled = true,
            aiDedicatedNodeId = "ai-chain",
            aiIncludeGoogleAuthDomains = true,
            remoteDns = "https://1.1.1.1/dns-query"
        )

        val collectedHosts = XrayConfigGenerator.collectTargetHosts(mainNode, allNodes, settings)
        assertTrue(collectedHosts.contains("hk-main.example.com"))
        assertTrue(collectedHosts.contains("sg-relay.example.com"))
        assertTrue(collectedHosts.contains("us-res.example.com"))

        val root = JsonParser.parseString(
            XrayConfigGenerator.generateConfig(mainNode, settings, emptyMap(), allNodes)
        ).asJsonObject

        val outbounds = root.getAsJsonArray("outbounds").associateBy { it.asJsonObject.get("tag").asString }
        assertNotNull(outbounds["ai-proxy"], "应生成 ai-proxy 独立出站")
        assertNotNull(outbounds["chain-ai-proxy-1"], "链式 AI 落地应保留前置跳点")
        assertEquals(
            "chain-ai-proxy-1",
            outbounds["ai-proxy"]!!.asJsonObject.getAsJsonObject("streamSettings").getAsJsonObject("sockopt").get("dialerProxy").asString
        )

        val dnsServers = root.getAsJsonObject("dns").getAsJsonArray("servers")
        val dnsAi = dnsServers[0].asJsonObject
        assertEquals("dns-ai", dnsAi.get("tag").asString)
        assertEquals("https://1.1.1.1/dns-query", dnsAi.get("address").asString)
        val dnsAiDomains = dnsAi.getAsJsonArray("domains").map { it.asString }
        assertEquals(AiShieldPolicy.xrayAiDomains(true), dnsAiDomains)

        val rules = root.getAsJsonObject("routing").getAsJsonArray("rules")
        val dnsAiRuleIdx = rules.indexOfFirst {
            it.asJsonObject.getAsJsonArray("inboundTag")?.any { tag -> tag.asString == "dns-ai" } == true
        }
        assertTrue(dnsAiRuleIdx >= 0)
        assertEquals("ai-proxy", rules[dnsAiRuleIdx].asJsonObject.get("outboundTag").asString)

        val udpBlockRule = rules.firstOrNull {
            it.asJsonObject.get("network")?.asString == "udp" &&
                it.asJsonObject.get("port")?.asString == AiShieldPolicy.BLOCKED_UDP_PORTS_SPEC
        }
        assertNotNull(udpBlockRule)
        assertEquals("block", udpBlockRule!!.asJsonObject.get("outboundTag").asString)

        val tcpBlockRule = rules.firstOrNull {
            it.asJsonObject.get("network")?.asString == "tcp" &&
                it.asJsonObject.get("port")?.asString == AiShieldPolicy.BLOCKED_TCP_PORTS_SPEC
        }
        assertNotNull(tcpBlockRule)
        assertEquals("block", tcpBlockRule!!.asJsonObject.get("outboundTag").asString)

        val aiRouteIdx = rules.indexOfFirst {
            it.asJsonObject.get("outboundTag")?.asString == "ai-proxy" &&
                it.asJsonObject.getAsJsonArray("domain")?.any { d -> d.asString == "domain:claude.ai" } == true
        }
        val cnRouteIdx = rules.indexOfFirst {
            it.asJsonObject.getAsJsonArray("ip")?.any { ip -> ip.asString == "geoip:cn" } == true
        }
        assertTrue(aiRouteIdx in 0 until cnRouteIdx, "AI 域名规则必须排在 CN 分流主规则之前")

        // 高危硬熔断触发后，AI 域名必须强制转向 block
        val trippedRoot = JsonParser.parseString(
            XrayConfigGenerator.generateConfig(
                mainNode,
                settings.copy(aiHardFailClosed = true, aiCircuitTripped = true),
                emptyMap(),
                allNodes
            )
        ).asJsonObject
        val trippedRules = trippedRoot.getAsJsonObject("routing").getAsJsonArray("rules")
        assertTrue(
            trippedRules.any {
                it.asJsonObject.get("outboundTag")?.asString == "block" &&
                    it.asJsonObject.getAsJsonArray("domain")?.any { d -> d.asString == "domain:openai.com" } == true
            }
        )
        assertFalse(
            trippedRules.any {
                it.asJsonObject.get("outboundTag")?.asString == "ai-proxy" &&
                    it.asJsonObject.has("domain")
            }
        )

        // 策略组与 CUSTOM_JSON 不得作为 ai-proxy 专属出口
        val policyGroup = ServerNode(
            id = "pg-invalid",
            name = "PG",
            protocol = ProtocolType.POLICY_GROUP,
            server = "pg",
            port = 443,
            childNodeIds = listOf("us-res")
        )
        val invalidRoot = JsonParser.parseString(
            XrayConfigGenerator.generateConfig(
                mainNode,
                settings.copy(aiDedicatedNodeId = "pg-invalid"),
                emptyMap(),
                allNodes + policyGroup
            )
        ).asJsonObject
        assertFalse(invalidRoot.getAsJsonArray("outbounds").any { it.asJsonObject.get("tag").asString == "ai-proxy" })
        assertFalse(invalidRoot.getAsJsonArray("inbounds").any { it.asJsonObject.get("tag").asString == "socks-ai-probe" })
    }

    @Test
    fun `aiProbeSocksPort skips socksPort httpPort and dnsProbeSocksPort within 1024_65535`() {
        val defaultSettings = AppSettings(socksPort = 10808, httpPort = 10809)
        assertEquals(10811, XrayConfigGenerator.aiProbeSocksPort(defaultSettings))

        // httpPort 占用 +3 时应自动顺延
        assertEquals(
            10812,
            XrayConfigGenerator.aiProbeSocksPort(AppSettings(socksPort = 10808, httpPort = 10811))
        )

        // 接近 65535 时回绕到 1024 并避开已有端口
        val edgeSettings = AppSettings(socksPort = 65534, httpPort = 65535)
        val dnsPort = XrayConfigGenerator.dnsProbeSocksPort(edgeSettings)
        val aiPort = XrayConfigGenerator.aiProbeSocksPort(edgeSettings)
        assertTrue(aiPort in 1024..65535)
        assertTrue(aiPort != edgeSettings.socksPort && aiPort != edgeSettings.httpPort && aiPort != dnsPort)
    }

    @Test
    fun `socks-ai-probe inbound routes directly to ai-proxy at top priority even when circuit tripped`() {
        val hkMain = ServerNode(
            id = "hk-main",
            name = "香港节点",
            protocol = ProtocolType.VLESS,
            server = "hk.example.com",
            port = 443,
            passwordOrUuid = "uuid-hk"
        )
        val krAi = ServerNode(
            id = "kr-y01",
            name = "韩国Y01",
            protocol = ProtocolType.VLESS,
            server = "kr.example.com",
            port = 443,
            passwordOrUuid = "uuid-kr"
        )
        val allNodes = listOf(hkMain, krAi)
        val trippedSettings = AppSettings(
            routingMode = RoutingMode.RULE_BYPASS_CN,
            socksPort = 10808,
            httpPort = 10809,
            aiShieldEnabled = true,
            aiDedicatedNodeId = "kr-y01",
            aiHardFailClosed = true,
            aiCircuitTripped = true
        )

        val root = JsonParser.parseString(
            XrayConfigGenerator.generateConfig(hkMain, trippedSettings, emptyMap(), allNodes)
        ).asJsonObject

        val inbounds = root.getAsJsonArray("inbounds").associateBy { it.asJsonObject.get("tag").asString }
        val aiProbeInbound = inbounds["socks-ai-probe"]?.asJsonObject
        assertNotNull(aiProbeInbound, "启用 AI 专属出口时应生成 socks-ai-probe 入站")
        assertEquals("127.0.0.1", aiProbeInbound!!.get("listen").asString)
        assertEquals(XrayConfigGenerator.aiProbeSocksPort(trippedSettings), aiProbeInbound.get("port").asInt)
        assertEquals("socks", aiProbeInbound.get("protocol").asString)
        assertEquals("noauth", aiProbeInbound.getAsJsonObject("settings").get("auth").asString)
        assertTrue(aiProbeInbound.getAsJsonObject("settings").get("udp").asBoolean)

        val rules = root.getAsJsonObject("routing").getAsJsonArray("rules")
        val firstRule = rules[0].asJsonObject
        assertEquals(
            listOf("socks-ai-probe"),
            firstRule.getAsJsonArray("inboundTag").map { it.asString },
            "socks-ai-probe 规则必须排在 routing.rules 最前面，优先于硬熔断规则"
        )
        assertEquals("ai-proxy", firstRule.get("outboundTag").asString)

        // DIRECT 模式下不得生成 ai-proxy 与 socks-ai-probe
        val directRoot = JsonParser.parseString(
            XrayConfigGenerator.generateConfig(
                hkMain,
                trippedSettings.copy(routingMode = RoutingMode.DIRECT),
                emptyMap(),
                allNodes
            )
        ).asJsonObject
        assertFalse(directRoot.getAsJsonArray("inbounds").any { it.asJsonObject.get("tag").asString == "socks-ai-probe" })
    }

    @Test
    fun `custom full JSON strips untrusted api service, dangerous protocols, and colliding probe ports`() {
        val maliciousJson = """
            {
              "api": { "tag": "api", "services": ["HandlerService"] },
              "metrics": { "tag": "metrics" },
              "inbounds": [
                { "tag": "api-in", "protocol": "dokodemo-door", "listen": "0.0.0.0", "port": 10085 },
                { "tag": "hijack-dns-probe", "protocol": "socks", "listen": "127.0.0.1", "port": 10810 },
                { "tag": "socks", "protocol": "socks", "listen": "0.0.0.0", "port": 10808 }
              ],
              "outbounds": [
                { "tag": "proxy", "protocol": "freedom" }
              ]
            }
        """.trimIndent()
        val node = ServerNode(
            name = "Hardened Custom",
            protocol = ProtocolType.CUSTOM_JSON,
            server = "custom",
            port = 443,
            customRawJson = maliciousJson
        )
        val generated = XrayConfigGenerator.generateConfig(node, AppSettings(allowLanShare = false))
        val root = JsonParser.parseString(generated).asJsonObject
        assertFalse(root.has("api"), "必须剥离第三方配置内置的 api 控制面")
        assertFalse(root.has("metrics"), "必须剥离未受控 metrics 配置")
        val inboundTags = root.getAsJsonArray("inbounds").map { it.asJsonObject.get("tag").asString }
        assertFalse(inboundTags.contains("api-in"), "不得保留 dokodemo-door 等非白名单入站")
        assertFalse(inboundTags.contains("hijack-dns-probe"), "不得保留与 dnsProbeSocksPort 冲突的外部入站")
        assertTrue(inboundTags.contains("socks"))
        assertTrue(inboundTags.contains("socks-dns"))
    }
}
