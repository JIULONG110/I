package com.iproxy.app.ui.edex

import com.iproxy.app.data.model.RoutingMode
import com.iproxy.app.data.model.VpnStatus
import java.util.Locale
import kotlin.math.roundToInt

internal object EdexHomeLogic {
    const val TUN_IPV4 = "10.0.0.2"

    fun spins(status: VpnStatus): Boolean = when (status) {
        VpnStatus.CONNECTING,
        VpnStatus.CONNECTED,
        VpnStatus.DISCONNECTING,
        VpnStatus.LOCKED -> true
        VpnStatus.DISCONNECTED,
        VpnStatus.ERROR -> false
    }

    fun stateLabel(status: VpnStatus): String = when (status) {
        VpnStatus.DISCONNECTED -> "OFFLINE"
        VpnStatus.CONNECTING -> "CONNECTING"
        VpnStatus.CONNECTED -> "ONLINE"
        VpnStatus.DISCONNECTING -> "CLOSING"
        VpnStatus.ERROR -> "ERROR"
        VpnStatus.LOCKED -> "LOCKED"
    }

    fun routeLabel(mode: RoutingMode): String = when (mode) {
        RoutingMode.RULE_BYPASS_CN -> "绕过大陆"
        RoutingMode.GLOBAL_PROXY -> "全局代理"
        RoutingMode.DIRECT -> "直连"
    }

    /**
     * 断开时不显示节点历史测速，避免 OFFLINE 旁边出现一个像实时延迟的数字。
     * 连接中 / 已连接 / 锁定才显示最近一次真实测速。
     */
    fun pingLabel(status: VpnStatus, latencyMs: Long?): String {
        val show = status == VpnStatus.CONNECTED ||
            status == VpnStatus.CONNECTING ||
            status == VpnStatus.LOCKED
        if (!show || latencyMs == null || latencyMs <= 0L) return "--ms"
        return "${latencyMs}ms"
    }

    fun endpointLabel(status: VpnStatus): String {
        return if (spins(status) && status != VpnStatus.DISCONNECTING) "--" else "(OFFLINE)"
    }

    /**
     * 隧道地址。只有 VPN 口已经建立且不是仅本地代理时才显示配置好的 tun 地址。
     * 读到真实网卡名时一并返回；读不到就不写 tun0。
     */
    fun tunnel(status: VpnStatus, proxyOnly: Boolean, observedName: String?): Pair<String, String> {
        val up = status == VpnStatus.CONNECTED || status == VpnStatus.LOCKED
        if (!up || proxyOnly) return "--" to ""
        val name = observedName?.takeIf { it.isNotBlank() }.orEmpty()
        return TUN_IPV4 to name
    }

    /** eDEX 网络图用的 Mbps：1 Mbps = 125000 B/s。 */
    fun mbps(bytesPerSec: Long): Double = bytesPerSec.coerceAtLeast(0L) / 125_000.0

    fun trafficHeader(upBps: Long, downBps: Long): String {
        return "UP ${formatMbps(upBps)} DOWN ${formatMbps(downBps)}"
    }

    fun formatMbps(bytesPerSec: Long): String {
        return String.format(Locale.US, "%.2f", mbps(bytesPerSec))
    }

    /** 与预览页 pb() 相同的 1000 进制，再整体大写成 KB。 */
    fun formatEdexBytes(bytes: Long): String {
        if (bytes <= 0L) return "0 B"
        val units = arrayOf("B", "kB", "MB", "GB")
        var value = bytes.toDouble()
        var index = 0
        while (value >= 1000.0 && index < units.lastIndex) {
            value /= 1000.0
            index++
        }
        val number = when {
            index == 0 -> value.roundToInt().toString()
            value < 10.0 -> String.format(Locale.US, "%.2f", value)
            value < 100.0 -> String.format(Locale.US, "%.1f", value)
            else -> value.roundToInt().toString()
        }
        return "$number ${units[index]}"
    }

    fun trafficTotal(upBytes: Long, downBytes: Long): String {
        val out = formatEdexBytes(upBytes)
        val inn = formatEdexBytes(downBytes)
        return "$out OUT, $inn IN".uppercase(Locale.US)
    }

    fun formatTemp(celsius: Float?): String {
        if (celsius == null || celsius < -20f || celsius > 125f) return "--"
        return "${celsius.roundToInt()}°C"
    }

    fun formatGhz(ghz: Float?): String {
        if (ghz == null || ghz <= 0f || ghz > 8f) return "--"
        return String.format(Locale.US, "%.2fGHz", ghz)
    }

    fun formatTasks(tasks: Int?): String {
        if (tasks == null || tasks <= 0) return "--"
        return tasks.toString()
    }

    fun formatAvg(values: List<Float>): String {
        if (values.isEmpty()) return "Avg. --%"
        return "Avg. ${values.average().roundToInt()}%"
    }

    fun coreGroups(count: Int): Pair<IntRange, IntRange?> {
        if (count <= 1) return 0 until count.coerceAtLeast(0) to null
        val mid = count / 2
        return (0 until mid) to (mid until count)
    }

    fun coreLabel(range: IntRange): String {
        if (range.isEmpty()) return "# --"
        val first = range.first + 1
        val last = range.last + 1
        return if (first == last) "# $first" else "# $first - $last"
    }

    /**
     * 状态边沿对应的音效。首次进入界面（previous == null）不发声。
     * scan 只在真正开始连接时播放，granted 在进入 ONLINE 时播放，denied 在断开或失败时播放。
     */
    fun soundsFor(previous: VpnStatus?, next: VpnStatus): List<String> {
        if (previous == null || previous == next) return emptyList()
        val sounds = ArrayList<String>(2)
        if (next == VpnStatus.CONNECTED && previous != VpnStatus.CONNECTED) sounds += "granted"
        val dropped = next == VpnStatus.DISCONNECTED || next == VpnStatus.ERROR
        val wasUp = previous == VpnStatus.CONNECTED ||
            previous == VpnStatus.CONNECTING ||
            previous == VpnStatus.DISCONNECTING ||
            previous == VpnStatus.LOCKED
        if (dropped && wasUp && next != previous) sounds += "denied"
        return sounds
    }

    fun shellLines(
        previous: VpnStatus?,
        next: VpnStatus,
        nodeName: String?,
        scheme: String?,
        ping: String,
        route: String,
        iface: String,
        error: String?
    ): List<String> {
        if (previous == null || previous == next) return emptyList()
        val lines = ArrayList<String>(4)
        when (next) {
            VpnStatus.CONNECTING -> lines += "\$ channel up · starting"
            VpnStatus.CONNECTED -> lines += channelUp(next, nodeName, scheme, ping, route, iface)
            VpnStatus.LOCKED -> {
                if (previous == VpnStatus.CONNECTED) {
                    lines += "\$ channel hold · locked"
                } else {
                    lines += channelUp(next, nodeName, scheme, ping, route, iface)
                }
            }
            VpnStatus.DISCONNECTING -> lines += "\$ channel down · closing"
            VpnStatus.DISCONNECTED -> lines += "\$ channel down · standby"
            VpnStatus.ERROR -> {
                val detail = error?.lineSequence()?.firstOrNull()?.trim()?.take(72).orEmpty()
                lines += if (detail.isBlank()) "\$ channel error" else "\$ channel error · $detail"
            }
        }
        return lines
    }

    private fun channelUp(
        status: VpnStatus,
        nodeName: String?,
        scheme: String?,
        ping: String,
        route: String,
        iface: String
    ): List<String> {
        val ifacePart = if (iface.isBlank()) stateLabel(status) else "$iface ${stateLabel(status)}"
        val node = nodeName?.takeIf { it.isNotBlank() } ?: "(none)"
        val proto = scheme?.takeIf { it.isNotBlank() } ?: "--"
        return listOf(
            "\$ channel up · $ifacePart",
            "\$ node $node $proto · $ping",
            "\$ route mode $route"
        )
    }
}
