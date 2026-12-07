package com.iproxy.app.core.util

/**
 * 连接自检结论。
 *
 * 只有拿到肯定证据（走 SOCKS 的出口 IP 与直连基线 IP 都已知且不同）
 * 才能报 NOT_LEAKED；其他任何拿不准的情况都不许声称“未泄漏”。
 */
enum class LeakVerdict {
    NOT_LEAKED,
    LEAK_DETECTED,
    UNKNOWN;

    companion object {
        /**
         * 纯函数：只根据输入算结论，不联网，方便单元测试。
         *
         * @param socksReachable SOCKS 隧道是否连得上（false = 隧道已死）
         * @param exitIp 经 SOCKS 查到的出口 IP（不知道传 null）
         * @param directIp 直连基线 IP（不知道传 null）
         */
        fun decide(socksReachable: Boolean, exitIp: String?, directIp: String?): LeakVerdictResult {
            if (!socksReachable) {
                return LeakVerdictResult(
                    UNKNOWN,
                    "SOCKS 隧道不可达，无法验证流量是否泄漏"
                )
            }
            val exit = exitIp?.trim().orEmpty()
            val direct = directIp?.trim().orEmpty()
            if (exit.isBlank()) {
                return LeakVerdictResult(
                    UNKNOWN,
                    "出口 IP 未获得，无法判断"
                )
            }
            if (direct.isBlank()) {
                return LeakVerdictResult(
                    UNKNOWN,
                    "直连基线未获得，无法判断"
                )
            }
            if (exit == direct) {
                return LeakVerdictResult(
                    LEAK_DETECTED,
                    "出口 IP 与直连 IP 一致，流量未走代理"
                )
            }
            return LeakVerdictResult(
                NOT_LEAKED,
                "出口 IP 与直连 IP 不同"
            )
        }
    }
}

data class LeakVerdictResult(
    val verdict: LeakVerdict,
    val reason: String
)
