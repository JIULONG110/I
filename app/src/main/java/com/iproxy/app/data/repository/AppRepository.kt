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
import com.iproxy.app.data.model.UnlockService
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
import libv2ray.CoreCallbackHandler
import libv2ray.Libv2ray
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.FileInputStream
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ServerSocket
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
     * 节点排序：优质在前、劣质在后。
     * 先按纯净度分档——住宅在前、机房在后、未测出最后；
     * 同一档里按延迟从快到慢；都没测到的沉底。
     */
    fun sortNodesByLatency() {
        val sorted = storage.readNodesSync().sortedWith(
            compareBy<ServerNode> { purityRank(it.ipPurity) }
                .thenBy {
                    when {
                        it.latencyMs == null -> Long.MAX_VALUE - 1
                        it.latencyMs < 0 -> Long.MAX_VALUE
                        else -> it.latencyMs
                    }
                }
                .thenBy { it.name }
        )
        storage.saveNodesSync(sorted)
    }

    /** 纯净度档位：住宅 0、机房 1、未测出 2。 */
    private fun purityRank(purity: IpPurity): Int = when (purity) {
        IpPurity.RESIDENTIAL -> 0
        IpPurity.DATACENTER -> 1
        IpPurity.UNKNOWN -> 2
    }

    /**
     * 从任意文本（剪贴板/二维码内容）导入单条或多条节点；
     * 若检测到 http(s):// 订阅链接（非代理节点），自动作为订阅导入并拉取
     */
    suspend fun importFromText(rawText: String): Result<Int> = withContext(Dispatchers.IO) {
        val trimmed = rawText.trim()
        if (trimmed.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("导入内容为空"))
        }

        // 检查是否单条 http(s) 订阅链接（没有端口凭据且不含代理关键字，或带常见订阅路径）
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

        val current = storage.readNodesSync().toMutableList()
        current.addAll(0, parsed.nodes)
        storage.saveNodesSync(current)
        if (storage.getSelectedNodeIdSync() == null) {
            storage.setSelectedNodeIdSync(parsed.nodes.first().id)
        }
        CoreLogBuffer.i("Import", "成功导入 ${parsed.nodes.size} 个节点")
        Result.success(parsed.nodes.size)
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

            // 用最新节点替换该订阅下的旧节点，保留其余分组节点
            val oldSelectedId = storage.getSelectedNodeIdSync()
            val otherNodes = storage.readNodesSync().filterNot { it.subscriptionId == sub.id }
            val merged = otherNodes + parsed.nodes
            storage.saveNodesSync(merged)

            if (merged.none { it.id == oldSelectedId }) {
                storage.setSelectedNodeIdSync(parsed.nodes.first().id)
            }

            subs[index] = sub.copy(
                lastUpdatedAt = System.currentTimeMillis(),
                nodeCount = parsed.nodes.size,
                uploadBytes = if (parsed.uploadBytes >= 0) parsed.uploadBytes else sub.uploadBytes,
                downloadBytes = if (parsed.downloadBytes >= 0) parsed.downloadBytes else sub.downloadBytes,
                totalBytes = if (parsed.totalBytes > 0) parsed.totalBytes else sub.totalBytes,
                expireTimestampSec = if (parsed.expireTimestampSec > 0) parsed.expireTimestampSec else sub.expireTimestampSec,
                lastError = null
            )
            storage.saveSubscriptionsSync(subs)
            CoreLogBuffer.i("Subscription", "订阅 [${sub.name}] 更新成功，共 ${parsed.nodes.size} 个节点")
            // 新节点进来立刻查一次出口纯净度，直连查不走代理。
            refreshNodesPurity()
            parsed.nodes.size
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
     *
     * 注意：这里用一次性接口 measureOutboundDelay 调两次（每次都是全新
     * 连接），不是同一条连接上发两次——因为再起一个带 SOCKS 入站的临时
     * 核心与主 VPN 核心并存无法在本地验证，改用这条已验证的退回方案。
     * 仍满足“两次取第二次”的 Throne 原则。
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
        val semaphore = Semaphore(20)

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
     * 解锁检测：测每个节点能打开 GPT / Claude / Gemini / Netflix 中的哪些，
     * 结果存到节点上，节点列表里用图标标出来。
     *
     * 做法：每个节点起一个临时 Xray 核心（带 SOCKS 入站，端口随机空闲口，
     * 用完就停，不与主 VPN 核心抢端口），再经 SOCKS 代理实测各服务首页。
     * 只看状态码不够——Claude 在不支持的地区（比如香港）也会回 200，
     * 挡人的话写在页面内容里，所以状态码和页面内容一起看（前 200KB）：
     * 2xx/3xx 且页面里没有被挡关键词、也不是 Cloudflare 人机验证页，
     * 才算能打开；403/451、有被挡关键词、撞上人机验证，都不算能打开。
     * 只记“能打开”的服务。临时核心与测速的一次性接口一样能与主核心并存。
     * 哪个服务都测不到就记空集，不报错；节点本身连不上也一样。
     */
    suspend fun checkUnlockServices(nodeIds: List<String>? = null): Unit = withContext(Dispatchers.IO) {
        val settings = storage.getSettingsOnce()
        val assetDir = IVpnService.ensureXrayAssetsDirectory(context)
        val coreReady = runCatching {
            Libv2ray.initCoreEnv(assetDir.absolutePath, "")
        }.isSuccess
        if (!coreReady) return@withContext

        val allNodes = storage.readNodesSync()
        val targets = if (nodeIds == null) allNodes else allNodes.filter { it.id in nodeIds }
        if (targets.isEmpty()) return@withContext
        // 临时核心比一次性测速接口重，并发数给 8。
        val semaphore = Semaphore(8)

        val results = coroutineScope {
            targets.map { node ->
                async {
                    semaphore.withPermit {
                        node.id to checkNodeUnlock(node, settings, allNodes)
                    }
                }
            }.awaitAll().toMap()
        }

        val updated = storage.readNodesSync().map { node ->
            val unlocked = results[node.id]
            if (unlocked != null) node.copy(unlockServices = unlocked) else node
        }
        storage.saveNodesSync(updated)
    }

    /** 测一个节点能打开哪些服务；测不到（核心起不来、节点不通）返回空集。 */
    private suspend fun checkNodeUnlock(
        node: ServerNode,
        settings: AppSettings,
        allNodes: List<ServerNode>
    ): Set<UnlockService> {
        val socksPort = findFreePort() ?: return emptySet()
        val cfg = runCatching {
            XrayConfigGenerator.generateUnlockTestConfig(node, settings, allNodes, socksPort)
        }.getOrNull() ?: return emptySet()
        // 临时核心只要一个空回调：启动/停止/状态都不用管，返回 0 即可。
        val controller = runCatching {
            Libv2ray.newCoreController(object : CoreCallbackHandler {
                override fun startup(): Long = 0L
                override fun shutdown(): Long = 0L
                override fun onEmitStatus(status: Long, message: String?): Long = 0L
            })
        }.getOrNull() ?: return emptySet()
        return try {
            runCatching { controller.startLoop(cfg, 0) }.onFailure {
                return emptySet()
            }
            // 等 SOCKS 入站起来再测，避免刚启动就连不上。
            waitForSocksPort(socksPort, timeoutMs = 5000)
            val client = OkHttpClient.Builder()
                .proxy(Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", socksPort)))
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(10, TimeUnit.SECONDS)
                .build()
            // 4 个服务并发测，原来一个一个串行测最慢要 40 秒，现在最慢 10 秒。
            coroutineScope {
                UnlockService.entries.map { service ->
                    async {
                        runCatching {
                            client.newCall(Request.Builder().url(service.url).build()).execute().use { resp ->
                                // 只看前 200KB 页面内容，够找被挡关键词了，省流量。
                                val body = runCatching { resp.peekBody(200 * 1024).string() }.getOrDefault("")
                                if (UnlockService.isAccessible(service, resp.code, body)) service else null
                            }
                        }.getOrNull()
                    }
                }.awaitAll().filterNotNull().toSet()
            }
        } finally {
            runCatching { controller.stopLoop() }
        }
    }

    /** 找一个空闲本地端口给临时核心的 SOCKS 入站用；找不到返回 null。 */
    private fun findFreePort(): Int? {
        return runCatching {
            ServerSocket(0).use { it.localPort }
        }.getOrNull()
    }

    /** 轮询等 SOCKS 端口能连上（临时核心刚启动时入站还没好），超时返回 false。 */
    private fun waitForSocksPort(port: Int, timeoutMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val ok = runCatching {
                java.net.Socket("127.0.0.1", port).use { true }
            }.getOrDefault(false)
            if (ok) return true
            Thread.sleep(200)
        }
        return false
    }

    /**
     * 刷新各节点出口 IP 纯净度（机房/住宅）与信任分，结果存到节点上，
     * 节点列表、首页当前节点、选节点弹窗里直接标出来，不用一个个连过去自检。
     *
     * 做法：取节点的出口服务器 IP（链式代理取最后一跳），直连查
     * ip-api 的 hosting 标记得纯净度，再查 ip.net.coffee 的 trust_score
     * 得信任分。直连查，不走代理、不耗机场流量。
     * 注意这是服务器 IP 的属性；极少数入口与出口 IP 不同的中转服务
     * （入口机房、出口住宅）会按入口算，不准确，但自建节点基本不会。
     * 查不到（域名解析失败、限流、超时）就保持原来的值，不报错。
     */
    suspend fun refreshNodesPurity(nodeIds: List<String>? = null): Unit = withContext(Dispatchers.IO) {
        val allNodes = storage.readNodesSync()
        val targets = if (nodeIds == null) allNodes else allNodes.filter { it.id in nodeIds }
        if (targets.isEmpty()) return@withContext
        val semaphore = Semaphore(6)

        val results = coroutineScope {
            targets.map { node ->
                async {
                    semaphore.withPermit {
                        val (purity, trustScore) = lookupExitPurity(node, allNodes)
                        node.id to (purity to trustScore)
                    }
                }
            }.awaitAll().toMap()
        }

        val updated = storage.readNodesSync().map { node ->
            val result = results[node.id]
            if (result != null) {
                val (purity, trustScore) = result
                node.copy(
                    ipPurity = purity ?: node.ipPurity,
                    ipTrustScore = trustScore ?: node.ipTrustScore
                )
            } else {
                node
            }
        }
        storage.saveNodesSync(updated)
    }

    /**
     * 查一个节点出口服务器 IP 的纯净度与信任分。
     * 返回 (纯净度, 信任分)，纯净度查不到为 null（调用方保持原值），
     * 信任分查不到为 null（只显示纯净度，不猜分）。
     */
    private fun lookupExitPurity(node: ServerNode, allNodes: List<ServerNode>): Pair<IpPurity?, Int?> {
        // 链式代理的出口是最后一跳；其他节点就是自己。
        val exitNode = if (node.protocol == ProtocolType.PROXY_CHAIN && node.childNodeIds.isNotEmpty()) {
            allNodes.firstOrNull { it.id == node.childNodeIds.last() } ?: node
        } else {
            node
        }
        val host = exitNode.server.trim()
        if (host.isBlank()) return null to null
        val ip = runCatching { java.net.InetAddress.getByName(host).hostAddress }.getOrNull()
            ?: return null to null
        if (ip.contains(":")) return null to null // IPv6 暂不查
        val purity = runCatching {
            val obj = fetchIpObject(httpClient, "http://ip-api.com/json/$ip?fields=status,hosting,proxy,query")
            IpPurity.decide(obj.optBoolean("hosting"), obj.optBoolean("proxy")).purity
        }.getOrNull() ?: return null to null
        val trustScore = fetchTrustScore(ip)
        return purity to trustScore
    }

    /** 直连查 ip.net.coffee 的 trust_score（0-100），查不到返回 null。 */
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
    }
}
