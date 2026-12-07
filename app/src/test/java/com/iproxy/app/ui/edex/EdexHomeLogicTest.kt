package com.iproxy.app.ui.edex

import com.iproxy.app.data.model.RoutingMode
import com.iproxy.app.data.model.VpnStatus
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class EdexHomeLogicTest {

    @Test
    fun `offline globe stays still and online globe spins`() {
        assertFalse(EdexHomeLogic.spins(VpnStatus.DISCONNECTED))
        assertFalse(EdexHomeLogic.spins(VpnStatus.ERROR))
        assertTrue(EdexHomeLogic.spins(VpnStatus.CONNECTING))
        assertTrue(EdexHomeLogic.spins(VpnStatus.CONNECTED))
        assertTrue(EdexHomeLogic.spins(VpnStatus.LOCKED))
    }

    @Test
    fun `missing metrics stay blank and speeds use real bytes`() {
        assertEquals("--ms", EdexHomeLogic.pingLabel(VpnStatus.DISCONNECTED, 358))
        assertEquals("--ms", EdexHomeLogic.pingLabel(VpnStatus.CONNECTED, null))
        assertEquals("--ms", EdexHomeLogic.pingLabel(VpnStatus.CONNECTED, 0))
        assertEquals("58ms", EdexHomeLogic.pingLabel(VpnStatus.CONNECTED, 58))
        assertEquals("(OFFLINE)", EdexHomeLogic.endpointLabel(VpnStatus.DISCONNECTED))
        assertEquals("--", EdexHomeLogic.endpointLabel(VpnStatus.CONNECTED))
        assertEquals("--" to "", EdexHomeLogic.tunnel(VpnStatus.DISCONNECTED, false, "tun0"))
        assertEquals("--" to "", EdexHomeLogic.tunnel(VpnStatus.CONNECTED, true, "tun0"))
        assertEquals(EdexHomeLogic.TUN_IPV4 to "tun0", EdexHomeLogic.tunnel(VpnStatus.CONNECTED, false, "tun0"))
        assertEquals(EdexHomeLogic.TUN_IPV4 to "", EdexHomeLogic.tunnel(VpnStatus.CONNECTED, false, null))
        assertEquals("绕过大陆", EdexHomeLogic.routeLabel(RoutingMode.RULE_BYPASS_CN))
        assertEquals("UP 1.00 DOWN 8.00", EdexHomeLogic.trafficHeader(125_000L, 1_000_000L))
        assertEquals("1.00 KB OUT, 0 B IN", EdexHomeLogic.trafficTotal(1000L, 0L))
        assertEquals("--", EdexHomeLogic.formatTemp(null))
        assertEquals("--", EdexHomeLogic.formatTemp(-40f))
        assertEquals("40°C", EdexHomeLogic.formatTemp(40.2f))
        assertEquals("--", EdexHomeLogic.formatGhz(null))
        assertEquals("1.86GHz", EdexHomeLogic.formatGhz(1.86f))
        assertEquals("Avg. --%", EdexHomeLogic.formatAvg(emptyList()))
        assertEquals("Avg. 63%", EdexHomeLogic.formatAvg(listOf(60f, 66f)))
    }

    @Test
    fun `sounds follow connect and disconnect edges and skip the first frame`() {
        assertEquals(emptyList<String>(), EdexHomeLogic.soundsFor(null, VpnStatus.CONNECTED))
        assertEquals(listOf("granted"), EdexHomeLogic.soundsFor(VpnStatus.CONNECTING, VpnStatus.CONNECTED))
        assertEquals(listOf("denied"), EdexHomeLogic.soundsFor(VpnStatus.CONNECTED, VpnStatus.DISCONNECTED))
        assertEquals(listOf("denied"), EdexHomeLogic.soundsFor(VpnStatus.CONNECTING, VpnStatus.ERROR))
        assertEquals(emptyList<String>(), EdexHomeLogic.soundsFor(VpnStatus.DISCONNECTED, VpnStatus.DISCONNECTED))
    }

    @Test
    fun `shell quotes the real node instead of a placeholder city`() {
        val lines = EdexHomeLogic.shellLines(
            previous = VpnStatus.CONNECTING,
            next = VpnStatus.CONNECTED,
            nodeName = "美国Y01",
            scheme = "ss",
            ping = "58ms",
            route = "绕过大陆",
            iface = "tun0",
            error = null
        )
        assertEquals(
            listOf(
                "\$ channel up · tun0 ONLINE",
                "\$ node 美国Y01 ss · 58ms",
                "\$ route mode 绕过大陆"
            ),
            lines
        )
        assertTrue(
            EdexHomeLogic.shellLines(
                VpnStatus.DISCONNECTED,
                VpnStatus.DISCONNECTED,
                "x",
                "ss",
                "--ms",
                "直连",
                "",
                null
            ).isEmpty()
        )
    }
}
