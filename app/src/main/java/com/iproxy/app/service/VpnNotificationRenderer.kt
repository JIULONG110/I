package com.iproxy.app.service

import com.iproxy.app.core.util.FormatUtils

internal data class VpnNotificationCopy(
    val compactTitle: String,
    val expandedTitle: String,
    val statusBadge: String,
    val speedLine: String,
    val footerSubtitle: String,
    val actionLabel: String,
    val compactActionLabel: String,
    val fallbackText: String
)

internal object VpnNotificationFormatter {

    fun formatConnecting(nodeName: String?, proxyOnlyMode: Boolean): VpnNotificationCopy {
        val cleanName = nodeName?.takeIf { it.isNotBlank() } ?: "安全加密通道"
        val modeLabel = if (proxyOnlyMode) "纯代理" else "VPN"
        return VpnNotificationCopy(
            compactTitle = "I · 正在连接 $cleanName",
            expandedTitle = "I · $cleanName",
            statusBadge = "$modeLabel · 连接中",
            speedLine = "正在初始化 Xray 内核与加密隧道...",
            footerSubtitle = "连接建立中 · 请稍候",
            actionLabel = "断开连接",
            compactActionLabel = "取消",
            fallbackText = "正在连接 · 准备启动代理内核"
        )
    }

    fun formatConnected(
        nodeName: String,
        protocolBadge: String,
        uplinkBps: Long,
        downlinkBps: Long,
        proxyOnlyMode: Boolean
    ): VpnNotificationCopy {
        val modeLabel = if (proxyOnlyMode) "纯代理" else "VPN"
        val cleanProto = protocolBadge.ifBlank { "安全节点" }
        val speedSummary = "↑ ${FormatUtils.formatSpeed(uplinkBps)}   ↓ ${FormatUtils.formatSpeed(downlinkBps)} · $modeLabel"
        return VpnNotificationCopy(
            compactTitle = "I · $nodeName",
            expandedTitle = "I · $nodeName",
            statusBadge = "$modeLabel · 已连接",
            speedLine = speedSummary,
            footerSubtitle = "$cleanProto · 安全通道运行中",
            actionLabel = "断开连接",
            compactActionLabel = "断开",
            fallbackText = "$speedSummary · 已连接"
        )
    }

    fun formatLocked(nodeName: String, attempt: Int): VpnNotificationCopy {
        val cleanName = nodeName.takeIf { it.isNotBlank() } ?: "安全加密通道"
        val speedLine = "网络已锁定，重连中（第 $attempt 次）"
        return VpnNotificationCopy(
            compactTitle = "I · $cleanName",
            expandedTitle = "I · $cleanName",
            statusBadge = "网络已锁定 · 重连中",
            speedLine = speedLine,
            footerSubtitle = "流量已锁定，不会明文直连",
            actionLabel = "断开连接",
            compactActionLabel = "断开",
            fallbackText = "$speedLine · 流量已锁定"
        )
    }
}
