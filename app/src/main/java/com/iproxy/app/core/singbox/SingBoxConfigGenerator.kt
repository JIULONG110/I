package com.iproxy.app.core.singbox

import com.google.gson.Gson
import com.iproxy.app.core.util.AiShieldPolicy
import com.iproxy.app.core.util.DnsLeakCheck
import com.iproxy.app.core.util.FormatUtils
import com.iproxy.app.data.model.AppSettings
import com.iproxy.app.data.model.ProtocolType
import com.iproxy.app.data.model.RoutingMode
import com.iproxy.app.data.model.SecurityMode
import com.iproxy.app.data.model.ServerNode
import com.iproxy.app.data.model.TransportNetwork
import java.io.File
import java.net.URI

/** 将应用节点模型转换为 sing-box 1.14 配置。无法无损转换的节点明确报错。 */
internal object SingBoxConfigGenerator {
    private val gson = Gson()

    fun generate(
        node: ServerNode,
        settings: AppSettings,
        resolvedHosts: Map<String, List<String>> = emptyMap(),
        ruleDir: File? = null
    ): String {
        require(!settings.enableFakeDns) { "sing-box 模式尚未支持 FakeDNS；请关闭 FakeDNS 或切回 Xray" }
        require(!(settings.aiShieldEnabled && settings.aiDedicatedNodeId.isNotBlank())) {
            "sing-box 模式暂不支持独立 AI 固定出口；请清空 AI 专属节点或切回 Xray 内核"
        }
        require(settings.customDirectRules.isBlank() && settings.customProxyRules.isBlank() && settings.customBlockRules.isBlank()) {
            "sing-box 模式尚未支持自定义分流规则；请清空规则或切回 Xray"
        }
        val inboundAddress = if (settings.allowLanShare) "0.0.0.0" else "127.0.0.1"
        val inbounds = listOf(
            mapOf("type" to "mixed", "tag" to "mixed-in", "listen" to inboundAddress, "listen_port" to settings.socksPort, "tcp_fast_open" to settings.tcpFastOpen),
            mapOf("type" to "http", "tag" to "http-in", "listen" to inboundAddress, "listen_port" to settings.httpPort, "tcp_fast_open" to settings.tcpFastOpen),
            mapOf("type" to "socks", "tag" to "dns-probe-in", "listen" to "127.0.0.1",
                "listen_port" to DnsLeakCheck.probeSocksPort(settings))
        )
        val proxy = outbound(node, settings, resolvedHosts)
        val rules = mutableListOf<Map<String, Any>>()
        val ruleSets = mutableListOf<Map<String, Any>>()

        if (settings.routingMode != RoutingMode.DIRECT) {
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
            if (settings.aiShieldEnabled && settings.aiHardFailClosed && settings.aiCircuitTripped) {
                rules += mapOf(
                    "domain_suffix" to AiShieldPolicy.aiDomains(settings.aiIncludeGoogleAuthDomains),
                    "action" to "reject"
                )
            }
            if (!settings.enableIpv6) {
                rules += mapOf("ip_cidr" to listOf("::/0"), "action" to "reject")
            }
            rules += mapOf("ip_is_private" to true, "action" to "route", "outbound" to "direct")
            if (settings.blockAds || settings.routingMode == RoutingMode.RULE_BYPASS_CN) {
                val dir = requireNotNull(ruleDir) { "sing-box 规则数据库尚未安装" }
                fun addRuleSet(tag: String, fileName: String) {
                    val path = File(dir, fileName)
                    require(path.isFile && path.length() > 100) { "sing-box 规则数据库缺失：$fileName" }
                    ruleSets += mapOf("tag" to tag, "type" to "local", "format" to "binary", "path" to path.absolutePath)
                }
                if (settings.blockAds) {
                    addRuleSet("ads", "geosite-category-ads-all.srs")
                    rules += mapOf("rule_set" to listOf("ads"), "action" to "reject")
                }
                if (settings.routingMode == RoutingMode.RULE_BYPASS_CN) {
                    addRuleSet("geosite-cn", "geosite-cn.srs")
                    addRuleSet("geoip-cn", "geoip-cn.srs")
                    rules += mapOf("rule_set" to listOf("geosite-cn", "geoip-cn"), "action" to "route", "outbound" to "direct")
                }
            }
        }

        val route = linkedMapOf<String, Any>(
            "auto_detect_interface" to true,
            "rules" to rules,
            "final" to if (settings.routingMode == RoutingMode.DIRECT) "direct" else "proxy"
        )
        if (ruleSets.isNotEmpty()) route["rule_set"] = ruleSets
        if (rules.none { it["action"] == "sniff" }) rules.add(0, mapOf("action" to "sniff"))
        rules.add(1, mapOf("protocol" to "dns", "action" to "hijack-dns"))
        // 权威 DNS 探测要作为普通 TCP 流量走完整代理链，不能被 DNS 劫持规则吞掉 TXT 回答。
        rules.add(1, mapOf("inbound" to listOf("dns-probe-in"), "action" to "route",
            "outbound" to if (settings.routingMode == RoutingMode.DIRECT) "direct" else "proxy"))
        route["default_domain_resolver"] = "bootstrap-dns"
        val bootstrapIp = settings.directDns.trim().takeIf(FormatUtils::isIpLiteral) ?: "223.5.5.5"
        val dns = linkedMapOf<String, Any>(
            "servers" to listOf(
                mapOf("tag" to "bootstrap-dns", "type" to "udp", "server" to bootstrapIp),
                dnsServer("remote-dns", settings.remoteDns, "proxy"),
                dnsServer("direct-dns", settings.directDns, "direct")
            ),
            "final" to if (settings.routingMode == RoutingMode.DIRECT) "direct-dns" else "remote-dns",
            "strategy" to if (settings.enableIpv6) "prefer_ipv4" else "ipv4_only"
        )
        if (settings.routingMode == RoutingMode.RULE_BYPASS_CN) {
            dns["rules"] = listOf(mapOf("rule_set" to listOf("geosite-cn"), "server" to "direct-dns"))
        }
        return gson.toJson(
            mapOf(
                "log" to mapOf("level" to "warn"),
                "dns" to dns,
                "inbounds" to inbounds,
                "outbounds" to listOf(proxy, mapOf("type" to "direct", "tag" to "direct")),
                "route" to route
            )
        )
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
        // sing-box 1.14 rejects an explicit detour to an empty direct outbound at service start.
        // With no detour, the DNS transport uses the physical network directly.
        if (detour != "direct") result["detour"] = detour
        if (!FormatUtils.isIpLiteral(server)) result["domain_resolver"] = "bootstrap-dns"
        if (uri != null) {
            if (uri.port > 0) result["server_port"] = uri.port
            if (type == "https") result["path"] = uri.rawPath?.ifBlank { "/dns-query" } ?: "/dns-query"
        }
        return result
    }

    private fun outbound(node: ServerNode, settings: AppSettings, resolvedHosts: Map<String, List<String>>): Map<String, Any> {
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
            "tag" to "proxy",
            "server" to (resolvedHosts[node.server]?.firstOrNull() ?: node.server),
            "server_port" to node.port
        )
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
                result["method"] = node.method
                result["password"] = node.passwordOrUuid
            }
            ProtocolType.SOCKS, ProtocolType.HTTP -> {
                if (node.username.isNotBlank()) result["username"] = node.username
                if (node.passwordOrUuid.isNotBlank()) result["password"] = node.passwordOrUuid
            }
            else -> Unit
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
