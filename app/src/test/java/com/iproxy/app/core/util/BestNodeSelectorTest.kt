package com.iproxy.app.core.util

import com.iproxy.app.data.model.ProtocolType
import com.iproxy.app.data.model.ServerNode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class BestNodeSelectorTest {

    private fun node(name: String, latencyMs: Long?) = ServerNode(
        name = name,
        protocol = ProtocolType.VLESS,
        server = "example.com",
        port = 443,
        latencyMs = latencyMs
    )

    @Test
    fun `pickBest returns lowest positive latency and skips group nodes`() {
        val group = node("group", 10L).copy(protocol = ProtocolType.POLICY_GROUP)
        val nodes = listOf(
            node("slow", 300L),
            node("dead", -1L),
            node("never", null),
            group,
            node("best", 50L)
        )
        assertEquals("best", BestNodeSelector.pickBest(nodes)?.name)
    }

    @Test
    fun `pickBest returns null when nothing usable`() {
        assertNull(BestNodeSelector.pickBest(listOf(node("dead", -1L), node("never", null))))
        assertNull(BestNodeSelector.pickBest(emptyList()))
    }

    @Test
    fun `shouldSwitch needs 30 percent faster`() {
        assertTrue(BestNodeSelector.shouldSwitch(100L, 69L, 0L, 1_000L))
        assertFalse(BestNodeSelector.shouldSwitch(100L, 70L, 0L, 1_000L))
        assertFalse(BestNodeSelector.shouldSwitch(100L, 80L, 0L, 1_000L))
    }

    @Test
    fun `shouldSwitch respects 5 minute cooldown`() {
        val now = 1_000_000L
        assertFalse(BestNodeSelector.shouldSwitch(100L, 10L, now - 4 * 60 * 1000L, now))
        assertTrue(BestNodeSelector.shouldSwitch(100L, 10L, now - 5 * 60 * 1000L, now))
        assertTrue(BestNodeSelector.shouldSwitch(100L, 10L, 0L, now))
    }

    @Test
    fun `shouldSwitch switches away from unusable current node`() {
        assertTrue(BestNodeSelector.shouldSwitch(-1L, 50L, 0L, 1_000L))
        assertTrue(BestNodeSelector.shouldSwitch(null, 50L, 0L, 1_000L))
        assertFalse(BestNodeSelector.shouldSwitch(100L, null, 0L, 1_000L))
        assertFalse(BestNodeSelector.shouldSwitch(100L, -1L, 0L, 1_000L))
    }
}
