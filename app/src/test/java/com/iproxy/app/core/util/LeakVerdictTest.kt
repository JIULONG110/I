package com.iproxy.app.core.util

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class LeakVerdictTest {

    @Test
    fun `SOCKS 不可达就是泄漏`() {
        val result = LeakVerdict.decide(socksReachable = false, exitIp = null, directIp = null)
        assertEquals(LeakVerdict.LEAK_DETECTED, result.verdict)
    }

    @Test
    fun `SOCKS 不可达优先于一切_即使两个 IP 看起来不同也报泄漏`() {
        val result = LeakVerdict.decide(
            socksReachable = false,
            exitIp = "203.0.113.10",
            directIp = "198.51.100.20"
        )
        assertEquals(LeakVerdict.LEAK_DETECTED, result.verdict)
    }

    @Test
    fun `出口等于直连就是泄漏`() {
        val result = LeakVerdict.decide(
            socksReachable = true,
            exitIp = "203.0.113.10",
            directIp = "203.0.113.10"
        )
        assertEquals(LeakVerdict.LEAK_DETECTED, result.verdict)
        assertEquals("出口 IP 与直连 IP 一致，流量未走代理", result.reason)
    }

    @Test
    fun `出口不同于直连就是未泄漏`() {
        val result = LeakVerdict.decide(
            socksReachable = true,
            exitIp = "203.0.113.10",
            directIp = "198.51.100.20"
        )
        assertEquals(LeakVerdict.NOT_LEAKED, result.verdict)
    }

    @Test
    fun `直连基线拿不到就是无法判断`() {
        val result = LeakVerdict.decide(
            socksReachable = true,
            exitIp = "203.0.113.10",
            directIp = null
        )
        assertEquals(LeakVerdict.UNKNOWN, result.verdict)
    }

    @Test
    fun `出口拿不到就是无法判断`() {
        val result = LeakVerdict.decide(
            socksReachable = true,
            exitIp = null,
            directIp = "198.51.100.20"
        )
        assertEquals(LeakVerdict.UNKNOWN, result.verdict)
    }

    @Test
    fun `IP 前后空白不影响比较`() {
        val result = LeakVerdict.decide(
            socksReachable = true,
            exitIp = " 203.0.113.10 ",
            directIp = "203.0.113.10"
        )
        assertEquals(LeakVerdict.LEAK_DETECTED, result.verdict)
    }
}
