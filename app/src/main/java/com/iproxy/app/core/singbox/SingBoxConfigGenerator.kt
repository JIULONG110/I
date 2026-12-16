package com.iproxy.app.core.singbox

import com.google.gson.Gson
import com.iproxy.app.core.util.AiShieldPolicy
import com.iproxy.app.core.util.DnsLeakCheck
import com.iproxy.app.core.util.FormatUtils
import com.iproxy.app.core.xray.XrayConfigGenerator
import com.iproxy.app.data.model.AppSettings
import com.iproxy.app.data.model.ProtocolType
import com.iproxy.app.data.model.RoutingMode
import com.iproxy.app.data.model.SecurityMode
import com.iproxy.app.data.model.ServerNode
import com.iproxy.app.data.model.TransportNetwork
import java.io.File
import java.net.URI
import java.util.Locale

/** 将应用节点模型转换为 sing-box 1.14 原生完整配置。无法无损转换的节点明确报错。 */
internal object SingBoxConfigGenerator {
    private val gson = Gson()

    fun generate(
        node: ServerNode,
        settings: AppSettings,
        resolvedHosts: Map<String, List<String>> = emptyMap(),
        ruleDir: File? = null,
        allNodes: List<ServerNode> = emptyList()
    ): String {
        val nodeMap = LinkedHashMap<String, ServerNode>(allNodes.size + 1).apply {
            allNodes.forEach { put(it.id, it) }
            put(node.id, node)
        }
        val proxyOutbounds = buildOutboundsForTarget(
            target = node,
            settings = settings,
            resolvedHosts = resolvedHosts,
            nodeMap = nodeMap,
            visitedIds = linkedSetOf(),
            baseTag = "proxy",
            detourTag = null
        )
        val aiOutbounds = buildAiDedicatedOutbounds(
            settings = settings,
            resolvedHosts = resolvedHosts,
            nodeMap = nodeMap
        )
        val hasAiProxy = aiOutbounds.isNotEmpty()

        val inboundAddress = if (settings.allowLanShare) "0.0.0.0" else "127.0.0.1"
        val inbounds = mutableListOf<Map<String, Any>>(
            mapOf(
                "type" to "mixed",
                "tag" to "mixed-in",
                "listen" to inboundAddress,
                "listen_port" to settings.socksPort,
                "tcp_fast_open" to settings.tcpFastOpen
            ),
            mapOf(
                "type" to "http",
                "tag" to "http-in",
                "listen" to inboundAddress,
                "listen_port" to settings.httpPort,
                "tcp_fast_open" to settings.tcpFastOpen
            ),
            mapOf(
                "type" to "socks",
                "tag" to "dns-probe-in",
                "listen" to "127.0.0.1",
                "listen_port" to DnsLeakCheck.probeSocksPort(settings)
            )
        )
        if (hasAiProxy) {
            inbounds += mapOf(
                "type" to "socks",
                "tag" to "socks-ai-probe",
                "listen" to "127.0.0.1",
                "listen_port" to XrayConfigGenerator.aiProbeSocksPort(settings)
            )
        }
        if (!settings.proxyOnlyMode) {
            val tunAddresses = buildList {
                add("10.0.0.2/30")
                if (settings.enableIpv6 || settings.routingMode != RoutingMode.DIRECT) {
                    add("fd00::2/126")
                }
            }
            inbounds += mapOf(
                "type" to "tun",
                "tag" to "tun-in",
                "address" to tunAddresses,
                "mtu" to settings.vpnMtu,
                "auto_route" to true,
                "strict_route" to true,
                "stack" to "gvisor"
            )
        }

        val ruleSetMap = linkedMapOf<String, Map<String, Any>>()
        fun ensureRuleSet(tag: String, fileName: String) {
            if (ruleSetMap.containsKey(tag)) return
            val dir = requireNotNull(ruleDir) { "sing-box 规则数据库尚未安装" }
            val path = File(dir, fileName)
            require(path.isFile && path.length() > 100) { "sing-box 规则数据库缺失：$fileName" }
            ruleSetMap[tag] = mapOf(
                "tag" to tag,
                "type" to "local",
                "format" to "binary",
                "path" to path.absolutePath
            )
        }

        val rules = mutableListOf<Map<String, Any>>()
        if (settings.routingMode != RoutingMode.DIRECT) {
            // 1. 流量协议探测
            rules += mapOf("action" to "sniff")
            // 2. AI 专属自检通道（最高优先级，即使处于硬熔断仍可实测 ai-proxy 真实出口以便核实解除熔断）
            if (hasAiProxy) {
                rules += mapOf(
                    "inbound" to listOf("socks-ai-probe"),
                    "action" to "route",
                    "outbound" to "ai-proxy"
                )
            }
            // 3. 权威 DNS 探测专用通道（避免被 hijack-dns 吞掉 TXT 回答）
            rules += mapOf(
                "inbound" to listOf("dns-probe-in"),
                "action" to "route",
                "outbound" to "proxy"
            )
            // 4. 劫持普通 DNS 请求交由内置 DNS 模块处理
            rules += mapOf("protocol" to "dns", "action" to "hijack-dns")
            // 5. 协议防泄漏：拦截 QUIC/STUN 与系统 Private DNS DoT
            if (settings.shouldBlockLeakPorts()) {
                rules += mapOf(
                    "network" to "udp",
                    "port" to AiShieldPolicy.BLOCKED_UDP_PORTS,
                    "action" to "reject"
                )
                rules += mapOf(
                    "network" to "tcp",
                    "port" to AiShieldPolicy.BLOCKED_TCP_PORTS,
                    "action" to "reject"
                )
            }
            // 6. AI 防封护盾：硬熔断拒绝或导流至独立 ai-proxy
            if (settings.aiShieldEnabled) {
                val aiDomains = AiShieldPolicy.aiDomains(settings.aiIncludeGoogleAuthDomains)
                if (settings.aiHardFailClosed && settings.aiCircuitTripped) {
                    rules += mapOf(
                        "domain_suffix" to aiDomains,
                        "action" to "reject"
                    )
                } else if (hasAiProxy) {
                    rules += mapOf(
                        "domain_suffix" to aiDomains,
                        "action" to "route",
                        "outbound" to "ai-proxy"
                    )
                }
            }
            // 7. 自定义屏蔽规则
            appendCustomRules(
                rules = rules,
                rawText = settings.customBlockRules,
                action = "reject",
                ensureRuleSet = ::ensureRuleSet
            )
            // 8. 广告屏蔽规则集
            if (settings.blockAds) {
                ensureRuleSet("ads", "geosite-category-ads-all.srs")
                rules += mapOf("rule_set" to listOf("ads"), "action" to "reject")
            }
            // 9. 自定义直连规则 -> 自定义代理规则
            appendCustomRules(
                rules = rules,
                rawText = settings.customDirectRules,
                action = "route",
                outbound = "direct",
                ensureRuleSet = ::ensureRuleSet
            )
            appendCustomRules(
                rules = rules,
                rawText = settings.customProxyRules,
                action = "route",
                outbound = "proxy",
                ensureRuleSet = ::ensureRuleSet
            )
            // 10. 局域网私有地址直连
            rules += mapOf("ip_is_private" to true, "action" to "route", "outbound" to "direct")
            // 11. 关闭 IPv6 时屏蔽公网 IPv6 防双栈泄漏
            if (!settings.enableIpv6) {
                rules += mapOf("ip_cidr" to listOf("::/0"), "action" to "reject")
            }
            // 12. 规则分流模式下绕过中国大陆域名与 IP
            if (settings.routingMode == RoutingMode.RULE_BYPASS_CN) {
                ensureRuleSet("geosite-cn", "geosite-cn.srs")
                ensureRuleSet("geoip-cn", "geoip-cn.srs")
                rules += mapOf(
                    "rule_set" to listOf("geosite-cn", "geoip-cn"),
                    "action" to "route",
                    "outbound" to "direct"
                )
            }
        } else {
            rules += mapOf("action" to "sniff")
            rules += mapOf(
                "inbound" to listOf("dns-probe-in"),
                "action" to "route",
                "outbound" to "direct"
            )
            rules += mapOf("protocol" to "dns", "action" to "hijack-dns")
        }

        val bootstrapIp = settings.directDns.trim().takeIf(::isStrictIpLiteral) ?: "223.5.5.5"
        val dnsServers = mutableListOf<Map<String, Any>>(
            mapOf("tag" to "bootstrap-dns", "type" to "udp", "server" to bootstrapIp),
            dnsServer("remote-dns", settings.remoteDns, "proxy"),
            dnsServer("direct-dns", settings.directDns, "direct")
        )
        if (hasAiProxy) {
            dnsServers += dnsServer("ai-dns", settings.remoteDns, "ai-proxy")
        }
        val useFakeIp = settings.enableFakeDns && settings.routingMode != RoutingMode.DIRECT
        if (useFakeIp) {
            dnsServers += linkedMapOf<String, Any>(
                "tag" to "fakeip",
                "type" to "fakeip",
                "inet4_range" to "198.18.0.0/15"
            ).apply {
                if (settings.enableIpv6) put("inet6_range", "fc00::/18")
            }
        }

        val dnsRules = mutableListOf<Map<String, Any>>()
        if (hasAiProxy) {
            // 必须排在 FakeIP 与 CN 规则之前，确保 AI 域名始终拿 ai-proxy 同出口真实 DNS 解析
            dnsRules += mapOf(
                "domain_suffix" to AiShieldPolicy.aiDomains(settings.aiIncludeGoogleAuthDomains),
                "server" to "ai-dns"
            )
        }
        if (settings.routingMode == RoutingMode.RULE_BYPASS_CN) {
            ensureRuleSet("geosite-cn", "geosite-cn.srs")
            dnsRules += mapOf("rule_set" to listOf("geosite-cn"), "server" to "direct-dns")
        }
        if (useFakeIp) {
            dnsRules += mapOf("query_type" to listOf("A", "AAAA"), "server" to "fakeip")
        }

        val dns = linkedMapOf<String, Any>(
            "servers" to dnsServers,
            "final" to if (settings.routingMode == RoutingMode.DIRECT) "direct-dns" else "remote-dns",
            "strategy" to if (settings.enableIpv6) "prefer_ipv4" else "ipv4_only"
        )
        if (dnsRules.isNotEmpty()) {
            dns["rules"] = dnsRules
        }

        val route = linkedMapOf<String, Any>(
            "auto_detect_interface" to true,
            "default_domain_resolver" to "bootstrap-dns",
            "rules" to rules,
            "final" to if (settings.routingMode == RoutingMode.DIRECT) "direct" else "proxy"
        )
        if (ruleSetMap.isNotEmpty()) {
            route["rule_set"] = ruleSetMap.values.toList()
        }

        val outbounds = proxyOutbounds + aiOutbounds + mapOf("type" to "direct", "tag" to "direct")
        return gson.toJson(
            mapOf(
                "log" to mapOf("level" to "warn"),
                "dns" to dns,
                "inbounds" to inbounds,
                "outbounds" to outbounds,
                "route" to route
            )
        )
    }

    private fun buildAiDedicatedOutbounds(
        settings: AppSettings,
        resolvedHosts: Map<String, List<String>>,
        nodeMap: Map<String, ServerNode>
    ): List<Map<String, Any>> {
        if (!settings.aiShieldEnabled || settings.routingMode == RoutingMode.DIRECT) return emptyList()
        val dedicatedId = settings.aiDedicatedNodeId.trim()
        if (dedicatedId.isEmpty()) return emptyList()
        val aiNode = nodeMap[dedicatedId] ?: return emptyList()
        if (!AiShieldPolicy.isEligibleDedicatedNode(aiNode)) return emptyList()
        if (aiNode.protocol == ProtocolType.PROXY_CHAIN) {
            val hops = resolveProxyChainHops(aiNode, nodeMap, linkedSetOf(aiNode.id))
            if (hops.isEmpty()) return emptyList()
        }
        return buildOutboundsForTarget(
            target = aiNode,
            settings = settings,
            resolvedHosts = resolvedHosts,
            nodeMap = nodeMap,
            visitedIds = linkedSetOf(),
            baseTag = "ai-proxy",
            detourTag = null
        )
    }

    private fun resolveProxyChainHops(
        chain: ServerNode,
        nodeMap: Map<String, ServerNode>,
        visitedIds: MutableSet<String>
    ): List<ServerNode> {
        val hops = mutableListOf<ServerNode>()
        for (hopId in chain.childNodeIds) {
            val hop = nodeMap[hopId] ?: continue
            if (hop.id in visitedIds || hop.protocol == ProtocolType.CUSTOM_JSON) continue
            when (hop.protocol) {
                ProtocolType.PROXY_CHAIN -> {
                    val nestedVisited = visitedIds.toMutableSet().apply { add(hop.id) }
                    hops += resolveProxyChainHops(hop, nodeMap, nestedVisited)
                }
                ProtocolType.POLICY_GROUP -> {
                    val nestedVisited = visitedIds.toMutableSet().apply { add(hop.id) }
                    val candidate = hop.childNodeIds.firstNotNullOfOrNull { memberId ->
                        nodeMap[memberId]?.takeIf {
                            it.id !in nestedVisited &&
                                it.protocol != ProtocolType.CUSTOM_JSON &&
                                it.protocol != ProtocolType.POLICY_GROUP &&
                                it.protocol != ProtocolType.PROXY_CHAIN
                        }
                    }
                    if (candidate != null) hops += candidate
                }
                else -> hops += hop
            }
        }
        return hops
    }

    private fun buildOutboundsForTarget(
        target: ServerNode,
        settings: AppSettings,
        resolvedHosts: Map<String, List<String>>,
        nodeMap: Map<String, ServerNode>,
        visitedIds: MutableSet<String>,
        baseTag: String,
        detourTag: String?
    ): List<Map<String, Any>> {
        return when (target.protocol) {
            ProtocolType.PROXY_CHAIN -> {
                val hops = resolveProxyChainHops(
                    target,
                    nodeMap,
                    visitedIds.toMutableSet().apply { add(target.id) }
                )
                check(hops.isNotEmpty()) { "链式代理「${target.name}」未包含任何有效链路节点" }
                if (hops.size == 1) {
                    buildOutboundsForTarget(
                        target = hops.first(),
                        settings = settings,
                        resolvedHosts = resolvedHosts,
                        nodeMap = nodeMap,
                        visitedIds = visitedIds,
                        baseTag = baseTag,
                        detourTag = detourTag
                    )
                } else {
                    val result = mutableListOf<Map<String, Any>>()
                    // 流量路径 hops[0] -> ... -> hops.last()；sing-box 使用 detour 指向前一跳，出口节点 tag 为 baseTag
                    val reversed = hops.asReversed()
                    reversed.forEachIndexed { revIdx, hop ->
                        val hopTag = if (revIdx == 0) baseTag else "chain-$baseTag-$revIdx"
                        val nextHopTag = if (revIdx < reversed.lastIndex) {
                            "chain-$baseTag-${revIdx + 1}"
                        } else {
                            detourTag
                        }
                        result += buildOutboundsForTarget(
                            target = hop,
                            settings = settings,
                            resolvedHosts = resolvedHosts,
                            nodeMap = nodeMap,
                            visitedIds = visitedIds,
                            baseTag = hopTag,
                            detourTag = nextHopTag
                        )
                    }
                    result
                }
            }
            else -> listOf(outbound(target, settings, resolvedHosts, tag = baseTag, detourTag = detourTag))
        }
    }

    private fun appendCustomRules(
        rules: MutableList<Map<String, Any>>,
        rawText: String,
        action: String,
        outbound: String? = null,
        ensureRuleSet: (tag: String, fileName: String) -> Unit
    ) {
        if (rawText.isBlank()) return
        val tokens = rawText.lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .flatMap { it.split(',') }
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
        if (tokens.isEmpty()) return

        val domains = linkedSetOf<String>()
        val domainSuffixes = linkedSetOf<String>()
        val domainKeywords = linkedSetOf<String>()
        val ipCidrs = linkedSetOf<String>()
        val ruleSets = linkedSetOf<String>()
        var matchPrivateIp = false

        for (token in tokens) {
            val lower = token.lowercase(Locale.ROOT)
            when {
                lower.startsWith("full:") -> {
                    val value = lower.substring(5).trim().trimEnd('.')
                    if (isValidDomainRuleToken(value)) domains += value
                }
                lower.startsWith("domain:") -> {
                    val value = lower.substring(7).trim().trimStart('.').trimEnd('.')
                    if (isValidDomainRuleToken(value)) domainSuffixes += value
                }
                lower.startsWith("keyword:") -> {
                    val value = token.substring(8).trim()
                    if (value.isNotEmpty()) domainKeywords += value
                }
                lower == "geosite:cn" -> {
                    ensureRuleSet("geosite-cn", "geosite-cn.srs")
                    ruleSets += "geosite-cn"
                }
                lower == "geoip:cn" -> {
                    ensureRuleSet("geoip-cn", "geoip-cn.srs")
                    ruleSets += "geoip-cn"
                }
                lower == "geosite:category-ads-all" -> {
                    ensureRuleSet("ads", "geosite-category-ads-all.srs")
                    ruleSets += "ads"
                }
                lower == "geoip:private" -> {
                    matchPrivateIp = true
                }
                lower.startsWith("geosite:") || lower.startsWith("geoip:") ||
                    lower.startsWith("regexp:") || lower.startsWith("ext:") -> {
                    // 跳过 sing-box 未内置的 Xray 专有前缀，避免产出非法字段或找不到 rule_set
                    continue
                }
                isValidIpOrCidr(token) -> {
                    ipCidrs += token.removePrefix("[").removeSuffix("]")
                }
                else -> {
                    val value = lower.trimStart('.').trimEnd('.')
                    if (isValidDomainRuleToken(value)) {
                        domainSuffixes += value
                    }
                }
            }
        }

        fun emitRule(key: String, value: Any) {
            val rule = linkedMapOf<String, Any>(key to value, "action" to action)
            if (!outbound.isNullOrBlank()) rule["outbound"] = outbound
            rules += rule
        }

        if (domains.isNotEmpty()) emitRule("domain", domains.toList())
        if (domainSuffixes.isNotEmpty()) emitRule("domain_suffix", domainSuffixes.toList())
        if (domainKeywords.isNotEmpty()) emitRule("domain_keyword", domainKeywords.toList())
        if (ipCidrs.isNotEmpty()) emitRule("ip_cidr", ipCidrs.toList())
        if (ruleSets.isNotEmpty()) emitRule("rule_set", ruleSets.toList())
        if (matchPrivateIp) emitRule("ip_is_private", true)
    }

    private fun isValidDomainRuleToken(value: String): Boolean =
        value.isNotEmpty() && !value.contains(':') && !value.contains('/') && !value.any(Char::isWhitespace)

    private fun isValidIpOrCidr(token: String): Boolean {
        val slashCount = token.count { it == '/' }
        if (slashCount == 0) return isStrictIpLiteral(token)
        if (slashCount > 1) return false
        val slashIdx = token.indexOf('/')
        val ipPart = token.substring(0, slashIdx).trim()
        val prefixPart = token.substring(slashIdx + 1).trim()
        if (!isStrictIpLiteral(ipPart)) return false
        val prefix = prefixPart.toIntOrNull() ?: return false
        return if (ipPart.contains(':')) prefix in 0..128 else prefix in 0..32
    }

    private fun isStrictIpLiteral(host: String): Boolean {
        val clean = host.trim().removePrefix("[").removeSuffix("]")
        if (clean.isEmpty()) return false
        if (!clean.contains(':')) {
            return FormatUtils.isIpLiteral(clean)
        }
        return isValidIpv6Literal(clean)
    }

    private fun isValidIpv6Literal(text: String): Boolean {
        if (text.contains(":::")) return false
        val doubleColonIdx = text.indexOf("::")
        if (doubleColonIdx >= 0 && text.indexOf("::", doubleColonIdx + 2) >= 0) return false
        val hextetRegex = Regex("^[0-9a-fA-F]{1,4}$")
        val ipv4Regex = Regex("""^(\d{1,3}\.){3}\d{1,3}$""")
        return if (doubleColonIdx >= 0) {
            val left = text.substring(0, doubleColonIdx)
            val right = text.substring(doubleColonIdx + 2)
            if (left.startsWith(':') || right.endsWith(':')) return false
            val leftParts = if (left.isEmpty()) emptyList() else left.split(':')
            val rightParts = if (right.isEmpty()) emptyList() else right.split(':')
            if (leftParts.any { !hextetRegex.matches(it) }) return false
            var rightGroups = 0
            for (i in rightParts.indices) {
                val part = rightParts[i]
                if (part.contains('.')) {
                    if (i != rightParts.lastIndex || !ipv4Regex.matches(part) || !FormatUtils.isIpLiteral(part)) return false
                    rightGroups += 2
                } else {
                    if (!hextetRegex.matches(part)) return false
                    rightGroups++
                }
            }
            leftParts.size + rightGroups <= 7
        } else {
            if (text.startsWith(':') || text.endsWith(':')) return false
            val parts = text.split(':')
            var totalGroups = 0
            for (i in parts.indices) {
                val part = parts[i]
                if (part.contains('.')) {
                    if (i != parts.lastIndex || !ipv4Regex.matches(part) || !FormatUtils.isIpLiteral(part)) return false
                    totalGroups += 2
                } else {
                    if (!hextetRegex.matches(part)) return false
                    totalGroups++
                }
            }
            totalGroups == 8
        }
    }

    private fun dnsServer(tag: String, rawAddress: String, detour: String): Map<String, Any> {
        val raw = rawAddress.trim().ifBlank { if (detour == "direct") "223.5.5.5" else "1.1.1.1" }
        val uri = if (raw.contains("://")) URI(raw) else null
        val type = when (uri?.scheme?.lowercase()) {
            null -> "udp"
            "tls" -> "tls"
            "https" -> "https"
            else -> error("sing-box 不支持此 DNS 地址：$raw")
        }
        val server = uri?.host ?: raw
        require(server.isNotBlank()) { "DNS 服务器地址不能为空" }
        val result = linkedMapOf<String, Any>("tag" to tag, "type" to type, "server" to server)
        // sing-box 1.14 启动时禁止 DNS Transport 显式 detour 到空配置 direct outbound；省略 detour 即直连物理网。
        if (detour != "direct") result["detour"] = detour
        if (!isStrictIpLiteral(server)) result["domain_resolver"] = "bootstrap-dns"
        if (uri != null) {
            if (uri.port > 0) result["server_port"] = uri.port
            if (type == "https") result["path"] = uri.rawPath?.ifBlank { "/dns-query" } ?: "/dns-query"
        }
        return result
    }

    private fun outbound(
        node: ServerNode,
        settings: AppSettings,
        resolvedHosts: Map<String, List<String>>,
        tag: String = "proxy",
        detourTag: String? = null
    ): Map<String, Any> {
        require(node.port in 1..65535 && node.server.isNotBlank()) { "节点地址或端口无效" }
        val type = when (node.protocol) {
            ProtocolType.VLESS -> "vless"
            ProtocolType.VMESS -> "vmess"
            ProtocolType.TROJAN -> "trojan"
            ProtocolType.SHADOWSOCKS -> "shadowsocks"
            ProtocolType.HYSTERIA2 -> "hysteria2"
            ProtocolType.SOCKS -> "socks"
            ProtocolType.HTTP -> "http"
            else -> error("sing-box 暂不支持此节点类型：${node.protocol.displayName}；请切回 Xray 内核")
        }
        val result = linkedMapOf<String, Any>(
            "type" to type,
            "tag" to tag,
            "server" to (resolvedHosts[node.server]?.firstOrNull() ?: node.server),
            "server_port" to node.port
        )
        if (!detourTag.isNullOrBlank()) result["detour"] = detourTag
        if (settings.tcpFastOpen) result["tcp_fast_open"] = true
        when (node.protocol) {
            ProtocolType.VLESS -> {
                result["uuid"] = node.passwordOrUuid
                if (node.flow.isNotBlank()) result["flow"] = node.flow
            }
            ProtocolType.VMESS -> {
                result["uuid"] = node.passwordOrUuid
                result["security"] = node.encryption.takeUnless { it.isBlank() || it == "none" } ?: "auto"
                if (node.alterId > 0) result["alter_id"] = node.alterId
            }
            ProtocolType.TROJAN, ProtocolType.HYSTERIA2 -> result["password"] = node.passwordOrUuid
            ProtocolType.SHADOWSOCKS -> {
                result["method"] = node.method.ifBlank { "aes-128-gcm" }
                result["password"] = node.passwordOrUuid
            }
            ProtocolType.SOCKS, ProtocolType.HTTP -> {
                if (node.username.isNotBlank()) result["username"] = node.username
                if (node.passwordOrUuid.isNotBlank()) result["password"] = node.passwordOrUuid
            }
            ProtocolType.CUSTOM_JSON, ProtocolType.PROXY_CHAIN, ProtocolType.POLICY_GROUP -> Unit
        }
        if (node.protocol == ProtocolType.HYSTERIA2) {
            if (node.hy2UpMbps > 0) result["up_mbps"] = node.hy2UpMbps
            if (node.hy2DownMbps > 0) result["down_mbps"] = node.hy2DownMbps
            if (node.hy2ObfsType.isNotBlank()) {
                result["obfs"] = mapOf("type" to node.hy2ObfsType, "password" to node.hy2ObfsPassword)
            }
            if (node.hy2PortHopping.isNotBlank()) result["server_ports"] = listOf(node.hy2PortHopping)
        }
        if (node.protocol in listOf(ProtocolType.VLESS, ProtocolType.VMESS, ProtocolType.TROJAN, ProtocolType.HYSTERIA2, ProtocolType.HTTP)) {
            val tls = tls(node, settings)
            if (tls != null) result["tls"] = tls
        }
        if (node.protocol in listOf(ProtocolType.VLESS, ProtocolType.VMESS, ProtocolType.TROJAN)) {
            val transport = transport(node)
            if (transport != null) result["transport"] = transport
            if (settings.enableMux && !node.flow.contains("vision", ignoreCase = true)) {
                result["multiplex"] = mapOf("enabled" to true, "protocol" to "h2mux", "max_streams" to settings.muxConcurrency)
            }
        }
        return result
    }

    private fun tls(node: ServerNode, settings: AppSettings): Map<String, Any>? {
        if (node.security == SecurityMode.NONE && node.protocol != ProtocolType.HYSTERIA2) return null
        require(node.pinSha256.isBlank()) {
            "节点「${node.name}」启用了 SHA-256 证书指纹锁定 (pinSha256)，sing-box 暂不兼容此 hex 格式，请使用 Xray 内核以防止静默绕过"
        }
        val tls = linkedMapOf<String, Any>("enabled" to true)
        val serverName = node.sni.ifBlank { node.server }
        if (serverName.isNotBlank()) tls["server_name"] = serverName
        if (node.allowInsecure) tls["insecure"] = true
        if (node.alpn.isNotBlank()) tls["alpn"] = node.alpn.split(',').map(String::trim).filter(String::isNotEmpty)
        if (node.fingerprint.isNotBlank()) tls["utls"] = mapOf("enabled" to true, "fingerprint" to node.fingerprint)
        if (node.security == SecurityMode.REALITY) {
            require(node.realityPublicKey.isNotBlank()) { "REALITY 公钥缺失" }
            tls["reality"] = mapOf("enabled" to true, "public_key" to node.realityPublicKey, "short_id" to node.realityShortId)
        }
        if (settings.enableFragment) tls["fragment"] = true
        return tls
    }

    private fun transport(node: ServerNode): Map<String, Any>? = when (node.network) {
        TransportNetwork.TCP, TransportNetwork.RAW -> null
        TransportNetwork.WS -> buildMap {
            put("type", "ws")
            put("path", node.path.ifBlank { "/" })
            if (node.host.isNotBlank()) put("headers", mapOf("Host" to node.host))
        }
        TransportNetwork.GRPC -> mapOf("type" to "grpc", "service_name" to node.grpcServiceName)
        TransportNetwork.HTTPUPGRADE -> buildMap {
            put("type", "httpupgrade")
            put("path", node.path.ifBlank { "/" })
            if (node.host.isNotBlank()) put("host", node.host)
        }
        TransportNetwork.QUIC -> mapOf("type" to "quic")
        else -> error("sing-box 暂不支持 ${node.network.value} 传输；请切回 Xray 内核")
    }
}
