package com.iproxy.app.ui.components

import com.iproxy.app.core.util.FormatUtils
import com.iproxy.app.data.model.VpnStatus

/**
 * 横向玻璃试管里要画的实时文案。节点名和协议只来自调用方传入的当前导入/连接节点，这里不保存任何节点。
 */
internal data class TubeStatusCopy(
    val title: String,
    val speedLine: String,
    val protocolLine: String,
    val statusPill: String,
    val actionLabel: String,
    val actionImportsNode: Boolean,
    val actionEnabled: Boolean,
    val particlesRunning: Boolean
)

internal fun formatHorizontalTubeStatus(
    status: VpnStatus,
    activeNodeName: String?,
    activeProtocolBadge: String?,
    selectedNodeName: String?,
    selectedProtocolBadge: String?,
    uplinkBps: Long,
    downlinkBps: Long,
    proxyOnlyMode: Boolean,
    lastError: String?
): TubeStatusCopy {
    val connectedPhase = status == VpnStatus.CONNECTED ||
        status == VpnStatus.CONNECTING ||
        status == VpnStatus.DISCONNECTING
    val nodeName = if (connectedPhase) {
        firstNonBlank(activeNodeName, selectedNodeName)
    } else {
        firstNonBlank(selectedNodeName, activeNodeName)
    }
    val protocolBadge = if (connectedPhase) {
        firstNonBlank(activeProtocolBadge, selectedProtocolBadge)
    } else {
        firstNonBlank(selectedProtocolBadge, activeProtocolBadge)
    }
    val modeLabel = if (proxyOnlyMode) "纯代理" else "VPN"
    val speedLine = "↑ ${FormatUtils.formatSpeed(uplinkBps.coerceAtLeast(0L))}   ↓ ${FormatUtils.formatSpeed(downlinkBps.coerceAtLeast(0L))} · $modeLabel"

    val protocolLine = when (status) {
        VpnStatus.CONNECTED -> protocolBadge?.let { "$it · 安全通道运行中" } ?: "安全通道运行中"
        VpnStatus.CONNECTING -> "正在建立安全加密通道"
        VpnStatus.DISCONNECTING -> "正在断开安全加密通道"
        VpnStatus.ERROR -> firstNonBlank(lastError) ?: "连接出现异常"
        VpnStatus.DISCONNECTED -> when {
            nodeName == null -> "导入节点后即可连接"
            protocolBadge != null -> "$protocolBadge · 当前未连接"
            else -> "当前未连接"
        }
    }
    val statusPill = when (status) {
        VpnStatus.CONNECTED -> "$modeLabel · 已连接"
        VpnStatus.CONNECTING -> "$modeLabel · 连接中"
        VpnStatus.DISCONNECTING -> "$modeLabel · 断开中"
        VpnStatus.ERROR -> "$modeLabel · 异常"
        VpnStatus.DISCONNECTED -> "$modeLabel · 未连接"
    }
    val hasNode = nodeName != null
    val actionLabel = when (status) {
        VpnStatus.CONNECTED, VpnStatus.CONNECTING, VpnStatus.DISCONNECTING -> "断开连接"
        VpnStatus.ERROR, VpnStatus.DISCONNECTED -> if (hasNode) "连接" else "去导入"
    }

    return TubeStatusCopy(
        title = nodeName?.let { "I · $it" } ?: "I · 尚未导入节点",
        speedLine = speedLine,
        protocolLine = protocolLine,
        statusPill = statusPill,
        actionLabel = actionLabel,
        actionImportsNode = !hasNode && (status == VpnStatus.DISCONNECTED || status == VpnStatus.ERROR),
        actionEnabled = status != VpnStatus.DISCONNECTING,
        particlesRunning = status == VpnStatus.CONNECTED
    )
}

private fun firstNonBlank(vararg values: String?): String? {
    return values.firstOrNull { !it.isNullOrBlank() }?.trim()
}
