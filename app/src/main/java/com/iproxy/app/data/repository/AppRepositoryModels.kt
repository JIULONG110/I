package com.iproxy.app.data.repository

import com.iproxy.app.core.util.DnsVerdict
import com.iproxy.app.core.util.IpPurity
import com.iproxy.app.core.util.LeakVerdict
import com.iproxy.app.data.model.RoutingMode
import com.iproxy.app.data.model.ServerNode

data class InstalledAppInfo(
    val packageName: String,
    val label: String,
    val isSystemApp: Boolean
)

data class ImportOutcome(val count: Int, val warnings: List<String> = emptyList())

/**
 * 连接自检（隧道 + DNS + 纯净度 + AI 专属出口）统一结果模型。
 * 新增字段均带默认值以兼容历史单测与调用点。
 */
data class LeakCheckResult(
    val publicIp: String,
    val country: String,
    val region: String,
    val city: String,
    val isp: String,
    val dnsServers: List<String>,
    val dnsMeasured: Boolean,
    val directIp: String,
    val verdict: LeakVerdict,
    val verdictReason: String,
    val dnsVerdict: DnsVerdict,
    val dnsVerdictReason: String,
    val dnsResolverIp: String,
    val dnsServerId: String,
    val checkedAtMs: Long,
    val ipPurity: IpPurity = IpPurity.UNKNOWN,
    val ipPurityReason: String = "",
    val ipAsn: String = "",
    /** ip.net.coffee 的 trust_score（0-100），越高越干净；查不到时 null */
    val ipTrustScore: Int? = null,
    val testedNodeId: String = "",
    val testedNodeName: String = "",
    val routingMode: RoutingMode = RoutingMode.RULE_BYPASS_CN,
    val dnsModuleSummary: String = "",
    val dnsModuleResolved: Boolean = false,
    val countryCode: String = "",
    val exitTimezone: String = "",
    val aiExitMeasured: Boolean = false,
    val aiExitNodeName: String = "",
    val aiPublicIp: String = "",
    val aiCountry: String = "",
    val aiCountryCode: String = "",
    val aiRegion: String = "",
    val aiCity: String = "",
    val aiIsp: String = "",
    val aiAsn: String = "",
    val aiTimezone: String = "",
    val aiIpPurity: IpPurity = IpPurity.UNKNOWN,
    val aiIpPurityReason: String = "",
    val aiIpTrustScore: Int? = null,
    val aiDnsVerdict: DnsVerdict = DnsVerdict.NOT_MEASURED,
    val aiDnsResolverIp: String = ""
)

data class GeoDbUpdateInfo(
    val tag: String,
    val updatedAtMs: Long
)

/**
 * 批量延迟测试进度事件：每完成一个节点单调递增上报。
 */
data class LatencyTestProgress(
    val completed: Int,
    val total: Int,
    val latestNodeId: String? = null,
    val latestLatencyMs: Long? = null
)

internal data class GeoDbFile(val name: String, val minSizeBytes: Long)

internal data class GeoReleaseMetadata(
    val tag: String = "",
    val sha256ByFile: Map<String, String> = emptyMap()
)

internal data class ExitGeoInfo(
    val publicIp: String,
    val country: String = "",
    val countryCode: String = "",
    val region: String = "",
    val city: String = "",
    val timezone: String = "",
    val isp: String = "",
    val asn: String = "",
    val hosting: Boolean? = null,
    val proxy: Boolean? = null,
    val note: String = ""
)

internal data class EvaluatedIpPurity(
    val purity: IpPurity,
    val reason: String,
    val asn: String
)

internal data class SubscriptionMergeOutcome(
    val mergedAllNodes: List<ServerNode>,
    val syncedSubNodes: List<ServerNode>,
    val configChangedIds: Set<String>
)
