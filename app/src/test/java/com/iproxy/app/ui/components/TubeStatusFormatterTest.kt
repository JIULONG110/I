package com.iproxy.app.ui.components

import com.iproxy.app.core.util.FormatUtils
import com.iproxy.app.data.model.VpnStatus
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TubeStatusFormatterTest {

    @Test
    fun `connected tube shows the live node and loops particles`() {
        val copy = formatHorizontalTubeStatus(
            status = VpnStatus.CONNECTED,
            activeNodeName = "Example Node",
            activeProtocolBadge = "VLESS·TLS",
            selectedNodeName = "Other Example",
            selectedProtocolBadge = "Trojan",
            uplinkBps = 1000L,
            downlinkBps = 2048L,
            proxyOnlyMode = false,
            lastError = null
        )

        assertEquals("I · Example Node", copy.title)
        assertEquals(
            "↑ ${FormatUtils.formatSpeed(1000L)}   ↓ ${FormatUtils.formatSpeed(2048L)} · VPN",
            copy.speedLine
        )
        assertEquals("VLESS·TLS · 安全通道运行中", copy.protocolLine)
        assertEquals("VPN · 已连接", copy.statusPill)
        assertEquals("断开连接", copy.actionLabel)
        assertFalse(copy.actionImportsNode)
        assertTrue(copy.actionEnabled)
        assertTrue(copy.particlesRunning)
    }

    @Test
    fun `disconnected tube shows the imported node and does not loop`() {
        val copy = formatHorizontalTubeStatus(
            status = VpnStatus.DISCONNECTED,
            activeNodeName = "Stale Example",
            activeProtocolBadge = "VLESS·TLS",
            selectedNodeName = "Example Node",
            selectedProtocolBadge = "Trojan·TLS",
            uplinkBps = 0L,
            downlinkBps = 0L,
            proxyOnlyMode = false,
            lastError = null
        )

        assertEquals("I · Example Node", copy.title)
        assertEquals("Trojan·TLS · 当前未连接", copy.protocolLine)
        assertEquals("VPN · 未连接", copy.statusPill)
        assertEquals("连接", copy.actionLabel)
        assertFalse(copy.protocolLine.contains("安全通道运行中"))
        assertFalse(copy.particlesRunning)
    }

    @Test
    fun `missing node does not invent a name and offers import`() {
        val copy = formatHorizontalTubeStatus(
            status = VpnStatus.DISCONNECTED,
            activeNodeName = "  ",
            activeProtocolBadge = null,
            selectedNodeName = null,
            selectedProtocolBadge = null,
            uplinkBps = 0L,
            downlinkBps = 0L,
            proxyOnlyMode = false,
            lastError = null
        )

        assertEquals("I · 尚未导入节点", copy.title)
        assertEquals("导入节点后即可连接", copy.protocolLine)
        assertEquals("去导入", copy.actionLabel)
        assertTrue(copy.actionImportsNode)
        assertFalse(copy.particlesRunning)
    }

    @Test
    fun `proxy mode and non-running states keep the supplied protocol and stop the loop`() {
        val connecting = formatHorizontalTubeStatus(
            status = VpnStatus.CONNECTING,
            activeNodeName = "Example Node",
            activeProtocolBadge = "Hysteria2",
            selectedNodeName = null,
            selectedProtocolBadge = null,
            uplinkBps = 0L,
            downlinkBps = 0L,
            proxyOnlyMode = true,
            lastError = null
        )
        assertEquals("纯代理 · 连接中", connecting.statusPill)
        assertEquals("正在建立安全加密通道", connecting.protocolLine)
        assertFalse(connecting.particlesRunning)

        val failed = formatHorizontalTubeStatus(
            status = VpnStatus.ERROR,
            activeNodeName = null,
            activeProtocolBadge = null,
            selectedNodeName = "Example Node",
            selectedProtocolBadge = "VLESS·TLS",
            uplinkBps = 0L,
            downlinkBps = 0L,
            proxyOnlyMode = false,
            lastError = "example.com unreachable"
        )
        assertEquals("example.com unreachable", failed.protocolLine)
        assertEquals("连接", failed.actionLabel)
        assertFalse(failed.particlesRunning)

        val stopping = formatHorizontalTubeStatus(
            status = VpnStatus.DISCONNECTING,
            activeNodeName = "Example Node",
            activeProtocolBadge = "VLESS·TLS",
            selectedNodeName = "Example Node",
            selectedProtocolBadge = "VLESS·TLS",
            uplinkBps = 10L,
            downlinkBps = 10L,
            proxyOnlyMode = false,
            lastError = null
        )
        assertFalse(stopping.actionEnabled)
        assertFalse(stopping.particlesRunning)
        assertFalse(stopping.protocolLine.contains("安全通道运行中"))
    }
}
