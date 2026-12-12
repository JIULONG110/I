package com.iproxy.app.data.repository

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.iproxy.app.core.parser.ShareLinkParser
import com.iproxy.app.core.parser.SubscriptionParser
import com.iproxy.app.core.util.AiShieldPolicy
import com.iproxy.app.core.util.CoreLogBuffer
import com.iproxy.app.core.util.CoreNodeEligibility
import com.iproxy.app.core.util.DnsLeakCheck
import com.iproxy.app.core.util.DnsVerdict
import com.iproxy.app.core.util.FormatUtils
import com.iproxy.app.core.util.HttpSecurity
import com.iproxy.app.core.util.HttpSecurity.hardenHttpsRedirects
import com.iproxy.app.core.util.IpPurity
import com.iproxy.app.core.util.IpPurityResult
import com.iproxy.app.core.util.LeakVerdict
import com.iproxy.app.core.util.LeakVerdictResult
import com.iproxy.app.core.xray.XrayConfigGenerator
import com.iproxy.app.data.local.AppStorage
import com.iproxy.app.data.model.AppSettings
import com.iproxy.app.data.model.ProtocolType
import com.iproxy.app.data.model.ProxyCore
import com.iproxy.app.data.model.RoutingMode
import com.iproxy.app.data.model.ServerNode
import com.iproxy.app.data.model.Subscription
import com.iproxy.app.data.model.TransportNetwork
import com.iproxy.app.data.model.VpnStatus
import com.iproxy.app.service.IQuickTileService
import com.iproxy.app.service.IVpnService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import libv2ray.CoreCallbackHandler
import libv2ray.CoreController
import libv2ray.Libv2ray
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * 已安装应用信息（用于分应用代理选择器）
 */
data class InstalledAppInfo(
    val packageName: String,
    val label: String,
    val isSystemApp: Boolean
)

data class ImportOutcome(val count: Int, val warnings: List<String> = emptyList())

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
 * @param dnsModuleResolved 当前内核的主 DNS 模块解析已成功；与 DNS 出口 IP 实测是两项独立结果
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

/**
 * 规则库更新结果：上游 release tag（拿不到时为空串）与本次更新时间
 */
data class GeoDbUpdateInfo(
    val tag: String,
    val updatedAtMs: Long
)

/**
 * 节点延迟测速实时进度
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
        .hardenHttpsRedirects()
        .build()

    // 串行化对节点/订阅的“读取-修改-写回”临界区，避免后台测速或并发订阅刷新互相覆盖；
    // 锁内只做微秒级内存与 MMKV 操作，绝不包含网络请求。
    private val nodeWriteLock = Any()
    private val subWriteLock = Any()

    val nodesFlow: StateFlow<List<ServerNode>> = storage.nodesFlow
    val subscriptionsFlow: StateFlow<List<Subscription>> = storage.subscriptionsFlow
    val selectedNodeIdFlow: StateFlow<String?> = storage.selectedNodeIdFlow
    val settingsFlow: Flow<AppSettings> = storage.settingsFlow

    fun selectNode(nodeId: String) {
        synchronized(nodeWriteLock) {
            val current = storage.readNodesSync()
            val index = current.indexOfFirst { it.id == nodeId }
            if (index > 0) {
                val reordered = buildList(current.size) {
                    add(current[index])
                    addAll(current.subList(0, index))
                    addAll(current.subList(index + 1, current.size))
                }
                storage.saveNodesSync(reordered)
            }
            storage.setSelectedNodeIdSync(nodeId)
        }
    }

    /** 切换 AI 专属固定出口节点，并自动清空旧的出口基线 IP 与硬熔断状态。 */
    suspend fun setAiDedicatedNode(nodeId: String) {
        storage.updateSettings { cur ->
            val trimmed = nodeId.trim()
            if (cur.aiDedicatedNodeId == trimmed) {
                cur
            } else {
                cur.copy(
                    aiDedicatedNodeId = trimmed,
                    aiPinnedExitIp = "",
                    aiCircuitTripped = false,
                    aiCircuitTrippedReason = ""
                )
            }
        }
    }

    fun upsertNode(node: ServerNode) {
        synchronized(nodeWriteLock) {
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
    }

    fun deleteNode(nodeId: String) {
        synchronized(nodeWriteLock) {
            val remaining = storage.readNodesSync().filterNot { it.id == nodeId }
            storage.saveNodesSync(remaining)
            if (storage.getSelectedNodeIdSync() == nodeId) {
                storage.setSelectedNodeIdSync(remaining.firstOrNull()?.id)
            }
        }
    }

    fun clearUnreachableNodes() {
        synchronized(nodeWriteLock) {
            val remaining = storage.readNodesSync().filter { it.latencyMs == null || it.latencyMs > 0 }
            storage.saveNodesSync(remaining)
            if (remaining.none { it.id == storage.getSelectedNodeIdSync() }) {
                storage.setSelectedNodeIdSync(remaining.firstOrNull()?.id)
            }
        }
    }

    /**
     * 节点排序：纯按真实延迟从快到慢（可用且延迟最低在前，未测速居中，超时不可达沉底）。
     */
    fun sortNodesByLatency() {
        synchronized(nodeWriteLock) {
            val sorted = storage.readNodesSync().sortedWith(NODE_LATENCY_COMPARATOR)
            storage.saveNodesSync(sorted)
        }
    }

    /**
     * 从任意文本（剪贴板/二维码内容）导入单条或多条节点；
     * 若检测到 http(s):// 订阅链接（非代理节点），自动作为订阅导入并拉取；
     * 节点列表自动去重，避免重复导入堆砌。
     */
    suspend fun importFromText(rawText: String): Result<ImportOutcome> = withContext(Dispatchers.IO) {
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
            return@withContext addAndRefreshSubscription(sub).map { ImportOutcome(it) }
        }

        val parsed = SubscriptionParser.parseContent(trimmed)
        if (parsed.nodes.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("未能识别出有效的代理节点链接"))
        }

        val dedupedIncoming = deduplicateNodes(parsed.nodes)
        val (merged, importedCount) = synchronized(nodeWriteLock) {
            val existing = storage.readNodesSync()
            val existingLocalKeys = existing
                .filter { it.subscriptionId == null }
                .associateBy { nodeConnectionSignature(it) }

            val freshOnly = dedupedIncoming.filter { nodeConnectionSignature(it) !in existingLocalKeys }
            val nextMerged = if (freshOnly.isNotEmpty()) {
                freshOnly + existing
            } else {
                existing
            }
            storage.saveNodesSync(nextMerged)

            val targetFirstId = freshOnly.firstOrNull()?.id
                ?: dedupedIncoming.firstOrNull()?.let { existingLocalKeys[nodeConnectionSignature(it)]?.id }
                ?: nextMerged.firstOrNull()?.id
            if (storage.getSelectedNodeIdSync() == null && targetFirstId != null) {
                storage.setSelectedNodeIdSync(targetFirstId)
            }
            nextMerged to (if (freshOnly.isNotEmpty()) freshOnly.size else dedupedIncoming.size)
        }

        CoreLogBuffer.i("Import", "导入识别 ${dedupedIncoming.size} 个节点，新增去重后 $importedCount 个（总计 ${merged.size}）")
        parsed.warnings.forEach { CoreLogBuffer.w("Import", it) }
        Result.success(ImportOutcome(importedCount, parsed.warnings))
    }

    suspend fun addAndRefreshSubscription(sub: Subscription): Result<Int> {
        val cleanUrl = sub.url.trim()
        if (!cleanUrl.startsWith("https://", ignoreCase = true) &&
            !cleanUrl.startsWith("http://", ignoreCase = true)
        ) {
            return Result.failure(IllegalArgumentException("订阅地址必须以 https:// 或 http:// 开头"))
        }
        val normalizedSub = sub.copy(url = cleanUrl)
        val targetSub = synchronized(subWriteLock) {
            val list = storage.readSubscriptionsSync().toMutableList()
            val existingIdx = list.indexOfFirst { it.id == normalizedSub.id || it.url == normalizedSub.url }
            val next = if (existingIdx >= 0) {
                normalizedSub.copy(id = list[existingIdx].id).also { list[existingIdx] = it }
            } else {
                normalizedSub.also { list.add(it) }
            }
            storage.saveSubscriptionsSync(list)
            next
        }
        return refreshSubscription(targetSub.id)
    }

    /**
     * 原地编辑已有订阅（保留订阅 ID、流量统计、节点数量与现有节点）；
     * 若 URL 发生变化且 [refreshIfUrlChanged] 为 true，则自动拉取新订阅内容并映射返回节点数。
     */
    suspend fun updateSubscription(
        subId: String,
        name: String,
        url: String,
        autoUpdateEnabled: Boolean,
        refreshIfUrlChanged: Boolean = true
    ): Result<Int?> = withContext(Dispatchers.IO) {
        val cleanUrl = url.trim()
        if (cleanUrl.isEmpty() ||
            (!cleanUrl.startsWith("https://", ignoreCase = true) &&
                !cleanUrl.startsWith("http://", ignoreCase = true))
        ) {
            return@withContext Result.failure(
                IllegalArgumentException("订阅地址必须以 https:// 或 http:// 开头")
            )
        }
        val parsedUri = runCatching { URI(cleanUrl) }.getOrNull()
        val authority = cleanUrl.substringAfter("://", "")
            .substringBefore('/')
            .substringBefore('?')
            .substringBefore('#')
        if (parsedUri?.host.isNullOrBlank() && authority.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("订阅地址格式无效"))
        }

        val cleanName = name.trim()
        val updateOutcome: Result<Pair<String, Boolean>> = synchronized(subWriteLock) {
            val list = storage.readSubscriptionsSync().toMutableList()
            val idx = list.indexOfFirst { it.id == subId }
            if (idx < 0) {
                Result.failure(IllegalArgumentException("订阅不存在"))
            } else {
                val duplicate = list.firstOrNull { it.id != subId && it.url.trim() == cleanUrl }
                if (duplicate != null) {
                    Result.failure(
                        IllegalArgumentException("该订阅地址已被「${duplicate.name}」使用")
                    )
                } else {
                    val current = list[idx]
                    val urlChanged = current.url.trim() != cleanUrl
                    val nextName = cleanName.ifBlank { current.name.ifBlank { "我的订阅" } }
                    list[idx] = current.copy(
                        name = nextName,
                        url = cleanUrl,
                        autoUpdateEnabled = autoUpdateEnabled,
                        lastError = if (urlChanged) null else current.lastError
                    )
                    storage.saveSubscriptionsSync(list)
                    Result.success(nextName to urlChanged)
                }
            }
        }

        val (updatedName, urlChanged) = updateOutcome.getOrElse { err ->
            return@withContext Result.failure(err)
        }

        if (urlChanged && refreshIfUrlChanged) {
            refreshSubscription(subId).map { it }
        } else {
            CoreLogBuffer.i("Subscription", "订阅 [$updatedName] 配置已更新")
            Result.success(null)
        }
    }

    fun deleteSubscription(subId: String, removeNodes: Boolean = true) {
        synchronized(subWriteLock) {
            val remainingSubs = storage.readSubscriptionsSync().filterNot { it.id == subId }
            storage.saveSubscriptionsSync(remainingSubs)
        }
        if (removeNodes) {
            synchronized(nodeWriteLock) {
                val remainingNodes = storage.readNodesSync().filterNot { it.subscriptionId == subId }
                storage.saveNodesSync(remainingNodes)
                if (remainingNodes.none { it.id == storage.getSelectedNodeIdSync() }) {
                    storage.setSelectedNodeIdSync(remainingNodes.firstOrNull()?.id)
                }
            }
        }
    }

    /**
     * 订阅到期 / 流量耗尽清理：任一订阅到期（expireTimestampSec 已过）或流量用完
     * （remainingBytes == 0），直接清除全部节点与全部订阅 URL，并断开当前连接。
     * 在每次订阅刷新后与启动时各检查一次；刷新失败时也按已存数据检查
     * （过期订阅可能直接返回错误）。
     *
     * @return true 表示执行了清理
     */
    fun clearAllIfAnySubscriptionExhaustedOrExpired(): Boolean {
        val subs = synchronized(subWriteLock) { storage.readSubscriptionsSync() }
        if (subs.isEmpty()) return false
        val nowSec = System.currentTimeMillis() / 1000
        val triggered = subs.any { sub ->
            (sub.expireTimestampSec > 0 && nowSec >= sub.expireTimestampSec) ||
                sub.remainingBytes == 0L
        }
        if (!triggered) return false
        synchronized(nodeWriteLock) {
            storage.saveNodesSync(emptyList())
            storage.setSelectedNodeIdSync(null)
        }
        synchronized(subWriteLock) {
            storage.saveSubscriptionsSync(emptyList())
        }
        val runtime = IVpnService.runtimeState.value
        if (runtime.status == VpnStatus.CONNECTED ||
            runtime.status == VpnStatus.CONNECTING ||
            runtime.status == VpnStatus.LOCKED
        ) {
            runCatching { IVpnService.stop(context.applicationContext) }
        }
        CoreLogBuffer.i("Subscription", "订阅已到期或流量用完，已清除全部节点与订阅 URL")
        return true
    }

    suspend fun refreshSubscription(subId: String): Result<Int> = withContext(Dispatchers.IO) {
        val initialSub = synchronized(subWriteLock) {
            storage.readSubscriptionsSync().firstOrNull { it.id == subId }
        } ?: return@withContext Result.failure(IllegalArgumentException("订阅不存在"))

        runCatching {
            val targetUrl = initialSub.url.trim()
            if (!targetUrl.startsWith("https://", ignoreCase = true) &&
                !targetUrl.startsWith("http://", ignoreCase = true)
            ) {
                error("订阅地址协议不受支持，请使用 https:// 订阅链接")
            }
            val req = Request.Builder()
                .url(targetUrl)
                .header("User-Agent", "I-Android/1.0 v2rayNG")
                .build()
            val (bodyText, userInfoHeader) = httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    error("服务器返回错误状态码: ${resp.code}")
                }
                val body = HttpSecurity.readBoundedString(resp, MAX_SUBSCRIPTION_BYTES)
                val header = resp.header("Subscription-Userinfo")
                    ?: resp.header("subscription-userinfo")
                body to header
            }

            val parsed = SubscriptionParser.parseContent(
                rawBody = bodyText,
                subscriptionId = initialSub.id,
                userInfoHeader = userInfoHeader
            )
            if (parsed.nodes.isEmpty()) {
                error("订阅响应中未包含任何可解析的节点")
            }
            parsed.warnings.forEach { CoreLogBuffer.w("Subscription", it) }

            // 无损替换该订阅下节点：保留稳定 ID（保护选中项 / 策略组 / 链式代理）与未变更节点的延迟缓存，并自动去重
            val (existingAll, merged, mergeResult) = synchronized(nodeWriteLock) {
                val curAll = storage.readNodesSync()
                val oldSelectedId = storage.getSelectedNodeIdSync()
                val outcome = mergeSubscriptionNodesLosslessly(
                    existingNodes = curAll,
                    freshNodes = parsed.nodes,
                    subscriptionId = initialSub.id
                )
                val nextMerged = outcome.mergedAllNodes
                storage.saveNodesSync(nextMerged)
                if (nextMerged.none { it.id == oldSelectedId }) {
                    storage.setSelectedNodeIdSync(outcome.syncedSubNodes.firstOrNull()?.id ?: nextMerged.firstOrNull()?.id)
                }
                Triple(curAll, nextMerged, outcome)
            }

            if (mergeResult.syncedSubNodes.any { it.protocol == ProtocolType.CUSTOM_JSON }) {
                storage.markCustomSubscriptionNoticePending()
            }

            synchronized(subWriteLock) {
                val subs = storage.readSubscriptionsSync().toMutableList()
                val idx = subs.indexOfFirst { it.id == initialSub.id }
                if (idx >= 0) {
                    val cur = subs[idx]
                    subs[idx] = cur.copy(
                        lastUpdatedAt = System.currentTimeMillis(),
                        nodeCount = mergeResult.syncedSubNodes.size,
                        uploadBytes = if (parsed.uploadBytes >= 0) parsed.uploadBytes else cur.uploadBytes,
                        downloadBytes = if (parsed.downloadBytes >= 0) parsed.downloadBytes else cur.downloadBytes,
                        totalBytes = if (parsed.totalBytes > 0) parsed.totalBytes else cur.totalBytes,
                        expireTimestampSec = if (parsed.expireTimestampSec > 0) parsed.expireTimestampSec else cur.expireTimestampSec,
                        lastError = null
                    )
                    storage.saveSubscriptionsSync(subs)
                }
            }
            CoreLogBuffer.i("Subscription", "订阅 [${initialSub.name}] 更新成功，共 ${mergeResult.syncedSubNodes.size} 个去重节点")

            val runtime = IVpnService.runtimeState.value
            val isVpnActive = runtime.status == VpnStatus.CONNECTED ||
                runtime.status == VpnStatus.CONNECTING ||
                runtime.status == VpnStatus.LOCKED
            val activeId = runtime.activeNodeId
            if (isVpnActive && activeId != null &&
                isActiveNodeAffectedBySub(activeId, initialSub.id, existingAll, merged, mergeResult.configChangedIds)
            ) {
                CoreLogBuffer.i("Subscription", "订阅 [${initialSub.name}] 变更影响当前连接节点，自动热重载隧道")
                runCatching { IVpnService.reapply(context.applicationContext) }
            }

            mergeResult.syncedSubNodes.size
        }.onFailure { err ->
            val rawMsg = err.message.orEmpty()
            val safeErrorMsg = if (rawMsg.contains("CLEARTEXT", ignoreCase = true)) {
                "出于安全策略已禁止明文 HTTP 远程订阅，请改用 HTTPS 订阅链接（仅本机 127.0.0.1/localhost 允许 HTTP）"
            } else {
                FormatUtils.redactSensitiveText(
                    rawMsg.replace(initialSub.url, FormatUtils.maskUrlForLog(initialSub.url))
                ).ifBlank { "更新失败" }
            }
            synchronized(subWriteLock) {
                val subs = storage.readSubscriptionsSync().toMutableList()
                val idx = subs.indexOfFirst { it.id == initialSub.id }
                if (idx >= 0) {
                    subs[idx] = subs[idx].copy(lastError = safeErrorMsg)
                    storage.saveSubscriptionsSync(subs)
                }
            }
            CoreLogBuffer.e("Subscription", "订阅 [${initialSub.name}] 更新失败: $safeErrorMsg")
        }.also {
            // 刷新后按最新数据检查：到期或流量用完则清除全部节点与订阅 URL
            clearAllIfAnySubscriptionExhaustedOrExpired()
        }
    }

    suspend fun refreshAllSubscriptions(): Int = coroutineScope {
        val subs = synchronized(subWriteLock) { storage.readSubscriptionsSync() }
        if (subs.isEmpty()) return@coroutineScope 0
        val semaphore = Semaphore(4)
        subs.map { sub ->
            async {
                semaphore.withPermit {
                    refreshSubscription(sub.id).getOrDefault(0)
                }
            }
        }.awaitAll().sum()
    }

    /**
     * 使用 Xray 内核并发测速（真连接 HTTP 204 延迟），按 Throne 标准：
     * 每个节点请求两次延迟测试 URL，取第二次的时间。第一次是热身
     * （建连接、握手），第二次是连接稳了之后的真实延迟，更准。
     *
     * 每完成一个节点立即持久化延迟与测速时间并单调回调 [onProgress]，支持协程协作取消。
     */
    suspend fun measureNodesDelay(
        nodeIds: List<String>? = null,
        onProgress: (LatencyTestProgress) -> Unit = {}
    ): Unit = measureNodesDelayWithEnv(
        nodeIds = nodeIds,
        onProgress = onProgress
    )

    internal suspend fun measureNodesDelayWithEnv(
        nodeIds: List<String>? = null,
        onProgress: (LatencyTestProgress) -> Unit = {},
        prepareCoreEnv: () -> Boolean = {
            val assetDir = IVpnService.ensureXrayAssetsDirectory(context)
            try {
                Libv2ray.initCoreEnv(assetDir.absolutePath, "")
                true
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                CoreLogBuffer.e("AppRepository", "初始化测速核心环境失败: ${err.message ?: err.javaClass.simpleName}")
                false
            }
        },
        probeAttempt: suspend (node: ServerNode, configJson: String, testUrl: String) -> Long = { _, cfg, url ->
            Libv2ray.measureOutboundDelay(cfg, url)
        }
    ): Unit = withContext(Dispatchers.IO) {
        currentCoroutineContext().ensureActive()
        val settings = storage.getSettingsOnce()
        currentCoroutineContext().ensureActive()

        val allNodes = synchronized(nodeWriteLock) { storage.readNodesSync() }
        val targetSet = nodeIds?.toSet()
        val targets = if (targetSet == null) allNodes else allNodes.filter { it.id in targetSet }
        val total = targets.size
        if (total == 0) return@withContext

        check(prepareCoreEnv()) { "初始化测速核心环境失败" }
        currentCoroutineContext().ensureActive()

        val semaphore = Semaphore(10)
        val completed = AtomicInteger(0)
        val progressLock = Any()

        coroutineScope {
            targets.map { node ->
                async {
                    currentCoroutineContext().ensureActive()
                    semaphore.withPermit {
                        currentCoroutineContext().ensureActive()
                        val delayMs = try {
                            val cfg = XrayConfigGenerator.generateSpeedTestConfig(node, settings, allNodes)
                            currentCoroutineContext().ensureActive()
                            // 第一次热身（建连与握手），若已超时/不可达则直接跳过二次测试，将失效节点测速耗时减半。
                            val warmup = try {
                                probeAttempt(node, cfg, settings.speedTestUrl)
                            } catch (ce: CancellationException) {
                                throw ce
                            } catch (_: Throwable) {
                                -1L
                            }
                            currentCoroutineContext().ensureActive()
                            if (warmup > 0L) {
                                try {
                                    probeAttempt(node, cfg, settings.speedTestUrl)
                                } catch (ce: CancellationException) {
                                    throw ce
                                } catch (_: Throwable) {
                                    -1L
                                }
                            } else {
                                -1L
                            }
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (_: Throwable) {
                            -1L
                        }

                        val callerContext = currentCoroutineContext()
                        callerContext.ensureActive()
                        val now = System.currentTimeMillis()
                        synchronized(nodeWriteLock) {
                            callerContext.ensureActive()
                            val updated = storage.readNodesSync().map { item ->
                                if (item.id == node.id) {
                                    item.copy(latencyMs = delayMs, lastTestedAt = now)
                                } else {
                                    item
                                }
                            }
                            storage.saveNodesSync(updated)
                        }

                        callerContext.ensureActive()
                        synchronized(progressLock) {
                            callerContext.ensureActive()
                            val done = completed.incrementAndGet()
                            onProgress(
                                LatencyTestProgress(
                                    completed = done,
                                    total = total,
                                    latestNodeId = node.id,
                                    latestLatencyMs = delayMs
                                )
                            )
                        }
                    }
                }
            }.awaitAll()
        }
    }

    internal interface StandaloneCoreHandle {
        val isStopped: Boolean
        fun stop()
    }

    /**
     * 为单个节点（含策略组/链式代理）拉起独立隔离的回环 SOCKS5 入站并执行 HTTPS 带宽测速。
     * 每 ~300ms 通过 [onSpeedUpdate] 回调实时速率 (Mbps)，支持协程取消并保证在 finally 中停止核心。
     */
    suspend fun measureNodeBandwidth(
        nodeId: String,
        testUrl: String = DEFAULT_BANDWIDTH_TEST_URL,
        maxDurationMs: Long = 10_000L,
        onSpeedUpdate: (Double) -> Unit = {}
    ): Result<Double> = measureNodeBandwidthInternal(
        nodeId = nodeId,
        testUrl = testUrl,
        maxDurationMs = maxDurationMs,
        onSpeedUpdate = onSpeedUpdate
    )

    internal suspend fun measureNodeBandwidthInternal(
        nodeId: String,
        testUrl: String = DEFAULT_BANDWIDTH_TEST_URL,
        maxDurationMs: Long = 10_000L,
        onSpeedUpdate: (Double) -> Unit = {},
        prepareCoreEnv: () -> Boolean = {
            val assetDir = IVpnService.ensureXrayAssetsDirectory(context)
            try {
                Libv2ray.initCoreEnv(assetDir.absolutePath, "")
                true
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                CoreLogBuffer.e("BandwidthTest", "初始化测速核心环境失败", err)
                false
            }
        },
        allocateLoopbackPort: () -> Int = {
            ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
        },
        startStandaloneCore: (configJson: String) -> StandaloneCoreHandle = { configJson ->
            val stopped = AtomicBoolean(false)
            val controller: CoreController = Libv2ray.newCoreController(object : CoreCallbackHandler {
                override fun startup(): Long = 0L

                override fun shutdown(): Long {
                    stopped.set(true)
                    return 0L
                }

                override fun onEmitStatus(status: Long, message: String?): Long = 0L
            })
            try {
                controller.startLoop(configJson, 0)
            } catch (t: Throwable) {
                runCatching { controller.stopLoop() }
                throw t
            }
            object : StandaloneCoreHandle {
                override val isStopped: Boolean get() = stopped.get()
                override fun stop() {
                    runCatching { controller.stopLoop() }
                }
            }
        },
        probeSocksReady: (port: Int) -> Boolean = { port ->
            probeSocksNoAuth("127.0.0.1", port, 200)
        },
        clientConfigurator: (OkHttpClient.Builder) -> Unit = {}
    ): Result<Double> = withContext(Dispatchers.IO) {
        currentCoroutineContext().ensureActive()

        val cleanUrl = testUrl.trim()
        val parsedUri = runCatching { URI(cleanUrl) }.getOrNull()
        if (!cleanUrl.startsWith("https://", ignoreCase = true) || parsedUri?.host.isNullOrBlank()) {
            return@withContext Result.failure(
                IllegalArgumentException("带宽测速地址必须使用有效的 HTTPS 链接")
            )
        }
        if (maxDurationMs <= 0L) {
            return@withContext Result.failure(
                IllegalArgumentException("测速时长必须大于 0")
            )
        }

        val settings = storage.getSettingsOnce()
        val allNodes = synchronized(nodeWriteLock) { storage.readNodesSync() }
        val targetNode = allNodes.firstOrNull { it.id == nodeId }
            ?: return@withContext Result.failure(IllegalArgumentException("节点不存在"))

        val candidateUrls = if (cleanUrl == DEFAULT_BANDWIDTH_TEST_URL) {
            listOf(DEFAULT_BANDWIDTH_TEST_URL, FALLBACK_BANDWIDTH_TEST_URL)
        } else {
            listOf(cleanUrl)
        }

        var coreHandle: StandaloneCoreHandle? = null
        var downloadClient: OkHttpClient? = null

        try {
            currentCoroutineContext().ensureActive()
            if (!prepareCoreEnv()) {
                return@withContext Result.failure(IllegalStateException("初始化测速核心环境失败"))
            }
            currentCoroutineContext().ensureActive()

            val socksPort = allocateLoopbackPort()
            val configJson = XrayConfigGenerator.generateStandaloneSocksConfig(
                node = targetNode,
                settings = settings,
                allNodes = allNodes,
                socksPort = socksPort
            )
            currentCoroutineContext().ensureActive()

            val startedHandle = startStandaloneCore(configJson)
            coreHandle = startedHandle

            waitForStandaloneSocksReady(
                socksPort = socksPort,
                isStopped = { startedHandle.isStopped },
                probeSocksReady = probeSocksReady
            )
            currentCoroutineContext().ensureActive()

            val readTimeoutMs = minOf(8_000L, maxDurationMs.coerceAtLeast(1_000L))
            val client = OkHttpClient.Builder()
                .proxy(Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", socksPort)))
                .connectTimeout(8, TimeUnit.SECONDS)
                .readTimeout(readTimeoutMs, TimeUnit.MILLISECONDS)
                .followRedirects(true)
                .hardenHttpsRedirects()
                .apply(clientConfigurator)
                .build()
            downloadClient = client

            var finalMbps: Double? = null
            var lastError: Throwable? = null
            val maxDurationNs = TimeUnit.MILLISECONDS.toNanos(maxDurationMs)

            for (candidateUrl in candidateUrls) {
                currentCoroutineContext().ensureActive()
                var bytesTransferred = 0L
                try {
                    val request = Request.Builder()
                        .url(candidateUrl)
                        .header("User-Agent", "I-Android/1.0")
                        .header("Accept-Encoding", "identity")
                        .build()
                    val call = client.newCall(request)
                    val completedMbps = coroutineScope {
                        val callFinished = AtomicBoolean(false)
                        // UNDISPATCHED + Dispatchers.Unconfined 确保取消信号立即中断阻塞中的 call.execute()/read()。
                        val cancelWatcher = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
                            try {
                                awaitCancellation()
                            } finally {
                                if (!callFinished.get()) {
                                    call.cancel()
                                }
                            }
                        }
                        try {
                            call.execute().use { resp ->
                                currentCoroutineContext().ensureActive()
                                if (!resp.isSuccessful) {
                                    error("测速服务器返回 HTTP ${resp.code}")
                                }
                                val input = resp.body.byteStream()
                                val buffer = ByteArray(64 * 1024)
                                val startNs = System.nanoTime()
                                var lastUpdateNs = startNs

                                while (true) {
                                    currentCoroutineContext().ensureActive()
                                    if (System.nanoTime() - startNs >= maxDurationNs) break

                                    val read = input.read(buffer)
                                    currentCoroutineContext().ensureActive()
                                    if (read < 0) break
                                    if (read == 0) continue

                                    bytesTransferred += read
                                    val nowNs = System.nanoTime()
                                    val elapsedNs = nowNs - startNs
                                    val mbps = computeBandwidthMbps(bytesTransferred, elapsedNs)
                                    if (nowNs - lastUpdateNs >= BANDWIDTH_PROGRESS_INTERVAL_NS) {
                                        lastUpdateNs = nowNs
                                        onSpeedUpdate(mbps)
                                    }
                                    if (elapsedNs >= maxDurationNs) break
                                }

                                if (bytesTransferred <= 0L) {
                                    error("测速响应未返回有效数据")
                                }
                                val totalElapsedNs = System.nanoTime() - startNs
                                computeBandwidthMbps(bytesTransferred, totalElapsedNs).also { speed ->
                                    onSpeedUpdate(speed)
                                }
                            }
                        } finally {
                            callFinished.set(true)
                            cancelWatcher.cancel()
                            call.cancel()
                        }
                    }
                    finalMbps = completedMbps
                    break
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    currentCoroutineContext().ensureActive()
                    lastError = t
                    if (bytesTransferred > 0L) {
                        throw t
                    }
                }
            }

            val measuredMbps = finalMbps ?: throw (lastError ?: IllegalStateException("带宽测速失败"))
            val callerContext = currentCoroutineContext()
            callerContext.ensureActive()

            val testedAt = System.currentTimeMillis()
            synchronized(nodeWriteLock) {
                callerContext.ensureActive()
                val updated = storage.readNodesSync().map { item ->
                    if (item.id == nodeId) {
                        item.copy(bandwidthMbps = measuredMbps, bandwidthTestedAt = testedAt)
                    } else {
                        item
                    }
                }
                storage.saveNodesSync(updated)
            }

            CoreLogBuffer.i(
                "BandwidthTest",
                "节点 [${targetNode.name}] 带宽测速完成: ${String.format(Locale.US, "%.2f", measuredMbps)} Mbps"
            )
            Result.success(measuredMbps)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            CoreLogBuffer.e(
                "BandwidthTest",
                "节点 [${targetNode.name}] 带宽测速失败 (${FormatUtils.maskUrlForLog(cleanUrl)})",
                t
            )
            Result.failure(t)
        } finally {
            runCatching { coreHandle?.stop() }
            runCatching {
                downloadClient?.connectionPool?.evictAll()
                downloadClient?.dispatcher?.executorService?.shutdown()
            }
        }
    }

    private suspend fun waitForStandaloneSocksReady(
        socksPort: Int,
        isStopped: () -> Boolean,
        probeSocksReady: (Int) -> Boolean
    ) {
        val deadlineMs = System.currentTimeMillis() + SOCKS_READY_TIMEOUT_MS
        while (true) {
            currentCoroutineContext().ensureActive()
            if (isStopped()) {
                error("测速 Xray 核心意外退出")
            }
            if (probeSocksReady(socksPort)) {
                return
            }
            if (System.currentTimeMillis() >= deadlineMs) {
                error("测速本地 SOCKS5 入站未就绪 (127.0.0.1:$socksPort)")
            }
            delay(SOCKS_PROBE_POLL_INTERVAL_MS)
        }
    }

    private fun probeSocksNoAuth(host: String, port: Int, timeoutMs: Int = 200): Boolean {
        return try {
            Socket().use { socket ->
                socket.soTimeout = timeoutMs.coerceAtLeast(100)
                socket.connect(InetSocketAddress(host, port), timeoutMs)
                val out = socket.getOutputStream()
                out.write(byteArrayOf(0x05, 0x01, 0x00))
                out.flush()
                val inp = socket.getInputStream()
                val reply = ByteArray(2)
                var readTotal = 0
                while (readTotal < 2) {
                    val n = inp.read(reply, readTotal, 2 - readTotal)
                    if (n <= 0) break
                    readTotal += n
                }
                readTotal == 2 && reply[0] == 0x05.toByte() && reply[1] == 0x00.toByte()
            }
        } catch (_: Exception) {
            false
        }
    }

    /**
     * 导入或订阅同步后自动静默测速并按延迟优选排序；
     * 若未连接且当前未选中或原选中节点已超时不可用，自动切到最快可达节点。
     */
    suspend fun measureAndPromoteNodes(targetNodeIds: List<String>? = null) = withContext(Dispatchers.IO) {
        measureNodesDelay(targetNodeIds)
        synchronized(nodeWriteLock) {
            val settings = storage.readSettingsSnapshotSync()
            val rawNodes = storage.readNodesSync()
            val sorted = rawNodes.sortedWith(
                compareBy<ServerNode> { !CoreNodeEligibility.supports(it, settings.proxyCore, rawNodes) }
                    .then(NODE_LATENCY_COMPARATOR)
            )
            storage.saveNodesSync(sorted)
            if (sorted.isEmpty()) return@synchronized
            val selectedId = storage.getSelectedNodeIdSync()
            val selectedNode = sorted.firstOrNull { it.id == selectedId }
            val isDisconnected = IVpnService.runtimeState.value.status == VpnStatus.DISCONNECTED ||
                IVpnService.runtimeState.value.status == VpnStatus.ERROR
            if (isDisconnected && (selectedNode == null || (selectedNode.latencyMs != null && selectedNode.latencyMs <= 0L))) {
                val fastestReachable = sorted.firstOrNull {
                    CoreNodeEligibility.supports(it, settings.proxyCore, rawNodes) &&
                        it.latencyMs != null && it.latencyMs > 0L
                }
                if (fastestReachable != null && fastestReachable.id != selectedId) {
                    storage.setSelectedNodeIdSync(fastestReachable.id)
                    runCatching { IQuickTileService.requestTileSync(context.applicationContext) }
                }
            }
        }
    }

    /** 经加密代理客户端查 ip.net.coffee 的 trust_score（0-100），查不到返回 null。 */
    private fun fetchTrustScore(ip: String, client: OkHttpClient): Int? {
        return runCatching {
            client.newCall(
                Request.Builder().url("https://ip.net.coffee/api/ip/lookup/$ip").build()
            ).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val obj = JsonParser.parseString(resp.body.string()).asJsonObject
                val score = obj.get("trust_score")
                    ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }
                    ?.asInt
                    ?: return null
                if (score in 0..100) score else null
            }
        }.getOrNull()
    }

    private data class AiProbeSnapshot(
        val geo: ExitGeoInfo,
        val purity: IpPurityResult,
        val trustScore: Int?,
        val dns: DnsLeakCheck.RealDnsResult? = null,
        val dnsVerdictOverride: DnsVerdict? = null
    )

    private fun buildSocksHttpClient(
        socksHost: String,
        socksPort: Int,
        timeoutSeconds: Long
    ): OkHttpClient = OkHttpClient.Builder()
        .proxy(Proxy(Proxy.Type.SOCKS, InetSocketAddress(socksHost, socksPort)))
        .connectTimeout(timeoutSeconds, TimeUnit.SECONDS)
        .readTimeout(timeoutSeconds, TimeUnit.SECONDS)
        .hardenHttpsRedirects()
        .build()

    private fun effectiveRiskCountry(geo: ExitGeoInfo): String = when {
        AiShieldPolicy.isUnsupportedRegion(geo.countryCode) -> geo.countryCode
        geo.country.isNotBlank() -> geo.country
        else -> geo.countryCode
    }

    /**
     * 一键泄漏自检：结构化并发检测直连基线、代理出口、真实 DNS 出口、主 DNS 模块，
     * 并在启用 Xray AI 专属固定出口时通过 `socks-ai-probe` 独立实测 `ai-proxy` 出口。
     *
     * @param ipApiUrl 出口查询地址（默认生产地址）；测试时指向本地假服务器
     * @param directIpApiUrl 直连基线查询地址（默认与 ipApiUrl 相同）；测试时指向另一个本地假服务器
     * @param socksHost SOCKS 主机（默认 127.0.0.1）；测试时指向本地 SOCKS 桩
     * @param socksPort SOCKS 端口（默认取设置里的 socksPort）；测试时指向本地 SOCKS 桩的端口
     * @param dnsSocksPort DNS 探测用的 SOCKS 端口（默认取双内核共用的探测专用入站端口）；
     *   测试时指向本地 SOCKS 桩的端口
     * @param dnsResolverHost DNS 探测用的解析服务器（默认 1.1.1.1）；测试时指向本地假 DNS 服务器
     * @param dnsResolverPort DNS 探测用的端口（默认 53）；测试时指向本地假 DNS 服务器的端口
     * @param aiSocksPort AI 专属出口探测端口（默认取 `XrayConfigGenerator.aiProbeSocksPort(settings)`）
     * @param aiIpApiUrl AI 专属出口查询地址（默认同 `ipApiUrl`）；测试时可指向单独假服务器
     */
    suspend fun runLeakCheck(
        ipApiUrl: String = IP_API_URL,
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
            val currentNodes = nodesFlow.value
            val selectedId = selectedNodeIdFlow.value
            val testedNode = currentNodes.firstOrNull { it.id == selectedId } ?: currentNodes.firstOrNull()
            val useDirectFallback = directIpApiUrl == IP_API_URL
            val useExitFallback = ipApiUrl == IP_API_URL
            val useAiFallback = aiIpApiUrl == IP_API_URL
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

            val directClient = OkHttpClient.Builder()
                .connectTimeout(5, TimeUnit.SECONDS)
                .readTimeout(5, TimeUnit.SECONDS)
                .hardenHttpsRedirects()
                .build()
            val proxiedClient = buildSocksHttpClient(socksHost, port, 6L)
            val fastProxyClient = proxiedClient.newBuilder()
                .connectTimeout(4, TimeUnit.SECONDS)
                .readTimeout(4, TimeUnit.SECONDS)
                .build()

            val dnsPort = dnsSocksPort ?: DnsLeakCheck.probeSocksPort(settings)

            coroutineScope {
                val directIpDeferred = async {
                    queryDirectBaselineIp(directClient, directIpApiUrl, useDirectFallback)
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
                val aiProbeDeferred = if (shouldLaunchSeparateAiProbe) {
                    async {
                        val aiClient = buildSocksHttpClient(socksHost, aiProbePort, 6L)
                        val fastAiClient = aiClient.newBuilder()
                            .connectTimeout(4, TimeUnit.SECONDS)
                            .readTimeout(4, TimeUnit.SECONDS)
                            .build()
                        runCatching {
                            val aiGeo = fetchExitGeoInfo(
                                client = aiClient,
                                primaryUrl = aiIpApiUrl,
                                useFallbacks = useAiFallback,
                                socksHost = socksHost,
                                socksPort = aiProbePort
                            )
                            val aiPurity = IpPurity.decide(aiGeo.hosting, aiGeo.proxy)
                            coroutineScope {
                                val aiTrustScoreDeferred = async { fetchTrustScore(aiGeo.publicIp, fastAiClient) }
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
                                    trustScore = aiTrustScoreDeferred.await(),
                                    dns = aiRealDnsDeferred.await()
                                )
                            }
                        }.onFailure { err ->
                            CoreLogBuffer.w("LeakCheck", "AI 专属出口探测失败: ${err.message ?: err.javaClass.simpleName}")
                        }.getOrNull()
                    }
                } else {
                    null
                }

                val exitGeo = try {
                    fetchExitGeoInfo(
                        client = proxiedClient,
                        primaryUrl = ipApiUrl,
                        useFallbacks = useExitFallback,
                        socksHost = socksHost,
                        socksPort = port
                    )
                } catch (err: SocksTunnelUnreachableException) {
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
                        directIp = directIp ?: "",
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

                val trustScoreDeferred = async { fetchTrustScore(exitGeo.publicIp, fastProxyClient) }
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
                    !isDirectMode && realDns?.whoamiIp == null) {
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
                val purityResult = IpPurity.decide(exitGeo.hosting, exitGeo.proxy)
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
                val riskIp = if (aiSnapshot != null) {
                    aiSnapshot.geo.publicIp
                } else {
                    exitGeo.publicIp
                }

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
                        if (vpnStatus == VpnStatus.CONNECTED || vpnStatus == VpnStatus.CONNECTING || vpnStatus == VpnStatus.LOCKED) {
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
                    directIp = directIp ?: "",
                    verdict = verdictResult.verdict,
                    verdictReason = verdictResult.reason,
                    dnsVerdict = dnsVerdictResult.verdict,
                    dnsVerdictReason = dnsVerdictReason,
                    dnsResolverIp = realDns?.whoamiIp ?: "",
                    dnsServerId = realDns?.serverId ?: "",
                    checkedAtMs = System.currentTimeMillis(),
                    ipPurity = purityResult.purity,
                    ipPurityReason = purityResult.reason,
                    ipAsn = exitGeo.asn,
                    ipTrustScore = trustScore,
                    testedNodeId = testedNode?.id.orEmpty(),
                    testedNodeName = testedNode?.name.orEmpty(),
                    routingMode = settings.routingMode,
                    dnsModuleSummary = dnsPathSummary,
                    dnsModuleResolved = dnsModuleResolved,
                    countryCode = exitGeo.countryCode,
                    exitTimezone = exitGeo.timezone,
                    aiExitMeasured = aiExitMeasured,
                    aiExitNodeName = if (aiSnapshot != null) aiDedicatedNode?.name.orEmpty() else "",
                    aiPublicIp = aiSnapshot?.geo?.publicIp.orEmpty(),
                    aiCountry = aiSnapshot?.geo?.country.orEmpty(),
                    aiCountryCode = aiSnapshot?.geo?.countryCode.orEmpty(),
                    aiRegion = aiSnapshot?.geo?.region.orEmpty(),
                    aiCity = aiSnapshot?.geo?.city.orEmpty(),
                    aiIsp = aiSnapshot?.geo?.isp.orEmpty(),
                    aiAsn = aiSnapshot?.geo?.asn.orEmpty(),
                    aiTimezone = aiSnapshot?.geo?.timezone.orEmpty(),
                    aiIpPurity = aiSnapshot?.purity?.purity ?: IpPurity.UNKNOWN,
                    aiIpPurityReason = aiSnapshot?.purity?.reason.orEmpty(),
                    aiIpTrustScore = aiSnapshot?.trustScore,
                    aiDnsVerdict = aiDnsVerdict,
                    aiDnsResolverIp = aiDnsResolverIp
                )
            }
        }.onFailure { err ->
            CoreLogBuffer.e("LeakCheck", "泄漏自检失败: ${err.message}")
        }
    }

    private class SocksTunnelUnreachableException(cause: Throwable? = null) : IOException("SOCKS 隧道不可达", cause)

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

    private fun fetchExitGeoInfo(
        client: OkHttpClient,
        primaryUrl: String,
        useFallbacks: Boolean,
        socksHost: String,
        socksPort: Int
    ): ExitGeoInfo {
        val primaryError = try {
            return parseIpApiGeoInfo(fetchJsonObjectStrict(client, primaryUrl))
        } catch (err: IOException) {
            if (!useFallbacks || !probeSocksReachable(socksHost, socksPort)) {
                throw SocksTunnelUnreachableException(err)
            }
            err
        } catch (err: Throwable) {
            if (!useFallbacks) throw err
            err
        }

        val fallbackParsers: List<Pair<String, (String) -> ExitGeoInfo?>> = listOf(
            "https://ipwho.is/" to ::parseIpWhoIsGeoInfo,
            "https://api.ip.sb/geoip" to ::parseIpSbGeoInfo,
            "https://api.ipify.org" to ::parsePlainIpGeoInfo
        )
        for ((url, parser) in fallbackParsers) {
            val parsed = runCatching {
                executeGetBody(client, url)?.let(parser)
            }.getOrNull()
            if (parsed != null) return parsed
        }
        throw IllegalStateException("代理节点无法访问外网或 IP 查询均超时（${primaryError.message ?: "请检查节点连通性"}）", primaryError)
    }

    /** 经指定客户端查 ip-api 严格校验；HTTP 错误 / 业务失败时抛错，连接失败时抛 IOException。 */
    private fun fetchJsonObjectStrict(client: OkHttpClient, url: String): JsonObject {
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

    private fun executeGetBody(client: OkHttpClient, url: String): String? {
        return client.newCall(
            Request.Builder()
                .url(url)
                .header("User-Agent", "I-Android/1.0")
                .build()
        ).execute().use { resp ->
            if (!resp.isSuccessful) null else resp.body.string()
        }
    }

    private fun probeSocksReachable(host: String, port: Int): Boolean {
        return runCatching {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(host, port), 500)
                true
            }
        }.getOrDefault(false)
    }

    /** 直连基线 IP 查询：主源失败/429 且允许降级时依次尝试国内稳定纯 IP 源。 */
    private fun queryDirectBaselineIp(
        client: OkHttpClient,
        primaryUrl: String,
        useFallbacks: Boolean
    ): String? {
        queryIpApiOnly(client, primaryUrl)?.let { return it }
        if (!useFallbacks) return null
        val fallbackUrls = listOf(
            "https://4.ipw.cn",
            "https://api-ipv4.ip.sb/ip",
            "https://api.ipify.org"
        )
        for (url in fallbackUrls) {
            val ip = runCatching {
                executeGetBody(client, url)?.trim()?.takeIf { FormatUtils.isIpLiteral(it) }
            }.getOrNull()
            if (!ip.isNullOrBlank()) return ip
        }
        return null
    }

    private fun queryIpApiOnly(client: OkHttpClient, url: String): String? {
        return try {
            client.newCall(
                Request.Builder().url(url).build()
            ).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val obj = JsonParser.parseString(resp.body.string()).asJsonObject
                if (obj.optString("status") != "success") return null
                obj.optString("query").ifBlank { null }
            }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * 在线更新最新的 geoip.dat 与 geosite.dat 分流规则库
     *
     * 多源 + 重试：直连 GitHub 失败时依次走 ghproxy 镜像，每个源最多 2 次。
     * 两个文件先全部下载到 .tmp 并校验通过，全部通过后才统一原子替换；
     * 任一文件失败，已下载的 .tmp 直接丢弃，旧文件原封不动。
     * 版本号取上游 release tag（下载跳转 URL 里带，或调 GitHub API 取）。
     */
    suspend fun updateGeoDatabases(): Result<GeoDbUpdateInfo> =
        updateGeoDatabasesFromSources(
            baseDownloadUrls = listOf(
                "https://github.com",
                "https://ghproxy.net/https://github.com",
                "https://gh-proxy.com/https://github.com"
            ),
            apiLatestUrl = "https://api.github.com/repos/Loyalsoldier/v2ray-rules-dat/releases/latest",
            files = listOf(
                GeoDbFile("geoip.dat", GEOIP_MIN_SIZE_BYTES),
                GeoDbFile("geosite.dat", GEOSITE_MIN_SIZE_BYTES)
            )
        )

    /**
     * 在线更新 geoip.dat 与 geosite.dat，并强制执行 SHA-256 完整性校验：
     * 1. 优先从上游 GitHub API / tag 重定向固定版本号并取得可信 SHA-256 摘要；
     * 2. 即便下载流量走镜像源，仍校验文件与可信摘要 / 多源 `.sha256sum` 一致；
     * 3. 找不到有效 `.sha256sum` 或摘要不匹配一律快速失败并丢弃 `.tmp`，保留旧规则库不动。
     */
    internal suspend fun updateGeoDatabasesFromSources(
        baseDownloadUrls: List<String>,
        apiLatestUrl: String = "https://api.github.com/repos/Loyalsoldier/v2ray-rules-dat/releases/latest",
        files: List<GeoDbFile> = listOf(
            GeoDbFile("geoip.dat", GEOIP_MIN_SIZE_BYTES),
            GeoDbFile("geosite.dat", GEOSITE_MIN_SIZE_BYTES)
        ),
        targetDirOverride: File? = null
    ): Result<GeoDbUpdateInfo> = withContext(Dispatchers.IO) {
        runCatching {
            require(baseDownloadUrls.isNotEmpty()) { "未配置可用的规则库下载源" }
            val dir = targetDirOverride?.apply { mkdirs() } ?: IVpnService.ensureXrayAssetsDirectory(context)
            val staged = files.map { file -> file to File(dir, "${file.name}.tmp") }
            try {
                val metadata = fetchLatestGeoDbMetadata(apiLatestUrl)
                val pinnedTag = metadata.tag.ifBlank {
                    resolveLatestTagFromRedirect(baseDownloadUrls.first())
                }
                val releasePathPrefix = if (pinnedTag.isNotBlank()) {
                    "$GEO_REPO_PATH/releases/download/$pinnedTag"
                } else {
                    "$GEO_REPO_PATH/releases/latest/download"
                }
                val observedTag = staged.map { (file, tmp) ->
                    downloadGeoDbFile(
                        file = file,
                        tmp = tmp,
                        baseDownloadUrls = baseDownloadUrls,
                        releasePathPrefix = releasePathPrefix,
                        trustedApiSha256 = metadata.sha256ByFile[file.name]
                    )
                }.firstOrNull { it.isNotBlank() } ?: pinnedTag
                staged.forEach { (file, tmp) ->
                    val target = File(dir, file.name)
                    if (!tmp.renameTo(target)) {
                        tmp.copyTo(target, overwrite = true)
                        tmp.delete()
                    }
                }
                val info = GeoDbUpdateInfo(tag = observedTag, updatedAtMs = System.currentTimeMillis())
                runCatching { storage.setGeoDbLastUpdatedAtSync(info.updatedAtMs) }
                CoreLogBuffer.i("GeoData", "GeoIP 与 GeoSite 规则库已通过 SHA-256 校验并更新 (${info.tag.ifBlank { "latest" }})")
                info
            } catch (e: Throwable) {
                staged.forEach { (_, tmp) -> tmp.delete() }
                throw e
            }
        }
    }

    /**
     * 下载并校验单个规则库文件：优先用可信上游 SHA-256，否则要求 `.sha256sum` 且与另一可达镜像一致。
     */
    private suspend fun downloadGeoDbFile(
        file: GeoDbFile,
        tmp: File,
        baseDownloadUrls: List<String>,
        releasePathPrefix: String,
        trustedApiSha256: String?
    ): String {
        val upstreamBase = baseDownloadUrls.first()
        val upstreamSha256 = trustedApiSha256 ?: fetchGeoChecksum(upstreamBase, releasePathPrefix, file.name)
        var lastFailure = ""
        var observedTag = ""
        for (baseUrl in baseDownloadUrls) {
            val fileUrl = "$baseUrl/$releasePathPrefix/${file.name}"
            repeat(GEO_DOWNLOAD_ATTEMPTS_PER_SOURCE) { attempt ->
                try {
                    val req = Request.Builder().url(fileUrl).build()
                    httpClient.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) error("下载 ${file.name} 失败: HTTP ${resp.code}")
                        if (observedTag.isBlank()) observedTag = extractGeoDbTag(resp)
                        tmp.outputStream().use { out ->
                            val buf = ByteArray(16 * 1024)
                            var total = 0L
                            val input = resp.body.byteStream()
                            while (true) {
                                val read = input.read(buf)
                                if (read < 0) break
                                total += read
                                if (total > MAX_GEO_DB_BYTES) error("${file.name} 下载体积超过上限")
                                out.write(buf, 0, read)
                            }
                        }
                    }
                    validateGeoDbFile(file, tmp)
                    val expectedSha256 = if (!upstreamSha256.isNullOrBlank()) {
                        upstreamSha256
                    } else {
                        val sourceHash = fetchGeoChecksum(baseUrl, releasePathPrefix, file.name)
                            ?: error("无法获取 ${file.name}.sha256sum 校验文件，已拒绝未经完整性校验的规则库")
                        val altMirrorHashes = baseDownloadUrls
                            .filter { it != baseUrl && it != upstreamBase }
                            .mapNotNull { alt -> fetchGeoChecksum(alt, releasePathPrefix, file.name) }
                        if (altMirrorHashes.any { !it.equals(sourceHash, ignoreCase = true) }) {
                            error("镜像源 ${file.name}.sha256sum 摘要不一致，存在篡改或版本漂移风险")
                        }
                        sourceHash
                    }
                    val actualSha256 = HttpSecurity.sha256Hex(tmp)
                    if (!actualSha256.equals(expectedSha256, ignoreCase = true)) {
                        error("${file.name} SHA-256 校验失败（预期 ${expectedSha256.take(12)}，实际 ${actualSha256.take(12)}）")
                    }
                    CoreLogBuffer.i("GeoData", "${file.name} 已下载并校验 SHA-256 (${tmp.length()} 字节，源: $fileUrl)")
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

    private fun fetchGeoChecksum(
        baseUrl: String,
        releasePathPrefix: String,
        fileName: String
    ): String? {
        val url = "$baseUrl/$releasePathPrefix/$fileName.sha256sum"
        return runCatching {
            val req = Request.Builder().url(url).build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val text = HttpSecurity.readBoundedString(resp, 16_384L)
                parseSha256Sum(text, fileName)
            }
        }.getOrNull()
    }

    /** 校验规则库文件：大小下限 + protobuf 文件头（GeoIP/GeoSite 列表首字段固定为 0x0A）。 */
    private fun validateGeoDbFile(file: GeoDbFile, tmp: File) {
        if (tmp.length() < file.minSizeBytes) error("${file.name} 下载不完整（${tmp.length()} 字节）")
        FileInputStream(tmp).use { input ->
            if (input.read() != 0x0A) error("${file.name} 内容异常：不是有效的规则库文件")
        }
    }

    /** 从下载响应的跳转链里取上游 release tag：最终 URL 或 302 Location 形如 …/releases/download/<tag>/geoip.dat 或 …/releases/tag/<tag>。 */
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
        for (marker in listOf("/releases/download/", "/releases/tag/")) {
            val idx = url.indexOf(marker)
            if (idx >= 0) {
                val tag = url.substring(idx + marker.length).split("/").firstOrNull().orEmpty()
                if (tag.isNotBlank() && tag != "geoip.dat" && tag != "geosite.dat") {
                    return tag
                }
            }
        }
        return ""
    }

    private fun resolveLatestTagFromRedirect(upstreamBaseUrl: String): String {
        return runCatching {
            val req = Request.Builder()
                .url("$upstreamBaseUrl/$GEO_REPO_PATH/releases/latest")
                .head()
                .build()
            httpClient.newCall(req).execute().use { resp ->
                extractGeoDbTag(resp)
            }
        }.getOrDefault("")
    }

    /** 调 GitHub API 取 latest release 的 tag_name 与可信资产 SHA-256 摘要；拿不到不阻断镜像回退。 */
    private fun fetchLatestGeoDbMetadata(apiLatestUrl: String): GeoReleaseMetadata {
        return runCatching {
            val req = Request.Builder()
                .url(apiLatestUrl)
                .header("Accept", "application/vnd.github+json")
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return GeoReleaseMetadata()
                val body = HttpSecurity.readBoundedString(resp, 512L * 1024L)
                val obj = JsonParser.parseString(body).asJsonObject
                val tag = obj.get("tag_name")
                    ?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
                val digests = linkedMapOf<String, String>()
                val assetsArr = obj.get("assets")?.takeIf { it.isJsonArray }?.asJsonArray
                assetsArr?.forEach { elem ->
                    if (!elem.isJsonObject) return@forEach
                    val assetObj = elem.asJsonObject
                    val name = assetObj.optString("name")
                    val digest = assetObj.optString("digest")
                    if (name.isNotBlank() && digest.startsWith("sha256:", ignoreCase = true)) {
                        val hex = digest.substringAfter(':').trim().lowercase()
                        if (SHA256_HEX_REGEX.matches(hex)) {
                            digests[name] = hex
                        }
                    }
                }
                GeoReleaseMetadata(tag = tag, sha256ByFile = digests)
            }
        }.getOrDefault(GeoReleaseMetadata())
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
        const val DEFAULT_BANDWIDTH_TEST_URL = "https://speed.cloudflare.com/__down?bytes=25000000"
        private const val FALLBACK_BANDWIDTH_TEST_URL = "https://proof.ovh.net/files/10Mb.dat"
        private const val BANDWIDTH_PROGRESS_INTERVAL_NS = 300_000_000L
        private const val SOCKS_READY_TIMEOUT_MS = 3_000L
        private const val SOCKS_PROBE_POLL_INTERVAL_MS = 40L

        internal fun computeBandwidthMbps(bytes: Long, elapsedNs: Long): Double {
            if (bytes <= 0L) return 0.0
            val elapsedSec = elapsedNs.coerceAtLeast(1_000_000L) / 1_000_000_000.0
            return (bytes * 8.0) / (elapsedSec * 1_000_000.0)
        }

        // ip-api.com 免费版只支持 HTTP（HTTPS 会返回 403），限流 45 次/分钟；
        // 一次自检固定发 2 次请求（直连基线 1 次 + 出口 1 次）。
        private const val IP_API_URL =
            "http://ip-api.com/json/?fields=status,message,country,countryCode,regionName,city,timezone,isp,org,as,query,hosting,proxy"
        private const val GEO_REPO_PATH = "Loyalsoldier/v2ray-rules-dat"
        private const val GEO_DOWNLOAD_ATTEMPTS_PER_SOURCE = 2
        private const val GEO_DOWNLOAD_RETRY_DELAY_MS = 1000L
        private const val MAX_SUBSCRIPTION_BYTES = 16L * 1024 * 1024
        private const val MAX_GEO_DB_BYTES = 128L * 1024 * 1024
        // 校验下限依据：上游最新 release（202611292204）geoip.dat 16,676,025 字节、
        // geosite.dat 11,589,481 字节；下限取实际大小约一半，错误页/截断文件绝无可能通过。
        private const val GEOIP_MIN_SIZE_BYTES = 8_000_000L
        private const val GEOSITE_MIN_SIZE_BYTES = 5_000_000L
        private val SHA256_HEX_REGEX = Regex("""^[0-9a-fA-F]{64}$""")
        private val SHA256_SUM_LINE_REGEX = Regex("""^([0-9a-fA-F]{64})(?:\s+[*]?(\S+))?$""")

        /**
         * 解析标准 `sha256sum` 文本并校验文件名匹配目标文件；格式异常或 HTML 错误页返回 null。
         */
        internal fun parseSha256Sum(content: String, expectedFileName: String): String? {
            val lines = content.lines().map { it.trim() }.filter { it.isNotEmpty() }
            if (lines.isEmpty()) return null
            for (line in lines) {
                val match = SHA256_SUM_LINE_REGEX.matchEntire(line) ?: continue
                val hex = match.groupValues[1].lowercase()
                val filePart = match.groupValues[2].substringAfterLast('/').trim()
                if (filePart.isNotEmpty()) {
                    if (filePart == expectedFileName) return hex
                } else if (lines.size == 1) {
                    return hex
                }
            }
            return null
        }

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
            val proxy: Boolean? = null
        )

        internal fun JsonObject.optString(key: String, default: String = ""): String {
            val el = get(key) ?: return default
            return if (el.isJsonPrimitive) el.asString else default
        }

        internal fun JsonObject.optBoolean(key: String): Boolean? {
            val el = get(key) ?: return null
            return if (el.isJsonPrimitive && el.asJsonPrimitive.isBoolean) el.asBoolean else null
        }

        internal fun JsonObject.optInt(key: String): Int? {
            val el = get(key) ?: return null
            return if (el.isJsonPrimitive && el.asJsonPrimitive.isNumber) el.asInt else null
        }

        internal fun parseIpApiGeoInfo(obj: JsonObject): ExitGeoInfo {
            val publicIp = obj.optString("query")
            if (publicIp.isBlank()) error("IP 查询未返回出口地址")
            return ExitGeoInfo(
                publicIp = publicIp,
                country = obj.optString("country"),
                countryCode = obj.optString("countryCode"),
                region = obj.optString("regionName"),
                city = obj.optString("city"),
                timezone = obj.optString("timezone"),
                isp = obj.optString("isp"),
                asn = obj.optString("as").substringBefore(" "),
                hosting = obj.optBoolean("hosting"),
                proxy = obj.optBoolean("proxy")
            )
        }

        internal fun parseIpWhoIsGeoInfo(body: String): ExitGeoInfo? {
            val obj = runCatching { JsonParser.parseString(body).asJsonObject }.getOrNull() ?: return null
            if (obj.optBoolean("success") == false) return null
            val ip = obj.optString("ip").trim()
            if (!FormatUtils.isIpLiteral(ip)) return null
            val conn = obj.get("connection")?.takeIf { it.isJsonObject }?.asJsonObject
            val asnNum = conn?.optInt("asn")
            val asn = if (asnNum != null && asnNum > 0) "AS$asnNum" else ""
            val isp = conn?.optString("isp").orEmpty().ifBlank { conn?.optString("org").orEmpty() }
            val tzElem = obj.get("timezone")
            val timezone = when {
                tzElem == null -> ""
                tzElem.isJsonObject -> tzElem.asJsonObject.optString("id")
                tzElem.isJsonPrimitive -> tzElem.asString
                else -> ""
            }
            return ExitGeoInfo(
                publicIp = ip,
                country = obj.optString("country"),
                countryCode = obj.optString("country_code").ifBlank { obj.optString("countryCode") },
                region = obj.optString("region"),
                city = obj.optString("city"),
                timezone = timezone,
                isp = isp,
                asn = asn,
                hosting = null,
                proxy = null
            )
        }

        internal fun parseIpSbGeoInfo(body: String): ExitGeoInfo? {
            val obj = runCatching { JsonParser.parseString(body).asJsonObject }.getOrNull() ?: return null
            val ip = obj.optString("ip").trim()
            if (!FormatUtils.isIpLiteral(ip)) return null
            val asnNum = obj.optInt("asn")
            val asn = if (asnNum != null && asnNum > 0) "AS$asnNum" else ""
            val isp = obj.optString("isp").ifBlank { obj.optString("organization") }
            return ExitGeoInfo(
                publicIp = ip,
                country = obj.optString("country"),
                countryCode = obj.optString("country_code").ifBlank { obj.optString("countryCode") },
                region = obj.optString("region"),
                city = obj.optString("city"),
                timezone = obj.optString("timezone"),
                isp = isp,
                asn = asn,
                hosting = null,
                proxy = null
            )
        }

        internal fun parsePlainIpGeoInfo(body: String): ExitGeoInfo? {
            val ip = body.trim()
            if (!FormatUtils.isIpLiteral(ip)) return null
            return ExitGeoInfo(publicIp = ip)
        }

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
                        lastTestedAt = if (sameConn) old.lastTestedAt else 0L,
                        bandwidthMbps = if (sameConn) old.bandwidthMbps else null,
                        bandwidthTestedAt = if (sameConn) old.bandwidthTestedAt else 0L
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
