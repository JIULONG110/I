package com.iproxy.app.core.util

import com.iproxy.app.data.model.AppSettings
import com.iproxy.app.data.model.ServerNode

object BackupNodeSelector {
    private const val FRESH_MS = 7L * 24 * 60 * 60 * 1000

    fun choose(nodes: List<ServerNode>, currentId: String?, settings: AppSettings, nowMs: Long): ServerNode? =
        nodes.asSequence()
            .filter { it.id != currentId && CoreNodeEligibility.supports(it, settings.proxyCore) }
            .filter { node ->
                node.latencyMs != null && node.latencyMs > 0 && node.lastTestedAt > 0 &&
                    nowMs >= node.lastTestedAt && nowMs - node.lastTestedAt <= FRESH_MS
            }
            .sortedWith(PlaybackNodeRanker.comparator(nowMs))
            .firstOrNull()
}
