package com.iproxy.app.core.util

/**
 * 真实 DNS 检测的结论：拿 whoami.cloudflare.com TXT 查到的 IP（即权威服务器
 * 看到的“是谁在问”）跟出口 IP / 直连基线 IP 对照。
 *
 * 只有拿到肯定证据（DNS 查到的 IP 与出口 IP 一致，且与直连基线不同）
 * 才能报 NOT_LEAKED；其他任何拿不准的情况都不许声称“DNS 未泄漏”。
 */
enum class DnsVerdict {
    NOT_LEAKED,
    LEAK_DETECTED,
    NOT_MEASURED;

    companion object {

        /**
         * 纯函数：只根据输入算结论，不联网，方便单元测试。
         *
         * @param exitIp 经 SOCKS 查到的出口 IP（不知道传 null）
         * @param dnsIp whoami TXT 查到的 IP（不知道传 null）
         * @param directIp 直连基线 IP（不知道传 null）
         * @param directMode 当前是否为直连模式（直连模式下 DNS 走直连是预期行为，不适用泄漏判断）
         */
        fun decide(
            exitIp: String?,
            dnsIp: String?,
            directIp: String?,
            directMode: Boolean
        ): DnsVerdictResult {
            if (directMode) {
                return DnsVerdictResult(
                    NOT_MEASURED,
                    "当前为直连模式，不适用泄漏判断"
                )
            }
            val dns = dnsIp?.trim().orEmpty()
            if (dns.isBlank()) {
                return DnsVerdictResult(
                    NOT_MEASURED,
                    "DNS 未测出"
                )
            }
            val direct = directIp?.trim().orEmpty()
            if (direct.isNotBlank() && dns == direct) {
                return DnsVerdictResult(
                    LEAK_DETECTED,
                    "DNS 查到的 IP $dns 与直连 IP 一致，DNS 未走代理"
                )
            }
            val exit = exitIp?.trim().orEmpty()
            if (exit.isNotBlank() && dns != exit) {
                return DnsVerdictResult(
                    LEAK_DETECTED,
                    "DNS 查到 $dns，出口 IP $exit，两者不一致"
                )
            }
            if (exit.isBlank()) {
                return DnsVerdictResult(
                    NOT_MEASURED,
                    "出口 IP 未获得，无法判断"
                )
            }
            if (direct.isBlank()) {
                return DnsVerdictResult(
                    NOT_MEASURED,
                    "直连基线未获得，无法判断"
                )
            }
            return DnsVerdictResult(
                NOT_LEAKED,
                "DNS 查到 $dns，与出口 IP 一致"
            )
        }

        /**
         * 综合判断 DNS 泄漏结论：除比对出口 IP / 直连基线外，同时纳管 `remoteDns` 配置风险与主 DNS 模块实测结果。
         */
        fun decideWithDiagnostics(
            exitIp: String?,
            dnsIp: String?,
            directIp: String?,
            directMode: Boolean,
            remoteDnsRisk: String? = null,
            dnsModuleError: String? = null
        ): DnsVerdictResult {
            if (directMode) {
                return DnsVerdictResult(
                    NOT_MEASURED,
                    "当前为直连模式，不适用泄漏判断"
                )
            }
            val base = decide(exitIp = exitIp, dnsIp = dnsIp, directIp = directIp, directMode = false)
            if (base.verdict == LEAK_DETECTED) return base
            if (!remoteDnsRisk.isNullOrBlank()) {
                return DnsVerdictResult(
                    NOT_MEASURED,
                    "DNS 配置有风险：$remoteDnsRisk；未取得实际泄漏证据"
                )
            }
            if (base.verdict == NOT_LEAKED && !dnsModuleError.isNullOrBlank()) {
                return DnsVerdictResult(
                    NOT_MEASURED,
                    "出口 DNS 一致，但$dnsModuleError；尚不能确认 DNS 通路正常"
                )
            }
            return base
        }
    }
}

data class DnsVerdictResult(
    val verdict: DnsVerdict,
    val reason: String
)
