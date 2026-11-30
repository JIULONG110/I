package com.iproxy.app.core.util

import java.util.Locale

/**
 * 下载测速：独立于延迟测速的功能。
 *
 * 做法：经本地 SOCKS 代理（与泄漏自检同一条路：hev -> Xray SOCKS 入站 -> 代理出站）
 * 下载一个测试文件，实测当前节点的下载吞吐。延迟（ms）只反映响应快慢，
 * 下载速度（MB/s）才反映下东西、看视频的实际快慢。
 */
data class DownloadSpeedResult(
    /** 平均下载速度，单位 MB/s。 */
    val speedMBps: Double,
    /** 实际下载字节数。 */
    val bytesDownloaded: Long,
    /** 下载耗时，单位毫秒。 */
    val elapsedMs: Long,
    val testedAtMs: Long = System.currentTimeMillis()
)

/** 纯函数：字节数 / 耗时 -> MB/s。 */
fun computeSpeedMBps(bytes: Long, elapsedMs: Long): Double {
    if (bytes <= 0L || elapsedMs <= 0L) return 0.0
    return bytes.toDouble() / 1024.0 / 1024.0 / (elapsedMs / 1000.0)
}

/** 纯函数：MB/s -> 展示文案，>= 1 用 MB/s，否则用 KB/s。 */
fun formatDownloadSpeed(speedMBps: Double): String {
    return if (speedMBps >= 1.0) {
        String.format(Locale.US, "%.1f MB/s", speedMBps)
    } else {
        String.format(Locale.US, "%d KB/s", (speedMBps * 1024.0).toInt().coerceAtLeast(0))
    }
}
