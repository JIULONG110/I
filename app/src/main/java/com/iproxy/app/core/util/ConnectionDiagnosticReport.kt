package com.iproxy.app.core.util

import com.iproxy.app.BuildConfig
import com.iproxy.app.data.model.AppSettings
import com.iproxy.app.data.model.VpnRuntimeState
import com.iproxy.app.data.repository.LeakCheckResult
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** A shareable summary containing results and state, never node credentials or endpoint addresses. */
object ConnectionDiagnosticReport {
    fun create(
        state: VpnRuntimeState,
        settings: AppSettings,
        check: LeakCheckResult?,
        checkError: String?,
        nowMs: Long = System.currentTimeMillis()
    ): String = buildString {
        val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss 'UTC'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        appendLine("I 连接诊断 · ${time.format(Date(nowMs))}")
        appendLine("应用版本：${BuildConfig.VERSION_NAME}")
        appendLine("内核：${settings.proxyCore.title} · 状态：${state.status}")
        appendLine("模式：${settings.routingMode.title} · VPN：${if (settings.proxyOnlyMode) "关闭（本地代理）" else "开启"}")
        appendLine("自动重连：${settings.autoReconnect} · 应用内网络锁：${settings.killSwitch}")
        val aiShieldMode = when {
            !settings.aiShieldEnabled -> "关闭"
            settings.aiDedicatedNodeId.isNotBlank() -> "开启（独立 AI 固定出口）"
            else -> "开启（跟随主出口）"
        }
        val aiCircuitState = when {
            !settings.aiShieldEnabled -> "未启用"
            settings.aiCircuitTripped -> "已触发硬熔断"
            settings.aiHardFailClosed -> "正常待命（硬熔断开启）"
            else -> "正常待命"
        }
        appendLine("AI 防封护盾：$aiShieldMode · 熔断状态：$aiCircuitState")
        appendLine("连接前优选：${settings.autoPreferPlaybackNode} · 备用节点：${settings.autoFallbackNode}")
        appendLine("重连次数：${state.reconnectAttempt} · 最近延迟：${state.lastLatencyMs ?: "未测"}")
        appendLine("连接错误类别：${errorCategory(state.lastError)}")
        appendLine("自检：${if (check == null) "未运行" else "已运行"}")
        if (check != null) {
            appendLine("隧道结论：${check.verdict}")
            appendLine("DNS 模块解析：${if (check.dnsModuleResolved) "成功" else "未证实"}")
            appendLine("DNS 出口实测：${if (check.dnsMeasured) "成功" else "未测出"}")
            appendLine("DNS 泄漏结论：${check.dnsVerdict}")
            appendLine("出口 IP：${if (check.publicIp.isBlank()) "未测出" else "已测出（已隐藏）"}")
            appendLine("直连 IP：${if (check.directIp.isBlank()) "未测出" else "已测出（已隐藏）"}")
        }
        if (checkError != null) appendLine("自检错误类别：${errorCategory(checkError)}")
        append("报告不包含节点地址、IP、订阅链接或连接凭据。")
    }

    private fun errorCategory(error: String?): String {
        if (error.isNullOrBlank()) return "无"
        return when {
            "授权" in error || "permission" in error.lowercase() -> "VPN 授权"
            "DNS" in error || "解析" in error -> "DNS 解析"
            "超时" in error || "timeout" in error.lowercase() -> "连接超时"
            "SOCKS" in error -> "本地代理通路"
            "启动" in error || "内核" in error -> "内核启动"
            else -> "其他连接错误"
        }
    }
}
