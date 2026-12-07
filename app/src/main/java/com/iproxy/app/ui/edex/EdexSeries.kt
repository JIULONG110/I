package com.iproxy.app.ui.edex

/**
 * 时间序列。绘图窗口左侧用最早一个真实采样拉平补齐，保证轨迹一出现就铺满宽度。
 * 补齐值等于已测到的最早读数（没有读数时为 0），不生成随机波形。
 */
internal class EdexSeries {
    private val samples = ArrayDeque<Pair<Long, Float>>()

    fun append(timeMs: Long, value: Float) {
        val last = samples.lastOrNull()
        if (last != null && timeMs < last.first) return
        samples.addLast(timeMs to value)
        val cutoff = timeMs - MAX_KEEP_MS
        while (samples.size > 2 && samples.first().first < cutoff) {
            samples.removeFirst()
        }
    }

    fun latest(): Float? = samples.lastOrNull()?.second

    fun points(nowMs: Long, windowMs: Long, stepMs: Long): List<Pair<Long, Float>> {
        if (windowMs <= 0L) return emptyList()
        val step = stepMs.coerceAtLeast(1L)
        val start = nowMs - windowMs
        val existing = samples.filter { it.first in start..nowMs }
        val anchor = existing.firstOrNull()?.second ?: samples.lastOrNull()?.second ?: 0f
        val firstReal = existing.firstOrNull()?.first ?: (nowMs + 1L)
        val head = ArrayList<Pair<Long, Float>>()
        var t = start
        while (t < firstReal && t <= nowMs) {
            head.add(t to anchor)
            t += step
        }
        return head + existing
    }

    companion object {
        private const val MAX_KEEP_MS = 120_000L
    }
}
