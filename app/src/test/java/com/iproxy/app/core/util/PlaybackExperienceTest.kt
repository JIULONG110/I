package com.iproxy.app.core.util

import com.iproxy.app.data.model.ProtocolType
import com.iproxy.app.data.model.ServerNode
import com.iproxy.app.data.model.VpnRuntimeState
import com.iproxy.app.data.model.VpnStatus
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PlaybackExperienceTest {
    @Test
    fun `manual stalls and VPN outages are measured separately`() {
        val tracker = PlaybackSessionTracker("node", "A", "sing-box", 1_000, 100)
        tracker.firstFrame(2_500)
        tracker.startBuffer(5_000)
        tracker.sample(VpnRuntimeState(status = VpnStatus.CONNECTED, activeNodeId = "node", totalDownlinkBytes = 500), 6_000)
        tracker.endBuffer(8_000)
        tracker.sample(VpnRuntimeState(status = VpnStatus.CONNECTING, activeNodeId = "node"), 9_000)
        tracker.sample(VpnRuntimeState(status = VpnStatus.CONNECTED, activeNodeId = "node", totalDownlinkBytes = 50), 11_000)
        val result = tracker.finish(13_000)
        assertEquals(1_500, result.firstFrameMs)
        assertEquals(1, result.bufferCount)
        assertEquals(3_000, result.bufferDurationMs)
        assertEquals(1, result.interruptions)
        assertEquals(2_000, result.interruptionDurationMs)
        assertEquals(450, result.downlinkBytes)
    }

    @Test
    fun `sustained throughput and observed stalls outweigh a small latency gain`() {
        val now = 1_000_000L
        val lowPing = ServerNode(name = "low ping", protocol = ProtocolType.VLESS, server = "a", port = 443,
            latencyMs = 80, bandwidthMbps = 3.0, bandwidthTestedAt = now,
            playbackDurationMs = 600_000, playbackBufferMs = 60_000, playbackInterruptions = 1,
            playbackLastAtMs = now)
        val stable = ServerNode(name = "stable", protocol = ProtocolType.VLESS, server = "b", port = 443,
            latencyMs = 130, bandwidthMbps = 30.0, bandwidthTestedAt = now,
            playbackDurationMs = 600_000, playbackLastAtMs = now)
        assertEquals("stable", listOf(lowPing, stable).sortedWith(PlaybackNodeRanker.comparator(now)).first().name)
        assertTrue(PlaybackNodeRanker.score(stable, now) > PlaybackNodeRanker.score(lowPing, now))
        val afterExpiry = now + 15L * 24 * 60 * 60 * 1000
        assertEquals("low ping", listOf(lowPing, stable).sortedWith(PlaybackNodeRanker.comparator(afterExpiry)).first().name)
    }
}
