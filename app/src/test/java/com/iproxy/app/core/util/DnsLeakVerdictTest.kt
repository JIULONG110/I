package com.iproxy.app.core.util

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DnsLeakVerdictTest {

    @Test
    fun `DNS等于出口且不同于直连就是未泄漏`() {
        val result = DnsVerdict.decide(
            exitIp = "203.0.113.10",
            dnsIp = "203.0.113.10",
            directIp = "198.51.100.20",
            directMode = false
        )
        assertEquals(DnsVerdict.NOT_LEAKED, result.verdict)
    }

    @Test
    fun `DNS等于直连就是泄漏_分流切直连的场景`() {
        val result = DnsVerdict.decide(
            exitIp = "198.51.100.20",
            dnsIp = "198.51.100.20",
            directIp = "198.51.100.20",
            directMode = false
        )
        assertEquals(DnsVerdict.LEAK_DETECTED, result.verdict)
    }

    @Test
    fun `DNS等于直连优先于等于出口`() {
        val result = DnsVerdict.decide(
            exitIp = "203.0.113.10",
            dnsIp = "198.51.100.20",
            directIp = "198.51.100.20",
            directMode = false
        )
        assertEquals(DnsVerdict.LEAK_DETECTED, result.verdict)
        assertEquals("DNS 查到的 IP 198.51.100.20 与直连 IP 一致，DNS 未走代理", result.reason)
    }

    @Test
    fun `DNS既不等于出口也不等于直连就是泄漏`() {
        val result = DnsVerdict.decide(
            exitIp = "203.0.113.10",
            dnsIp = "192.0.2.55",
            directIp = "198.51.100.20",
            directMode = false
        )
        assertEquals(DnsVerdict.LEAK_DETECTED, result.verdict)
        assertEquals("DNS 查到 192.0.2.55，出口 IP 203.0.113.10，两者不一致", result.reason)
    }

    @Test
    fun `DNS没查到就是未测出`() {
        val result = DnsVerdict.decide(
            exitIp = "203.0.113.10",
            dnsIp = null,
            directIp = "198.51.100.20",
            directMode = false
        )
        assertEquals(DnsVerdict.NOT_MEASURED, result.verdict)
    }

    @Test
    fun `直连模式就是未测出`() {
        val result = DnsVerdict.decide(
            exitIp = "198.51.100.20",
            dnsIp = "198.51.100.20",
            directIp = "198.51.100.20",
            directMode = true
        )
        assertEquals(DnsVerdict.NOT_MEASURED, result.verdict)
    }

    @Test
    fun `出口拿不到就是未测出`() {
        val result = DnsVerdict.decide(
            exitIp = null,
            dnsIp = "203.0.113.10",
            directIp = "198.51.100.20",
            directMode = false
        )
        assertEquals(DnsVerdict.NOT_MEASURED, result.verdict)
    }

    @Test
    fun `直连基线拿不到时即使DNS等于出口也不报未泄漏`() {
        val result = DnsVerdict.decide(
            exitIp = "203.0.113.10",
            dnsIp = "203.0.113.10",
            directIp = null,
            directMode = false
        )
        assertEquals(DnsVerdict.NOT_MEASURED, result.verdict)
    }

    @Test
    fun `IP前后空白不影响比较`() {
        val result = DnsVerdict.decide(
            exitIp = "203.0.113.10",
            dnsIp = " 203.0.113.10 ",
            directIp = "198.51.100.20",
            directMode = false
        )
        assertEquals(DnsVerdict.NOT_LEAKED, result.verdict)
    }

    @Test
    fun `配置国内或内网境外DNS以及主模块异常时即使旁路通过也报DNS风险`() {
        val domesticRisk = DnsLeakCheck.assessRemoteDnsRisk("223.5.5.5")
        assertNotNull(domesticRisk)
        assertNotNull(DnsLeakCheck.assessRemoteDnsRisk("https://dns.alidns.com/dns-query"))
        assertNotNull(DnsLeakCheck.assessRemoteDnsRisk("192.168.1.1:53"))
        assertNull(DnsLeakCheck.assessRemoteDnsRisk("1.1.1.1"))
        assertNull(DnsLeakCheck.assessRemoteDnsRisk("https://dns.google/dns-query"))
        assertNull(DnsLeakCheck.assessRemoteDnsRisk("100.100.100.100"))

        val withRisk = DnsVerdict.decideWithDiagnostics(
            exitIp = "203.0.113.10",
            dnsIp = "203.0.113.10",
            directIp = "198.51.100.20",
            directMode = false,
            remoteDnsRisk = domesticRisk
        )
        assertEquals(DnsVerdict.NOT_MEASURED, withRisk.verdict)
        val provenLeak = DnsVerdict.decideWithDiagnostics(
            exitIp = "203.0.113.10", dnsIp = "198.51.100.20", directIp = "198.51.100.20",
            directMode = false, remoteDnsRisk = domesticRisk
        )
        assertEquals(DnsVerdict.LEAK_DETECTED, provenLeak.verdict)

        val withModuleFail = DnsVerdict.decideWithDiagnostics(
            exitIp = "203.0.113.10",
            dnsIp = "203.0.113.10",
            directIp = "198.51.100.20",
            directMode = false,
            remoteDnsRisk = null,
            dnsModuleError = "主 DNS 模块无法解析"
        )
        assertEquals(DnsVerdict.NOT_MEASURED, withModuleFail.verdict)
        assertTrue(DnsLeakCheck.describeProbeFailure(java.net.SocketTimeoutException("Read timed out"))
            .contains("不能据此判断泄漏"))

        assertTrue(DnsLeakCheck.isFakeDnsIp("198.18.0.5"))
        assertTrue(DnsLeakCheck.isFakeDnsIp("198.19.255.254"))
        assertFalse(DnsLeakCheck.isFakeDnsIp("1.1.1.1"))
        assertFalse(DnsLeakCheck.isFakeDnsIp("198.20.0.1"))
    }
}
