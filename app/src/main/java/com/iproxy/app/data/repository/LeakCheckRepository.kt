package com.iproxy.app.data.repository

import android.content.Context
import com.iproxy.app.core.util.AiShieldPolicy
import com.iproxy.app.core.util.CoreLogBuffer
import com.iproxy.app.core.util.DnsLeakCheck
import com.iproxy.app.core.util.DnsVerdict
import com.iproxy.app.core.util.IpPurity
import com.iproxy.app.core.util.LeakVerdict
import com.iproxy.app.core.util.LeakVerdictResult
import com.iproxy.app.core.xray.XrayConfigGenerator
import com.iproxy.app.data.local.AppStorage
import com.iproxy.app.data.model.AppSettings
import com.iproxy.app.data.model.ProxyCore
import com.iproxy.app.data.model.RoutingMode
import com.iproxy.app.data.model.VpnStatus
import com.iproxy.app.service.IVpnService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * 一键泄漏自检仓储：结构化并发校验直连基线、主代理出口、DNS 出口与模块连通性，
 * 并在启用 AI 专属固定出口时独立实测 `ai-proxy` 与其专用 DNS 通路，按高危规则执行硬熔断。
 */
internal class LeakCheckRepository(
    private val context: Context,
    private val storage: AppStorage,
    private val purityChecker: IpPurityChecker
) {

    private class SocksTunnelUnreachableException(cause: Throwable? = null) :
        IOException("SOCKS 隧道不可达", cause)

    private data class AiProbeSnapshot(
        val geo: ExitGeoInfo,
        val purity: EvaluatedIpPurity,
        val trustScore: Int?,
        val dns: DnsLeakCheck.RealDnsResult? = null,
        val dnsVerdictOverride: DnsVerdict? = null
    )

    suspend fun runLeakCheck(
        ipApiUrl: String = IpPurityChecker.DEFAULT_HTTPS_GEO_URL,
        directIpApiUrl: String = ipApiUrl,
        socksHost: String = "127.0.0.1",
        socksPort: Int? = null,
        dnsSocksPort: Int? = null,
        dnsResolverHost: String = DnsLeakCheck.CLOUDFLARE_DNS,
        dnsResolverPort: Int = DnsLeakCheck.DNS_PORT,
        aiSocksPort: Int? = null,
        aiIpApiUrl: String = ipApiUrl
    ): Result<LeakCheckResult> = withContext(Dispatchers.IO) {
        runCatching {
            val settings = storage.readSettingsSnapshotSync()
            val port = socksPort ?: settings.socksPort
            val currentNodes = storage.nodesFlow.value
            val selectedId = storage.selectedNodeIdFlow.value
            val testedNode = currentNodes.firstOrNull { it.id == selectedId } ?: currentNodes.firstOrNull()
            val probeMainDnsModule = dnsSocksPort == null &&
                dnsResolverHost == DnsLeakCheck.CLOUDFLARE_DNS &&
                settings.routingMode != RoutingMode.DIRECT

            val aiDedicatedId = settings.aiDedicatedNodeId.trim()
            val aiNodeCandidate = if (aiDedicatedId.isNotEmpty()) {
                currentNodes.firstOrNull { it.id == aiDedicatedId }
            } else {
                null
            }
            val aiDedicatedNode = aiNodeCandidate?.takeIf(AiShieldPolicy::isEligibleDedicatedNode)
            val shouldProbeAiExit = (settings.proxyCore == ProxyCore.XRAY || settings.proxyCore == ProxyCore.SING_BOX) &&
                settings.aiShieldEnabled &&
                aiDedicatedId.isNotEmpty() &&
                settings.routingMode != RoutingMode.DIRECT &&
                (aiNodeCandidate == null || aiDedicatedNode != null)
            val sameAsMainNode = aiDedicatedNode != null && testedNode != null && aiDedicatedNode.id == testedNode.id
            val shouldLaunchSeparateAiProbe = shouldProbeAiExit &&
                (!sameAsMainNode || aiSocksPort != null || aiIpApiUrl != ipApiUrl)
            val reuseMainExitAsAi = shouldProbeAiExit && sameAsMainNode && !shouldLaunchSeparateAiProbe
            val aiProbePort = aiSocksPort ?: XrayConfigGenerator.aiProbeSocksPort(settings)

            val hasPersonalKey = settings.iplocateApiKey.isNotBlank()
            val dnsPort = dnsSocksPort ?: DnsLeakCheck.probeSocksPort(settings)

            val socksClient = purityChecker.buildSocksHttpClient(socksHost, port, timeoutSeconds = 6L)
            val shortSocksClient = socksClient.newBuilder()
                .connectTimeout(4L, java.util.concurrent.TimeUnit.SECONDS)
                .readTimeout(4L, java.util.concurrent.TimeUnit.SECONDS)
                .build()
            val aiClient = if (shouldLaunchSeparateAiProbe) {
                purityChecker.buildSocksHttpClient(socksHost, aiProbePort, timeoutSeconds = 6L)
            } else {
                null
            }
            val fastAiClient = aiClient?.newBuilder()
                ?.connectTimeout(4L, java.util.concurrent.TimeUnit.SECONDS)
                ?.readTimeout(4L, java.util.concurrent.TimeUnit.SECONDS)
                ?.build()

            coroutineScope {
                val directIpDeferred = async {
                    purityChecker.queryDirectBaselineIp(directIpApiUrl)
                }
                val realDnsDeferred = async {
                    runCatching {
                        DnsLeakCheck.probeRealDns(socksHost, dnsPort, dnsResolverHost, dnsResolverPort)
                    }
                }
                val dnsModuleDeferred = async {
                    if (probeMainDnsModule) {
                        DnsLeakCheck.probeDnsModuleViaMainSocks(
                            socksHost = socksHost,
                            mainSocksPort = port,
                            remoteDns = settings.remoteDns,
                            expectFakeDns = settings.enableFakeDns,
                            resolverHost = dnsResolverHost,
                            resolverPort = dnsResolverPort
                        )
                    } else {
                        null
                    }
                }
                val aiProbeDeferred = if (shouldLaunchSeparateAiProbe && aiClient != null) {
                    async {
                        runCatching {
                            val aiGeo = purityChecker.fetchExitGeoInfo(aiClient, aiIpApiUrl, settings.iplocateApiKey)
                            val aiPurity = purityChecker.evaluatePurity(
                                geo = aiGeo,
                                hasPersonalKey = hasPersonalKey || purityChecker.isCustomGeoOverride(aiIpApiUrl)
                            )
                            val aiTrustDeferred = async {
                                fastAiClient?.let { purityChecker.fetchTrustScore(aiGeo.publicIp, it) }
                            }
                            val aiRealDnsDeferred = async {
                                runCatching {
                                    DnsLeakCheck.probeRealDns(
                                        socksHost = socksHost,
                                        socksPort = aiProbePort,
                                        resolverHost = dnsResolverHost,
                                        resolverPort = dnsResolverPort
                                    )
                                }.onFailure { err ->
                                    CoreLogBuffer.w(
                                        "LeakCheck",
                                        "AI 专属通道 DNS 探测失败: ${err.message ?: err.javaClass.simpleName}"
                                    )
                                }.getOrNull()
                            }
                            AiProbeSnapshot(
                                geo = aiGeo,
                                purity = aiPurity,
                                trustScore = aiTrustDeferred.await(),
                                dns = aiRealDnsDeferred.await()
                            )
                        }.onFailure { err ->
                            CoreLogBuffer.w("LeakCheck", "AI 专属出口探测失败: ${err.message ?: err.javaClass.simpleName}")
                        }.getOrNull()
                    }
                } else {
                    null
                }

                val exitGeo = try {
                    try {
                        purityChecker.fetchExitGeoInfo(socksClient, ipApiUrl, settings.iplocateApiKey)
                    } catch (err: IOException) {
                        if (!purityChecker.probeSocksReachable(socksHost, port)) {
                            throw SocksTunnelUnreachableException(err)
                        }
                        throw err
                    }
                } catch (_: SocksTunnelUnreachableException) {
                    realDnsDeferred.cancel()
                    dnsModuleDeferred.cancel()
                    aiProbeDeferred?.cancel()
                    val directIp = directIpDeferred.await()
                    return@coroutineScope LeakCheckResult(
                        publicIp = "",
                        country = "",
                        region = "",
                        city = "",
                        isp = "",
                        dnsServers = listOf(settings.remoteDns),
                        dnsMeasured = false,
                        directIp = directIp,
                        verdict = LeakVerdict.UNKNOWN,
                        verdictReason = "SOCKS 隧道不可达，无法验证流量是否泄漏",
                        dnsVerdict = DnsVerdict.NOT_MEASURED,
                        dnsVerdictReason = "隧道已死，未测 DNS",
                        dnsResolverIp = "",
                        dnsServerId = "",
                        checkedAtMs = System.currentTimeMillis(),
                        testedNodeId = testedNode?.id.orEmpty(),
                        testedNodeName = testedNode?.name.orEmpty(),
                        routingMode = settings.routingMode
                    )
                } catch (err: Throwable) {
                    directIpDeferred.cancel()
                    realDnsDeferred.cancel()
                    dnsModuleDeferred.cancel()
                    aiProbeDeferred?.cancel()
                    throw err
                }

                val trustScoreDeferred = async {
                    purityChecker.fetchTrustScore(exitGeo.publicIp, shortSocksClient)
                }
                val directIp = directIpDeferred.await()
                val realDnsAttempt = realDnsDeferred.await()
                val realDns = realDnsAttempt.getOrNull()
                val dnsModule = dnsModuleDeferred.await()
                val dnsModuleResolved = dnsModule?.status in
                    setOf(DnsLeakCheck.DnsModuleStatus.OK, DnsLeakCheck.DnsModuleStatus.FAKEDNS_ACTIVE)
                val trustScore = trustScoreDeferred.await()
                val measuredAi = aiProbeDeferred?.await()?.takeIf { it.geo.publicIp.isNotBlank() }

                val isDirectMode = settings.routingMode == RoutingMode.DIRECT
                val remoteDnsRisk = if (isDirectMode) null else DnsLeakCheck.assessRemoteDnsRisk(settings.remoteDns)
                val dnsModuleError = if (!isDirectMode && dnsModule?.status == DnsLeakCheck.DnsModuleStatus.FAILED) {
                    dnsModule.errorMessage
                } else {
                    null
                }

                CoreLogBuffer.i(
                    "LeakCheck",
                    "DNS 探测：whoami=${if (realDns?.whoamiIp != null) "已测到" else "未测到"}，" +
                        "解析服务器=${realDns?.serverId ?: "无"}" +
                        (dnsModule?.let { "，主模块=${it.summary}" } ?: "")
                )

                val dnsVerdictResult = DnsVerdict.decideWithDiagnostics(
                    exitIp = exitGeo.publicIp,
                    dnsIp = realDns?.whoamiIp,
                    directIp = directIp,
                    directMode = isDirectMode,
                    remoteDnsRisk = remoteDnsRisk,
                    dnsModuleError = dnsModuleError
                )
                val dnsVerdictReason = if (dnsVerdictResult.verdict == DnsVerdict.NOT_MEASURED &&
                    !isDirectMode && realDns?.whoamiIp == null
                ) {
                    val probeReason = DnsLeakCheck.describeProbeFailure(realDnsAttempt.exceptionOrNull())
                    if (dnsModuleResolved) {
                        val coreName = if (settings.proxyCore == ProxyCore.SING_BOX) "sing-box" else "Xray"
                        "$coreName 主 DNS 解析正常；DNS 出口 IP 未验证：$probeReason"
                    } else {
                        "DNS 未测出：$probeReason"
                    }
                } else {
                    dnsVerdictResult.reason
                }
                val verdictResult = if (isDirectMode) {
                    LeakVerdictResult(LeakVerdict.UNKNOWN, "当前为直连模式，不适用泄漏判断")
                } else {
                    LeakVerdict.decide(true, exitGeo.publicIp, directIp)
                }
                val purityResult = purityChecker.evaluatePurity(
                    geo = exitGeo,
                    hasPersonalKey = hasPersonalKey || purityChecker.isCustomGeoOverride(ipApiUrl)
                )
                val dnsPathSummary = buildDnsPathSummary(
                    settings = settings,
                    realDns = realDns,
                    dnsModule = dnsModule,
                    remoteDnsRisk = remoteDnsRisk
                )

                val aiSnapshot = measuredAi ?: if (reuseMainExitAsAi && exitGeo.publicIp.isNotBlank()) {
                    AiProbeSnapshot(
                        geo = exitGeo,
                        purity = purityResult,
                        trustScore = trustScore,
                        dns = realDns,
                        dnsVerdictOverride = dnsVerdictResult.verdict
                    )
                } else {
                    null
                }
                val aiExitMeasured = aiSnapshot != null
                val aiDnsVerdict = when {
                    aiSnapshot == null -> DnsVerdict.NOT_MEASURED
                    aiSnapshot.dnsVerdictOverride != null -> aiSnapshot.dnsVerdictOverride
                    else -> DnsVerdict.decideWithDiagnostics(
                        exitIp = aiSnapshot.geo.publicIp,
                        dnsIp = aiSnapshot.dns?.whoamiIp,
                        directIp = directIp,
                        directMode = isDirectMode,
                        remoteDnsRisk = remoteDnsRisk,
                        dnsModuleError = null
                    ).verdict
                }
                val aiDnsResolverIp = aiSnapshot?.dns?.whoamiIp.orEmpty()

                val hasActiveSeparateAiNode = aiDedicatedNode != null &&
                    settings.routingMode != RoutingMode.DIRECT &&
                    settings.aiShieldEnabled &&
                    aiDedicatedNode.id != testedNode?.id

                val riskCountry = if (aiSnapshot != null) {
                    effectiveRiskCountry(aiSnapshot.geo)
                } else {
                    effectiveRiskCountry(exitGeo)
                }
                val riskIp = aiSnapshot?.geo?.publicIp ?: exitGeo.publicIp

                if (!isDirectMode &&
                    settings.aiShieldEnabled &&
                    settings.aiHardFailClosed &&
                    riskIp.isNotBlank() &&
                    (aiExitMeasured || !hasActiveSeparateAiNode)
                ) {
                    var shouldReapplyForTrip = false
                    storage.updateSettings { cur ->
                        if (!cur.aiShieldEnabled || !cur.aiHardFailClosed || cur.routingMode == RoutingMode.DIRECT) {
                            return@updateSettings cur
                        }
                        val tripReason = AiShieldPolicy.evaluateCircuitTripReason(
                            country = riskCountry,
                            currentExitIp = riskIp,
                            pinnedExitIp = cur.aiPinnedExitIp
                        )
                        when {
                            tripReason != null -> {
                                if (!cur.aiCircuitTripped || cur.aiCircuitTrippedReason != tripReason) {
                                    if (!cur.aiCircuitTripped) shouldReapplyForTrip = true
                                    cur.copy(
                                        aiCircuitTripped = true,
                                        aiCircuitTrippedReason = tripReason
                                    )
                                } else {
                                    cur
                                }
                            }
                            cur.aiPinnedExitIp.isBlank() -> {
                                cur.copy(aiPinnedExitIp = riskIp.trim())
                            }
                            else -> cur
                        }
                    }
                    if (shouldReapplyForTrip) {
                        val vpnStatus = IVpnService.runtimeState.value.status
                        if (vpnStatus == VpnStatus.CONNECTED ||
                            vpnStatus == VpnStatus.CONNECTING ||
                            vpnStatus == VpnStatus.LOCKED
                        ) {
                            runCatching { IVpnService.reapply(context) }
                        }
                        CoreLogBuffer.w("AiShield", "AI 防封护盾检测到高危地区或出口 IP 漂移，已触发硬熔断")
                    }
                }

                LeakCheckResult(
                    publicIp = exitGeo.publicIp,
                    country = exitGeo.country,
                    region = exitGeo.region,
                    city = exitGeo.city,
                    isp = exitGeo.isp,
                    dnsServers = listOf(settings.remoteDns),
                    dnsMeasured = realDns?.whoamiIp != null,
                    directIp = directIp,
                    verdict = verdictResult.verdict,
                    verdictReason = verdictResult.reason,
                    dnsVerdict = dnsVerdictResult.verdict,
                    dnsVerdictReason = dnsVerdictReason,
                    dnsResolverIp = realDns?.whoamiIp.orEmpty(),
                    dnsServerId = realDns?.serverId.orEmpty(),
                    checkedAtMs = System.currentTimeMillis(),
                    ipPurity = purityResult.purity,
                    ipPurityReason = purityResult.reason,
                    ipAsn = purityResult.asn,
                    ipTrustScore = trustScore,
                    testedNodeId = testedNode?.id.orEmpty(),
                    testedNodeName = testedNode?.name.orEmpty(),
                    routingMode = settings.routingMode,
                    dnsModuleSummary = dnsPathSummary,
                    dnsModuleResolved = dnsModuleResolved,
                    countryCode = exitGeo.countryCode,
                    exitTimezone = exitGeo.timezone,
                    aiExitMeasured = aiExitMeasured,
                    aiExitNodeName = if (aiExitMeasured) {
                        aiDedicatedNode?.name?.ifBlank { aiDedicatedId } ?: aiDedicatedId
                    } else {
                        ""
                    },
                    aiPublicIp = aiSnapshot?.geo?.publicIp.orEmpty(),
                    aiCountry = aiSnapshot?.geo?.country.orEmpty(),
                    aiCountryCode = aiSnapshot?.geo?.countryCode.orEmpty(),
                    aiRegion = aiSnapshot?.geo?.region.orEmpty(),
                    aiCity = aiSnapshot?.geo?.city.orEmpty(),
                    aiIsp = aiSnapshot?.geo?.isp.orEmpty(),
                    aiAsn = aiSnapshot?.purity?.asn.orEmpty(),
                    aiTimezone = aiSnapshot?.geo?.timezone.orEmpty(),
                    aiIpPurity = aiSnapshot?.purity?.purity ?: IpPurity.UNKNOWN,
                    aiIpPurityReason = aiSnapshot?.purity?.reason.orEmpty(),
                    aiIpTrustScore = aiSnapshot?.trustScore,
                    aiDnsVerdict = aiDnsVerdict,
                    aiDnsResolverIp = aiDnsResolverIp
                )
            }
        }
    }

    private fun effectiveRiskCountry(geo: ExitGeoInfo): String = when {
        AiShieldPolicy.isUnsupportedRegion(geo.countryCode) -> geo.countryCode
        geo.country.isNotBlank() -> geo.country
        else -> geo.countryCode
    }

    private fun buildDnsPathSummary(
        settings: AppSettings,
        realDns: DnsLeakCheck.RealDnsResult?,
        dnsModule: DnsLeakCheck.DnsModuleProbeResult?,
        remoteDnsRisk: String?
    ): String {
        if (settings.routingMode == RoutingMode.DIRECT) {
            return "直连 DNS：${settings.directDns}"
        }
        val parts = mutableListOf<String>()
        if (!remoteDnsRisk.isNullOrBlank()) {
            parts += remoteDnsRisk
        } else if (dnsModule != null && dnsModule.summary.isNotBlank()) {
            parts += dnsModule.summary
        } else {
            parts += "境外 DNS：${settings.remoteDns}"
        }
        val pop = realDns?.serverId?.trim().orEmpty()
        if (pop.isNotBlank()) {
            parts += "出口 POP：$pop"
        }
        return parts.joinToString(" · ")
    }
}
