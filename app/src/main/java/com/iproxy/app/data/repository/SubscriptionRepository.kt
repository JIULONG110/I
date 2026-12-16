package com.iproxy.app.data.repository

import android.content.Context
import com.iproxy.app.core.parser.SubscriptionParser
import com.iproxy.app.core.util.CoreLogBuffer
import com.iproxy.app.core.util.HttpSecurity
import com.iproxy.app.core.xray.XrayConfigGenerator
import com.iproxy.app.data.local.AppStorage
import com.iproxy.app.data.model.AppSettings
import com.iproxy.app.data.model.ProtocolType
import com.iproxy.app.data.model.Subscription
import com.iproxy.app.data.model.VpnStatus
import com.iproxy.app.service.IVpnService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.Inet4Address
import java.net.InetAddress
import java.net.URI

/**
 * 订阅管理与同步仓储：负责订阅 CURD、URL 安全防 SSRF 校验、有界拉取、无损合并与耗尽/过期熔断。
 */
internal class SubscriptionRepository(
    private val context: Context,
    private val storage: AppStorage,
    private val httpClient: OkHttpClient,
    private val nodeWriteLock: Any,
    private val subWriteLock: Any
) {

    suspend fun addAndRefreshSubscription(sub: Subscription): Result<Int> {
        val cleanUrl = sub.url.trim()
        val settings = storage.readSettingsSnapshotSync()
        val urlErr = validateSubscriptionUrlReason(cleanUrl, settings)
        if (urlErr != null) {
            return Result.failure(IllegalArgumentException(urlErr))
        }
        val normalizedSub = sub.copy(url = cleanUrl)
        val targetSub = synchronized(subWriteLock) {
            val list = storage.readSubscriptionsSync().toMutableList()
            val existingIdx = list.indexOfFirst { it.id == normalizedSub.id || it.url == normalizedSub.url }
            val next = if (existingIdx >= 0) {
                list[existingIdx].copy(
                    name = normalizedSub.name,
                    autoUpdateEnabled = normalizedSub.autoUpdateEnabled
                ).also { list[existingIdx] = it }
            } else {
                list.add(0, normalizedSub)
                normalizedSub
            }
            storage.saveSubscriptionsSync(list)
            next
        }
        return refreshSubscription(targetSub.id)
    }

    suspend fun updateSubscription(
        subId: String,
        name: String,
        url: String,
        autoUpdateEnabled: Boolean,
        refreshIfUrlChanged: Boolean = true
    ): Result<Int?> = withContext(Dispatchers.IO) {
        val cleanUrl = url.trim()
        val settings = storage.readSettingsSnapshotSync()
        val urlError = validateSubscriptionUrlReason(cleanUrl, settings)
        if (urlError != null) {
            return@withContext Result.failure(IllegalArgumentException(urlError))
        }
        val cleanName = name.trim()
        val updateOutcome = synchronized(subWriteLock) {
            val list = storage.readSubscriptionsSync().toMutableList()
            val idx = list.indexOfFirst { it.id == subId }
            if (idx < 0) {
                return@synchronized Result.failure<Pair<Boolean, Subscription>>(
                    IllegalArgumentException("订阅不存在或已被删除")
                )
            }
            val dupIdx = list.indexOfFirst { it.id != subId && it.url.trim() == cleanUrl }
            if (dupIdx >= 0) {
                return@synchronized Result.failure<Pair<Boolean, Subscription>>(
                    IllegalArgumentException("该订阅地址已存在于「${list[dupIdx].name}」中")
                )
            }
            val current = list[idx]
            val urlChanged = current.url.trim() != cleanUrl
            val updated = current.copy(
                name = cleanName.ifBlank { current.name },
                url = cleanUrl,
                autoUpdateEnabled = autoUpdateEnabled,
                lastError = if (urlChanged) null else current.lastError
            )
            list[idx] = updated
            storage.saveSubscriptionsSync(list)
            Result.success(urlChanged to updated)
        }
        val (urlChanged, _) = updateOutcome.getOrElse { err ->
            return@withContext Result.failure(err)
        }
        if (urlChanged && refreshIfUrlChanged) {
            refreshSubscription(subId).map { it }
        } else {
            Result.success(null)
        }
    }

    fun deleteSubscription(subId: String, removeNodes: Boolean = true) {
        synchronized(subWriteLock) {
            val subs = storage.readSubscriptionsSync().filterNot { it.id == subId }
            storage.saveSubscriptionsSync(subs)
        }
        if (removeNodes) {
            synchronized(nodeWriteLock) {
                val nodes = storage.readNodesSync().filterNot { it.subscriptionId == subId }
                storage.saveNodesSync(nodes)
                val sel = storage.getSelectedNodeIdSync()
                if (sel != null && nodes.none { it.id == sel }) {
                    storage.setSelectedNodeIdSync(nodes.firstOrNull()?.id)
                }
            }
        }
    }

    /**
     * 严格保留既有行为契约：任一订阅流量耗尽或到期则自动清理全部订阅与关联节点。
     */
    fun clearAllIfAnySubscriptionExhaustedOrExpired(nowMs: Long = System.currentTimeMillis()): Boolean {
        val nowSec = nowMs / 1000L
        val subs = storage.readSubscriptionsSync()
        val triggered = subs.any { sub ->
            val expired = sub.expireTimestampSec > 0L && nowSec >= sub.expireTimestampSec
            val exhausted = sub.totalBytes > 0L && sub.usedBytes >= sub.totalBytes
            expired || exhausted
        }
        if (!triggered) return false

        synchronized(subWriteLock) {
            storage.saveSubscriptionsSync(emptyList())
        }
        synchronized(nodeWriteLock) {
            storage.saveNodesSync(emptyList())
            storage.setSelectedNodeIdSync(null)
        }
        CoreLogBuffer.w("Sub", "检测到订阅已到期或流量耗尽，已按安全策略自动清空订阅与节点")
        return true
    }

    suspend fun refreshSubscription(subId: String): Result<Int> = withContext(Dispatchers.IO) {
        val sub = storage.readSubscriptionsSync().firstOrNull { it.id == subId }
            ?: return@withContext Result.failure(IllegalArgumentException("订阅不存在"))

        val urlErr = validateSubscriptionUrlReason(sub.url.trim(), storage.readSettingsSnapshotSync())
        if (urlErr != null) {
            synchronized(subWriteLock) {
                val subs = storage.readSubscriptionsSync().toMutableList()
                val idx = subs.indexOfFirst { it.id == subId }
                if (idx >= 0) {
                    subs[idx] = subs[idx].copy(lastError = urlErr)
                    storage.saveSubscriptionsSync(subs)
                }
            }
            return@withContext Result.failure(IllegalArgumentException(urlErr))
        }

        val outcome = runCatching {
            val req = Request.Builder()
                .url(sub.url.trim())
                .header("User-Agent", "I-Android/1.0 ClashMeta v2rayNG")
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    error("订阅服务器返回 HTTP ${resp.code}")
                }
                val userInfoHeader = resp.header("Subscription-Userinfo")
                val rawBody = HttpSecurity.readBoundedString(resp, MAX_SUBSCRIPTION_BYTES)
                val parsed = SubscriptionParser.parseContent(
                    rawBody = rawBody,
                    subscriptionId = sub.id,
                    userInfoHeader = userInfoHeader
                )
                val hasCustomJson = parsed.nodes.any { it.protocol == ProtocolType.CUSTOM_JSON }
                if (hasCustomJson) {
                    storage.markCustomSubscriptionNoticePending()
                }
                if (parsed.nodes.isEmpty() && parsed.warnings.isNotEmpty()) {
                    error(parsed.warnings.first())
                }
                Triple(parsed, rawBody, userInfoHeader)
            }
        }

        return@withContext outcome.fold(
            onSuccess = { (parsed, _, _) ->
                var needReconnect = false
                var finalSubNodesCount = 0
                synchronized(nodeWriteLock) {
                    val existingNodes = storage.readNodesSync()
                    val merge = NodeRepository.mergeSubscriptionNodesLosslessly(
                        existingNodes = existingNodes,
                        freshNodes = parsed.nodes,
                        subscriptionId = sub.id
                    )
                    storage.saveNodesSync(merge.mergedAllNodes)
                    finalSubNodesCount = merge.syncedSubNodes.size
                    val activeId = storage.getSelectedNodeIdSync()
                    if (activeId == null) {
                        val firstId = merge.syncedSubNodes.firstOrNull()?.id
                            ?: merge.mergedAllNodes.firstOrNull()?.id
                        if (firstId != null) storage.setSelectedNodeIdSync(firstId)
                    } else if (merge.mergedAllNodes.none { it.id == activeId }) {
                        storage.setSelectedNodeIdSync(
                            merge.syncedSubNodes.firstOrNull()?.id
                                ?: merge.mergedAllNodes.firstOrNull()?.id
                        )
                        needReconnect = true
                    } else if (
                        NodeRepository.isActiveNodeAffectedBySub(
                            activeNodeId = activeId,
                            subscriptionId = sub.id,
                            oldNodes = existingNodes,
                            newNodes = merge.mergedAllNodes,
                            changedIds = merge.configChangedIds
                        )
                    ) {
                        needReconnect = true
                    }
                }
                synchronized(subWriteLock) {
                    val subs = storage.readSubscriptionsSync().toMutableList()
                    val idx = subs.indexOfFirst { it.id == sub.id }
                    if (idx >= 0) {
                        subs[idx] = subs[idx].copy(
                            lastUpdatedAt = System.currentTimeMillis(),
                            nodeCount = finalSubNodesCount,
                            uploadBytes = if (parsed.uploadBytes >= 0) parsed.uploadBytes else subs[idx].uploadBytes,
                            downloadBytes = if (parsed.downloadBytes >= 0) parsed.downloadBytes else subs[idx].downloadBytes,
                            totalBytes = if (parsed.totalBytes >= 0) parsed.totalBytes else subs[idx].totalBytes,
                            expireTimestampSec = if (parsed.expireTimestampSec >= 0) parsed.expireTimestampSec else subs[idx].expireTimestampSec,
                            lastError = null
                        )
                        storage.saveSubscriptionsSync(subs)
                    }
                }
                clearAllIfAnySubscriptionExhaustedOrExpired()
                val runtime = IVpnService.runtimeState.value
                val isVpnActive = runtime.status == VpnStatus.CONNECTED ||
                    runtime.status == VpnStatus.CONNECTING ||
                    runtime.status == VpnStatus.LOCKED
                if (needReconnect && isVpnActive) {
                    runCatching { IVpnService.reapply(context.applicationContext) }
                }
                CoreLogBuffer.i("Sub", "订阅「${sub.name}」同步成功：共 $finalSubNodesCount 个节点")
                Result.success(finalSubNodesCount)
            },
            onFailure = { err ->
                synchronized(subWriteLock) {
                    val subs = storage.readSubscriptionsSync().toMutableList()
                    val idx = subs.indexOfFirst { it.id == sub.id }
                    if (idx >= 0) {
                        subs[idx] = subs[idx].copy(lastError = err.message ?: "同步失败")
                        storage.saveSubscriptionsSync(subs)
                    }
                }
                CoreLogBuffer.w("Sub", "订阅「${sub.name}」同步失败：${err.message}")
                Result.failure(err)
            }
        )
    }

    suspend fun refreshAllSubscriptions(): Int = coroutineScope {
        val subs = storage.readSubscriptionsSync()
        if (subs.isEmpty()) return@coroutineScope 0
        val results = subs.map { sub ->
            async { refreshSubscription(sub.id).isSuccess }
        }.awaitAll()
        results.count { it }
    }

    companion object {
        private const val MAX_SUBSCRIPTION_BYTES = 8L * 1024 * 1024

        fun validateExternalSubscriptionUrl(url: String, settings: AppSettings = AppSettings()) {
            val reason = validateSubscriptionUrlReason(url, settings)
            if (reason != null) throw IllegalArgumentException(reason)
        }

        /**
         * 校验订阅 URL 合法性与 SSRF 防护：
         * - 仅允许 http/https 且必须具备合法 host；
         * - 拒绝 link-local (169.254.0.0/16)、通配地址 (0.0.0.0/::) 及私网保留网段；
         * - 拒绝回环主机直指当前应用自身暴露的 SOCKS/HTTP/Probe 入站端口（允许独立端口的本地测试与转换服务）。
         */
        fun validateSubscriptionUrlReason(rawUrl: String, settings: AppSettings): String? {
            val cleanUrl = rawUrl.trim()
            if (cleanUrl.isEmpty()) return "订阅地址不能为空"
            val parsedUri = runCatching { URI(cleanUrl) }.getOrNull()
            val authority = cleanUrl.substringAfter("://", "")
            val scheme = parsedUri?.scheme?.lowercase()
            val host = parsedUri?.host?.trim()?.lowercase()
            if (scheme !in setOf("http", "https") ||
                host.isNullOrBlank() ||
                authority.startsWith("/") ||
                authority.startsWith("?")
            ) {
                return "请输入有效的 http:// 或 https:// 订阅地址"
            }

            val dnsProbePort = XrayConfigGenerator.dnsProbeSocksPort(settings)
            val aiProbePort = XrayConfigGenerator.aiProbeSocksPort(settings)
            val port = if (parsedUri.port > 0) parsedUri.port else if (scheme == "https") 443 else 80
            val isLoopback = host == "localhost" || host == "127.0.0.1" || host == "::1" || host == "[::1]"
            if (isLoopback && port in setOf(settings.socksPort, settings.httpPort, dnsProbePort, aiProbePort)) {
                return "订阅地址不能指向本应用自身监听端口 ($port)"
            }
            if (host == "0.0.0.0" || host == "::" || host == "[::]" || host == "169.254.169.254") {
                return "禁止使用受限或内网元数据订阅地址 ($host)"
            }
            val numericAddr = if (host.matches(Regex("^\\d+\\.\\d+\\.\\d+\\.\\d+$"))) {
                runCatching { InetAddress.getByName(host) as? Inet4Address }.getOrNull()
            } else null
            if (numericAddr != null && !numericAddr.isLoopbackAddress) {
                if (numericAddr.isLinkLocalAddress || numericAddr.isSiteLocalAddress || numericAddr.isMulticastAddress) {
                    return "禁止使用内网或保留地址作为订阅源 ($host)"
                }
            }
            return null
        }
    }
}
