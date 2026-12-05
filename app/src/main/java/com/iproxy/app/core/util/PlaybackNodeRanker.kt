package com.iproxy.app.core.util

import com.iproxy.app.data.model.ServerNode

/** Stable playback favors sustained capacity and observed interruptions over tiny ping differences. */
object PlaybackNodeRanker {
    private const val BANDWIDTH_FRESH_MS = 7L * 24 * 60 * 60 * 1000
    private const val EXPERIENCE_FRESH_MS = 14L * 24 * 60 * 60 * 1000

    fun score(node: ServerNode, nowMs: Long): Double {
        val ping = node.latencyMs?.takeIf { it > 0 } ?: 1000L
        val bandwidth = node.bandwidthMbps?.takeIf {
            it.isFinite() && it > 0 && node.bandwidthTestedAt > 0 &&
                nowMs >= node.bandwidthTestedAt && nowMs - node.bandwidthTestedAt <= BANDWIDTH_FRESH_MS
        } ?: 0.0
        val experienceFresh = node.playbackLastAtMs > 0 && nowMs >= node.playbackLastAtMs &&
            nowMs - node.playbackLastAtMs <= EXPERIENCE_FRESH_MS
        val confidence = if (experienceFresh) (node.playbackDurationMs / 300_000.0).coerceIn(0.0, 1.0) else 0.0
        val stallRatio = if (node.playbackDurationMs > 0) {
            node.playbackBufferMs.toDouble() / node.playbackDurationMs
        } else 0.0
        val interruptionsPerHour = if (node.playbackDurationMs > 0) {
            node.playbackInterruptions * 3_600_000.0 / node.playbackDurationMs
        } else 0.0
        return 100.0 - ping.coerceAtMost(1000L) / 20.0 +
            bandwidth.coerceAtMost(40.0) * 0.8 -
            confidence * (stallRatio.coerceAtMost(1.0) * 250.0 +
                interruptionsPerHour.coerceAtMost(6.0) * 10.0)
    }

    fun comparator(nowMs: Long): Comparator<ServerNode> =
        compareBy<ServerNode> {
            when {
                it.latencyMs == null -> 1
                it.latencyMs <= 0L -> 2
                else -> 0
            }
        }.thenByDescending { score(it, nowMs) }.thenBy { it.name }
}
