package com.iproxy.app.service

import com.iproxy.app.data.model.AppSettings
import com.iproxy.app.data.model.PerAppMode
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class IVpnServiceConfigTest {

    @Test
    fun `hev tunnel yaml omits username and password so Xray noauth matches`() {
        val yaml = IVpnService.buildHevTunnelConfigYaml(AppSettings())

        assertFalse(yaml.contains("username"))
        assertFalse(yaml.contains("password"))
        assertFalse(yaml.contains("ipv6:"))
        assertTrue(yaml.contains("mtu: 1500"))
        assertTrue(yaml.contains("ipv4: 10.0.0.2"))
        assertTrue(yaml.contains("port: 10808"))
        assertTrue(yaml.contains("address: 127.0.0.1"))
        assertTrue(yaml.contains("udp: 'udp'"))
        assertTrue(yaml.contains("task-stack-size: 86016"))
    }

    @Test
    fun `hev tunnel yaml includes ipv6 and custom port when enabled`() {
        val yaml = IVpnService.buildHevTunnelConfigYaml(
            AppSettings(
                enableIpv6 = true,
                socksPort = 20808,
                vpnMtu = 1420
            )
        )

        assertTrue(yaml.contains("ipv6: 'fd00::2'"))
        assertTrue(yaml.contains("port: 20808"))
        assertTrue(yaml.contains("mtu: 1420"))
        assertFalse(yaml.contains("username"))
        assertFalse(yaml.contains("password"))
    }

    @Test
    fun `notification formatter exposes real node name, speeds, mode and disconnect label`() {
        val connectedVpn = VpnNotificationFormatter.formatConnected(
            nodeName = "美国静态 (链式代理)",
            protocolBadge = "链式代理·2跳",
            uplinkBps = 40L,
            downlinkBps = 2048L,
            proxyOnlyMode = false
        )
        assertTrue(connectedVpn.expandedTitle.contains("美国静态 (链式代理)"))
        assertTrue(connectedVpn.speedLine.contains("↑ 40 B/s"))
        assertTrue(connectedVpn.speedLine.contains("↓ 2.00 KB/s"))
        assertTrue(connectedVpn.speedLine.contains("VPN"))
        assertTrue(connectedVpn.statusBadge.contains("VPN"))
        assertTrue(connectedVpn.actionLabel == "断开连接")

        val connectedProxyOnly = VpnNotificationFormatter.formatConnected(
            nodeName = "香港高速",
            protocolBadge = "VLESS·REALITY",
            uplinkBps = 0L,
            downlinkBps = 0L,
            proxyOnlyMode = true
        )
        assertTrue(connectedProxyOnly.statusBadge.contains("纯代理"))
        assertTrue(connectedProxyOnly.speedLine.contains("纯代理"))

        val connecting = VpnNotificationFormatter.formatConnecting(nodeName = "日本节点", proxyOnlyMode = false)
        assertTrue(connecting.expandedTitle.contains("日本节点"))
        assertTrue(connecting.statusBadge.contains("连接中"))
    }

    @Test
    fun `compact tube notification uses 8 distinct compact node-style frames`() {
        assertEquals(8, IVpnService.COMPACT_TUBE_FRAMES.size)
        assertEquals(8, IVpnService.COMPACT_TUBE_FRAMES.distinct().size)
        assertEquals(80, IVpnService.EXPANDED_TUBE_FRAME_COUNT)
    }

    @Test
    fun `one slow SOCKS handshake keeps active sessions alive`() = runBlocking {
        var probes = 0
        assertTrue(IVpnService.isWatchdogHealthy(false, true) { ++probes == 2 })
        assertEquals(2, probes)
        assertFalse(IVpnService.isWatchdogHealthy(false, false) { error("tunnel already stopped") })
        assertTrue(IVpnService.isWatchdogHealthy(true, false) { true })
        assertFalse(IVpnService.isWatchdogHealthy(true, false) { false })
    }

    @Test
    fun `sing-box native TUN watchdog checks engine liveness and SOCKS probe without hev`() = runBlocking {
        assertTrue(
            IVpnService.isWatchdogHealthy(
                proxyOnlyMode = false,
                hevRunning = false,
                isSingBox = true,
                singBoxRunning = true
            ) { true }
        )
        assertFalse(
            IVpnService.isWatchdogHealthy(
                proxyOnlyMode = false,
                hevRunning = true,
                isSingBox = true,
                singBoxRunning = false
            ) { error("sing-box engine already stopped") }
        )
        assertFalse(
            IVpnService.isWatchdogHealthy(
                proxyOnlyMode = false,
                hevRunning = false,
                isSingBox = true,
                singBoxRunning = true
            ) { false }
        )
        assertTrue(
            IVpnService.isWatchdogHealthy(
                proxyOnlyMode = true,
                hevRunning = false,
                isSingBox = true,
                singBoxRunning = true
            ) { true }
        )
    }

    @Test
    fun `recover on handoff and after the last network returns but ignore duplicate notifications`() {
        val history = PhysicalNetworkHistory()
        assertFalse(history.update(null))
        assertFalse(history.update(1))
        assertFalse(history.update(1))
        assertTrue(history.update(2))
        assertFalse(history.update(null))
        assertFalse(history.update(null))
        assertTrue(history.update(2))
        assertFalse(history.update(2))
        assertFalse(history.update(null))
        assertTrue(history.update(3))
    }

    @Test
    fun `only-proxy-selected mode fails closed when no valid installed package is selected`() {
        val emptySelection = AppSettings(
            perAppMode = PerAppMode.ONLY_PROXY_SELECTED,
            selectedAppPackages = emptySet(),
            proxyOnlyMode = false
        )
        assertNotNull(
            IVpnService.validatePerAppPolicyError(emptySelection, "com.iproxy.app") { true }
        )

        val selfOrUninstalledOnly = AppSettings(
            perAppMode = PerAppMode.ONLY_PROXY_SELECTED,
            selectedAppPackages = setOf("com.iproxy.app", "com.missing.app"),
            proxyOnlyMode = false
        )
        assertNotNull(
            IVpnService.validatePerAppPolicyError(selfOrUninstalledOnly, "com.iproxy.app") { pkg ->
                pkg == "com.iproxy.app"
            }
        )

        val validSelection = AppSettings(
            perAppMode = PerAppMode.ONLY_PROXY_SELECTED,
            selectedAppPackages = setOf("com.iproxy.app", "org.mozilla.firefox", "com.missing.app"),
            proxyOnlyMode = false
        )
        assertEquals(
            listOf("org.mozilla.firefox"),
            IVpnService.resolveValidAllowedPackages(validSelection, "com.iproxy.app") { pkg ->
                pkg == "org.mozilla.firefox"
            }
        )
        assertNull(
            IVpnService.validatePerAppPolicyError(validSelection, "com.iproxy.app") { pkg ->
                pkg == "org.mozilla.firefox"
            }
        )

        assertNull(
            IVpnService.validatePerAppPolicyError(
                emptySelection.copy(proxyOnlyMode = true),
                "com.iproxy.app"
            ) { true }
        )
        assertNull(
            IVpnService.validatePerAppPolicyError(
                emptySelection.copy(perAppMode = PerAppMode.BYPASS_SELECTED),
                "com.iproxy.app"
            ) { false }
        )
    }
}
