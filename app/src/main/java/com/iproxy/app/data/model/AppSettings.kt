package com.iproxy.app.data.model

/**
 * 路由分流模式
 */
enum class RoutingMode(val title: String, val subtitle: String) {
    RULE_BYPASS_CN("规则分流（推荐）", "绕过局域网及中国大陆直连，海外流量走代理"),
    GLOBAL_PROXY("全局代理", "除局域网外所有网络流量均通过代理转发"),
    DIRECT("直连模式", "仅提供基础网络通道，所有流量直连不经过代理")
}

/**
 * 分应用代理模式
 */
enum class PerAppMode(val title: String) {
    DISABLED("关闭（全局应用）"),
    BYPASS_SELECTED("绕过选中的应用"),
    ONLY_PROXY_SELECTED("仅代理选中的应用")
}

/** 运行连接使用的代理内核。旧备份缺失该字段时仍使用 Xray。 */
enum class ProxyCore(val title: String) {
    XRAY("Xray"),
    SING_BOX("sing-box")
}

/**
 * 全局应用设置
 */
data class AppSettings(
    val proxyCore: ProxyCore = ProxyCore.XRAY,
    val routingMode: RoutingMode = RoutingMode.RULE_BYPASS_CN,
    val blockAds: Boolean = true,
    val remoteDns: String = "1.1.1.1",
    val directDns: String = "223.5.5.5",
    val enableFakeDns: Boolean = false,
    val enableIpv6: Boolean = false,
    val enableMux: Boolean = false,
    val muxConcurrency: Int = 8,
    val tcpFastOpen: Boolean = false,
    val enableFragment: Boolean = false,
    val allowLanShare: Boolean = false,
    val proxyOnlyMode: Boolean = false,
    val socksPort: Int = 10808,
    val httpPort: Int = 10809,
    val vpnMtu: Int = 1500,
    val speedTestUrl: String = "https://www.gstatic.com/generate_204",
    val perAppMode: PerAppMode = PerAppMode.DISABLED,
    val selectedAppPackages: Set<String> = emptySet(),
    val autoReconnect: Boolean = true,
    val killSwitch: Boolean = false,
    val autoBootConnect: Boolean = false,
    val customDirectRules: String = "",
    val customProxyRules: String = "",
    val customBlockRules: String = "",
    val geoDbVersion: String = "",
    val geoDbUpdatedAtMs: Long = 0L,
    val aiShieldEnabled: Boolean = false,
    val aiDedicatedNodeId: String = "",
    val blockQuicAndLeakPorts: Boolean = false,
    val aiIncludeGoogleAuthDomains: Boolean = false,
    val aiHardFailClosed: Boolean = true,
    val aiPinnedExitIp: String = "",
    val aiCircuitTripped: Boolean = false,
    val aiCircuitTrippedReason: String = "",
    /** 可选的用户个人 iplocate.io 免费 API Key，仅通过 HTTPS 校验 AI 出口托管/代理标记 */
    val iplocateApiKey: String = "",
    /** 降低导航与微粒动画动效强度，节省 OLED GPU 功耗与发热 */
    val reduceParticleMotion: Boolean = false
) {
    /**
     * 防止 Gson UnsafeAllocator 在读取旧版本/残缺 JSON 时注入 null，并兜底非法端口与 MTU。
     */
    @Suppress("USELESS_ELVIS")
    fun sanitized(): AppSettings = copy(
        proxyCore = (proxyCore as ProxyCore?) ?: ProxyCore.XRAY,
        routingMode = (routingMode as RoutingMode?) ?: RoutingMode.RULE_BYPASS_CN,
        remoteDns = (remoteDns as String?)?.ifBlank { null } ?: "1.1.1.1",
        directDns = (directDns as String?)?.ifBlank { null } ?: "223.5.5.5",
        socksPort = if (socksPort in 1024..65535) socksPort else 10808,
        httpPort = if (httpPort in 1024..65535) httpPort else 10809,
        vpnMtu = if (vpnMtu in 1200..9000) vpnMtu else 1500,
        speedTestUrl = (speedTestUrl as String?)?.ifBlank { null } ?: "https://www.gstatic.com/generate_204",
        perAppMode = (perAppMode as PerAppMode?) ?: PerAppMode.DISABLED,
        selectedAppPackages = (selectedAppPackages as Set<String>?) ?: emptySet(),
        customDirectRules = (customDirectRules as String?) ?: "",
        customProxyRules = (customProxyRules as String?) ?: "",
        customBlockRules = (customBlockRules as String?) ?: "",
        geoDbVersion = (geoDbVersion as String?) ?: "",
        muxConcurrency = if (muxConcurrency in 1..128) muxConcurrency else 8,
        tcpFastOpen = (tcpFastOpen as Boolean?) ?: false,
        aiShieldEnabled = (aiShieldEnabled as Boolean?) ?: false,
        aiDedicatedNodeId = (aiDedicatedNodeId as String?) ?: "",
        blockQuicAndLeakPorts = (blockQuicAndLeakPorts as Boolean?) ?: false,
        aiIncludeGoogleAuthDomains = (aiIncludeGoogleAuthDomains as Boolean?) ?: false,
        aiHardFailClosed = (aiHardFailClosed as Boolean?) ?: true,
        aiPinnedExitIp = (aiPinnedExitIp as String?) ?: "",
        aiCircuitTripped = (aiCircuitTripped as Boolean?) ?: false,
        aiCircuitTrippedReason = (aiCircuitTrippedReason as String?) ?: "",
        iplocateApiKey = ((iplocateApiKey as String?) ?: "").trim(),
        reduceParticleMotion = (reduceParticleMotion as Boolean?) ?: false
    )

    /** 判断是否启用了应用内网络锁（含 AI 防封护盾强行联动）。 */
    fun isNetworkLockEffective(): Boolean = killSwitch || aiShieldEnabled

    /** 判断是否强制屏蔽 QUIC HTTP/3、WebRTC STUN 与 Private DNS DoT 等泄漏端口。 */
    fun shouldBlockLeakPorts(): Boolean = aiShieldEnabled || blockQuicAndLeakPorts

    /**
     * 判断两次配置之间是否改变了核心/TUN/分流相关参数（需要热重载隧道以生效）。
     */
    fun requiresTunnelReapplyComparedTo(other: AppSettings): Boolean {
        val perAppPackagesChanged = (perAppMode != PerAppMode.DISABLED || other.perAppMode != PerAppMode.DISABLED) &&
            selectedAppPackages != other.selectedAppPackages
        return routingMode != other.routingMode ||
            proxyCore != other.proxyCore ||
            blockAds != other.blockAds ||
            remoteDns != other.remoteDns ||
            directDns != other.directDns ||
            enableFakeDns != other.enableFakeDns ||
            enableIpv6 != other.enableIpv6 ||
            enableMux != other.enableMux ||
            muxConcurrency != other.muxConcurrency ||
            tcpFastOpen != other.tcpFastOpen ||
            enableFragment != other.enableFragment ||
            allowLanShare != other.allowLanShare ||
            proxyOnlyMode != other.proxyOnlyMode ||
            socksPort != other.socksPort ||
            httpPort != other.httpPort ||
            vpnMtu != other.vpnMtu ||
            perAppMode != other.perAppMode ||
            perAppPackagesChanged ||
            customDirectRules != other.customDirectRules ||
            customProxyRules != other.customProxyRules ||
            customBlockRules != other.customBlockRules ||
            aiShieldEnabled != other.aiShieldEnabled ||
            aiDedicatedNodeId != other.aiDedicatedNodeId ||
            blockQuicAndLeakPorts != other.blockQuicAndLeakPorts ||
            aiIncludeGoogleAuthDomains != other.aiIncludeGoogleAuthDomains ||
            aiHardFailClosed != other.aiHardFailClosed ||
            aiCircuitTripped != other.aiCircuitTripped
    }
}
