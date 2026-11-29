package com.iproxy.app.core.util

/**
 * 断线重连退避策略：纯函数，便于单元测试。
 * nextDelayMs(attempt) 返回第 attempt 次重连尝试前的等待毫秒数（attempt 从 1 开始）。
 */
object ReconnectPolicy {

    fun nextDelayMs(attempt: Int): Long = when (attempt) {
        1 -> 2_000L
        2 -> 4_000L
        3 -> 8_000L
        4 -> 15_000L
        else -> 30_000L
    }
}
