package com.iproxy.app.data.repository

import com.google.gson.Gson
import com.iproxy.app.core.util.IpPurity
import com.iproxy.app.data.model.AppSettings
import com.iproxy.app.data.model.PerAppMode
import com.iproxy.app.data.model.ProtocolType
import com.iproxy.app.data.model.ServerNode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AppRepositorySyncAndSortTest {

    @Test
    fun `sortByPureLatency sorts reachable ascending then untested then timeout ignoring hidden purity`() {
        val nFastDatacenter = ServerNode(
            id = "1",
            name = "Fast DC",
            protocol = ProtocolType.VLESS,
            server = "1.1.1.1",
            port = 443,
            latencyMs = 45L,
            ipPurity = IpPurity.DATACENTER
        )
        val nSlowResidential = ServerNode(
            id = "2",
            name = "Slow Res",
            protocol = ProtocolType.VLESS,
            server = "2.2.2.2",
            port = 443,
            latencyMs = 240L,
            ipPurity = IpPurity.RESIDENTIAL
        )
        val nUntested = ServerNode(
            id = "3",
            name = "Untested",
            protocol = ProtocolType.VLESS,
            server = "3.3.3.3",
            port = 443,
            latencyMs = null
        )
        val nTimeout = ServerNode(
            id = "4",
            name = "Timeout",
            protocol = ProtocolType.VLESS,
            server = "4.4.4.4",
            port = 443,
            latencyMs = -1L
        )

        val sorted = AppRepository.sortByPureLatency(listOf(nTimeout, nSlowResidential, nUntested, nFastDatacenter))
        assertEquals(listOf("1", "2", "3", "4"), sorted.map { it.id })
    }

    @Test
    fun `mergeSubscriptionNodesLosslessly preserves node IDs cache deduplicates and detects affected composites`() {
        val otherLocal = ServerNode(
            id = "local-1",
            name = "My Local",
            protocol = ProtocolType.SOCKS,
            server = "127.0.0.1",
            port = 1080
        )
        val oldHk = ServerNode(
            id = "sub-hk-id",
            name = "HK 01",
            protocol = ProtocolType.VLESS,
            server = "hk1.example.com",
            port = 443,
            passwordOrUuid = "uuid-hk",
            subscriptionId = "sub-a",
            latencyMs = 58L,
            lastTestedAt = 1000L
        )
        val oldJp = ServerNode(
            id = "sub-jp-id",
            name = "JP 01",
            protocol = ProtocolType.TROJAN,
            server = "jp-old.example.com",
            port = 443,
            passwordOrUuid = "pw-jp",
            subscriptionId = "sub-a",
            latencyMs = 95L,
            lastTestedAt = 1000L
        )
        val chain = ServerNode(
            id = "chain-1",
            name = "HK->JP",
            protocol = ProtocolType.PROXY_CHAIN,
            server = "chain",
            port = 443,
            childNodeIds = listOf("sub-hk-id", "sub-jp-id")
        )

        // Fresh payload: HK unchanged (+ duplicate copy), JP migrated IP in-place keeping same name
        val freshHk1 = oldHk.copy(id = "random-new-1", latencyMs = null, lastTestedAt = 0L)
        val freshHkDup = oldHk.copy(id = "random-new-dup", latencyMs = null, lastTestedAt = 0L)
        val freshJpRotated = oldJp.copy(id = "random-new-2", server = "jp-new.example.com", latencyMs = null, lastTestedAt = 0L)

        val existing = listOf(otherLocal, oldHk, oldJp, chain)
        val outcome = AppRepository.mergeSubscriptionNodesLosslessly(
            existingNodes = existing,
            freshNodes = listOf(freshHk1, freshHkDup, freshJpRotated),
            subscriptionId = "sub-a"
        )

        assertEquals(2, outcome.syncedSubNodes.size, "重复节点应自动去重")
        val syncedHk = outcome.syncedSubNodes[0]
        val syncedJp = outcome.syncedSubNodes[1]
        assertEquals("sub-hk-id", syncedHk.id, "未变更节点必须保留原 ID 以免选路和策略组失效")
        assertEquals(58L, syncedHk.latencyMs, "未变更节点应保留延迟缓存")
        assertEquals("sub-jp-id", syncedJp.id, "同名同协议迁移节点应继承原 ID")
        assertNull(syncedJp.latencyMs, "地址变更后应清除旧延迟等待重新测速")

        assertTrue("sub-jp-id" in outcome.configChangedIds)
        assertFalse("sub-hk-id" in outcome.configChangedIds)
        assertTrue(
            AppRepository.isActiveNodeAffectedBySub(
                activeNodeId = "chain-1",
                subscriptionId = "sub-a",
                oldNodes = existing,
                newNodes = outcome.mergedAllNodes,
                changedIds = outcome.configChangedIds
            ),
            "链式代理引用到变更节点时应触发自动热重载"
        )
        assertFalse(
            AppRepository.isActiveNodeAffectedBySub(
                activeNodeId = "sub-hk-id",
                subscriptionId = "sub-a",
                oldNodes = existing,
                newNodes = outcome.mergedAllNodes,
                changedIds = outcome.configChangedIds
            ),
            "当前连接节点自身与配置均未变动时不应无故重启隧道"
        )
    }

    @Test
    fun `AppSettings ignores legacy removed theme or language fields and detects reapply necessity`() {
        val legacyJson = """{"remoteDns":"8.8.8.8","themeMode":"LIGHT","language":"EN","socksPort":10808}"""
        val restored = Gson().fromJson(legacyJson, AppSettings::class.java).sanitized()
        assertEquals("8.8.8.8", restored.remoteDns)
        assertEquals(10808, restored.socksPort)

        val base = AppSettings()
        assertFalse(base.copy(autoReconnect = false, killSwitch = true, autoBootConnect = true).requiresTunnelReapplyComparedTo(base))
        assertTrue(base.copy(enableIpv6 = true).requiresTunnelReapplyComparedTo(base))
        assertTrue(base.copy(allowLanShare = true).requiresTunnelReapplyComparedTo(base))
        assertTrue(base.copy(perAppMode = PerAppMode.BYPASS_SELECTED).requiresTunnelReapplyComparedTo(base))
        assertTrue(base.copy(customDirectRules = "example.com").requiresTunnelReapplyComparedTo(base))
    }
}
