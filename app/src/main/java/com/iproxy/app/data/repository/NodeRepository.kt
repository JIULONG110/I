package com.iproxy.app.data.repository

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import com.iproxy.app.core.parser.ShareLinkParser
import com.iproxy.app.core.parser.SubscriptionParser
import com.iproxy.app.data.local.AppStorage
import com.iproxy.app.data.model.ProtocolType
import com.iproxy.app.data.model.ServerNode
import com.iproxy.app.data.model.Subscription
import com.iproxy.app.data.model.VpnStatus
import com.iproxy.app.service.IQuickTileService
import com.iproxy.app.service.IVpnService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 节点与基础设置仓储：负责节点增删改查、排序去重、订阅无损合并、本地导入解析、分享链接导出及已安装应用清单。
 */
internal class NodeRepository(
    private val context: Context,
    private val storage: AppStorage,
    private val nodeWriteLock: Any,
    private val onAddAndRefreshSubscription: suspend (Subscription) -> Result<Int>
) {

    fun selectNode(nodeId: String) {
        synchronized(nodeWriteLock) {
            val current = storage.readNodesSync()
            val index = current.indexOfFirst { it.id == nodeId }
            if (index > 0) {
                val reordered = buildList(current.size) {
                    add(current[index])
                    current.forEachIndexed { i, n -> if (i != index) add(n) }
                }
                storage.saveNodesSync(reordered)
            }
        }
        storage.setSelectedNodeIdSync(nodeId)
        runCatching { IQuickTileService.requestTileSync(context.applicationContext) }
        reapplyIfVpnActive()
    }

    suspend fun setAiDedicatedNode(nodeId: String) = withContext(Dispatchers.IO) {
        val trimmed = nodeId.trim()
        storage.updateSettings { cur ->
            cur.copy(
                aiDedicatedNodeId = trimmed,
                aiPinnedExitIp = "",
                aiCircuitTripped = false,
                aiCircuitTrippedReason = ""
            )
        }
        reapplyIfVpnActive()
    }

    fun upsertNode(node: ServerNode) {
        synchronized(nodeWriteLock) {
            val current = storage.readNodesSync().toMutableList()
            val idx = current.indexOfFirst { it.id == node.id }
            if (idx >= 0) current[idx] = node else current.add(0, node)
            storage.saveNodesSync(current)
            if (storage.getSelectedNodeIdSync() == null) {
                storage.setSelectedNodeIdSync(node.id)
            }
        }
        reapplyIfVpnActive()
    }

    private fun reapplyIfVpnActive() {
        val status = IVpnService.runtimeState.value.status
        if (status == VpnStatus.CONNECTED ||
            status == VpnStatus.CONNECTING ||
            status == VpnStatus.LOCKED
        ) {
            runCatching { IVpnService.reapply(context.applicationContext) }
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
            val sel = storage.getSelectedNodeIdSync()
            if (sel != null && remaining.none { it.id == sel }) {
                storage.setSelectedNodeIdSync(remaining.firstOrNull()?.id)
            }
        }
    }

    fun sortNodesByLatency() {
        synchronized(nodeWriteLock) {
            val sorted = storage.readNodesSync().sortedWith(NODE_LATENCY_COMPARATOR)
            storage.saveNodesSync(sorted)
        }
    }

    suspend fun importFromText(rawText: String): Result<ImportOutcome> = withContext(Dispatchers.IO) {
        runCatching {
            val trimmed = rawText.trim()
            require(trimmed.isNotEmpty()) { "输入内容为空" }

            // 如果看起来是一个单独的 HTTP/HTTPS 订阅链接，按订阅方式添加并立即拉取
            val isSingleHttpSub = !trimmed.contains('\n') &&
                !trimmed.contains('\r') &&
                (trimmed.startsWith("http://", ignoreCase = true) ||
                    trimmed.startsWith("https://", ignoreCase = true))

            if (isSingleHttpSub) {
                SubscriptionRepository.validateExternalSubscriptionUrl(
                    url = trimmed,
                    settings = storage.readSettingsSnapshotSync()
                )
                val sub = Subscription(
                    name = "订阅 ${storage.readSubscriptionsSync().size + 1}",
                    url = trimmed
                )
                onAddAndRefreshSubscription(sub).getOrThrow().let { count ->
                    return@runCatching ImportOutcome(count)
                }
            }

            val parsed = SubscriptionParser.parseContent(trimmed)
            require(parsed.nodes.isNotEmpty()) {
                val hint = parsed.warnings.firstOrNull()
                if (hint != null) "未解析出可用节点：$hint" else "未能识别出任何支持的代理节点或订阅链接"
            }

            val dedupedIncoming = deduplicateNodes(parsed.nodes)
            val (merged, importedCount) = synchronized(nodeWriteLock) {
                val existing = storage.readNodesSync()
                val existingLocalKeys = existing
                    .filter { it.subscriptionId == null }
                    .map { nodeConnectionSignature(it) }
                    .toHashSet()
                val freshOnly = dedupedIncoming.filter { nodeConnectionSignature(it) !in existingLocalKeys }
                val nextMerged = if (freshOnly.isNotEmpty()) {
                    freshOnly + existing
                } else {
                    existing
                }
                if (freshOnly.isNotEmpty()) {
                    storage.saveNodesSync(nextMerged)
                }
                val targetFirstId = freshOnly.firstOrNull()?.id
                    ?: existing.firstOrNull { nodeConnectionSignature(it) == nodeConnectionSignature(dedupedIncoming.first()) }?.id
                if (storage.getSelectedNodeIdSync() == null && targetFirstId != null) {
                    storage.setSelectedNodeIdSync(targetFirstId)
                }
                nextMerged to freshOnly.size
            }

            val warnings = if (importedCount == 0 && dedupedIncoming.isNotEmpty()) {
                listOf("节点已存在，已自动去重跳过") + parsed.warnings
            } else {
                parsed.warnings
            }
            if (merged.isNotEmpty() && storage.getSelectedNodeIdSync() == null) {
                storage.setSelectedNodeIdSync(merged.first().id)
            }
            ImportOutcome(importedCount, warnings)
        }
    }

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
        val NODE_LATENCY_COMPARATOR: Comparator<ServerNode> =
            compareBy<ServerNode> {
                val lat = it.latencyMs
                when {
                    lat != null && lat > 0L -> 0
                    lat == null -> 1
                    else -> 2
                }
            }.thenBy {
                val lat = it.latencyMs
                if (lat != null && lat > 0L) lat else Long.MAX_VALUE
            }.thenBy { it.name }

        fun sortByPureLatency(nodes: List<ServerNode>): List<ServerNode> =
            nodes.sortedWith(NODE_LATENCY_COMPARATOR)

        fun nodeConnectionSignature(node: ServerNode): String = listOf(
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

        fun deduplicateNodes(nodes: List<ServerNode>): List<ServerNode> {
            val seen = LinkedHashSet<String>()
            val result = ArrayList<ServerNode>(nodes.size)
            for (node in nodes) {
                if (seen.add(nodeConnectionSignature(node))) {
                    result.add(node)
                }
            }
            return result
        }

        fun mergeSubscriptionNodesLosslessly(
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
            availableOld.forEach { removed -> changedIds.add(removed.id) }

            return SubscriptionMergeOutcome(
                mergedAllNodes = otherNodes + syncedSubNodes,
                syncedSubNodes = syncedSubNodes,
                configChangedIds = changedIds
            )
        }

        fun isActiveNodeAffectedBySub(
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
