package com.iproxy.app.core.util

import com.iproxy.app.data.model.ProtocolType
import com.iproxy.app.data.model.ServerNode
import java.util.Locale
import java.util.TimeZone

enum class AiRiskLevel {
    SAFE,
    CAUTION,
    HIGH_RISK,
    UNKNOWN
}

data class AiRiskAssessment(
    val level: AiRiskLevel,
    val title: String,
    val reason: String,
    val advice: String
)

/**
 * AI 防封护盾核心策略：统一维护 Claude / ChatGPT / Gemini 及其人机验证域、
 * 禁用地区识别、出口风控评估、IP 漂移熔断与设备时区/语言环境自检。
 */
object AiShieldPolicy {

    val CLAUDE_DOMAINS: List<String> = listOf(
        "claude.ai",
        "anthropic.com",
        "claude.com",
        "claudeusercontent.com",
        "statsig.anthropic.com"
    )

    val CHATGPT_DOMAINS: List<String> = listOf(
        "openai.com",
        "chatgpt.com",
        "oaistatic.com",
        "oaiusercontent.com",
        "sora.com",
        "chat.com"
    )

    val GEMINI_DOMAINS: List<String> = listOf(
        "gemini.google.com",
        "aistudio.google.com",
        "generativelanguage.googleapis.com",
        "alkalimakersuite-pa.clients6.google.com",
        "makersuite.google.com",
        "bard.google.com",
        "deepmind.com",
        "deepmind.google",
        "notebooklm.google.com",
        "notebooklm.google",
        "labs.google",
        "aisandbox-pa.googleapis.com"
    )

    val SHARED_RISK_DOMAINS: List<String> = listOf(
        "challenges.cloudflare.com",
        "turnstile.cloudflare.com",
        "arkoselabs.com",
        "funcaptcha.com",
        "js.stripe.com",
        "api.stripe.com"
    )

    val GOOGLE_AUTH_DOMAINS: List<String> = listOf(
        "accounts.google.com",
        "oauth2.googleapis.com"
    )

    /** 屏蔽 QUIC (HTTP/3 UDP 443) 与 WebRTC STUN (UDP 3478/5349/19302) 端口，防止绕过或漏出真实 IP。 */
    val BLOCKED_UDP_PORTS: List<Int> = listOf(443, 3478, 5349, 19302)

    /** 屏蔽 Android 系统 Private DNS (DoT TCP 853)，迫使 DNS 解析落入代理核内模块与专属 AI 出口。 */
    val BLOCKED_TCP_PORTS: List<Int> = listOf(853)

    const val BLOCKED_UDP_PORTS_SPEC: String = "443,3478,5349,19302"
    const val BLOCKED_TCP_PORTS_SPEC: String = "853"

    private val UNSUPPORTED_COUNTRY_CODES = setOf(
        "cn", "hk", "mo", "ru", "by", "kp", "ir", "sy", "cu", "ve"
    )

    private val UNSUPPORTED_ENGLISH_NAMES = setOf(
        "china",
        "mainland china",
        "people's republic of china",
        "prc",
        "hong kong",
        "hongkong",
        "hong kong sar",
        "macao",
        "macau",
        "macao sar",
        "macau sar",
        "russia",
        "russian federation",
        "belarus",
        "republic of belarus",
        "north korea",
        "dprk",
        "democratic people's republic of korea",
        "iran",
        "islamic republic of iran",
        "syria",
        "syrian arab republic",
        "cuba",
        "republic of cuba",
        "venezuela",
        "bolivarian republic of venezuela"
    )

    private val UNSUPPORTED_CHINESE_NAMES = listOf(
        "中国大陆",
        "中国内地",
        "中华人民共和国",
        "中国香港",
        "香港",
        "中国澳门",
        "澳门",
        "白俄罗斯",
        "俄罗斯",
        "北朝鲜",
        "朝鲜",
        "伊朗",
        "叙利亚",
        "古巴",
        "委内瑞拉"
    )

    private val CHINA_AND_RESTRICTED_TIMEZONES = setOf(
        "asia/shanghai",
        "asia/chongqing",
        "asia/chungking",
        "asia/harbin",
        "asia/urumqi",
        "asia/kashgar",
        "prc",
        "asia/hong_kong",
        "asia/macau",
        "asia/macao"
    )

    /** 返回去重保序后的 AI 业务及验证裸域名列表。 */
    fun aiDomains(includeGoogleAuth: Boolean): List<String> {
        val result = LinkedHashSet<String>()
        result.addAll(CLAUDE_DOMAINS)
        result.addAll(CHATGPT_DOMAINS)
        result.addAll(GEMINI_DOMAINS)
        result.addAll(SHARED_RISK_DOMAINS)
        if (includeGoogleAuth) {
            result.addAll(GOOGLE_AUTH_DOMAINS)
        }
        return result.toList()
    }

    /** 输出供 Xray 路由与 DNS 使用的 `domain:...` 列表（去重保序）。 */
    fun xrayAiDomains(includeGoogleAuth: Boolean): List<String> =
        aiDomains(includeGoogleAuth).map { "domain:$it" }

    /** 节点是否可作为独立的 `ai-proxy` 固定出口（静态节点 / 链式代理 / 自定义出站）。 */
    fun isEligibleDedicatedNode(node: ServerNode): Boolean =
        node.protocol != ProtocolType.CUSTOM_JSON && node.protocol != ProtocolType.POLICY_GROUP

    private val UNSUPPORTED_ENGLISH_REGEXES = UNSUPPORTED_ENGLISH_NAMES.map { name ->
        Regex("(?<![a-z0-9])${Regex.escape(name)}(?![a-z0-9])")
    }

    /** 判断出口国家/地区是否命中常见 AI 服务禁用或高危封号地区（兼容中英文与两位国家码）。 */
    fun isUnsupportedRegion(country: String): Boolean {
        val trimmed = country.trim()
        if (trimmed.isEmpty()) return false
        val lower = trimmed.lowercase(Locale.ROOT)

        // 先排除台湾及中华民国写法，避免含 "china"/"中国" 误判
        if (lower.contains("taiwan") || trimmed.contains("台湾") || trimmed.contains("臺灣") ||
            (lower.contains("republic of china") && !lower.contains("people's republic of china"))
        ) {
            return false
        }

        if (lower == "中国" || UNSUPPORTED_CHINESE_NAMES.any { trimmed.contains(it) }) {
            return true
        }

        if (UNSUPPORTED_ENGLISH_REGEXES.any { it.containsMatchIn(lower) }) {
            return true
        }

        val tokens = lower.split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }
        return tokens.any { it in UNSUPPORTED_COUNTRY_CODES }
    }

    /** 综合隧道、DNS、出口地区与 IP 纯净度/信任分评估当前 AI 访问风控等级。 */
    fun evaluateExitRisk(
        country: String,
        ipPurity: IpPurity,
        ipTrustScore: Int?,
        dnsVerdict: DnsVerdict,
        leakVerdict: LeakVerdict
    ): AiRiskAssessment {
        val highRisks = mutableListOf<String>()
        if (leakVerdict == LeakVerdict.LEAK_DETECTED) {
            highRisks += "隧道存在真实 IP 泄漏"
        }
        if (dnsVerdict == DnsVerdict.LEAK_DETECTED) {
            highRisks += "DNS 解析发生泄漏（DNS 出口与业务出口不一致）"
        }
        val trimmedCountry = country.trim()
        if (trimmedCountry.isNotEmpty() && isUnsupportedRegion(trimmedCountry)) {
            highRisks += "出口地区「$trimmedCountry」属于 AI 服务限制或不支持地区"
        }
        if (ipTrustScore != null && ipTrustScore < 40) {
            highRisks += "出口 IP 信任分过低（$ipTrustScore/100）"
        }

        if (highRisks.isNotEmpty()) {
            return AiRiskAssessment(
                level = AiRiskLevel.HIGH_RISK,
                title = "高危 · 存在封号或拒访风险",
                reason = highRisks.joinToString("；"),
                advice = "建议立即启用硬熔断并切换至美国、日本或新加坡等支持地区的干净住宅节点。"
            )
        }

        val cautions = mutableListOf<String>()
        if (ipPurity == IpPurity.DATACENTER) {
            cautions += "出口为机房 IP，较易触发 Cloudflare 验证或风控挑战"
        }
        if (ipTrustScore != null && ipTrustScore in 40..69) {
            cautions += "出口 IP 信任分一般（$ipTrustScore/100）"
        }
        if (leakVerdict == LeakVerdict.NOT_LEAKED &&
            trimmedCountry.isNotEmpty() &&
            ipPurity == IpPurity.RESIDENTIAL &&
            dnsVerdict == DnsVerdict.NOT_MEASURED
        ) {
            cautions += "DNS 出口 IP 尚未实测验证"
        }

        if (cautions.isNotEmpty()) {
            return AiRiskAssessment(
                level = AiRiskLevel.CAUTION,
                title = "中等风险 · 建议加固后使用",
                reason = cautions.joinToString("；"),
                advice = "建议开启 AI 防封护盾锁定专属出口与 QUIC/DoT 拦截，并优先选用高信任分住宅节点。"
            )
        }

        if (leakVerdict == LeakVerdict.UNKNOWN ||
            trimmedCountry.isEmpty() ||
            ipPurity == IpPurity.UNKNOWN ||
            dnsVerdict == DnsVerdict.NOT_MEASURED
        ) {
            return AiRiskAssessment(
                level = AiRiskLevel.UNKNOWN,
                title = "未知 · 尚未取得完整出口证据",
                reason = "当前缺少出口地区、IP 纯净度或 DNS 实测结果，暂无法确认安全性。",
                advice = "请先连接支持 TCP/53 探测的节点并重新运行连接自检。"
            )
        }

        val scoreNote = ipTrustScore?.let { "，信任分 $it/100" }.orEmpty()
        return AiRiskAssessment(
            level = AiRiskLevel.SAFE,
            title = "低风险 · 适合 AI 长期稳定使用",
            reason = "出口地区（$trimmedCountry）支持 AI 服务，隧道与 DNS 均无泄漏且为住宅 IP$scoreNote。",
            advice = "建议继续锁定 AI 专属固定出口并开启高危自动硬熔断，避免后续节点切换引发 IP 漂移。"
        )
    }

    /** 判断是否应触发高危硬熔断，返回熔断原因；合规时返回 null。 */
    fun evaluateCircuitTripReason(
        country: String,
        currentExitIp: String,
        pinnedExitIp: String
    ): String? {
        val trimmedCountry = country.trim()
        if (trimmedCountry.isNotEmpty() && isUnsupportedRegion(trimmedCountry)) {
            return "出口位于受限地区（$trimmedCountry），已触发 AI 硬熔断"
        }
        val current = currentExitIp.trim()
        val pinned = pinnedExitIp.trim()
        if (pinned.isNotEmpty() && current.isNotEmpty() && current != pinned) {
            return "AI 出口 IP 发生漂移，已触发硬熔断"
        }
        return null
    }

    /** 检测设备系统时区或语言地区是否处于中国大陆及受限区域，给出设备侧风险提醒。 */
    fun inspectDeviceEnvironment(
        locale: Locale = Locale.getDefault(),
        timeZoneId: String = TimeZone.getDefault().id
    ): String? {
        val trimmedTz = timeZoneId.trim()
        val lowerTz = trimmedTz.lowercase(Locale.ROOT)
        val localeCountry = locale.country.trim().uppercase(Locale.ROOT)
        val languageTag = locale.toLanguageTag().lowercase(Locale.ROOT)

        val hints = mutableListOf<String>()
        if (lowerTz in CHINA_AND_RESTRICTED_TIMEZONES) {
            hints += "系统时区为 $trimmedTz"
        }
        if (localeCountry in setOf("CN", "HK", "MO") || languageTag.endsWith("-cn") || languageTag.contains("-cn-")) {
            hints += "系统地区为 ${locale.toLanguageTag()}"
        }
        if (hints.isEmpty()) return null
        return "设备环境提醒：检测到${hints.joinToString("且")}；AI 官方客户端或 Web 仍可能读取系统时区、语言或定位权限，建议敏感操作优先使用网页端或与节点地区保持一致。"
    }
}
