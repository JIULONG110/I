package com.iproxy.app.core.util

import com.iproxy.app.data.model.ProtocolType
import com.iproxy.app.data.model.ServerNode
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs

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
 * AI 出口时区与系统语言/地区对齐方案：帮助用户将本机时区与地区快速对齐到合规出口所在位置，
 * 降低 Claude / AI 服务因设备时区/地区与出口 IP 不一致触发的风控风险。
 */
data class AiLocaleAlignmentPlan(
    val targetTimeZoneId: String,
    val targetCityLabel: String,
    val targetUtcOffset: String,
    val recommendedLocaleLabel: String,
    val currentTimeZoneId: String,
    val currentUtcOffset: String,
    val offsetDiffHours: Int,
    val needsTimeZoneFix: Boolean,
    val needsLocaleFix: Boolean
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
        "中國大陸",
        "中国内地",
        "中國內地",
        "中华人民共和国",
        "中華人民共和國",
        "中国香港",
        "中國香港",
        "香港",
        "中国澳门",
        "中國澳門",
        "澳门",
        "澳門",
        "白俄罗斯",
        "白俄羅斯",
        "俄罗斯",
        "俄羅斯",
        "北朝鲜",
        "北朝鮮",
        "朝鲜",
        "朝鮮",
        "伊朗",
        "叙利亚",
        "敘利亞",
        "古巴",
        "委内瑞拉",
        "委內瑞拉"
    )

    private val RESTRICTED_LOCALE_COUNTRIES = setOf("CN", "HK", "MO")

    private val AVAILABLE_TIMEZONE_BY_LOWER: Map<String, String> by lazy {
        TimeZone.getAvailableIDs().associateBy { it.lowercase(Locale.ROOT) }
    }

    private val COUNTRY_NAME_TO_ISO = mapOf(
        "kr" to "KR",
        "south korea" to "KR",
        "republic of korea" to "KR",
        "korea, republic of" to "KR",
        "korea" to "KR",
        "韩国" to "KR",
        "南韩" to "KR",
        "韓國" to "KR",
        "jp" to "JP",
        "japan" to "JP",
        "日本" to "JP",
        "sg" to "SG",
        "singapore" to "SG",
        "新加坡" to "SG",
        "us" to "US",
        "usa" to "US",
        "united states" to "US",
        "united states of america" to "US",
        "美国" to "US",
        "美國" to "US",
        "gb" to "GB",
        "uk" to "GB",
        "united kingdom" to "GB",
        "great britain" to "GB",
        "england" to "GB",
        "英国" to "GB",
        "英國" to "GB",
        "tw" to "TW",
        "taiwan" to "TW",
        "taiwan, province of china" to "TW",
        "chinese taipei" to "TW",
        "台湾" to "TW",
        "台灣" to "TW",
        "臺灣" to "TW",
        "中国台湾" to "TW",
        "中國台灣" to "TW",
        "中國臺灣" to "TW",
        "de" to "DE",
        "germany" to "DE",
        "deutschland" to "DE",
        "德国" to "DE",
        "德國" to "DE",
        "ca" to "CA",
        "canada" to "CA",
        "加拿大" to "CA",
        "au" to "AU",
        "australia" to "AU",
        "澳大利亚" to "AU",
        "澳大利亞" to "AU",
        "澳洲" to "AU",
        "fr" to "FR",
        "france" to "FR",
        "法国" to "FR",
        "法國" to "FR",
        "nl" to "NL",
        "netherlands" to "NL",
        "the netherlands" to "NL",
        "holland" to "NL",
        "荷兰" to "NL",
        "荷蘭" to "NL",
        "ch" to "CH",
        "switzerland" to "CH",
        "瑞士" to "CH",
        "ie" to "IE",
        "ireland" to "IE",
        "爱尔兰" to "IE",
        "愛爾蘭" to "IE",
        "in" to "IN",
        "india" to "IN",
        "印度" to "IN",
        "th" to "TH",
        "thailand" to "TH",
        "泰国" to "TH",
        "泰國" to "TH",
        "vn" to "VN",
        "vietnam" to "VN",
        "viet nam" to "VN",
        "越南" to "VN",
        "my" to "MY",
        "malaysia" to "MY",
        "马来西亚" to "MY",
        "馬來西亞" to "MY",
        "id" to "ID",
        "indonesia" to "ID",
        "印度尼西亚" to "ID",
        "印尼" to "ID",
        "ph" to "PH",
        "philippines" to "PH",
        "菲律宾" to "PH",
        "菲律賓" to "PH",
        "it" to "IT",
        "italy" to "IT",
        "意大利" to "IT",
        "es" to "ES",
        "spain" to "ES",
        "西班牙" to "ES",
        "se" to "SE",
        "sweden" to "SE",
        "瑞典" to "SE",
        "no" to "NO",
        "norway" to "NO",
        "挪威" to "NO",
        "fi" to "FI",
        "finland" to "FI",
        "芬兰" to "FI",
        "芬蘭" to "FI",
        "pl" to "PL",
        "poland" to "PL",
        "波兰" to "PL",
        "波蘭" to "PL",
        "br" to "BR",
        "brazil" to "BR",
        "巴西" to "BR",
        "mx" to "MX",
        "mexico" to "MX",
        "墨西哥" to "MX",
        "ae" to "AE",
        "united arab emirates" to "AE",
        "uae" to "AE",
        "阿联酋" to "AE",
        "il" to "IL",
        "israel" to "IL",
        "以色列" to "IL",
        "tr" to "TR",
        "turkey" to "TR",
        "turkiye" to "TR",
        "türkiye" to "TR",
        "土耳其" to "TR",
        "nz" to "NZ",
        "new zealand" to "NZ",
        "新西兰" to "NZ",
        "新西蘭" to "NZ"
    )

    private val COUNTRY_FALLBACK_TIMEZONES = mapOf(
        "KR" to "Asia/Seoul",
        "JP" to "Asia/Tokyo",
        "SG" to "Asia/Singapore",
        "US" to "America/Los_Angeles",
        "GB" to "Europe/London",
        "TW" to "Asia/Taipei",
        "DE" to "Europe/Berlin",
        "CA" to "America/Toronto",
        "AU" to "Australia/Sydney",
        "FR" to "Europe/Paris",
        "NL" to "Europe/Amsterdam",
        "CH" to "Europe/Zurich",
        "IE" to "Europe/Dublin",
        "IN" to "Asia/Kolkata",
        "TH" to "Asia/Bangkok",
        "VN" to "Asia/Ho_Chi_Minh",
        "MY" to "Asia/Kuala_Lumpur",
        "ID" to "Asia/Jakarta",
        "PH" to "Asia/Manila",
        "IT" to "Europe/Rome",
        "ES" to "Europe/Madrid",
        "SE" to "Europe/Stockholm",
        "NO" to "Europe/Oslo",
        "FI" to "Europe/Helsinki",
        "PL" to "Europe/Warsaw",
        "BR" to "America/Sao_Paulo",
        "MX" to "America/Mexico_City",
        "AE" to "Asia/Dubai",
        "IL" to "Asia/Jerusalem",
        "TR" to "Europe/Istanbul",
        "NZ" to "Pacific/Auckland"
    )

    private val TIMEZONE_CITY_LABELS = mapOf(
        "Asia/Seoul" to "首尔",
        "Asia/Tokyo" to "东京",
        "Asia/Singapore" to "新加坡",
        "Asia/Taipei" to "台北",
        "America/Los_Angeles" to "洛杉矶",
        "America/New_York" to "纽约",
        "America/Chicago" to "芝加哥",
        "America/Denver" to "丹佛",
        "America/Phoenix" to "菲尼克斯",
        "America/Anchorage" to "安克雷奇",
        "Pacific/Honolulu" to "火奴鲁鲁",
        "America/Toronto" to "多伦多",
        "America/Vancouver" to "温哥华",
        "America/Montreal" to "蒙特利尔",
        "Europe/London" to "伦敦",
        "Europe/Berlin" to "柏林",
        "Europe/Frankfurt" to "法兰克福",
        "Europe/Paris" to "巴黎",
        "Europe/Amsterdam" to "阿姆斯特丹",
        "Europe/Zurich" to "苏黎世",
        "Europe/Dublin" to "都柏林",
        "Europe/Rome" to "罗马",
        "Europe/Madrid" to "马德里",
        "Europe/Stockholm" to "斯德哥尔摩",
        "Europe/Oslo" to "奥斯陆",
        "Europe/Helsinki" to "赫尔辛基",
        "Europe/Warsaw" to "华沙",
        "Europe/Istanbul" to "伊斯坦布尔",
        "Australia/Sydney" to "悉尼",
        "Australia/Melbourne" to "墨尔本",
        "Australia/Perth" to "珀斯",
        "Australia/Brisbane" to "布里斯班",
        "Pacific/Auckland" to "奥克兰",
        "Asia/Kolkata" to "加尔各答",
        "Asia/Calcutta" to "加尔各答",
        "Asia/Bangkok" to "曼谷",
        "Asia/Ho_Chi_Minh" to "胡志明市",
        "Asia/Kuala_Lumpur" to "吉隆坡",
        "Asia/Jakarta" to "雅加达",
        "Asia/Manila" to "马尼拉",
        "Asia/Dubai" to "迪拜",
        "Asia/Jerusalem" to "耶路撒冷",
        "America/Sao_Paulo" to "圣保罗",
        "America/Mexico_City" to "墨西哥城"
    )

    private val COUNTRY_RECOMMENDED_LOCALES = mapOf(
        "KR" to "English (United States) 或 韩国 (ko-KR)",
        "JP" to "English (United States) 或 日本 (ja-JP)",
        "SG" to "English (United States) 或 English (Singapore)",
        "US" to "English (United States)",
        "GB" to "English (United Kingdom) 或 English (United States)",
        "TW" to "繁體中文（台灣）或 English (United States)",
        "DE" to "English (United States) 或 Deutsch (de-DE)",
        "CA" to "English (Canada) 或 English (United States)",
        "AU" to "English (Australia) 或 English (United States)",
        "FR" to "English (United States) 或 Français (fr-FR)",
        "NL" to "English (United States) 或 Nederlands (nl-NL)",
        "CH" to "English (United States) 或 Deutsch (de-CH)",
        "IE" to "English (Ireland) 或 English (United States)",
        "NZ" to "English (New Zealand) 或 English (United States)"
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
        if (lower.contains("taiwan") || trimmed.contains("台湾") || trimmed.contains("台灣") || trimmed.contains("臺灣") ||
            (lower.contains("republic of china") && !lower.contains("people's republic of china"))
        ) {
            return false
        }

        if (lower == "中国" || lower == "中國" || UNSUPPORTED_CHINESE_NAMES.any { trimmed.contains(it) }) {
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
            title = "低风险 · 适合使用 Claude / ChatGPT / Gemini",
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

    /**
     * 为支持 Claude 等 AI 服务的合规出口地区生成本机时区与系统语言/地区对齐方案；
     * 中国大陆、香港、澳门等受限地区或未知国家直接返回 `null`。
     */
    fun buildAlignmentPlan(
        country: String,
        exitTimezone: String = "",
        currentLocale: Locale = Locale.getDefault(),
        currentTimeZone: TimeZone = TimeZone.getDefault()
    ): AiLocaleAlignmentPlan? {
        val trimmedCountry = country.trim()
        if (trimmedCountry.isEmpty() || isUnsupportedRegion(trimmedCountry)) {
            return null
        }

        val countryIso = normalizeSupportedCountryIso(trimmedCountry)
        val measuredTz = resolveValidNonRestrictedTimeZone(exitTimezone)
        val targetTimeZoneId = measuredTz
            ?: countryIso?.let { COUNTRY_FALLBACK_TIMEZONES[it] }
            ?: return null

        val now = System.currentTimeMillis()
        val targetTz = TimeZone.getTimeZone(targetTimeZoneId)
        val currentOffsetMs = currentTimeZone.getOffset(now)
        val targetOffsetMs = targetTz.getOffset(now)
        val diffMinutes = abs(targetOffsetMs - currentOffsetMs) / 60_000
        val offsetDiffHours = (diffMinutes + 30) / 60

        val currentTzId = currentTimeZone.id.trim().ifEmpty { "Unknown" }
        val needsTimeZoneFix = diffMinutes > 0 || offsetDiffHours > 0 || isRestrictedTimeZone(currentTzId)
        val needsLocaleFix = isRestrictedLocale(currentLocale)

        val fallbackTzForCountry = countryIso?.let { COUNTRY_FALLBACK_TIMEZONES[it] }
        val targetCityLabel = TIMEZONE_CITY_LABELS[targetTimeZoneId]
            ?: fallbackTzForCountry?.let { TIMEZONE_CITY_LABELS[it] }
            ?: targetTimeZoneId.substringAfterLast('/').replace('_', ' ')
        val recommendedLocaleLabel = countryIso?.let { COUNTRY_RECOMMENDED_LOCALES[it] }
            ?: "English (United States)"

        return AiLocaleAlignmentPlan(
            targetTimeZoneId = targetTimeZoneId,
            targetCityLabel = targetCityLabel,
            targetUtcOffset = formatUtcOffset(targetTz, now),
            recommendedLocaleLabel = recommendedLocaleLabel,
            currentTimeZoneId = currentTzId,
            currentUtcOffset = formatUtcOffset(currentTimeZone, now),
            offsetDiffHours = offsetDiffHours,
            needsTimeZoneFix = needsTimeZoneFix,
            needsLocaleFix = needsLocaleFix
        )
    }

    private fun normalizeSupportedCountryIso(country: String): String? {
        val lower = country.trim().lowercase(Locale.ROOT)
        COUNTRY_NAME_TO_ISO[lower]?.let { return it }
        val tokens = lower.split(Regex("[^a-z0-9\\u4e00-\\u9fff]+")).filter { it.isNotEmpty() }
        for (token in tokens) {
            COUNTRY_NAME_TO_ISO[token]?.let { return it }
        }
        return null
    }

    private fun resolveValidNonRestrictedTimeZone(rawTimezone: String): String? {
        val trimmed = rawTimezone.trim()
        if (trimmed.isEmpty()) return null
        val matched = AVAILABLE_TIMEZONE_BY_LOWER[trimmed.lowercase(Locale.ROOT)] ?: return null
        if (isRestrictedTimeZone(matched)) return null
        return matched
    }

    private fun isRestrictedTimeZone(timeZoneId: String): Boolean =
        timeZoneId.trim().lowercase(Locale.ROOT) in CHINA_AND_RESTRICTED_TIMEZONES

    private fun isRestrictedLocale(locale: Locale): Boolean {
        val localeCountry = locale.country.trim().uppercase(Locale.ROOT)
        val languageTag = locale.toLanguageTag().lowercase(Locale.ROOT)
        return localeCountry in RESTRICTED_LOCALE_COUNTRIES ||
            languageTag.endsWith("-cn") || languageTag.contains("-cn-") ||
            languageTag.endsWith("-hk") || languageTag.contains("-hk-") ||
            languageTag.endsWith("-mo") || languageTag.contains("-mo-")
    }

    private fun formatUtcOffset(timeZone: TimeZone, atMillis: Long): String {
        val offsetMinutes = timeZone.getOffset(atMillis) / 60_000
        val sign = if (offsetMinutes >= 0) "+" else "-"
        val absMinutes = abs(offsetMinutes)
        val hours = absMinutes / 60
        val mins = absMinutes % 60
        return String.format(Locale.US, "GMT%s%02d:%02d", sign, hours, mins)
    }

    /** 检测设备系统时区或语言地区是否处于中国大陆及受限区域，给出设备侧风险提醒。 */
    fun inspectDeviceEnvironment(
        locale: Locale = Locale.getDefault(),
        timeZoneId: String = TimeZone.getDefault().id
    ): String? {
        val trimmedTz = timeZoneId.trim()

        val hints = mutableListOf<String>()
        if (isRestrictedTimeZone(trimmedTz)) {
            hints += "系统时区为 $trimmedTz"
        }
        if (isRestrictedLocale(locale)) {
            hints += "系统地区为 ${locale.toLanguageTag()}"
        }
        if (hints.isEmpty()) return null
        return "设备环境提醒：检测到${hints.joinToString("且")}；AI 官方客户端或 Web 仍可能读取系统时区、语言或定位权限，建议敏感操作优先使用网页端或与节点地区保持一致。"
    }
}
