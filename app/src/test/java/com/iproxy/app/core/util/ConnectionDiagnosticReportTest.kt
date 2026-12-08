package com.iproxy.app.core.util

import com.iproxy.app.data.model.AppSettings
import com.iproxy.app.data.model.VpnRuntimeState
import com.iproxy.app.data.model.VpnStatus
import com.iproxy.app.data.repository.LeakCheckResult
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ConnectionDiagnosticReportTest {
    @Test
    fun `diagnostic report hides node names addresses and raw errors`() {
        val state = VpnRuntimeState(
            status = VpnStatus.ERROR,
            activeNodeName = "私人节点 secret.example.com",
            lastError = "连接超时 secret.example.com:443 token=abcd"
        )
        val check = LeakCheckResult(
            publicIp = "203.0.113.5", country = "", region = "", city = "", isp = "",
            dnsServers = listOf("1.1.1.1"), dnsMeasured = false, directIp = "198.51.100.3",
            verdict = LeakVerdict.UNKNOWN, verdictReason = "", dnsVerdict = DnsVerdict.NOT_MEASURED,
            dnsVerdictReason = "", dnsResolverIp = "", dnsServerId = "", checkedAtMs = 1L
        )
        val settings = AppSettings(
            aiShieldEnabled = true,
            aiDedicatedNodeId = "secret-ai-node.example.com",
            aiPinnedExitIp = "203.0.113.88",
            aiCircuitTripped = true,
            aiCircuitTrippedReason = "出口 IP 漂移"
        )
        val report = ConnectionDiagnosticReport.create(state, settings, check, null, nowMs = 1L)
        assertTrue(report.contains("连接错误类别：连接超时"))
        assertTrue(report.contains("DNS 出口实测：未测出"))
        assertTrue(report.contains("AI 防封护盾：开启（独立 AI 固定出口）"))
        assertTrue(report.contains("已触发硬熔断"))
        for (secret in listOf("私人节点", "secret.example.com", "token=", "203.0.113.5", "198.51.100.3", "secret-ai-node.example.com", "203.0.113.88")) {
            assertFalse(report.contains(secret), "Report leaked: $secret")
        }
    }
}
