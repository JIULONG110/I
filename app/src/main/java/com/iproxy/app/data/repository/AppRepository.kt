package com.iproxy.app.data.repository

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.iproxy.app.core.parser.ShareLinkParser
import com.iproxy.app.core.parser.SubscriptionParser
import com.iproxy.app.core.util.CoreLogBuffer
import com.iproxy.app.core.util.DnsLeakCheck
import com.iproxy.app.core.util.DnsVerdict
import com.iproxy.app.core.util.DnsVerdictResult
import com.iproxy.app.core.util.IpPurity
import com.iproxy.app.core.util.LeakVerdict
import com.iproxy.app.core.util.LeakVerdictResult
import com.iproxy.app.core.xray.XrayConfigGenerator
import com.iproxy.app.data.local.AppStorage
import com.iproxy.app.data.model.AppSettings
import com.iproxy.app.data.model.RoutingMode
import com.iproxy.app.data.model.ProtocolType
import com.iproxy.app.data.model.ServerNode
import com.iproxy.app.data.model.Subscription
import com.iproxy.app.data.model.VpnStatus
import com.iproxy.app.service.IQuickTileService
import com.iproxy.app.service.IVpnService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import libv2ray.Libv2ray
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.FileInputStream
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.TimeUnit

/**
 * 已安装应用信息（用于分应用代理选择器）
 */
data class InstalledAppInfo(
    val packageName: String,
    val label: String,
    val isSystemApp: Boolean
)

/**
 * 泄漏自检结果
 *
 * @param dnsMeasured DNS 是否为实测结果；true 表示 whoami TXT 真查到了 IP，不再是只显示配置值
 * @param directIp 直连基线 IP（不走代理查到的设备真实 IP，用于和出口 IP 对照；拿不到时为空串）
 * @param verdict 结论：只有出口 IP 与直连基线 IP 都已知且不同时才是 NOT_LEAKED
 * @param verdictReason 结论的一句话原因
 * @param dnsVerdict DNS 结论：whoami TXT 查到的 IP 与出口 IP 对照的结果
 * @param dnsVerdictReason DNS 结论的一句话原因
 * @param dnsResolverIp whoami TXT 查到的 IP（未测出时为空串）
 * @param dnsServerId CHAOS TXT id.server 的返回值（未知时为空串，仅作“确实在和 Cloudflare 对话”的提示）
 * @param ipPurity 出口 IP 纯净度：机房 IP / 住宅 IP / 未测出（由 ip-api 的 hosting 标记判定）
 * @param ipPurityReason 纯净度结论的一句话原因
 * @param ipAsn 出口 IP 的 ASN 编号（例如 AS5650，未测出时为空串）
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
    // 出口 IP 信任分（0-100，ip.net.coffee 的 trust_score；null = 没测到）。
    val ipTrustScore: Int? = null
)

/**
 * 规则库更新结果：上游 release tag（拿不到时为空串）与本次更新时间
 */
data class GeoDbUpdateInfo(
    val tag: String,
    val updatedAtMs: Long
)

private data class GeoDbFile(val name: String, val minSizeBytes: Long)

/**
 * 核心业务仓库：统一管理节点、订阅拉取、真连接测速、规则库更新与系统应用列表
 */
class AppRepository(
    private val context: Context,
    val storage: AppStorage = AppStorage(context)
) {

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    val nodesFlow: StateFlow<List<ServerNode>> = storage.nodesFlow
    val subscriptionsFlow: StateFlow<List<Subscription>> = storage.subscriptionsFlow
    val selectedNodeIdFlow: StateFlow<String?> = storage.selectedNodeIdFlow
    val settingsFlow: Flow<AppSettings> = storage.settingsFlow

    fun selectNode(nodeId: String) {
        storage.setSelectedNodeIdSync(nodeId)
    }

    fun upsertNode(node: ServerNode) {
        val current = storage.readNodesSync().toMutableList()
        val idx = current.indexOfFirst { it.id == node.id }
        if (idx >= 0) {
            current[idx] = node
        } else {
            current.add(0, node)
        }
        storage.saveNodesSync(current)
        if (storage.getSelectedNodeIdSync() == null) {
            storage.setSelectedNodeIdSync(node.id)
        }
    }

    fun deleteNode(nodeId: String) {
        val remaining = storage.readNodesSync().filterNot { it.id == nodeId }
        storage.saveNodesSync(remaining)
        if (storage.getSelectedNodeIdSync() == nodeId) {
            storage.setSelectedNodeIdSync(remaining.firstOrNull()?.id)
        }
    }

    fun clearUnreachableNodes() {
        val remaining = storage.readNodesSync().filter { it.latencyMs == null || it.latencyMs > 0 }
        storage.saveNodesSync(remaining)
        if (remaining.none { it.id == storage.getSelectedNodeIdSync() }) {
            storage.setSelectedNodeIdSync(remaining.firstOrNull()?.id)
        }
    }

    /**
     * 节点排序：纯按真实延迟从快到慢（可用且延迟最低在前，未测速居中，超时不可达沉底）。
     */
    fun sortNodesByLatency() {
        val sorted = storage.readNodesSync().sortedWith(NODE_LATENCY_COMPARATOR)
        storage.saveNodesSync(sorted)
    }

    /**
     * 从任意文本（剪贴板/二维码内容）导入单条或多条节点；
     * 若检测到 http(s):// 订阅链接（非代理节点），自动作为订阅导入并拉取；
     * 节点列表自动去重，避免重复导入堆砌。
     */
    suspend fun importFromText(rawText: String): Result<Int> = withContext(Dispatchers.IO) {
        val trimmed = rawText.trim()
        if (trimmed.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("导入内容为空"))
        }

        val isSingleHttpSub = !trimmed.contains('\n') &&
            (trimmed.startsWith("http://", ignoreCase = true) ||
                trimmed.startsWith("https://", ignoreCase = true)) &&
            !trimmed.contains('@')

        if (isSingleHttpSub) {
            val sub = Subscription(
                name = "订阅 ${storage.readSubscriptionsSync().size + 1}",
                url = trimmed
            )
            return@withContext addAndRefreshSubscription(sub)
        }

        val parsed = SubscriptionParser.parseContent(trimmed)
        if (parsed.nodes.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("未能识别出有效的代理节点链接"))
        }

        val dedupedIncoming = deduplicateNodes(parsed.nodes)
        val existing = storage.readNodesSync()
        val existingLocalKeys = existing
            .filter { it.subscriptionId == null }
            .associateBy { nodeConnectionSignature(it) }

        val freshOnly = dedupedIncoming.filter { nodeConnectionSignature(it) !in existingLocalKeys }
        val merged = if (freshOnly.isNotEmpty()) {
            freshOnly + existing
        } else {
            existing
        }
        storage.saveNodesSync(merged)

        val targetFirstId = freshOnly.firstOrNull()?.id
            ?: dedupedIncoming.firstOrNull()?.let { existingLocalKeys[nodeConnectionSignature(it)]?.id }
            ?: merged.firstOrNull()?.id
        if (storage.getSelectedNodeIdSync() == null && targetFirstId != null) {
            storage.setSelectedNodeIdSync(targetFirstId)
        }

        val importedCount = if (freshOnly.isNotEmpty()) freshOnly.size else dedupedIncoming.size
        CoreLogBuffer.i("Import", "导入识别 ${dedupedIncoming.size} 个节点，新增去重后 $importedCount 个")
        Result.success(importedCount)
    }

    suspend fun addAndRefreshSubscription(sub: Subscription): Result<Int> {
        val list = storage.readSubscriptionsSync().toMutableList()
        val existingIdx = list.indexOfFirst { it.id == sub.id || it.url == sub.url }
        val targetSub = if (existingIdx >= 0) {
            sub.copy(id = list[existingIdx].id).also { list[existingIdx] = it }
        } else {
            sub.also { list.add(it) }
        }
        storage.saveSubscriptionsSync(list)
        return refreshSubscription(targetSub.id)
    }

    fun deleteSubscription(subId: String, removeNodes: Boolean = true) {
        val remainingSubs = storage.readSubscriptionsSync().filterNot { it.id == subId }
        storage.saveSubscriptionsSync(remainingSubs)
        if (removeNodes) {
            val remainingNodes = storage.readNodesSync().filterNot { it.subscriptionId == subId }
            storage.saveNodesSync(remainingNodes)
            if (remainingNodes.none { it.id == storage.getSelectedNodeIdSync() }) {
                storage.setSelectedNodeIdSync(remainingNodes.firstOrNull()?.id)
            }
        }
    }

    suspend fun refreshSubscription(subId: String): Result<Int> = withContext(Dispatchers.IO) {
        val subs = storage.readSubscriptionsSync().toMutableList()
        val index = subs.indexOfFirst { it.id == subId }
        if (index < 0) {
            return@withContext Result.failure(IllegalArgumentException("订阅不存在"))
        }
        val sub = subs[index]
        runCatching {
            val req = Request.Builder()
                .url(sub.url)
                .header("User-Agent", "I-Android/1.0 v2rayNG")
                .build()
            val (bodyText, userInfoHeader) = httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    error("服务器返回错误状态码: ${resp.code}")
                }
                val body = resp.body.string()
                val header = resp.header("Subscription-Userinfo")
                    ?: resp.header("subscription-userinfo")
                body to header
            }

            val parsed = SubscriptionParser.parseContent(
                rawBody = bodyText,
                subscriptionId = sub.id,
                userInfoHeader = userInfoHeader
            )
            if (parsed.nodes.isEmpty()) {
                error("订阅响应中未包含任何可解析的节点")
            }

            // 无损替换该订阅下节点：保留稳定 ID（保护选中项 / 策略组 / 链式代理）与未变更节点的延迟缓存，并自动去重
            val existingAll = storage.readNodesSync()
            val oldSelectedId = storage.getSelectedNodeIdSync()
            val mergeResult = mergeSubscriptionNodesLosslessly(
                existingNodes = existingAll,
                freshNodes = parsed.nodes,
                subscriptionId = sub.id
            )
            val merged = mergeResult.mergedAllNodes
            storage.saveNodesSync(merged)

            if (merged.none { it.id == oldSelectedId }) {
                storage.setSelectedNodeIdSync(mergeResult.syncedSubNodes.firstOrNull()?.id ?: merged.firstOrNull()?.id)
            }

            subs[index] = sub.copy(
                lastUpdatedAt = System.currentTimeMillis(),
                nodeCount = mergeResult.syncedSubNodes.size,
                uploadBytes = if (parsed.uploadBytes >= 0) parsed.uploadBytes else sub.uploadBytes,
                downloadBytes = if (parsed.downloadBytes >= 0) parsed.downloadBytes else sub.downloadBytes,
                totalBytes = if (parsed.totalBytes > 0) parsed.totalBytes else sub.totalBytes,
                expireTimestampSec = if (parsed.expireTimestampSec > 0) parsed.expireTimestampSec else sub.expireTimestampSec,
                lastError = null
            )
            storage.saveSubscriptionsSync(subs)
            CoreLogBuffer.i("Subscription", "订阅 [${sub.name}] 更新成功，共 ${mergeResult.syncedSubNodes.size} 个去重节点")

            val runtime = IVpnService.runtimeState.value
            val isVpnActive = runtime.status == VpnStatus.CONNECTED ||
                runtime.status == VpnStatus.CONNECTING ||
                runtime.status == VpnStatus.LOCKED
            val activeId = runtime.activeNodeId
            if (isVpnActive && activeId != null &&
                isActiveNodeAffectedBySub(activeId, sub.id, existingAll, merged, mergeResult.configChangedIds)
            ) {
                CoreLogBuffer.i("Subscription", "订阅 [${sub.name}] 变更影响当前连接节点，自动热重载隧道")
                runCatching { IVpnService.reapply(context.applicationContext) }
            }

            mergeResult.syncedSubNodes.size
        }.onFailure { err ->
            subs[index] = sub.copy(lastError = err.message ?: "更新失败")
            storage.saveSubscriptionsSync(subs)
            CoreLogBuffer.e("Subscription", "订阅 [${sub.name}] 更新失败", err)
        }
    }

    suspend fun refreshAllSubscriptions(): Int {
        val subs = storage.readSubscriptionsSync()
        var totalUpdated = 0
        for (sub in subs) {
            refreshSubscription(sub.id).onSuccess { totalUpdated += it }
        }
        return totalUpdated
    }

    /**
     * 使用 Xray 内核并发测速（真连接 HTTP 204 延迟），按 Throne 标准：
     * 每个节点请求两次延迟测试 URL，取第二次的时间。第一次是热身
     * （建连接、握手），第二次是连接稳了之后的真实延迟，更准。
     */
    suspend fun measureNodesDelay(nodeIds: List<String>? = null): Unit = withContext(Dispatchers.IO) {
        val settings = storage.getSettingsOnce()
        val assetDir = IVpnService.ensureXrayAssetsDirectory(context)
        val coreReady = runCatching {
            Libv2ray.initCoreEnv(assetDir.absolutePath, "")
        }.onFailure { err ->
            CoreLogBuffer.e("AppRepository", "初始化测速核心环境失败: ${err.message ?: err.javaClass.simpleName}")
        }.isSuccess
        if (!coreReady) return@withContext

        val allNodes = storage.readNodesSync()
        val targets = if (nodeIds == null) allNodes else allNodes.filter { it.id in nodeIds }
        val semaphore = Semaphore(10)

        val results = coroutineScope {
            targets.map { node ->
                async {
                    semaphore.withPermit {
                        val delayMs = runCatching {
                            val cfg = XrayConfigGenerator.generateSpeedTestConfig(node, settings, allNodes)
                            // 第一次热身，结果丢掉；第二次才是要的延迟。
                            runCatching { Libv2ray.measureOutboundDelay(cfg, settings.speedTestUrl) }
                            Libv2ray.measureOutboundDelay(cfg, settings.speedTestUrl)
                        }.getOrElse { -1L }
                        node.id to delayMs
                    }
                }
            }.awaitAll().toMap()
        }

        val now = System.currentTimeMillis()
        val updated = storage.readNodesSync().map { node ->
            val measured = results[node.id]
            if (measured != null) {
                node.copy(latencyMs = measured, lastTestedAt = now)
            } else {
                node
            }
        }
        storage.saveNodesSync(updated)
    }

    /**
     * 导入或订阅同步后自动静默测速并按延迟优选排序；
     * 若未连接且当前未选中或原选中节点已超时不可用，自动切到最快可达节点。
     */
    suspend fun measureAndPromoteNodes(targetNodeIds: List<String>? = null) = withContext(Dispatchers.IO) {
        measureNodesDelay(targetNodeIds)
        sortNodesByLatency()
        val nodes = storage.readNodesSync()
        if (nodes.isEmpty()) return@withContext
        val selectedId = storage.getSelectedNodeIdSync()
        val selectedNode = nodes.firstOrNull { it.id == selectedId }
        val isDisconnected = IVpnService.runtimeState.value.status == VpnStatus.DISCONNECTED ||
            IVpnService.runtimeState.value.status == VpnStatus.ERROR
        if (isDisconnected && (selectedNode == null || (selectedNode.latencyMs != null && selectedNode.latencyMs <= 0L))) {
            val fastestReachable = nodes.firstOrNull { it.latencyMs != null && it.latencyMs > 0L }
            if (fastestReachable != null && fastestReachable.id != selectedId) {
                storage.setSelectedNodeIdSync(fastestReachable.id)
                runCatching { IQuickTileService.requestTileSync(context.applicationContext) }
            }
        }
    }

    /** 直连查 ip.net.coffee 的 trust_score（0-100），用于单次泄漏自检，查不到返回 null。 */
    private fun fetchTrustScore(ip: String): Int? {
        return runCatching {
            httpClient.newCall(
                Request.Builder().url("https://ip.net.coffee/api/ip/lookup/$ip").build()
            ).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val obj = JsonParser.parseString(resp.body.string()).asJsonObject
                val score = obj.get("trust_score")?.asInt ?: return null
                if (score in 0..100) score else null
            }
        }.getOrNull()
    }

    /**
     * 一键泄漏自检：查两次，对照出结论。
     * (a) 直连查一次，拿到设备真实 IP 做基线；(b) 经本地 SOCKS5 入站
     * （与 TUN 转发同一条路：hev -> Xray SOCKS 入站 -> 代理出站）查一次，
     * 拿到出口 IP / 地理 / ISP；(c) 同样经 SOCKS 向 ns3.cloudflare.com
     * 查 whoami.cloudflare.com 的 TXT（即权威服务器看到的“是谁在问”），
     * 对照出口 IP 给出 DNS 结论，并顺带查 1.1.1.1 的 CHAOS TXT id.server
     * 确认确实在和 Cloudflare 对话。
     *
     * 关键点：App 自身进程的流量默认被 addDisallowedApplication 排除在 TUN 之外，
     * 直接发请求会走明文直连、永远显示真实 IP，所以直连请求正好做基线，
     * 出口请求必须显式走 SOCKS 代理。
     * ip-api.com 免费版只支持 HTTP（HTTPS 会返回 403），应用已放行明文流量。
     *
     * 结论规则（见 LeakVerdict.decide）：SOCKS 连不上 = 泄漏，作为成功结果返回；
     * 出口 IP 与直连 IP 一致 = 泄漏；两者都已知且不同 = 未泄漏；直连基线拿不到 =
     * 无法判断。只有真正的非隧道失败（ip-api 返回错误状态、响应解析不了）
     * 才走失败分支。
     *
     * @param ipApiUrl 出口查询地址（默认生产地址）；测试时指向本地假服务器
     * @param directIpApiUrl 直连基线查询地址（默认与 ipApiUrl 相同）；测试时指向另一个本地假服务器
     * @param socksHost SOCKS 主机（默认 127.0.0.1）；测试时指向本地 SOCKS 桩
     * @param socksPort SOCKS 端口（默认取设置里的 socksPort）；测试时指向本地 SOCKS 桩的端口
     * @param dnsSocksPort DNS 探测用的 SOCKS 端口（默认取探测专用入站端口，
     *   见 XrayConfigGenerator.dnsProbeSocksPort）；测试时指向本地 SOCKS 桩的端口
     * @param dnsResolverHost DNS 探测用的解析服务器（默认 1.1.1.1）；测试时指向本地假 DNS 服务器
     * @param dnsResolverPort DNS 探测用的端口（默认 53）；测试时指向本地假 DNS 服务器的端口
     */
    suspend fun runLeakCheck(
        ipApiUrl: String = IP_API_URL,
        directIpApiUrl: String = ipApiUrl,
        socksHost: String = "127.0.0.1",
        socksPort: Int? = null,
        dnsSocksPort: Int? = null,
        dnsResolverHost: String = DnsLeakCheck.CLOUDFLARE_DNS,
        dnsResolverPort: Int = DnsLeakCheck.DNS_PORT
    ): Result<LeakCheckResult> = withContext(Dispatchers.IO) {
        runCatching {
            val settings = storage.readSettingsSnapshotSync()
            val port = socksPort ?: settings.socksPort
            // DNS 探测走专用入站（见 dnsProbeSocksPort）：主 socks 入站的 53
            // 端口会被 DNS 模块拦截、TXT 一律回空包，探测永远测不出。

            val directClient = OkHttpClient.Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(10, TimeUnit.SECONDS)
                .build()
            val directIp = queryIpOnly(directClient, directIpApiUrl)

            val proxiedClient = OkHttpClient.Builder()
                .proxy(Proxy(Proxy.Type.SOCKS, InetSocketAddress(socksHost, port)))
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(10, TimeUnit.SECONDS)
                .build()

            val ipObj = try {
                fetchIpObject(proxiedClient, ipApiUrl)
            } catch (err: java.io.IOException) {
                // SOCKS 连不上 = 隧道已死 = 泄漏：作为成功结果返回，带结论，不走失败分支
                return@runCatching LeakCheckResult(
                    publicIp = "",
                    country = "",
                    region = "",
                    city = "",
                    isp = "",
                    dnsServers = listOf(settings.remoteDns),
                    dnsMeasured = false,
                    directIp = directIp ?: "",
                    verdict = LeakVerdict.LEAK_DETECTED,
                    verdictReason = "SOCKS 隧道不可达",
                    dnsVerdict = DnsVerdict.NOT_MEASURED,
                    dnsVerdictReason = "隧道已死，未测 DNS",
                    dnsResolverIp = "",
                    dnsServerId = "",
                    checkedAtMs = System.currentTimeMillis()
                )
            }
            val publicIp = ipObj.optString("query")
            if (publicIp.isBlank()) error("IP 查询未返回出口地址")

            // 真实 DNS 检测：向 ns3 要 whoami TXT，对照出口 IP；查不到/超时只标“未测出”，
            // 绝不影响隧道结论、绝不走失败分支。注意走探测专用 SOCKS 端口。
            val dnsPort = dnsSocksPort ?: XrayConfigGenerator.dnsProbeSocksPort(settings)
            val realDns = runCatching {
                DnsLeakCheck.probeRealDns(socksHost, dnsPort, dnsResolverHost, dnsResolverPort)
            }.getOrNull()
            // 诊断用：只记测没测到和解析服务器，不记 IP。
            CoreLogBuffer.i(
                "LeakCheck",
                "DNS 探测：whoami=${if (realDns?.whoamiIp != null) "已测到" else "未测到"}，" +
                    "解析服务器=${realDns?.serverId ?: "无"}"
            )
            val dnsVerdictResult = if (settings.routingMode == RoutingMode.DIRECT) {
                DnsVerdictResult(DnsVerdict.NOT_MEASURED, "当前为直连模式，不适用泄漏判断")
            } else {
                DnsVerdict.decide(publicIp, realDns?.whoamiIp, directIp, false)
            }

            val verdictResult = if (settings.routingMode == RoutingMode.DIRECT) {
                // 直连模式本来就不走代理，出口 IP 就是真实 IP，不适用泄漏判断
                LeakVerdictResult(LeakVerdict.UNKNOWN, "当前为直连模式，不适用泄漏判断")
            } else {
                LeakVerdict.decide(true, publicIp, directIp)
            }

            // IP 纯净度：ip-api 的 hosting 标记判定机房/住宅，as 字段取 ASN 编号。
            // 信任分：ip.net.coffee 的 trust_score，查不到就不显示。
            val purityResult = IpPurity.decide(ipObj.optBoolean("hosting"), ipObj.optBoolean("proxy"))
            val ipAsn = ipObj.optString("as").substringBefore(" ")
            val trustScore = fetchTrustScore(publicIp)

            LeakCheckResult(
                publicIp = publicIp,
                country = ipObj.optString("country"),
                region = ipObj.optString("regionName"),
                city = ipObj.optString("city"),
                isp = ipObj.optString("isp"),
                dnsServers = listOf(settings.remoteDns),
                dnsMeasured = realDns?.whoamiIp != null,
                directIp = directIp ?: "",
                verdict = verdictResult.verdict,
                verdictReason = verdictResult.reason,
                dnsVerdict = dnsVerdictResult.verdict,
                dnsVerdictReason = dnsVerdictResult.reason,
                dnsResolverIp = realDns?.whoamiIp ?: "",
                dnsServerId = realDns?.serverId ?: "",
                checkedAtMs = System.currentTimeMillis(),
                ipPurity = purityResult.purity,
                ipPurityReason = purityResult.reason,
                ipAsn = ipAsn,
                ipTrustScore = trustScore
            )
        }.onFailure { err ->
            CoreLogBuffer.e("LeakCheck", "泄漏自检失败: ${err.message}")
        }
    }

    /** 经指定客户端查 ip-api，返回解析后的 JSON；HTTP 错误 / 业务失败时抛错，连接失败时抛 IOException。 */
    private fun fetchIpObject(client: OkHttpClient, url: String): JsonObject {
        client.newCall(
            Request.Builder().url(url).build()
        ).execute().use { resp ->
            if (!resp.isSuccessful) {
                if (resp.code == 429) error("IP 查询被限流，请稍后再试")
                error("IP 查询失败（HTTP ${resp.code}）")
            }
            val obj = JsonParser.parseString(resp.body.string()).asJsonObject
            if (obj.optString("status") != "success") {
                error("IP 查询失败：${obj.optString("message", "未知错误")}")
            }
            return obj
        }
    }

    /** 只取 IP 字符串：任何失败（连不上、HTTP 错误、业务失败、解析失败）都返回 null，调用方按“基线未获得”处理。 */
    private fun queryIpOnly(client: OkHttpClient, url: String): String? {
        return try {
            client.newCall(
                Request.Builder().url(url).build()
            ).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val obj = JsonParser.parseString(resp.body.string()).asJsonObject
                if (obj.optString("status") != "success") return null
                obj.optString("query").ifBlank { return null }
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun JsonObject.optString(key: String, default: String = ""): String {
        val el = get(key) ?: return default
        return if (el.isJsonPrimitive) el.asString else default
    }

    private fun JsonObject.optBoolean(key: String): Boolean? {
        val el = get(key) ?: return null
        return if (el.isJsonPrimitive && el.asJsonPrimitive.isBoolean) el.asBoolean else null
    }

    /**
     * 在线更新最新的 geoip.dat 与 geosite.dat 分流规则库
     *
     * 多源 + 重试：直连 GitHub 失败时依次走 ghproxy 镜像，每个源最多 2 次。
     * 两个文件先全部下载到 .tmp 并校验通过，全部通过后才统一原子替换；
     * 任一文件失败，已下载的 .tmp 直接丢弃，旧文件原封不动。
     * 版本号取上游 release tag（下载跳转 URL 里带，或调 GitHub API 取）。
     */
    suspend fun updateGeoDatabases(): Result<GeoDbUpdateInfo> = withContext(Dispatchers.IO) {
        runCatching {
            val dir = IVpnService.ensureXrayAssetsDirectory(context)
            val files = listOf(
                GeoDbFile("geoip.dat", GEOIP_MIN_SIZE_BYTES),
                GeoDbFile("geosite.dat", GEOSITE_MIN_SIZE_BYTES)
            )
            val staged = files.map { file -> file to File(dir, "${file.name}.tmp") }
            try {
                val tag = staged.map { (file, tmp) -> downloadGeoDbFile(file, tmp) }
                    .firstOrNull { it.isNotBlank() } ?: fetchLatestGeoDbTag()
                staged.forEach { (file, tmp) ->
                    if (!tmp.renameTo(File(dir, file.name))) error("替换 ${file.name} 失败，旧规则库未动")
                }
                val info = GeoDbUpdateInfo(tag = tag, updatedAtMs = System.currentTimeMillis())
                runCatching { storage.setGeoDbLastUpdatedAtSync(info.updatedAtMs) }
                CoreLogBuffer.i("GeoData", "GeoIP 与 GeoSite 规则库已更新至最新版 (${info.tag})")
                info
            } catch (e: Throwable) {
                staged.forEach { (_, tmp) -> tmp.delete() }
                throw e
            }
        }
    }

    /**
     * 下载单个规则库文件：依次尝试直连 GitHub 与 ghproxy 镜像，每个源最多 2 次；
     * 写 .tmp 后校验大小与文件头（protobuf 首字节 0x0A），不通过直接报错。
     * 返回下载过程中观测到的上游 release tag（走镜像时拿不到，返回空串）。
     */
    private suspend fun downloadGeoDbFile(file: GeoDbFile, tmp: File): String {
        val path = "Loyalsoldier/v2ray-rules-dat/releases/latest/download/${file.name}"
        val sources = listOf(
            "https://github.com/$path",
            "https://ghproxy.net/https://github.com/$path",
            "https://gh-proxy.com/https://github.com/$path"
        )
        var lastFailure = ""
        var observedTag = ""
        for (source in sources) {
            repeat(GEO_DOWNLOAD_ATTEMPTS_PER_SOURCE) { attempt ->
                try {
                    val req = Request.Builder().url(source).build()
                    httpClient.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) error("下载 ${file.name} 失败: HTTP ${resp.code}")
                        if (observedTag.isBlank()) observedTag = extractGeoDbTag(resp)
                        tmp.outputStream().use { out -> resp.body.byteStream().copyTo(out) }
                    }
                    validateGeoDbFile(file, tmp)
                    CoreLogBuffer.i("GeoData", "${file.name} 已下载 (${tmp.length()} 字节，源: $source)")
                    return observedTag
                } catch (e: Throwable) {
                    lastFailure = e.message ?: e.javaClass.simpleName
                    tmp.delete()
                    if (attempt + 1 < GEO_DOWNLOAD_ATTEMPTS_PER_SOURCE) delay(GEO_DOWNLOAD_RETRY_DELAY_MS)
                }
            }
        }
        error("下载 ${file.name} 失败：$lastFailure")
    }

    /** 校验规则库文件：大小下限 + protobuf 文件头（GeoIP/GeoSite 列表首字段固定为 0x0A）。 */
    private fun validateGeoDbFile(file: GeoDbFile, tmp: File) {
        if (tmp.length() < file.minSizeBytes) error("${file.name} 下载不完整（${tmp.length()} 字节）")
        FileInputStream(tmp).use { input ->
            if (input.read() != 0x0A) error("${file.name} 内容异常：不是有效的规则库文件")
        }
    }

    /** 从下载响应的跳转链里取上游 release tag：最终 URL 或 302 Location 形如 …/releases/download/<tag>/geoip.dat。 */
    private fun extractGeoDbTag(resp: Response): String {
        var current: Response? = resp
        while (current != null) {
            extractTagFromGeoUrl(current.request.url.toString())
                .takeIf { it.isNotBlank() }?.let { return it }
            current.header("Location")?.let { location ->
                extractTagFromGeoUrl(location).takeIf { it.isNotBlank() }?.let { return it }
            }
            current = current.priorResponse
        }
        return ""
    }

    private fun extractTagFromGeoUrl(url: String): String {
        val marker = "/releases/download/"
        val idx = url.indexOf(marker)
        if (idx < 0) return ""
        val tag = url.substring(idx + marker.length).split("/").firstOrNull().orEmpty()
        return if (tag == "geoip.dat" || tag == "geosite.dat") "" else tag
    }

    /** 调 GitHub API 取 latest release 的 tag_name；拿不到返回空串，不影响已下载的更新本身。 */
    private fun fetchLatestGeoDbTag(): String {
        return runCatching {
            val req = Request.Builder()
                .url("https://api.github.com/repos/Loyalsoldier/v2ray-rules-dat/releases/latest")
                .header("Accept", "application/vnd.github+json")
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return ""
                val body = resp.body.string()
                JsonParser.parseString(body).asJsonObject.get("tag_name")
                    ?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
            }
        }.getOrDefault("")
    }

    /**
     * 读取手机已安装应用列表，供分应用代理配置使用
     */
    suspend fun loadInstalledApps(): List<InstalledAppInfo> = withContext(Dispatchers.IO) {
        val pm = context.packageManager
        val apps = pm.getInstalledApplications(PackageManager.GET_META_DATA)
        apps.filter { it.packageName != context.packageName }
            .map { info ->
                val isSystem = (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0
                val label = runCatching { pm.getApplicationLabel(info).toString() }
                    .getOrDefault(info.packageName)
                InstalledAppInfo(
                    packageName = info.packageName,
                    label = label,
                    isSystemApp = isSystem
                )
            }
            .sortedWith(compareBy<InstalledAppInfo> { it.isSystemApp }.thenBy { it.label.lowercase() })
    }

    fun exportNodeShareLink(node: ServerNode): String = ShareLinkParser.toShareLink(node)

    companion object {
        // ip-api.com 免费版只支持 HTTP（HTTPS 会返回 403），限流 45 次/分钟；
        // 一次自检固定发 2 次请求（直连基线 1 次 + 出口 1 次）。
        private const val IP_API_URL =
            "http://ip-api.com/json/?fields=status,message,country,regionName,city,isp,org,as,query,hosting,proxy"
        private const val GEO_DOWNLOAD_ATTEMPTS_PER_SOURCE = 2
        private const val GEO_DOWNLOAD_RETRY_DELAY_MS = 1000L
        // 校验下限依据：上游最新 release（202611292204）geoip.dat 16,676,025 字节、
        // geosite.dat 11,589,481 字节；下限取实际大小约一半，错误页/截断文件绝无可能通过。
        private const val GEOIP_MIN_SIZE_BYTES = 8_000_000L
        private const val GEOSITE_MIN_SIZE_BYTES = 5_000_000L

        internal data class SubscriptionMergeOutcome(
            val mergedAllNodes: List<ServerNode>,
            val syncedSubNodes: List<ServerNode>,
            val configChangedIds: Set<String>
        )

        internal val NODE_LATENCY_COMPARATOR: Comparator<ServerNode> =
            compareBy<ServerNode> {
                when {
                    it.latencyMs == null -> Long.MAX_VALUE - 1
                    it.latencyMs <= 0L -> Long.MAX_VALUE
                    else -> it.latencyMs
                }
            }.thenBy { it.name }

        internal fun sortByPureLatency(nodes: List<ServerNode>): List<ServerNode> =
            nodes.sortedWith(NODE_LATENCY_COMPARATOR)

        internal fun nodeConnectionSignature(node: ServerNode): String = listOf(
            node.protocol.name,
            node.server.trim().lowercase(),
            node.port.toString(),
            node.username.trim(),
            node.passwordOrUuid.trim(),
            node.method.trim(),
            node.encryption.trim(),
            node.flow.trim(),
            node.network.name,
            node.headerType.trim(),
            node.host.trim(),
            node.path.trim(),
            node.xhttpMode.trim(),
            node.grpcServiceName.trim(),
            node.security.name,
            node.sni.trim(),
            node.alpn.trim(),
            node.fingerprint.trim(),
            node.allowInsecure.toString(),
            node.pinSha256.trim(),
            node.realityPublicKey.trim(),
            node.realityShortId.trim(),
            node.hy2ObfsPassword.trim(),
            node.hy2PortHopping.trim(),
            node.wgPrivateKey.trim(),
            node.wgPublicKey.trim(),
            node.masquePath.trim(),
            node.masqueWarpPrivateKey.trim(),
            node.customRawJson.trim()
        ).joinToString("|")

        internal fun deduplicateNodes(nodes: List<ServerNode>): List<ServerNode> {
            val seen = LinkedHashSet<String>()
            val result = ArrayList<ServerNode>(nodes.size)
            for (node in nodes) {
                if (seen.add(nodeConnectionSignature(node))) {
                    result.add(node)
                }
            }
            return result
        }

        internal fun mergeSubscriptionNodesLosslessly(
            existingNodes: List<ServerNode>,
            freshNodes: List<ServerNode>,
            subscriptionId: String
        ): SubscriptionMergeOutcome {
            val otherNodes = existingNodes.filterNot { it.subscriptionId == subscriptionId }
            val oldSubNodes = existingNodes.filter { it.subscriptionId == subscriptionId }
            val availableOld = oldSubNodes.toMutableList()
            val dedupedFresh = deduplicateNodes(freshNodes)
            val changedIds = linkedSetOf<String>()

            val syncedSubNodes = dedupedFresh.map { fresh ->
                val freshSig = nodeConnectionSignature(fresh)
                val matchIdx = availableOld.indexOfFirst { old ->
                    nodeConnectionSignature(old) == freshSig && old.name == fresh.name
                }.takeIf { it >= 0 }
                    ?: availableOld.indexOfFirst { old ->
                        nodeConnectionSignature(old) == freshSig
                    }.takeIf { it >= 0 }
                    ?: availableOld.indexOfFirst { old ->
                        old.name == fresh.name && old.protocol == fresh.protocol
                    }

                if (matchIdx >= 0) {
                    val old = availableOld.removeAt(matchIdx)
                    val sameConn = nodeConnectionSignature(old) == freshSig
                    if (!sameConn) changedIds.add(old.id)
                    fresh.copy(
                        id = old.id,
                        latencyMs = if (sameConn) old.latencyMs else null,
                        lastTestedAt = if (sameConn) old.lastTestedAt else 0L
                    )
                } else {
                    fresh
                }
            }
            // 原节点从订阅中消失也标记为配置受影响
            availableOld.forEach { removed -> changedIds.add(removed.id) }

            return SubscriptionMergeOutcome(
                mergedAllNodes = otherNodes + syncedSubNodes,
                syncedSubNodes = syncedSubNodes,
                configChangedIds = changedIds
            )
        }

        internal fun isActiveNodeAffectedBySub(
            activeNodeId: String,
            subscriptionId: String,
            oldNodes: List<ServerNode>,
            newNodes: List<ServerNode>,
            changedIds: Set<String>
        ): Boolean {
            if (activeNodeId in changedIds) return true
            val newMap = newNodes.associateBy { it.id }
            val oldMap = oldNodes.associateBy { it.id }
            val active = newMap[activeNodeId] ?: oldMap[activeNodeId] ?: return true
            if (active.protocol == ProtocolType.POLICY_GROUP) {
                if (active.policySubscriptionId == subscriptionId || active.policySubscriptionId == "ALL") {
                    return true
                }
            }
            if (active.protocol == ProtocolType.POLICY_GROUP || active.protocol == ProtocolType.PROXY_CHAIN) {
                return active.childNodeIds.any { it in changedIds }
            }
            return false
        }
    }
}
