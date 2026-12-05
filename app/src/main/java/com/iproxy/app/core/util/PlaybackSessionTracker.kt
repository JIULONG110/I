package com.iproxy.app.core.util

import com.iproxy.app.data.model.VpnRuntimeState
import com.iproxy.app.data.model.VpnStatus

/** User marked playback events plus VPN observations. No app traffic or URLs are inspected. */
data class PlaybackReport(
    val nodeId: String,
    val nodeName: String,
    val core: String,
    val startedAtMs: Long,
    val durationMs: Long,
    val firstFrameMs: Long?,
    val bufferCount: Int,
    val bufferDurationMs: Long,
    val interruptions: Int,
    val interruptionDurationMs: Long,
    val downlinkBytes: Long
)

class PlaybackSessionTracker(
    val nodeId: String,
    val nodeName: String,
    val core: String,
    val startedAtMs: Long,
    initialDownlinkBytes: Long
) {
    private var firstFrameAtMs: Long? = null
    private var bufferStartedAtMs: Long? = null
    private var outageStartedAtMs: Long? = null
    private var lastDownlinkBytes = initialDownlinkBytes.coerceAtLeast(0)
    private var downlinkBytes = 0L
    private var bufferCount = 0
    private var bufferDurationMs = 0L
    private var interruptions = 0
    private var interruptionDurationMs = 0L

    val isBuffering: Boolean get() = bufferStartedAtMs != null
    val hasFirstFrame: Boolean get() = firstFrameAtMs != null

    fun firstFrame(nowMs: Long) {
        if (firstFrameAtMs == null) firstFrameAtMs = nowMs.coerceAtLeast(startedAtMs)
    }

    fun startBuffer(nowMs: Long) {
        if (bufferStartedAtMs == null) {
            bufferStartedAtMs = nowMs.coerceAtLeast(startedAtMs)
            bufferCount++
        }
    }

    fun endBuffer(nowMs: Long) {
        bufferStartedAtMs?.let { bufferDurationMs += (nowMs - it).coerceAtLeast(0) }
        bufferStartedAtMs = null
    }

    fun sample(state: VpnRuntimeState, nowMs: Long) {
        val connected = state.status == VpnStatus.CONNECTED && state.activeNodeId == nodeId
        if (connected) {
            outageStartedAtMs?.let { interruptionDurationMs += (nowMs - it).coerceAtLeast(0) }
            outageStartedAtMs = null
            val current = state.totalDownlinkBytes.coerceAtLeast(0)
            downlinkBytes += if (current >= lastDownlinkBytes) current - lastDownlinkBytes else current
            lastDownlinkBytes = current
        } else if (outageStartedAtMs == null) {
            outageStartedAtMs = nowMs.coerceAtLeast(startedAtMs)
            interruptions++
        }
    }

    fun finish(nowMs: Long): PlaybackReport {
        val end = nowMs.coerceAtLeast(startedAtMs)
        endBuffer(end)
        outageStartedAtMs?.let { interruptionDurationMs += (end - it).coerceAtLeast(0) }
        outageStartedAtMs = null
        return PlaybackReport(
            nodeId, nodeName, core, startedAtMs, end - startedAtMs,
            firstFrameAtMs?.let { it - startedAtMs }, bufferCount, bufferDurationMs,
            interruptions, interruptionDurationMs, downlinkBytes
        )
    }
}
