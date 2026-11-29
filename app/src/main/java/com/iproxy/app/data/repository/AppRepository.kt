package com.iproxy.app.data.repository

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.iproxy.app.core.parser.ShareLinkParser
import com.iproxy.app.core.parser.SubscriptionParser
import com.iproxy.app.core.util.CoreLogBuffer
import com.iproxy.app.core.xray.XrayConfigGenerator
import com.iproxy.app.data.local.AppStorage
import com.iproxy.app.data.model.AppSettings
import com.iproxy.app.data.model.ServerNode
import com.iproxy.app.data.model.Subscription
import com.iproxy.app.service.IVpnService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import libv2ray.Libv2ray
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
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
 * @param dnsMeasured DNS 是否为实测结果；false 表示显示的是隧道已配置的 DNS，未实测
 */
data class LeakCheckResult(
    val publicIp: String,
    val country: String,
    val region: String,
    val city: String,
    val isp: String,
    val dnsServers: List<String>,
    val dnsMeasured: Boolean,
    val checkedAtMs: Long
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

    fun sortNodesByLatency() {
        val sorted = storage.readNodesSync().sortedWith(
            compareBy<ServerNode> {
                when {
                    it.latencyMs == null -> Long.MAX_VALUE - 1
                    it.latencyMs < 0 -> Long.MAX_VALUE
                    else -> it.latencyMs
                }
            }.thenBy { it.name }
        )
        storage.saveNodesSync(sorted)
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
     * 使用 Xray 内核并发测速（真连接 HTTP 204 延迟）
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
        val semaphore = Semaphore(6)

        val results = coroutineScope {
            targets.map { node ->
                async {
                    semaphore.withPermit {
                        val delayMs = runCatching {
                            val cfg = XrayConfigGenerator.generateSpeedTestConfig(node, settings, allNodes)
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
     * 一键泄漏自检：经本地 SOCKS5 入站（与 TUN 转发同一条路：hev -> Xray SOCKS 入站 -> 代理出站）
     * 查询出口 IP / 地理 / ISP，并尽力探测实际使用的 DNS 解析服务器。
     *
     * 关键点：App 自身进程的流量默认被 addDisallowedApplication 排除在 TUN 之外，
     * 直接发请求会走明文直连、永远显示真实 IP，所以必须显式走 SOCKS 代理。
     * ip-api.com 免费版只支持 HTTP（HTTPS 会返回 403），应用已放行明文流量。
     */
    suspend fun runLeakCheck(): Result<LeakCheckResult> = withContext(Dispatchers.IO) {
        runCatching {
            val settings = storage.readSettingsSnapshotSync()
            val proxiedClient = OkHttpClient.Builder()
                .proxy(Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", settings.socksPort)))
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(10, TimeUnit.SECONDS)
                .build()

            val ipJson = proxiedClient.newCall(
                Request.Builder()
                    .url("http://ip-api.com/json/?fields=status,message,country,regionName,city,isp,org,as,query")
                    .build()
            ).execute().use { resp ->
                if (!resp.isSuccessful) {
                    if (resp.code == 429) error("IP 查询被限流，请稍后再试")
                    error("IP 查询失败（HTTP ${resp.code}）")
                }
                resp.body.string()
            }
            val ipObj = JsonParser.parseString(ipJson).asJsonObject
            if (ipObj.optString("status") != "success") {
                error("IP 查询失败：${ipObj.optString("message", "未知错误")}")
            }
            val publicIp = ipObj.optString("query")
            if (publicIp.isBlank()) error("IP 查询未返回出口地址")

            val (dnsServers, dnsMeasured) = probeDnsServers(proxiedClient, settings.remoteDns)

            LeakCheckResult(
                publicIp = publicIp,
                country = ipObj.optString("country"),
                region = ipObj.optString("regionName"),
                city = ipObj.optString("city"),
                isp = ipObj.optString("isp"),
                dnsServers = dnsServers,
                dnsMeasured = dnsMeasured,
                checkedAtMs = System.currentTimeMillis()
            )
        }.recoverCatching { err ->
            if (err is java.io.IOException) {
                throw IllegalStateException("无法连接检测服务，请检查网络或节点是否可用")
            }
            throw err
        }.onFailure { err ->
            CoreLogBuffer.e("LeakCheck", "泄漏自检失败: ${err.message}")
        }
    }

    /**
     * 探测实际使用的 DNS 解析服务器（尽力而为）：
     * 先试 api.bash.ws/dnsleak，拿不到可用结果时回退为隧道已配置的 remoteDns，
     * 并标记为未实测，绝不编造一个“检测到”的结果。
     */
    private fun probeDnsServers(proxiedClient: OkHttpClient, configuredDns: String): Pair<List<String>, Boolean> {
        val probeClient = proxiedClient.newBuilder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .build()
        val measured = runCatching {
            probeClient.newCall(
                Request.Builder().url("https://api.bash.ws/dnsleak").build()
            ).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching emptyList<String>()
                parseDnsLeakResponse(resp.body.string())
            }
        }.getOrDefault(emptyList())
        if (measured.isNotEmpty()) return measured to true
        return listOf(configuredDns) to false
    }

    /** 容忍式解析 dnsleak 响应：只认 dns/servers/resolvers 下的 IPv4 地址串，拿不到就返回空列表走回退。 */
    private fun parseDnsLeakResponse(body: String): List<String> {
        val found = LinkedHashSet<String>()
        runCatching { collectDnsIps(JsonParser.parseString(body), found) }
        return found.toList()
    }

    private fun collectDnsIps(element: JsonElement, out: MutableSet<String>) {
        when {
            element.isJsonObject -> {
                val obj = element.asJsonObject
                for ((key, value) in obj.entrySet()) {
                    if (key == "dns" || key == "servers" || key == "resolvers") {
                        collectServerIps(value, out)
                    }
                }
            }
            element.isJsonArray -> element.asJsonArray.forEach { collectServerIps(it, out) }
        }
    }

    private fun collectServerIps(element: JsonElement, out: MutableSet<String>) {
        when {
            element.isJsonObject -> {
                element.asJsonObject.get("ip")
                    ?.takeIf { it.isJsonPrimitive }?.asString
                    ?.takeIf { it.isIpv4() }?.let { out += it }
            }
            element.isJsonArray -> element.asJsonArray.forEach { collectServerIps(it, out) }
            element.isJsonPrimitive -> element.asString.takeIf { it.isIpv4() }?.let { out += it }
        }
    }

    private fun String.isIpv4(): Boolean {
        val parts = split(".")
        if (parts.size != 4) return false
        return parts.all { part -> part.toIntOrNull()?.let { it in 0..255 } == true }
    }

    private fun JsonObject.optString(key: String, default: String = ""): String {
        val el = get(key) ?: return default
        return if (el.isJsonPrimitive) el.asString else default
    }

    /**
     * 在线更新最新的 geoip.dat 与 geosite.dat 分流规则库
     */
    suspend fun updateGeoDatabases(): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val dir = IVpnService.ensureXrayAssetsDirectory(context)
            val urls = mapOf(
                "geoip.dat" to "https://github.com/Loyalsoldier/v2ray-rules-dat/releases/latest/download/geoip.dat",
                "geosite.dat" to "https://github.com/Loyalsoldier/v2ray-rules-dat/releases/latest/download/geosite.dat"
            )
            urls.forEach { (name, url) ->
                val req = Request.Builder().url(url).build()
                httpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) error("下载 $name 失败: HTTP ${resp.code}")
                    val tmpFile = File(dir, "$name.tmp")
                    resp.body.byteStream().use { input ->
                        tmpFile.outputStream().use { output -> input.copyTo(output) }
                    }
                    if (tmpFile.length() < 500_000L) error("$name 下载内容异常")
                    val target = File(dir, name)
                    if (target.exists()) target.delete()
                    tmpFile.renameTo(target)
                }
            }
            CoreLogBuffer.i("GeoData", "GeoIP 与 GeoSite 规则库已更新至最新版")
        }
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
}
