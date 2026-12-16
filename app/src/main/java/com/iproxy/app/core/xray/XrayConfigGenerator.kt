package com.iproxy.app.core.xray

import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.iproxy.app.core.util.AiShieldPolicy
import com.iproxy.app.core.util.DnsLeakCheck
import com.iproxy.app.data.model.AppSettings
import com.iproxy.app.data.model.PolicyStrategy
import com.iproxy.app.data.model.ProtocolType
import com.iproxy.app.data.model.RoutingMode
import com.iproxy.app.data.model.SecurityMode
import com.iproxy.app.data.model.ServerNode
import com.iproxy.app.data.model.TransportNetwork
import java.util.Base64

/**
 * Xray-core JSON 运行时配置生成器
 *
 * 严格兼容 AndroidLibXrayLite v26.11.26 (Xray-core v26.x) 规范：
 * 支持 VLESS / VMess / Trojan / Shadowsocks / Hysteria2 / WireGuard / MASQUE / SOCKS / HTTP /
 * 策略组 (PolicyGroup) / 链式代理 (ProxyChain) / 自定义出站 (CustomOutbound) / 自定义配置 (CustomJson)
 */
object XrayConfigGenerator {

    private val gson = GsonBuilder().setPrettyPrinting().create()
    private const val PROXY_BALANCER_TAG = "proxy-balancer"
    private val LOOPBACK_LISTEN_HOSTS = setOf("127.0.0.1", "::1", "localhost")

    /**
     * DNS 探测专用 SOCKS 入站端口：主 SOCKS 端口 +2（默认 10810），
     * 若撞上 httpPort 再往后挪。
     *
     * 探测必须走这个入站，不能走主 socks 入站：主 socks 入站的 53 端口流量
     * 会被路由规则截到 DNS 模块（dns-out），而 Xray 的 DNS 出站只接管
     * A/AAAA、其余类型（包括 whoami 用的 TXT）一律回空包，于是 DNS
     * 永远“未测出”。socks-dns 入站不在那条规则的 inboundTag 里，
     * 53 端口流量按普通规则走代理出站，能真正问到 ns3。
     */
    fun dnsProbeSocksPort(settings: AppSettings): Int = DnsLeakCheck.probeSocksPort(settings)

    /**
     * AI 专属出口探测专用 SOCKS 入站端口：从 `socksPort + 3` 开始顺延，
     * 避开 `socksPort`、`httpPort` 与 `dnsProbeSocksPort(settings)`，限制在 1024..65535。
     */
    fun aiProbeSocksPort(settings: AppSettings): Int {
        val dnsPort = dnsProbeSocksPort(settings)
        val candidate = settings.socksPort + 3
        var port = if (candidate in 1024..65535) candidate else 1024
        repeat(65535 - 1024 + 1) {
            if (port != settings.socksPort && port != settings.httpPort && port != dnsPort) {
                return port
            }
            port = if (port >= 65535) 1024 else port + 1
        }
        return 10811
    }

    /** TCP 系代理协议：TCP Fast Open 只对这类出站的 TCP 拨号生效。 */
    private val TCP_STREAM_PROTOCOLS = setOf(
        ProtocolType.VLESS,
        ProtocolType.VMESS,
        ProtocolType.TROJAN,
        ProtocolType.SHADOWSOCKS,
        ProtocolType.HTTP
    )

    private data class BuiltProxyPlan(
        val outbounds: List<JsonObject>,
        val hasAiOutbound: Boolean = false,
        val balancerTag: String? = null,
        val balancers: JsonArray = JsonArray(),
        val observatory: JsonObject? = null,
        val burstObservatory: JsonObject? = null
    )

    /**
     * 生成完整运行时 Xray JSON 配置字符串
     */
    fun generateConfig(
        node: ServerNode,
        settings: AppSettings,
        resolvedHosts: Map<String, List<String>> = emptyMap(),
        allNodes: List<ServerNode> = emptyList()
    ): String {
        if (node.protocol == ProtocolType.CUSTOM_JSON && node.customRawJson.isNotBlank()) {
            val customRoot = runCatching {
                JsonParser.parseString(node.customRawJson).asJsonObject
            }.getOrNull()
            if (customRoot != null) {
                return patchCustomConfig(customRoot, settings, resolvedHosts)
            }
        }

        val plan = buildProxyPlan(node, settings, resolvedHosts, allNodes)
        val root = JsonObject()

        // 1. 日志配置
        root.add("log", JsonObject().apply {
            addProperty("loglevel", "warning")
        })

        // 2. 流量统计与策略配置（驱动主页实时网速与流量面板）
        root.add("stats", JsonObject())
        root.add("policy", buildStatsPolicy())

        // 3. 入站监听（本地 SOCKS5 供 hev-socks5-tunnel 使用 + 本地 HTTP 代理）
        root.add("inbounds", buildInbounds(settings, hasAiOutbound = plan.hasAiOutbound))

        // 4. 出站节点（proxy / proxy-* + chain-* + direct + block + dns-out）
        val outbounds = JsonArray()
        plan.outbounds.forEach { outbounds.add(it) }
        outbounds.add(buildDirectOutbound(settings))
        outbounds.add(buildBlockOutbound())
        outbounds.add(buildDnsOutbound())
        root.add("outbounds", outbounds)

        // 5. Observatory 探测（仅策略组需要）
        plan.observatory?.let { root.add("observatory", it) }
        plan.burstObservatory?.let { root.add("burstObservatory", it) }

        // 6. DNS 与可选 FakeDNS
        root.add("dns", buildDns(settings, resolvedHosts, hasAiOutbound = plan.hasAiOutbound))
        if (settings.enableFakeDns) {
            root.add("fakedns", JsonArray().apply {
                add(JsonObject().apply {
                    addProperty("ipPool", "198.18.0.0/15")
                    addProperty("poolSize", 65535)
                })
            })
        }

        // 7. 路由分流与均衡器规则
        root.add("routing", buildRouting(settings, plan))

        return gson.toJson(root)
    }

    /**
     * 生成专用于单节点 / 策略组 / 链式代理真连接测速的最小 Xray 配置
     */
    fun generateSpeedTestConfig(
        node: ServerNode,
        settings: AppSettings,
        allNodes: List<ServerNode> = emptyList()
    ): String {
        if (node.protocol == ProtocolType.CUSTOM_JSON && node.customRawJson.isNotBlank()) {
            val customRoot = runCatching {
                JsonParser.parseString(node.customRawJson).asJsonObject
            }.getOrNull()
            if (customRoot != null && customRoot.has("outbounds")) {
                // 测速专用配置移除自定义入站监听与统计节点，避免暴露 0.0.0.0 端口或与主代理端口冲突
                val sanitized = customRoot.deepCopy()
                sanitized.remove("inbounds")
                sanitized.remove("fakedns")
                sanitized.remove("stats")
                sanitized.add("log", JsonObject().apply { addProperty("loglevel", "none") })
                return sanitized.toString()
            }
        }
        val plan = buildProxyPlan(node, settings, emptyMap(), allNodes)
        val root = JsonObject()
        root.add("log", JsonObject().apply { addProperty("loglevel", "none") })
        root.add("outbounds", JsonArray().apply {
            plan.outbounds.forEach { add(it) }
            add(buildDirectOutbound(settings))
        })
        plan.observatory?.let { root.add("observatory", it) }
        plan.burstObservatory?.let { root.add("burstObservatory", it) }
        if (plan.balancerTag != null) {
            root.add("routing", JsonObject().apply {
                addProperty("domainStrategy", "AsIs")
                add("balancers", plan.balancers)
                add("rules", JsonArray().apply {
                    add(JsonObject().apply {
                        addProperty("type", "field")
                        addProperty("network", "tcp,udp")
                        addProperty("balancerTag", plan.balancerTag)
                    })
                })
            })
        }
        return root.toString()
    }

    /**
     * 生成独立隔离的本地 SOCKS5 (127.0.0.1, noauth) 运行配置（无 TUN、无日志输出），
     * 用于单节点带宽测速等独立代理通道场景。
     */
    fun generateStandaloneSocksConfig(
        node: ServerNode,
        settings: AppSettings,
        allNodes: List<ServerNode> = emptyList(),
        socksPort: Int
    ): String {
        require(socksPort in 1..65535) { "socksPort 必须在 1..65535 之间: $socksPort" }

        val socksInbound = JsonObject().apply {
            addProperty("tag", "socks")
            addProperty("listen", "127.0.0.1")
            addProperty("port", socksPort)
            addProperty("protocol", "socks")
            add("settings", JsonObject().apply {
                addProperty("auth", "noauth")
                addProperty("udp", true)
                addProperty("userLevel", 8)
            })
        }

        if (node.protocol == ProtocolType.CUSTOM_JSON && node.customRawJson.isNotBlank()) {
            val customRoot = runCatching {
                JsonParser.parseString(node.customRawJson).asJsonObject
            }.getOrNull()
            if (customRoot != null) {
                if (!customRoot.has("outbounds") && customRoot.has("protocol")) {
                    val clonedOutbound = customRoot.deepCopy().apply { addProperty("tag", "proxy") }
                    return buildStandaloneSocksConfigFromPlan(
                        plan = BuiltProxyPlan(listOf(clonedOutbound)),
                        settings = settings,
                        socksInbound = socksInbound
                    )
                }
                if (customRoot.has("outbounds") && customRoot.get("outbounds").isJsonArray) {
                    val sanitized = customRoot.deepCopy()
                    sanitized.remove("fakedns")
                    sanitized.remove("stats")
                    sanitized.remove("policy")
                    sanitized.add("log", JsonObject().apply { addProperty("loglevel", "none") })
                    sanitized.add("inbounds", JsonArray().apply { add(socksInbound) })

                    val outbounds = sanitized.getAsJsonArray("outbounds")
                    val existingTags = outbounds.mapNotNull { elem ->
                        elem.takeIf { it.isJsonObject }?.asJsonObject?.get("tag")
                            ?.takeIf { it.isJsonPrimitive }?.asString
                    }.toSet()
                    if ("direct" !in existingTags) outbounds.add(buildDirectOutbound(settings))
                    if ("block" !in existingTags) outbounds.add(buildBlockOutbound())

                    val routing = sanitized.get("routing")?.takeIf { it.isJsonObject }?.asJsonObject
                    val rules = routing?.get("rules")?.takeIf { it.isJsonArray }?.asJsonArray
                    if (rules != null) {
                        val filtered = JsonArray()
                        rules.forEach { rule ->
                            val outTag = rule.takeIf { it.isJsonObject }?.asJsonObject
                                ?.get("outboundTag")?.takeIf { it.isJsonPrimitive }?.asString
                            if (outTag != "dns-out") {
                                filtered.add(rule)
                            }
                        }
                        routing.add("rules", filtered)
                    }
                    return sanitized.toString()
                }
            }
        }

        val plan = buildProxyPlan(node, settings, emptyMap(), allNodes)
        return buildStandaloneSocksConfigFromPlan(plan, settings, socksInbound)
    }

    private fun buildStandaloneSocksConfigFromPlan(
        plan: BuiltProxyPlan,
        settings: AppSettings,
        socksInbound: JsonObject
    ): String {
        val root = JsonObject()
        root.add("log", JsonObject().apply { addProperty("loglevel", "none") })
        root.add("inbounds", JsonArray().apply { add(socksInbound) })
        root.add("outbounds", JsonArray().apply {
            plan.outbounds.forEach { add(it) }
            add(buildDirectOutbound(settings))
            add(buildBlockOutbound())
        })
        plan.observatory?.let { root.add("observatory", it) }
        plan.burstObservatory?.let { root.add("burstObservatory", it) }
        root.add("routing", JsonObject().apply {
            addProperty("domainStrategy", "AsIs")
            if (plan.balancers.size() > 0) {
                add("balancers", plan.balancers)
            }
            add("rules", JsonArray().apply {
                add(JsonObject().apply {
                    addProperty("type", "field")
                    addProperty("network", "tcp,udp")
                    assignProxyTarget(this, plan.balancerTag)
                })
            })
        })
        return root.toString()
    }

    /**
     * 收集当前节点及其组合子节点（以及 AI 防封护盾专属出口节点）所需预解析的全部非 IP 服务器域名
     */
    fun collectTargetHosts(
        node: ServerNode,
        allNodes: List<ServerNode> = emptyList(),
        settings: AppSettings? = null
    ): List<String> {
        val nodeMap = allNodes.associateBy { it.id }
        val result = linkedSetOf<String>()
        val visitedIds = linkedSetOf<String>()
        collectTargetHostsRecursive(node, nodeMap, allNodes, visitedIds, result)
        if (settings != null && settings.aiShieldEnabled && settings.aiDedicatedNodeId.isNotBlank()) {
            val aiNode = nodeMap[settings.aiDedicatedNodeId.trim()]
            if (aiNode != null && AiShieldPolicy.isEligibleDedicatedNode(aiNode)) {
                collectTargetHostsRecursive(aiNode, nodeMap, allNodes, visitedIds, result)
            }
        }
        return result.toList()
    }

    private fun collectTargetHostsRecursive(
        node: ServerNode,
        nodeMap: Map<String, ServerNode>,
        allNodes: List<ServerNode>,
        visitedIds: MutableSet<String>,
        outHosts: MutableSet<String>
    ) {
        if (!visitedIds.add(node.id)) return
        when (node.protocol) {
            ProtocolType.POLICY_GROUP -> {
                resolvePolicyGroupMembers(node, nodeMap, allNodes, visitedIds).forEach { child ->
                    collectTargetHostsRecursive(child, nodeMap, allNodes, visitedIds, outHosts)
                }
            }
            ProtocolType.PROXY_CHAIN -> {
                resolveProxyChainHops(node, nodeMap, visitedIds).forEach { hop ->
                    collectTargetHostsRecursive(hop, nodeMap, allNodes, visitedIds, outHosts)
                }
            }
            ProtocolType.CUSTOM_JSON, ProtocolType.CUSTOM_OUTBOUND -> {
                collectHostsFromCustomJson(node.customRawJson, outHosts)
            }
            else -> {
                val host = node.server.trim()
                if (host.isNotEmpty()) outHosts.add(host)
            }
        }
    }

    private fun collectHostsFromCustomJson(rawJson: String, outHosts: MutableSet<String>) {
        if (rawJson.isBlank()) return
        val sanitized = rawJson.replace("{{tag}}", "proxy").replace("{{detour}}", "direct")
        val elem = runCatching { JsonParser.parseString(sanitized) }.getOrNull() ?: return
        val outboundObjs = mutableListOf<JsonObject>()
        when {
            elem.isJsonArray -> elem.asJsonArray.forEach { if (it.isJsonObject) outboundObjs.add(it.asJsonObject) }
            elem.isJsonObject -> {
                val obj = elem.asJsonObject
                if (obj.has("outbounds") && obj.get("outbounds").isJsonArray) {
                    obj.getAsJsonArray("outbounds").forEach { if (it.isJsonObject) outboundObjs.add(it.asJsonObject) }
                } else {
                    outboundObjs.add(obj)
                }
            }
        }
        outboundObjs.forEach { outObj ->
            val settingsObj = outObj.getAsJsonObject("settings") ?: return@forEach
            listOfNotNull(settingsObj.get("address")?.takeIf { it.isJsonPrimitive }?.asString)
                .forEach { addr -> if (addr.isNotBlank() && addr != "localhost") outHosts.add(addr.trim()) }
            settingsObj.getAsJsonArray("vnext")?.forEach { item ->
                val addr = item.takeIf { it.isJsonObject }?.asJsonObject?.get("address")?.takeIf { it.isJsonPrimitive }?.asString
                if (!addr.isNullOrBlank() && addr != "localhost") outHosts.add(addr.trim())
            }
            settingsObj.getAsJsonArray("servers")?.forEach { item ->
                val addr = item.takeIf { it.isJsonObject }?.asJsonObject?.get("address")?.takeIf { it.isJsonPrimitive }?.asString
                if (!addr.isNullOrBlank() && addr != "localhost") outHosts.add(addr.trim())
            }
        }
    }

    private fun buildStatsPolicy(): JsonObject = JsonObject().apply {
        add("levels", JsonObject().apply {
            add("8", JsonObject().apply {
                addProperty("handshake", 4)
                addProperty("connIdle", 300)
                addProperty("uplinkOnly", 1)
                addProperty("downlinkOnly", 1)
            })
        })
        add("system", JsonObject().apply {
            addProperty("statsOutboundUplink", true)
            addProperty("statsOutboundDownlink", true)
        })
    }

    private fun patchCustomConfig(
        customRoot: JsonObject,
        settings: AppSettings,
        resolvedHosts: Map<String, List<String>> = emptyMap()
    ): String {
        val clonedRoot = customRoot.deepCopy()
        // 剥离第三方自定义配置可能携带的控制面 / 遥测端口，仅由宿主策略统一管理
        clonedRoot.remove("api")
        clonedRoot.remove("metrics")
        clonedRoot.remove("policy")
        // 若是单个 outbound 对象而非完整配置，自动包裹进完整模板
        if (!clonedRoot.has("outbounds") && clonedRoot.has("protocol")) {
            val cloned = clonedRoot.apply { addProperty("tag", "proxy") }
            val root = JsonObject()
            root.add("log", JsonObject().apply { addProperty("loglevel", "warning") })
            root.add("stats", JsonObject())
            root.add("policy", buildStatsPolicy())
            root.add("inbounds", buildInbounds(settings))
            root.add("outbounds", JsonArray().apply {
                add(cloned)
                add(buildDirectOutbound(settings))
                add(buildBlockOutbound())
                add(buildDnsOutbound())
            })
            root.add("dns", buildDns(settings, resolvedHosts))
            root.add("routing", buildRouting(settings, BuiltProxyPlan(listOf(cloned))))
            return gson.toJson(root)
        }

        val dnsProbePort = dnsProbeSocksPort(settings)
        val aiProbePort = aiProbeSocksPort(settings)
        val allowedInboundProtocols = setOf("socks", "http")
        val inbounds = JsonArray()
        val rawInbounds = clonedRoot.get("inbounds")?.takeIf { it.isJsonArray }?.asJsonArray
        if (rawInbounds != null) {
            rawInbounds.forEach { elem ->
                if (!elem.isJsonObject) return@forEach
                val inboundObj = elem.asJsonObject
                val proto = inboundObj.get("protocol")?.takeIf { it.isJsonPrimitive }?.asString?.lowercase().orEmpty()
                if (proto !in allowedInboundProtocols) return@forEach
                val port = inboundObj.get("port")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asInt ?: -1
                if (port == dnsProbePort || port == aiProbePort) return@forEach
                val tag = inboundObj.get("tag")?.takeIf { it.isJsonPrimitive }?.asString
                val rawListen = inboundObj.get("listen")?.takeIf { it.isJsonPrimitive }?.asString?.trim().orEmpty()
                if (tag == "socks-dns" || (!settings.allowLanShare && rawListen !in LOOPBACK_LISTEN_HOSTS)) {
                    inboundObj.addProperty("listen", "127.0.0.1")
                }
                inbounds.add(inboundObj)
            }
        }
        if (inbounds.size() == 0) {
            buildInbounds(settings).forEach { inbounds.add(it) }
        }
        clonedRoot.add("inbounds", inbounds)
        val hasDnsProbeInbound = inbounds.any {
            it.isJsonObject && it.asJsonObject.get("tag")?.asString == "socks-dns"
        }
        if (!hasDnsProbeInbound) {
            inbounds.add(buildDnsProbeInbound(settings))
        }

        if (resolvedHosts.isNotEmpty()) {
            val dnsObj = if (clonedRoot.has("dns") && clonedRoot.get("dns").isJsonObject) {
                clonedRoot.getAsJsonObject("dns")
            } else {
                JsonObject().also { clonedRoot.add("dns", it) }
            }
            val hostsObj = if (dnsObj.has("hosts") && dnsObj.get("hosts").isJsonObject) {
                dnsObj.getAsJsonObject("hosts")
            } else {
                JsonObject().also { dnsObj.add("hosts", it) }
            }
            resolvedHosts.forEach { (domain, ips) ->
                if (!hostsObj.has(domain)) {
                    if (ips.size == 1) {
                        hostsObj.addProperty(domain, ips.first())
                    } else if (ips.size > 1) {
                        hostsObj.add(domain, JsonArray().apply { ips.forEach { add(it) } })
                    }
                }
            }
        }
        if (!settings.enableIpv6 && settings.routingMode != RoutingMode.DIRECT &&
            clonedRoot.has("dns") && clonedRoot.get("dns").isJsonObject
        ) {
            clonedRoot.getAsJsonObject("dns").addProperty("queryStrategy", "UseIPv4")
        }

        val outboundsArr = clonedRoot.get("outbounds")?.takeIf { it.isJsonArray }?.asJsonArray
        val primaryProxyTag = outboundsArr
            ?.mapNotNull { it.takeIf { elem -> elem.isJsonObject }?.asJsonObject?.get("tag")?.asString }
            ?.firstOrNull { it == "proxy" }
            ?: outboundsArr
                ?.mapNotNull { it.takeIf { elem -> elem.isJsonObject }?.asJsonObject?.get("tag")?.asString }
                ?.firstOrNull { it.isNotBlank() && it != "direct" && it != "block" && it != "dns-out" }
            ?: "proxy"

        val existingBlackholeTag = outboundsArr
            ?.firstOrNull { elem ->
                elem.isJsonObject && (
                    elem.asJsonObject.get("protocol")?.asString == "blackhole" ||
                        elem.asJsonObject.get("tag")?.asString == "block"
                    )
            }?.asJsonObject?.get("tag")?.asString
        val blockTag = if (existingBlackholeTag != null) {
            existingBlackholeTag
        } else if (outboundsArr != null && !settings.enableIpv6 && settings.routingMode != RoutingMode.DIRECT) {
            outboundsArr.add(buildBlockOutbound())
            "block"
        } else {
            null
        }

        val routingObj = if (clonedRoot.has("routing") && clonedRoot.get("routing").isJsonObject) {
            clonedRoot.getAsJsonObject("routing")
        } else {
            JsonObject().apply { addProperty("domainStrategy", "IPIfNonMatch") }
                .also { clonedRoot.add("routing", it) }
        }
        val existingRules = if (routingObj.has("rules") && routingObj.get("rules").isJsonArray) {
            routingObj.getAsJsonArray("rules")
        } else {
            JsonArray().also { routingObj.add("rules", it) }
        }
        val hasDnsProbeRule = existingRules.any { rule ->
            rule.isJsonObject && rule.asJsonObject.getAsJsonArray("inboundTag")
                ?.any { tag -> tag.asString == "socks-dns" } == true
        }
        val hasIpv6BlockRule = existingRules.any { rule ->
            rule.isJsonObject && rule.asJsonObject.getAsJsonArray("ip")
                ?.any { ip -> ip.asString == "::/0" } == true
        }

        val updatedRules = JsonArray()
        if (!hasDnsProbeRule && settings.routingMode != RoutingMode.DIRECT) {
            updatedRules.add(JsonObject().apply {
                addProperty("type", "field")
                add("inboundTag", JsonArray().apply { add("socks-dns") })
                addProperty("outboundTag", primaryProxyTag)
            })
        }
        if (!settings.enableIpv6 && settings.routingMode != RoutingMode.DIRECT && !hasIpv6BlockRule && blockTag != null) {
            updatedRules.add(JsonObject().apply {
                addProperty("type", "field")
                add("ip", JsonArray().apply { add("::/0") })
                addProperty("outboundTag", blockTag)
            })
        }
        existingRules.forEach { updatedRules.add(it) }
        routingObj.add("rules", updatedRules)

        if (!clonedRoot.has("stats")) {
            clonedRoot.add("stats", JsonObject())
        }
        return gson.toJson(clonedRoot)
    }

    private fun buildProxyPlan(
        node: ServerNode,
        settings: AppSettings,
        resolvedHosts: Map<String, List<String>>,
        allNodes: List<ServerNode>
    ): BuiltProxyPlan {
        val nodeMap = allNodes.associateBy { it.id }
        val aiOutbounds = buildAiDedicatedOutbounds(settings, resolvedHosts, nodeMap)

        if (node.protocol == ProtocolType.POLICY_GROUP) {
            val members = resolvePolicyGroupMembers(node, nodeMap, allNodes, linkedSetOf(node.id))
            check(members.isNotEmpty()) { "策略组「${node.name}」未包含任何可用子节点，请先添加节点" }

            if (members.size == 1) {
                val singleOutbounds = buildOutboundsForTarget(
                    target = members.first(),
                    settings = settings,
                    resolvedHosts = resolvedHosts,
                    nodeMap = nodeMap,
                    visitedIds = linkedSetOf(node.id),
                    baseTag = "proxy",
                    dialerProxyTag = null
                ) + aiOutbounds
                return BuiltProxyPlan(
                    outbounds = singleOutbounds,
                    hasAiOutbound = aiOutbounds.isNotEmpty()
                )
            }

            val combinedOutbounds = mutableListOf<JsonObject>()
            val firstMemberTag = "proxy-1"
            members.forEachIndexed { index, child ->
                val childBaseTag = "proxy-${index + 1}"
                combinedOutbounds.addAll(
                    buildOutboundsForTarget(
                        target = child,
                        settings = settings,
                        resolvedHosts = resolvedHosts,
                        nodeMap = nodeMap,
                        visitedIds = linkedSetOf(node.id),
                        baseTag = childBaseTag,
                        dialerProxyTag = null
                    )
                )
            }

            val selectorPrefix = "proxy-"
            val probeUrl = settings.speedTestUrl.ifBlank { "https://www.gstatic.com/generate_204" }
            var observatory: JsonObject? = null
            var burstObservatory: JsonObject? = null

            when (node.policyStrategy) {
                PolicyStrategy.LEAST_PING -> {
                    observatory = JsonObject().apply {
                        add("subjectSelector", JsonArray().apply { add(selectorPrefix) })
                        addProperty("probeURL", probeUrl)
                        addProperty("probeInterval", "3m")
                        addProperty("enableConcurrency", true)
                    }
                }
                PolicyStrategy.FALLBACK, PolicyStrategy.LEAST_LOAD -> {
                    burstObservatory = JsonObject().apply {
                        add("subjectSelector", JsonArray().apply { add(selectorPrefix) })
                        add("pingConfig", JsonObject().apply {
                            addProperty("destination", probeUrl)
                            addProperty("interval", "5m")
                            addProperty("timeout", "30s")
                            addProperty("sampling", 2)
                        })
                    }
                }
                PolicyStrategy.ROUND_ROBIN, PolicyStrategy.RANDOM -> Unit
            }

            val strategyType = when (node.policyStrategy) {
                PolicyStrategy.FALLBACK -> PolicyStrategy.LEAST_LOAD.value
                else -> node.policyStrategy.value
            }
            val strategyObj = JsonObject().apply {
                addProperty("type", strategyType)
                if (strategyType == PolicyStrategy.LEAST_LOAD.value) {
                    add("settings", JsonObject().apply {
                        addProperty("expected", 1)
                        if (node.policyStrategy == PolicyStrategy.FALLBACK) {
                            addProperty("tolerance", 0.2)
                            addProperty("maxRTT", "5000ms")
                        }
                    })
                }
            }
            val balancerObj = JsonObject().apply {
                addProperty("tag", PROXY_BALANCER_TAG)
                add("selector", JsonArray().apply { add(selectorPrefix) })
                addProperty("fallbackTag", firstMemberTag)
                add("strategy", strategyObj)
            }

            return BuiltProxyPlan(
                outbounds = combinedOutbounds + aiOutbounds,
                hasAiOutbound = aiOutbounds.isNotEmpty(),
                balancerTag = PROXY_BALANCER_TAG,
                balancers = JsonArray().apply { add(balancerObj) },
                observatory = observatory,
                burstObservatory = burstObservatory
            )
        }

        val outbounds = buildOutboundsForTarget(
            target = node,
            settings = settings,
            resolvedHosts = resolvedHosts,
            nodeMap = nodeMap,
            visitedIds = linkedSetOf(),
            baseTag = "proxy",
            dialerProxyTag = null
        ) + aiOutbounds
        return BuiltProxyPlan(
            outbounds = outbounds,
            hasAiOutbound = aiOutbounds.isNotEmpty()
        )
    }

    private fun buildAiDedicatedOutbounds(
        settings: AppSettings,
        resolvedHosts: Map<String, List<String>>,
        nodeMap: Map<String, ServerNode>
    ): List<JsonObject> {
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
            dialerProxyTag = null
        )
    }

    private fun resolvePolicyGroupMembers(
        group: ServerNode,
        nodeMap: Map<String, ServerNode>,
        allNodes: List<ServerNode>,
        visitedIds: MutableSet<String>
    ): List<ServerNode> {
        val rawSelected = mutableListOf<ServerNode>()
        group.childNodeIds.forEach { childId ->
            nodeMap[childId]?.let { rawSelected.add(it) }
        }
        if (group.policySubscriptionId.isNotBlank() && allNodes.isNotEmpty()) {
            val kw = group.policyFilter.trim()
            val subNodes = allNodes.filter { candidate ->
                candidate.id != group.id &&
                    !candidate.isGroupNode() &&
                    candidate.protocol != ProtocolType.CUSTOM_JSON &&
                    (group.policySubscriptionId == "ALL" || candidate.subscriptionId == group.policySubscriptionId) &&
                    (kw.isEmpty() || candidate.name.contains(kw, ignoreCase = true))
            }
            rawSelected.addAll(subNodes)
        }

        val resolved = linkedMapOf<String, ServerNode>()
        for (item in rawSelected) {
            if (item.protocol == ProtocolType.CUSTOM_JSON) continue
            if (item.protocol == ProtocolType.POLICY_GROUP) {
                if (visitedIds.add(item.id)) {
                    resolvePolicyGroupMembers(item, nodeMap, allNodes, visitedIds).forEach { leaf ->
                        resolved.putIfAbsent(leaf.id, leaf)
                    }
                }
            } else if (item.id !in visitedIds) {
                resolved.putIfAbsent(item.id, item)
            }
        }
        return resolved.values.toList()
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
                    hops.addAll(resolveProxyChainHops(hop, nodeMap, nestedVisited))
                }
                ProtocolType.POLICY_GROUP -> {
                    val nestedVisited = visitedIds.toMutableSet().apply { add(hop.id) }
                    resolvePolicyGroupMembers(hop, nodeMap, nodeMap.values.toList(), nestedVisited)
                        .firstOrNull()
                        ?.let { hops.add(it) }
                }
                else -> hops.add(hop)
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
        dialerProxyTag: String?
    ): List<JsonObject> {
        return when (target.protocol) {
            ProtocolType.PROXY_CHAIN -> {
                val hops = resolveProxyChainHops(target, nodeMap, visitedIds.toMutableSet().apply { add(target.id) })
                check(hops.isNotEmpty()) { "链式代理「${target.name}」未包含任何有效链路节点" }
                if (hops.size == 1) {
                    buildOutboundsForTarget(
                        target = hops.first(),
                        settings = settings,
                        resolvedHosts = resolvedHosts,
                        nodeMap = nodeMap,
                        visitedIds = visitedIds,
                        baseTag = baseTag,
                        dialerProxyTag = dialerProxyTag
                    )
                } else {
                    val result = mutableListOf<JsonObject>()
                    // 数据包逻辑：hops[0] 最接近本机直连出网，hops.last() 为出口节点（tag=baseTag）
                    val reversed = hops.asReversed()
                    reversed.forEachIndexed { revIdx, hop ->
                        val hopTag = if (revIdx == 0) baseTag else "chain-$baseTag-$revIdx"
                        val nextHopTag = if (revIdx < reversed.lastIndex) {
                            "chain-$baseTag-${revIdx + 1}"
                        } else {
                            dialerProxyTag
                        }
                        result.addAll(
                            buildOutboundsForTarget(
                                target = hop,
                                settings = settings,
                                resolvedHosts = resolvedHosts,
                                nodeMap = nodeMap,
                                visitedIds = visitedIds,
                                baseTag = hopTag,
                                dialerProxyTag = nextHopTag
                            )
                        )
                    }
                    result
                }
            }
            ProtocolType.CUSTOM_OUTBOUND -> {
                buildCustomOutbounds(target, settings, baseTag, dialerProxyTag)
            }
            else -> {
                listOf(buildProxyOutbound(target, settings, resolvedHosts, baseTag, dialerProxyTag))
            }
        }
    }

    private fun buildCustomOutbounds(
        node: ServerNode,
        settings: AppSettings,
        baseTag: String,
        dialerProxyTag: String?
    ): List<JsonObject> {
        val rawText = node.customRawJson
            .replace("{{tag}}", baseTag)
            .replace("{{detour}}", dialerProxyTag.orEmpty())
            .trim()
        val parsed = runCatching { JsonParser.parseString(rawText) }.getOrNull()
        val result = mutableListOf<JsonObject>()

        when {
            parsed != null && parsed.isJsonArray -> {
                parsed.asJsonArray.forEach { elem ->
                    if (elem.isJsonObject) result.add(elem.asJsonObject.deepCopy())
                }
            }
            parsed != null && parsed.isJsonObject -> {
                val obj = parsed.asJsonObject
                if (obj.has("outbounds") && obj.get("outbounds").isJsonArray) {
                    obj.getAsJsonArray("outbounds").forEach { elem ->
                        if (elem.isJsonObject) result.add(elem.asJsonObject.deepCopy())
                    }
                } else {
                    result.add(obj.deepCopy())
                }
            }
        }

        if (result.isEmpty()) {
            return listOf(buildDirectOutbound(settings).apply { addProperty("tag", baseTag) })
        }

        // 首元素承担对外入站出口标签；末元素承载底层 dialerProxy 链路下一跳
        result.first().addProperty("tag", baseTag)
        if (!dialerProxyTag.isNullOrBlank()) {
            applyDialerProxy(result.last(), dialerProxyTag)
        }
        return result
    }

    private fun buildInbounds(settings: AppSettings, hasAiOutbound: Boolean = false): JsonArray {
        val listenHost = if (settings.allowLanShare) "0.0.0.0" else "127.0.0.1"
        val destOverride = JsonArray().apply {
            add("http")
            add("tls")
            add("quic")
            if (settings.enableFakeDns) add("fakedns")
        }
        val sniffing = JsonObject().apply {
            addProperty("enabled", true)
            add("destOverride", destOverride)
            addProperty("routeOnly", false)
        }

        return JsonArray().apply {
            add(JsonObject().apply {
                addProperty("tag", "socks")
                addProperty("listen", listenHost)
                addProperty("port", settings.socksPort)
                addProperty("protocol", "socks")
                add("settings", JsonObject().apply {
                    addProperty("auth", "noauth")
                    addProperty("udp", true)
                    addProperty("userLevel", 8)
                })
                add("sniffing", sniffing)
            })
            // DNS 探测专用 SOCKS 入站：强制绑定回环地址 127.0.0.1（即使开启局域网共享也不对外暴露）。
            add(buildDnsProbeInbound(settings))
            add(JsonObject().apply {
                addProperty("tag", "http")
                addProperty("listen", listenHost)
                addProperty("port", settings.httpPort)
                addProperty("protocol", "http")
                add("settings", JsonObject().apply {
                    addProperty("userLevel", 8)
                })
                add("sniffing", sniffing.deepCopy())
            })
            // AI 专属出口自检入站：强制仅监听 127.0.0.1，独立探测 ai-proxy 真实出口。
            if (hasAiOutbound) {
                add(buildAiProbeInbound(settings))
            }
        }
    }

    private fun buildDnsProbeInbound(settings: AppSettings): JsonObject =
        buildLoopbackSocksInbound(tag = "socks-dns", port = dnsProbeSocksPort(settings))

    private fun buildAiProbeInbound(settings: AppSettings): JsonObject =
        buildLoopbackSocksInbound(tag = "socks-ai-probe", port = aiProbeSocksPort(settings))

    private fun buildLoopbackSocksInbound(tag: String, port: Int): JsonObject = JsonObject().apply {
        addProperty("tag", tag)
        addProperty("listen", "127.0.0.1")
        addProperty("port", port)
        addProperty("protocol", "socks")
        add("settings", JsonObject().apply {
            addProperty("auth", "noauth")
            addProperty("udp", true)
            addProperty("userLevel", 8)
        })
    }

    fun buildProxyOutbound(
        node: ServerNode,
        settings: AppSettings,
        resolvedHosts: Map<String, List<String>> = emptyMap(),
        tag: String = "proxy",
        dialerProxyTag: String? = null
    ): JsonObject {
        val outbound = JsonObject()
        outbound.addProperty("tag", tag)
        val allowDirectTuning = dialerProxyTag.isNullOrBlank()

        when (node.protocol) {
            ProtocolType.VLESS -> {
                outbound.addProperty("protocol", "vless")
                outbound.add("settings", JsonObject().apply {
                    addProperty("address", node.server)
                    addProperty("port", node.port)
                    addProperty("id", node.passwordOrUuid)
                    addProperty("encryption", node.encryption.ifBlank { "none" })
                    if (node.flow.isNotBlank()) addProperty("flow", node.flow)
                    addProperty("level", 8)
                })
                outbound.add("streamSettings", buildStreamSettings(node, settings, allowDirectTuning))
                applyMuxIfNeeded(outbound, node, settings)
            }
            ProtocolType.VMESS -> {
                outbound.addProperty("protocol", "vmess")
                outbound.add("settings", JsonObject().apply {
                    addProperty("address", node.server)
                    addProperty("port", node.port)
                    addProperty("id", node.passwordOrUuid)
                    addProperty("security", node.method.ifBlank { "auto" })
                    addProperty("level", 8)
                })
                outbound.add("streamSettings", buildStreamSettings(node, settings, allowDirectTuning))
                applyMuxIfNeeded(outbound, node, settings)
            }
            ProtocolType.TROJAN -> {
                outbound.addProperty("protocol", "trojan")
                outbound.add("settings", JsonObject().apply {
                    addProperty("address", node.server)
                    addProperty("port", node.port)
                    addProperty("password", node.passwordOrUuid)
                    if (node.flow.isNotBlank()) addProperty("flow", node.flow)
                    addProperty("level", 8)
                })
                outbound.add("streamSettings", buildStreamSettings(node, settings, allowDirectTuning))
            }
            ProtocolType.SHADOWSOCKS -> {
                outbound.addProperty("protocol", "shadowsocks")
                outbound.add("settings", JsonObject().apply {
                    addProperty("address", node.server)
                    addProperty("port", node.port)
                    addProperty("password", node.passwordOrUuid)
                    addProperty("method", node.method.ifBlank { "aes-128-gcm" })
                    addProperty("level", 8)
                })
                outbound.add("streamSettings", buildStreamSettings(node, settings, allowDirectTuning))
            }
            ProtocolType.HYSTERIA2 -> {
                // Xray v26.x 中 Hysteria2 使用 protocol="hysteria", settings.version=2
                outbound.addProperty("protocol", "hysteria")
                outbound.add("settings", JsonObject().apply {
                    addProperty("version", 2)
                    addProperty("address", node.server)
                    addProperty("port", node.port)
                })
                outbound.add("streamSettings", buildHysteria2StreamSettings(node))
            }
            ProtocolType.WIREGUARD -> {
                outbound.addProperty("protocol", "wireguard")
                outbound.add("settings", JsonObject().apply {
                    addProperty("secretKey", node.wgPrivateKey)
                    add("address", JsonArray().apply {
                        node.wgLocalAddress.split(",")
                            .map { it.trim() }
                            .filter { it.isNotEmpty() && (settings.enableIpv6 || !it.contains(":")) }
                            .ifEmpty { listOf("10.0.0.2/32") }
                            .forEach { add(it) }
                    })
                    add("peers", JsonArray().apply {
                        add(JsonObject().apply {
                            addProperty("publicKey", node.wgPublicKey)
                            if (node.wgPresharedKey.isNotBlank()) {
                                addProperty("preSharedKey", node.wgPresharedKey)
                            }
                            val endpointHost = if (node.server.contains(":")) "[${node.server}]" else node.server
                            addProperty("endpoint", "$endpointHost:${node.port}")
                        })
                    })
                    addProperty("mtu", node.wgMtu)
                    val reservedInts = node.wgReserved.split(",")
                        .mapNotNull { it.trim().toIntOrNull() }
                    if (reservedInts.isNotEmpty()) {
                        add("reserved", JsonArray().apply { reservedInts.forEach { add(it) } })
                    }
                })
            }
            ProtocolType.MASQUE -> {
                outbound.addProperty("protocol", "masque")
                outbound.add("settings", JsonObject().apply {
                    addProperty("address", node.server)
                    addProperty("port", node.port)
                    val remoteDnsList = node.masqueRemoteDns.split(",")
                        .map { it.trim() }
                        .filter { it.isNotEmpty() }
                    if (remoteDnsList.isNotEmpty()) {
                        add("remoteDNS", JsonArray().apply { remoteDnsList.forEach { add(it) } })
                    }
                })
                outbound.add("streamSettings", buildMasqueStreamSettings(node))
            }
            ProtocolType.SOCKS -> {
                outbound.addProperty("protocol", "socks")
                outbound.add("settings", JsonObject().apply {
                    addProperty("address", node.server)
                    addProperty("port", node.port)
                    if (node.username.isNotBlank()) addProperty("user", node.username)
                    if (node.passwordOrUuid.isNotBlank()) addProperty("pass", node.passwordOrUuid)
                    addProperty("level", 8)
                })
            }
            ProtocolType.HTTP -> {
                outbound.addProperty("protocol", "http")
                outbound.add("settings", JsonObject().apply {
                    addProperty("address", node.server)
                    addProperty("port", node.port)
                    if (node.username.isNotBlank()) addProperty("user", node.username)
                    if (node.passwordOrUuid.isNotBlank()) addProperty("pass", node.passwordOrUuid)
                    addProperty("level", 8)
                })
                if (node.security == SecurityMode.TLS) {
                    outbound.add("streamSettings", buildStreamSettings(node, settings, allowDirectTuning))
                }
            }
            ProtocolType.CUSTOM_JSON,
            ProtocolType.CUSTOM_OUTBOUND,
            ProtocolType.POLICY_GROUP,
            ProtocolType.PROXY_CHAIN -> {
                outbound.addProperty("protocol", "freedom")
            }
        }

        if (!dialerProxyTag.isNullOrBlank()) {
            applyDialerProxy(outbound, dialerProxyTag)
        } else if (resolvedHosts.containsKey(node.server) &&
            node.protocol != ProtocolType.CUSTOM_JSON &&
            node.protocol != ProtocolType.CUSTOM_OUTBOUND
        ) {
            val sockopt = ensureSockopt(outbound)
            sockopt.addProperty("domainStrategy", if (settings.enableIpv6) "UseIP" else "UseIPv4")
        }

        // TCP Fast Open：只写给 TCP 系代理出站的 streamSettings.sockopt；
        // Hysteria2 / WireGuard / MASQUE 走 UDP，不适用；direct / freedom 出站不加。
        if (settings.tcpFastOpen && node.protocol in TCP_STREAM_PROTOCOLS) {
            ensureSockopt(outbound).addProperty("tcpFastOpen", true)
        }
        return outbound
    }

    private fun applyDialerProxy(outbound: JsonObject, dialerProxyTag: String) {
        val sockopt = ensureSockopt(outbound)
        sockopt.addProperty("dialerProxy", dialerProxyTag)
        val xhttpDownload = outbound.getAsJsonObject("streamSettings")
            ?.getAsJsonObject("xhttpSettings")
            ?.getAsJsonObject("extra")
            ?.getAsJsonObject("downloadSettings")
        if (xhttpDownload != null) {
            val dlSockopt = if (xhttpDownload.has("sockopt")) {
                xhttpDownload.getAsJsonObject("sockopt")
            } else {
                JsonObject().also { xhttpDownload.add("sockopt", it) }
            }
            dlSockopt.addProperty("dialerProxy", dialerProxyTag)
        }
    }

    private fun ensureSockopt(outbound: JsonObject): JsonObject {
        val stream = if (outbound.has("streamSettings")) {
            outbound.getAsJsonObject("streamSettings")
        } else {
            JsonObject().also { outbound.add("streamSettings", it) }
        }
        return if (stream.has("sockopt")) {
            stream.getAsJsonObject("sockopt")
        } else {
            JsonObject().also { stream.add("sockopt", it) }
        }
    }

    private fun buildStreamSettings(
        node: ServerNode,
        settings: AppSettings,
        allowFragment: Boolean = true
    ): JsonObject {
        val stream = JsonObject()
        val netName = if (node.network == TransportNetwork.RAW) "tcp" else node.network.value
        stream.addProperty("network", netName)

        when (node.network) {
            TransportNetwork.TCP, TransportNetwork.RAW -> {
                stream.add("tcpSettings", JsonObject().apply {
                    add("header", JsonObject().apply {
                        addProperty("type", node.headerType.ifBlank { "none" })
                    })
                })
            }
            TransportNetwork.WS -> {
                stream.add("wsSettings", JsonObject().apply {
                    addProperty("path", node.path.ifBlank { "/" })
                    if (node.host.isNotBlank()) {
                        addProperty("host", node.host)
                    }
                })
            }
            TransportNetwork.HTTPUPGRADE -> {
                stream.add("httpupgradeSettings", JsonObject().apply {
                    addProperty("path", node.path.ifBlank { "/" })
                    if (node.host.isNotBlank()) {
                        addProperty("host", node.host)
                    }
                })
            }
            TransportNetwork.XHTTP -> {
                stream.add("xhttpSettings", JsonObject().apply {
                    addProperty("path", node.path.ifBlank { "/" })
                    if (node.host.isNotBlank()) addProperty("host", node.host)
                    if (node.xhttpMode.isNotBlank()) addProperty("mode", node.xhttpMode)
                })
            }
            TransportNetwork.GRPC -> {
                stream.add("grpcSettings", JsonObject().apply {
                    addProperty("serviceName", node.grpcServiceName)
                    addProperty("multiMode", node.grpcMode == "multi")
                    addProperty("idle_timeout", 60)
                    addProperty("health_check_timeout", 20)
                })
            }
            else -> {}
        }

        val resolvedSni = node.sni.ifBlank {
            node.host.ifBlank { node.server }
        }

        if (node.security == SecurityMode.TLS) {
            stream.addProperty("security", "tls")
            stream.add("tlsSettings", buildTlsObject(node, resolvedSni))
        } else if (node.security == SecurityMode.REALITY) {
            stream.addProperty("security", "reality")
            stream.add("realitySettings", JsonObject().apply {
                addProperty("serverName", resolvedSni)
                addProperty("fingerprint", node.fingerprint.ifBlank { "chrome" })
                addProperty("publicKey", node.realityPublicKey)
                if (node.realityShortId.isNotBlank()) addProperty("shortId", node.realityShortId)
                if (node.realitySpiderX.isNotBlank()) addProperty("spiderX", node.realitySpiderX)
            })
        } else {
            stream.addProperty("security", "none")
        }

        // 若启用分片防阻断，为直连出口的 TLS / REALITY TCP 出站注入 finalmask.tcp fragment
        if (allowFragment &&
            settings.enableFragment &&
            (node.security == SecurityMode.TLS || node.security == SecurityMode.REALITY)
        ) {
            val packets = if (node.security == SecurityMode.REALITY) "1-3" else "tlshello"
            stream.add("finalmask", JsonObject().apply {
                add("tcp", JsonArray().apply {
                    add(JsonObject().apply {
                        addProperty("type", "fragment")
                        add("settings", JsonObject().apply {
                            addProperty("packets", packets)
                            addProperty("length", "50-100")
                            addProperty("delay", "10-20")
                            addProperty("maxSplit", "10")
                        })
                    })
                })
            })
        }

        return stream
    }

    private fun buildMasqueStreamSettings(node: ServerNode): JsonObject {
        val stream = JsonObject()
        stream.addProperty("network", "masque")
        stream.addProperty("security", "tls")
        val resolvedSni = node.sni.ifBlank { node.host.ifBlank { node.server } }
        stream.add("tlsSettings", buildTlsObject(node, resolvedSni))

        val masqueSettings = JsonObject()
        if (node.masquePath.isNotBlank()) {
            masqueSettings.addProperty("path", node.masquePath.trim())
        }
        if (node.host.isNotBlank()) {
            masqueSettings.addProperty("host", node.host.trim())
        }

        val headersMap = linkedMapOf<String, String>()
        if (node.username.isNotBlank() || node.passwordOrUuid.isNotBlank()) {
            val rawCred = "${node.username}:${node.passwordOrUuid}".toByteArray(Charsets.UTF_8)
            headersMap["Authorization"] = "Basic ${Base64.getEncoder().encodeToString(rawCred)}"
        }
        node.masqueHeaders.lines().forEach { line ->
            val idx = line.indexOf(':')
            if (idx > 0) {
                val key = line.substring(0, idx).trim()
                val value = line.substring(idx + 1).trim()
                if (key.isNotEmpty() && value.isNotEmpty()) {
                    // 移除同义大小写旧键避免覆盖 Authorization
                    headersMap.keys.firstOrNull { it.equals(key, ignoreCase = true) }?.let {
                        headersMap.remove(it)
                    }
                    headersMap[key] = value
                }
            }
        }
        if (headersMap.isNotEmpty()) {
            masqueSettings.add("headers", JsonObject().apply {
                headersMap.forEach { (k, v) -> addProperty(k, v) }
            })
        }

        if (node.masqueWarpPrivateKey.isNotBlank()) {
            masqueSettings.add("warp", JsonObject().apply {
                addProperty("privateKey", node.masqueWarpPrivateKey.trim())
                if (node.masqueWarpPublicKey.isNotBlank()) {
                    addProperty("publicKey", node.masqueWarpPublicKey.trim())
                }
                val addresses = node.masqueWarpAddress.split(",")
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .ifEmpty { listOf("172.16.0.2/32") }
                add("address", JsonArray().apply { addresses.forEach { add(it) } })
            })
        }

        stream.add("masqueSettings", masqueSettings)
        return stream
    }

    private fun buildHysteria2StreamSettings(node: ServerNode): JsonObject {
        val stream = JsonObject()
        stream.addProperty("network", "hysteria")
        stream.add("hysteriaSettings", JsonObject().apply {
            addProperty("version", 2)
            addProperty("auth", node.passwordOrUuid)
        })
        stream.addProperty("security", "tls")
        val sni = node.sni.ifBlank { node.server }
        stream.add("tlsSettings", JsonObject().apply {
            addProperty("serverName", sni)
            addProperty("allowInsecure", node.allowInsecure && node.pinSha256.isBlank())
            add("alpn", JsonArray().apply { add("h3") })
            if (node.pinSha256.isNotBlank()) {
                addProperty("pinnedPeerCertSha256", node.pinSha256)
            }
        })

        // 构造 Salamander 混淆与端口跳跃 finalmask
        val udpMasks = JsonArray()
        if (node.hy2ObfsPassword.isNotBlank() && !node.hy2ObfsType.equals("none", ignoreCase = true)) {
            udpMasks.add(JsonObject().apply {
                addProperty("type", "salamander")
                add("settings", JsonObject().apply {
                    addProperty("password", node.hy2ObfsPassword)
                })
            })
        }
        if (node.hy2PortHopping.isNotBlank()) {
            udpMasks.add(JsonObject().apply {
                addProperty("type", "udphop")
                add("settings", JsonObject().apply {
                    addProperty("mode", "intervallocal,intervalremote")
                    addProperty("interval", "30")
                    addProperty("remotePorts", node.hy2PortHopping)
                })
            })
        }
        val quicParams = JsonObject()
        if (node.hy2UpMbps > 0) quicParams.addProperty("brutalUp", "${node.hy2UpMbps}mbps")
        if (node.hy2DownMbps > 0) quicParams.addProperty("brutalDown", "${node.hy2DownMbps}mbps")
        if (node.hy2UpMbps > 0 || node.hy2DownMbps > 0) quicParams.addProperty("congestion", "brutal")

        if (udpMasks.size() > 0 || quicParams.size() > 0) {
            stream.add("finalmask", JsonObject().apply {
                if (udpMasks.size() > 0) add("udp", udpMasks)
                if (quicParams.size() > 0) add("quicParams", quicParams)
            })
        }
        return stream
    }

    private fun buildTlsObject(node: ServerNode, sni: String): JsonObject {
        return JsonObject().apply {
            addProperty("serverName", sni)
            addProperty("allowInsecure", node.allowInsecure && node.pinSha256.isBlank())
            if (node.fingerprint.isNotBlank()) addProperty("fingerprint", node.fingerprint)
            val alpns = node.alpn.split(",").map { it.trim() }.filter { it.isNotEmpty() }
            if (alpns.isNotEmpty()) {
                add("alpn", JsonArray().apply { alpns.forEach { add(it) } })
            }
            if (node.pinSha256.isNotBlank()) {
                addProperty("pinnedPeerCertSha256", node.pinSha256)
            }
        }
    }

    private fun applyMuxIfNeeded(outbound: JsonObject, node: ServerNode, settings: AppSettings) {
        val eligible = settings.enableMux &&
            node.network != TransportNetwork.XHTTP &&
            node.flow.isBlank()
        outbound.add("mux", JsonObject().apply {
            addProperty("enabled", eligible)
            addProperty("concurrency", if (eligible) settings.muxConcurrency else -1)
        })
    }

    private fun buildDirectOutbound(settings: AppSettings): JsonObject {
        return JsonObject().apply {
            addProperty("tag", "direct")
            addProperty("protocol", "freedom")
            add("streamSettings", JsonObject().apply {
                add("sockopt", JsonObject().apply {
                    addProperty("domainStrategy", if (settings.enableIpv6) "UseIP" else "UseIPv4")
                })
            })
        }
    }

    private fun buildBlockOutbound(): JsonObject {
        return JsonObject().apply {
            addProperty("tag", "block")
            addProperty("protocol", "blackhole")
            add("settings", JsonObject().apply {
                add("response", JsonObject().apply { addProperty("type", "http") })
            })
        }
    }

    private fun buildDnsOutbound(): JsonObject {
        return JsonObject().apply {
            addProperty("tag", "dns-out")
            addProperty("protocol", "dns")
        }
    }

    private fun buildDns(
        settings: AppSettings,
        resolvedHosts: Map<String, List<String>> = emptyMap(),
        hasAiOutbound: Boolean = false
    ): JsonObject {
        val servers = JsonArray()
        val remoteDns = settings.remoteDns.ifBlank { "1.1.1.1" }
        val directDns = settings.directDns.ifBlank { "223.5.5.5" }

        // AI 专属 DNS 优先绑定至 dns-ai，并在路由中固定导流至 ai-proxy，保证解析出口与业务出口 100% 同 IP、同地区
        if (settings.aiShieldEnabled && hasAiOutbound && settings.routingMode != RoutingMode.DIRECT) {
            servers.add(JsonObject().apply {
                addProperty("tag", "dns-ai")
                addProperty("address", remoteDns)
                add("domains", JsonArray().apply {
                    AiShieldPolicy.xrayAiDomains(settings.aiIncludeGoogleAuthDomains).forEach { add(it) }
                })
            })
        }
        if (settings.enableFakeDns) {
            servers.add("fakedns")
        }

        if (settings.routingMode == RoutingMode.RULE_BYPASS_CN) {
            servers.add(JsonObject().apply {
                addProperty("tag", "dns-direct")
                addProperty("address", directDns)
                add("domains", JsonArray().apply { add("geosite:cn") })
                add("expectIPs", JsonArray().apply { add("geoip:cn") })
            })
            servers.add(JsonObject().apply {
                addProperty("address", remoteDns)
                add("domains", JsonArray().apply { add("geosite:geolocation-!cn") })
            })
            // 未命中上述集合的域名回落到远端 DNS
            servers.add(remoteDns)
        } else if (settings.routingMode == RoutingMode.DIRECT) {
            servers.add(directDns)
        } else {
            servers.add(remoteDns)
        }

        return JsonObject().apply {
            addProperty("tag", "dns-module")
            if (resolvedHosts.isNotEmpty()) {
                val hostsObj = JsonObject()
                resolvedHosts.forEach { (domain, ips) ->
                    if (ips.size == 1) {
                        hostsObj.addProperty(domain, ips.first())
                    } else if (ips.size > 1) {
                        hostsObj.add(domain, JsonArray().apply { ips.forEach { add(it) } })
                    }
                }
                if (hostsObj.size() > 0) {
                    add("hosts", hostsObj)
                }
            }
            add("servers", servers)
            addProperty("queryStrategy", if (settings.enableIpv6) "UseIP" else "UseIPv4")
        }
    }

    private fun buildRouting(settings: AppSettings, plan: BuiltProxyPlan): JsonObject {
        val rules = JsonArray()
        val balancerTag = plan.balancerTag

        if (settings.routingMode != RoutingMode.DIRECT) {
            if (settings.aiShieldEnabled && plan.hasAiOutbound) {
                // 最高优先级路由：确保即使处于硬熔断状态，连接自检仍能探测真实 ai-proxy 出口以供核实并解除熔断
                rules.add(JsonObject().apply {
                    addProperty("type", "field")
                    add("inboundTag", JsonArray().apply { add("socks-ai-probe") })
                    addProperty("outboundTag", "ai-proxy")
                })
            }
            // 接管来自 socks 入站的 DNS 请求交由内置 DNS 模块分流/FakeDNS 处理
            rules.add(JsonObject().apply {
                addProperty("type", "field")
                add("inboundTag", JsonArray().apply { add("socks") })
                addProperty("port", "53")
                addProperty("outboundTag", "dns-out")
            })
            // DNS 探测专用入站（socks-dns）必须明确走代理出站：链式代理时，
            // 探测的 DNS-over-TCP 要跟上网流量一样走完整链路到出口节点。
            // 不能只靠兜底默认路由——实测链式下 DNS 会只走到第一跳，
            // whoami 查到的就是第一跳的 IP，报 DNS 泄露。
            rules.add(JsonObject().apply {
                addProperty("type", "field")
                add("inboundTag", JsonArray().apply { add("socks-dns") })
                assignProxyTarget(this, balancerTag)
            })
            if (settings.routingMode == RoutingMode.RULE_BYPASS_CN) {
                rules.add(JsonObject().apply {
                    addProperty("type", "field")
                    add("inboundTag", JsonArray().apply { add("dns-direct") })
                    addProperty("outboundTag", "direct")
                })
            }
            if (settings.aiShieldEnabled && plan.hasAiOutbound) {
                rules.add(JsonObject().apply {
                    addProperty("type", "field")
                    add("inboundTag", JsonArray().apply { add("dns-ai") })
                    addProperty("outboundTag", "ai-proxy")
                })
            }
            rules.add(JsonObject().apply {
                addProperty("type", "field")
                add("inboundTag", JsonArray().apply { add("dns-module") })
                assignProxyTarget(this, balancerTag)
            })
            if (settings.shouldBlockLeakPorts()) {
                // 屏蔽 QUIC HTTP/3、WebRTC STUN (UDP 443/3478/5349/19302) 与 Private DNS DoT (TCP 853)
                rules.add(JsonObject().apply {
                    addProperty("type", "field")
                    addProperty("network", "udp")
                    addProperty("port", AiShieldPolicy.BLOCKED_UDP_PORTS_SPEC)
                    addProperty("outboundTag", "block")
                })
                rules.add(JsonObject().apply {
                    addProperty("type", "field")
                    addProperty("network", "tcp")
                    addProperty("port", AiShieldPolicy.BLOCKED_TCP_PORTS_SPEC)
                    addProperty("outboundTag", "block")
                })
            }
        }

        // 1. 用户自定义屏蔽规则
        addCustomRuleIfPresent(rules, settings.customBlockRules, "block", balancerTag = null)

        // 2. 广告屏蔽（基于 geosite:category-ads-all）
        if (settings.blockAds) {
            rules.add(JsonObject().apply {
                addProperty("type", "field")
                add("domain", JsonArray().apply { add("geosite:category-ads-all") })
                addProperty("outboundTag", "block")
            })
        }

        // 2.5 AI 防封护盾硬熔断与专属出口绑定（优先于用户自定义规则与默认分流规则）
        if (settings.routingMode != RoutingMode.DIRECT && settings.aiShieldEnabled) {
            val aiTargetTag = when {
                settings.aiHardFailClosed && settings.aiCircuitTripped -> "block"
                plan.hasAiOutbound -> "ai-proxy"
                else -> null
            }
            if (aiTargetTag != null) {
                val aiDomains = AiShieldPolicy.xrayAiDomains(settings.aiIncludeGoogleAuthDomains)
                rules.add(JsonObject().apply {
                    addProperty("type", "field")
                    add("domain", JsonArray().apply { aiDomains.forEach { add(it) } })
                    addProperty("outboundTag", aiTargetTag)
                })
            }
        }

        // 3. 用户自定义直连与代理规则
        addCustomRuleIfPresent(rules, settings.customDirectRules, "direct", balancerTag = null)
        addCustomRuleIfPresent(rules, settings.customProxyRules, "proxy", balancerTag = balancerTag)

        // 4. 分流模式主规则
        when (settings.routingMode) {
            RoutingMode.RULE_BYPASS_CN -> {
                rules.add(JsonObject().apply {
                    addProperty("type", "field")
                    add("ip", JsonArray().apply { add("geoip:private") })
                    addProperty("outboundTag", "direct")
                })
                if (!settings.enableIpv6) {
                    rules.add(JsonObject().apply {
                        addProperty("type", "field")
                        add("ip", JsonArray().apply { add("::/0") })
                        addProperty("outboundTag", "block")
                    })
                }
                rules.add(JsonObject().apply {
                    addProperty("type", "field")
                    add("ip", JsonArray().apply { add("geoip:cn") })
                    addProperty("outboundTag", "direct")
                })
                rules.add(JsonObject().apply {
                    addProperty("type", "field")
                    add("domain", JsonArray().apply {
                        add("geosite:private")
                        add("geosite:cn")
                    })
                    addProperty("outboundTag", "direct")
                })
            }
            RoutingMode.GLOBAL_PROXY -> {
                rules.add(JsonObject().apply {
                    addProperty("type", "field")
                    add("ip", JsonArray().apply { add("geoip:private") })
                    addProperty("outboundTag", "direct")
                })
                if (!settings.enableIpv6) {
                    rules.add(JsonObject().apply {
                        addProperty("type", "field")
                        add("ip", JsonArray().apply { add("::/0") })
                        addProperty("outboundTag", "block")
                    })
                }
            }
            RoutingMode.DIRECT -> {
                rules.add(JsonObject().apply {
                    addProperty("type", "field")
                    addProperty("network", "tcp,udp")
                    addProperty("outboundTag", "direct")
                })
            }
        }

        // 5. Explicitly route every unmatched TCP/UDP flow; never depend on outbound order.
        if (settings.routingMode != RoutingMode.DIRECT) {
            rules.add(JsonObject().apply {
                addProperty("type", "field")
                addProperty("network", "tcp,udp")
                assignProxyTarget(this, balancerTag)
            })
        }

        return JsonObject().apply {
            // A final catch-all always matches. IPIfNonMatch would therefore never retry
            // geoip:cn/private rules with a resolved domain; resolve on demand instead.
            addProperty("domainStrategy", if (settings.routingMode == RoutingMode.DIRECT) {
                "IPIfNonMatch"
            } else {
                "IPOnDemand"
            })
            if (plan.balancers.size() > 0) {
                add("balancers", plan.balancers)
            }
            add("rules", rules)
        }
    }

    private fun assignProxyTarget(ruleObj: JsonObject, balancerTag: String?) {
        if (balancerTag != null) {
            ruleObj.addProperty("balancerTag", balancerTag)
        } else {
            ruleObj.addProperty("outboundTag", "proxy")
        }
    }

    private fun addCustomRuleIfPresent(
        rules: JsonArray,
        rawText: String,
        outboundTag: String,
        balancerTag: String?
    ) {
        val items = rawText.lines()
            .flatMap { it.split(',') }
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
        if (items.isEmpty()) return

        val domains = JsonArray()
        val ips = JsonArray()
        items.forEach { item ->
            val looksLikeIpOrCidr = item.contains('/') ||
                item.startsWith("geoip:", ignoreCase = true) ||
                item.all { it.isDigit() || it == '.' || it == ':' }
            if (looksLikeIpOrCidr) ips.add(item) else domains.add(item)
        }

        if (domains.size() > 0) {
            rules.add(JsonObject().apply {
                addProperty("type", "field")
                add("domain", domains)
                if (balancerTag != null) addProperty("balancerTag", balancerTag) else addProperty("outboundTag", outboundTag)
            })
        }
        if (ips.size() > 0) {
            rules.add(JsonObject().apply {
                addProperty("type", "field")
                add("ip", ips)
                if (balancerTag != null) addProperty("balancerTag", balancerTag) else addProperty("outboundTag", outboundTag)
            })
        }
    }
}
