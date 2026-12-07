package com.iproxy.app.core.util

import com.iproxy.app.data.model.AppSettings
import com.iproxy.app.data.model.ProtocolType
import com.iproxy.app.data.model.ProxyCore
import com.iproxy.app.data.model.ServerNode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class BackupNodeSelectorTest {
    @Test
    fun `fallback only selects fresh reachable compatible different node`() {
        val now = 1_800_000_000_000L
        val current = ServerNode(name = "current", protocol = ProtocolType.SOCKS,
            server = "a.test", port = 1000, latencyMs = 20, lastTestedAt = now - 1_000)
        val stale = ServerNode(name = "stale", protocol = ProtocolType.SOCKS,
            server = "b.test", port = 1000, latencyMs = 10, lastTestedAt = now - 9L * 24 * 60 * 60 * 1000)
        val unsupported = ServerNode(name = "unsupported", protocol = ProtocolType.WIREGUARD,
            server = "c.test", port = 1000, latencyMs = 15, lastTestedAt = now - 1_000)
        val good = ServerNode(name = "good", protocol = ProtocolType.SOCKS,
            server = "d.test", port = 1000, latencyMs = 80, lastTestedAt = now - 1_000)
        val nodes = listOf(current, stale, unsupported, good)
        val singBox = AppSettings(proxyCore = ProxyCore.SING_BOX)
        assertEquals(good.id, BackupNodeSelector.choose(nodes, current.id, singBox, now)?.id)
        assertNull(BackupNodeSelector.choose(listOf(current, stale, unsupported), current.id, singBox, now))
    }
}
