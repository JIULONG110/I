package com.iproxy.app.core.xray

import android.content.Context
import com.iproxy.app.core.util.CoreLogBuffer
import com.iproxy.app.data.model.AppSettings
import com.iproxy.app.data.model.RoutingMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.EOFException
import java.io.File
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * 流量路由动作判决结果，对应 Xray-core 的 proxy / direct / block 出站。
 */
enum class RouteAction {
    PROXY,
    DIRECT,
    BLOCK
}

/**
 * GeoSite Protobuf Domain.Type 枚举映射（与 Xray-core routercommon/common.proto 对齐）。
 */
enum class GeoSiteDomainType(val protoValue: Int) {
    PLAIN(0),
    REGEX(1),
    ROOT_DOMAIN(2),
    FULL(3);

    companion object {
        fun fromProto(value: Int): GeoSiteDomainType =
            entries.firstOrNull { it.protoValue == value } ?: PLAIN
    }
}

/**
 * 单条 GeoSite 域名匹配规则。
 */
data class GeoSiteDomainRule(
    val type: GeoSiteDomainType,
    val value: String,
    val attributes: Set<String> = emptySet()
)

/**
 * 单条 GeoIP CIDR 规则（4 字节 IPv4 或 16 字节 IPv6）。
 */
class GeoIpCidrRule(
    val addressBytes: ByteArray,
    val prefixLength: Int
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is GeoIpCidrRule) return false
        return prefixLength == other.prefixLength && addressBytes.contentEquals(other.addressBytes)
    }

    override fun hashCode(): Int {
        var result = addressBytes.contentHashCode()
        result = 31 * result + prefixLength
        return result
    }

    override fun toString(): String = "GeoIpCidrRule(bytes=${addressBytes.size}, prefix=$prefixLength)"
}

/**
 * 路由规则测试匹配结果。
 */
data class RouteMatchResult(
    val normalizedTarget: String,
    val isIpTarget: Boolean,
    val action: RouteAction,
    val ruleSource: String,
    val matchedRule: String,
    val explanation: String,
    val mayHitGeoIpAtRuntime: Boolean = false
)

/**
 * 镜像 [XrayConfigGenerator.buildRouting] 的路由规则匹配器，并内置纯 Kotlin Protobuf 线格式解析器
 * 用于懒加载与缓存 `geosite.dat`（以及可选的 `geoip.dat`）。
 *
 * - 应用内使用 `RoutingRuleMatcher(context)` 在 `Dispatchers.IO` 上按需加载私有目录或 assets 中的规则库；
 * - 单元测试可直接通过 `RoutingRuleMatcher(geoSiteCategories, geoIpCategories)` 注入内存规则表，无需 Android Context。
 */
class RoutingRuleMatcher private constructor(
    private val appContext: Context?,
    initialGeoSite: Map<String, List<GeoSiteDomainRule>>,
    initialGeoIp: Map<String, List<GeoIpCidrRule>>
) {
    constructor(
        geoSiteCategories: Map<String, List<GeoSiteDomainRule>> = emptyMap(),
        geoIpCategories: Map<String, List<GeoIpCidrRule>> = emptyMap()
    ) : this(
        appContext = null,
        initialGeoSite = geoSiteCategories,
        initialGeoIp = geoIpCategories
    )

    constructor(context: Context) : this(
        appContext = context.applicationContext,
        initialGeoSite = emptyMap(),
        initialGeoIp = emptyMap()
    )

    private val loadMutex = Mutex()
    private val geoSiteCache = ConcurrentHashMap<String, CompiledGeoSiteCategory>()
    private val missingGeoSiteCategories = ConcurrentHashMap.newKeySet<String>()
    private val geoIpCache = ConcurrentHashMap<String, List<GeoIpCidrRule>>()
    private val missingGeoIpCategories = ConcurrentHashMap.newKeySet<String>()

    @Volatile
    private var lastGeoSiteFingerprint: String? = null

    @Volatile
    private var lastGeoIpFingerprint: String? = null

    init {
        initialGeoSite.forEach { (rawCode, rules) ->
            val code = rawCode.trim().lowercase(Locale.ROOT)
            if (code.isNotEmpty()) {
                geoSiteCache[code] = CompiledGeoSiteCategory.fromRules(rules)
            }
        }
        initialGeoIp.forEach { (rawCode, cidrs) ->
            val code = rawCode.trim().lowercase(Locale.ROOT)
            if (code.isNotEmpty()) {
                geoIpCache[code] = cidrs.toList()
            }
        }
    }

    /**
     * 异步加载当前 [settings] 所需的 GeoSite/GeoIP 分类并在 `Dispatchers.IO` 上缓存，随后执行同步匹配。
     */
    suspend fun evaluate(rawInput: String, settings: AppSettings): RouteMatchResult {
        ensureCategoriesLoaded(settings)
        return match(rawInput, settings)
    }

    /**
     * 预加载当前 [settings] 引用的 `geosite:` / `geoip:` 分类。
     */
    suspend fun ensureCategoriesLoaded(settings: AppSettings) {
        val context = appContext ?: return
        val neededGeoSite = collectRequiredGeoSiteCategories(settings)
        val neededGeoIp = collectRequiredGeoIpCategories(settings)
        if (neededGeoSite.isEmpty() && neededGeoIp.isEmpty()) return

        withContext(Dispatchers.IO) {
            loadMutex.withLock {
                loadGeoSiteIfNeeded(context, neededGeoSite)
                loadGeoIpIfNeeded(context, neededGeoIp)
            }
        }
    }

    private fun loadGeoSiteIfNeeded(context: Context, neededCategories: Set<String>) {
        if (neededCategories.isEmpty()) return
        val assetFile = resolveGeoAssetFile(context.filesDir, GEOSITE_FILE_NAME)
        val fingerprint = computeSourceFingerprint(assetFile, GEOSITE_FILE_NAME)
        if (lastGeoSiteFingerprint != fingerprint) {
            geoSiteCache.clear()
            missingGeoSiteCategories.clear()
            lastGeoSiteFingerprint = fingerprint
        }

        val toLoad = neededCategories.filterTo(linkedSetOf()) { cat ->
            !geoSiteCache.containsKey(cat) && !missingGeoSiteCategories.contains(cat)
        }
        if (toLoad.isEmpty()) return

        runCatching {
            openGeoStream(context, assetFile, GEOSITE_FILE_NAME).use { input ->
                val parsed = parseGeoSiteList(input, filterCategories = toLoad)
                parsed.forEach { (cat, rules) ->
                    geoSiteCache[cat] = CompiledGeoSiteCategory.fromRules(rules)
                }
                toLoad.forEach { cat ->
                    if (!parsed.containsKey(cat)) {
                        missingGeoSiteCategories.add(cat)
                    }
                }
            }
        }.onFailure { err ->
            CoreLogBuffer.w(TAG, "读取 $GEOSITE_FILE_NAME 失败: ${err.message}")
        }
    }

    private fun loadGeoIpIfNeeded(context: Context, neededCategories: Set<String>) {
        if (neededCategories.isEmpty()) return
        val assetFile = resolveGeoAssetFile(context.filesDir, GEOIP_FILE_NAME)
        val fingerprint = computeSourceFingerprint(assetFile, GEOIP_FILE_NAME)
        if (lastGeoIpFingerprint != fingerprint) {
            geoIpCache.clear()
            missingGeoIpCategories.clear()
            lastGeoIpFingerprint = fingerprint
        }

        val toLoad = neededCategories.filterTo(linkedSetOf()) { cat ->
            !geoIpCache.containsKey(cat) && !missingGeoIpCategories.contains(cat)
        }
        if (toLoad.isEmpty()) return

        runCatching {
            openGeoStream(context, assetFile, GEOIP_FILE_NAME).use { input ->
                val parsed = parseGeoIpList(input, filterCategories = toLoad)
                parsed.forEach { (cat, cidrs) ->
                    geoIpCache[cat] = cidrs
                }
                toLoad.forEach { cat ->
                    if (!parsed.containsKey(cat)) {
                        missingGeoIpCategories.add(cat)
                    }
                }
            }
        }.onFailure { err ->
            CoreLogBuffer.w(TAG, "读取 $GEOIP_FILE_NAME 失败: ${err.message}")
        }
    }

    /**
     * 严格按照 [XrayConfigGenerator.buildRouting] 规则顺序执行同步路由匹配：
     * (a) customBlockRules -> BLOCK
     * (b) blockAds (geosite:category-ads-all) -> BLOCK
     * (c) customDirectRules -> DIRECT
     * (d) customProxyRules -> PROXY
     * (e) routingMode 默认策略
     */
    fun match(rawInput: String, settings: AppSettings): RouteMatchResult {
        val target = normalizeTargetInput(rawInput)
        require(target.isNotEmpty()) { "请输入有效的域名、URL 或 IP 地址" }

        val targetIpBytes = parseIpBytes(target)
        val isIpTarget = targetIpBytes != null

        // (a) 用户自定义屏蔽规则
        findCustomRuleMatch(settings.customBlockRules, target, targetIpBytes)?.let { rule ->
            return RouteMatchResult(
                normalizedTarget = target,
                isIpTarget = isIpTarget,
                action = RouteAction.BLOCK,
                ruleSource = "自定义屏蔽规则",
                matchedRule = rule,
                explanation = "命中自定义屏蔽规则「$rule」，该流量将被直接拦截。"
            )
        }

        // (b) 广告屏蔽（geosite:category-ads-all）
        if (settings.blockAds && !isIpTarget) {
            matchGeoSite(target, "category-ads-all")?.let { subMatch ->
                val matched = "geosite:category-ads-all ($subMatch)"
                return RouteMatchResult(
                    normalizedTarget = target,
                    isIpTarget = false,
                    action = RouteAction.BLOCK,
                    ruleSource = "广告拦截",
                    matchedRule = matched,
                    explanation = "命中广告屏蔽库 geosite:category-ads-all（子规则 $subMatch），请求将被拦截。"
                )
            }
        }

        // (c) 用户自定义直连规则
        findCustomRuleMatch(settings.customDirectRules, target, targetIpBytes)?.let { rule ->
            return RouteMatchResult(
                normalizedTarget = target,
                isIpTarget = isIpTarget,
                action = RouteAction.DIRECT,
                ruleSource = "自定义直连规则",
                matchedRule = rule,
                explanation = "命中自定义直连规则「$rule」，将绕过代理直接连接。"
            )
        }

        // (d) 用户自定义代理规则
        findCustomRuleMatch(settings.customProxyRules, target, targetIpBytes)?.let { rule ->
            return RouteMatchResult(
                normalizedTarget = target,
                isIpTarget = isIpTarget,
                action = RouteAction.PROXY,
                ruleSource = "自定义代理规则",
                matchedRule = rule,
                explanation = "命中自定义代理规则「$rule」，将强制通过当前代理节点转发。"
            )
        }

        // (e) 分流模式主规则
        return when (settings.routingMode) {
            RoutingMode.DIRECT -> RouteMatchResult(
                normalizedTarget = target,
                isIpTarget = isIpTarget,
                action = RouteAction.DIRECT,
                ruleSource = "直连模式",
                matchedRule = "network:tcp,udp -> direct",
                explanation = "当前处于「直连模式」，未命中屏蔽或自定义代理规则的流量全部直连。"
            )

            RoutingMode.GLOBAL_PROXY -> matchGlobalProxyMode(target, targetIpBytes, settings)

            RoutingMode.RULE_BYPASS_CN -> matchRuleBypassCnMode(target, targetIpBytes, settings)
        }
    }

    private fun matchGlobalProxyMode(
        target: String,
        targetIpBytes: ByteArray?,
        settings: AppSettings
    ): RouteMatchResult {
        if (targetIpBytes != null) {
            if (matchesGeoIp(targetIpBytes, "private")) {
                return RouteMatchResult(
                    normalizedTarget = target,
                    isIpTarget = true,
                    action = RouteAction.DIRECT,
                    ruleSource = "全局代理 · 局域网直连",
                    matchedRule = "geoip:private",
                    explanation = "命中局域网/保留地址段 (geoip:private)，即使在全局代理模式下也直连放行。"
                )
            }
            if (!settings.enableIpv6 && targetIpBytes.size == 16) {
                return RouteMatchResult(
                    normalizedTarget = target,
                    isIpTarget = true,
                    action = RouteAction.BLOCK,
                    ruleSource = "IPv6 防泄漏屏蔽",
                    matchedRule = "::/0",
                    explanation = "未开启 IPv6 路由，公网 IPv6 流量命中 ::/0 黑洞规则而被拦截，防止双栈泄漏。"
                )
            }
        }
        return RouteMatchResult(
            normalizedTarget = target,
            isIpTarget = targetIpBytes != null,
            action = RouteAction.PROXY,
            ruleSource = "全局代理默认",
            matchedRule = "default -> proxy",
            explanation = if (targetIpBytes != null) {
                "未命中直连与拦截规则，在全局代理模式下通过当前节点转发。"
            } else {
                "未命中屏蔽或自定义直连规则，在全局代理模式下通过当前节点转发（若运行时解析出局域网 IP 仍会直连）。"
            }
        )
    }

    private fun matchRuleBypassCnMode(
        target: String,
        targetIpBytes: ByteArray?,
        settings: AppSettings
    ): RouteMatchResult {
        if (targetIpBytes != null) {
            if (matchesGeoIp(targetIpBytes, "private")) {
                return RouteMatchResult(
                    normalizedTarget = target,
                    isIpTarget = true,
                    action = RouteAction.DIRECT,
                    ruleSource = "规则分流 · 局域网直连",
                    matchedRule = "geoip:private",
                    explanation = "命中局域网/保留地址段 (geoip:private)，直接连接不经过代理。"
                )
            }
            if (!settings.enableIpv6 && targetIpBytes.size == 16) {
                return RouteMatchResult(
                    normalizedTarget = target,
                    isIpTarget = true,
                    action = RouteAction.BLOCK,
                    ruleSource = "IPv6 防泄漏屏蔽",
                    matchedRule = "::/0",
                    explanation = "未开启 IPv6 路由，公网 IPv6 地址命中 ::/0 黑洞规则而被拦截，防止双栈泄漏。"
                )
            }
            if (matchesGeoIp(targetIpBytes, "cn")) {
                return RouteMatchResult(
                    normalizedTarget = target,
                    isIpTarget = true,
                    action = RouteAction.DIRECT,
                    ruleSource = "规则分流 · 大陆 IP 直连",
                    matchedRule = "geoip:cn",
                    explanation = "命中中国大陆 IP 地址库 (geoip:cn)，绕过代理直接连接。"
                )
            }
            return RouteMatchResult(
                normalizedTarget = target,
                isIpTarget = true,
                action = RouteAction.PROXY,
                ruleSource = "规则分流 · 默认代理",
                matchedRule = "fallback -> proxy",
                explanation = "未命中局域网或中国大陆 IP 规则，通过当前代理节点转发。"
            )
        }

        // Domain target: Xray 配置将 geosite:private 与 geosite:cn 一并列入直连规则
        matchGeoSite(target, "private")?.let { subMatch ->
            return RouteMatchResult(
                normalizedTarget = target,
                isIpTarget = false,
                action = RouteAction.DIRECT,
                ruleSource = "规则分流 · 私有域名直连",
                matchedRule = "geosite:private ($subMatch)",
                explanation = "命中私有域名集合 geosite:private（子规则 $subMatch），直接连接。"
            )
        }
        matchGeoSite(target, "cn")?.let { subMatch ->
            return RouteMatchResult(
                normalizedTarget = target,
                isIpTarget = false,
                action = RouteAction.DIRECT,
                ruleSource = "规则分流 · 大陆域名直连",
                matchedRule = "geosite:cn ($subMatch)",
                explanation = "命中中国大陆域名库 geosite:cn（子规则 $subMatch），绕过代理直接连接。"
            )
        }

        return RouteMatchResult(
            normalizedTarget = target,
            isIpTarget = false,
            action = RouteAction.PROXY,
            ruleSource = "规则分流 · 默认代理",
            matchedRule = "fallback -> proxy (domainStrategy: IPIfNonMatch)",
            explanation = "未命中自定义规则与 GeoSite 直连库，默认走代理；" +
                "注意：实际运行时路由启用了 IPIfNonMatch，若该域名解析出中国大陆 IP 仍会命中 geoip:cn 转为直连。",
            mayHitGeoIpAtRuntime = true
        )
    }

    private fun findCustomRuleMatch(
        rawRules: String,
        normalizedDomain: String,
        targetIpBytes: ByteArray?
    ): String? {
        val tokens = parseCustomRuleTokens(rawRules)
        for (token in tokens) {
            if (matchesSingleRuleToken(token, normalizedDomain, targetIpBytes)) {
                return token
            }
        }
        return null
    }

    private fun matchesSingleRuleToken(
        rule: String,
        normalizedDomain: String,
        targetIpBytes: ByteArray?
    ): Boolean {
        val trimmed = rule.trim()
        if (trimmed.isEmpty()) return false
        val lower = trimmed.lowercase(Locale.ROOT)

        return when {
            lower.startsWith("geoip:") -> {
                if (targetIpBytes == null) return false
                val code = lower.substring(6).trim()
                code.isNotEmpty() && matchesGeoIp(targetIpBytes, code)
            }
            lower.startsWith("geosite:") -> {
                if (targetIpBytes != null) return false
                val spec = lower.substring(8).trim()
                spec.isNotEmpty() && matchGeoSite(normalizedDomain, spec) != null
            }
            lower.startsWith("full:") -> {
                if (targetIpBytes != null) return false
                val pattern = lower.substring(5).trim().trimEnd('.')
                pattern.isNotEmpty() && normalizedDomain == pattern
            }
            lower.startsWith("domain:") -> {
                if (targetIpBytes != null) return false
                val pattern = lower.substring(7).trim().trimStart('.').trimEnd('.')
                matchesDomainSuffix(normalizedDomain, pattern)
            }
            lower.startsWith("keyword:") -> {
                if (targetIpBytes != null) return false
                val pattern = trimmed.substring(8).trim()
                pattern.isNotEmpty() && normalizedDomain.contains(pattern, ignoreCase = true)
            }
            lower.startsWith("regexp:") -> {
                if (targetIpBytes != null) return false
                val pattern = trimmed.substring(7).trim()
                pattern.isNotEmpty() && matchesRegexSafely(normalizedDomain, pattern)
            }
            trimmed.contains('/') -> {
                if (targetIpBytes == null) return false
                val cidr = parseCidr(trimmed) ?: return false
                matchesCidr(targetIpBytes, cidr.addressBytes, cidr.prefixLength)
            }
            else -> {
                val ruleIp = parseIpBytes(trimmed)
                if (ruleIp != null) {
                    targetIpBytes != null && targetIpBytes.contentEquals(ruleIp)
                } else {
                    if (targetIpBytes != null) return false
                    val pattern = lower.trimStart('.').trimEnd('.')
                    matchesDomainSuffix(normalizedDomain, pattern)
                }
            }
        }
    }

    private fun matchGeoSite(normalizedDomain: String, spec: String): String? {
        val atIdx = spec.indexOf('@')
        val categoryName = (if (atIdx >= 0) spec.substring(0, atIdx) else spec).trim().lowercase(Locale.ROOT)
        if (categoryName.isEmpty()) return null
        val category = geoSiteCache[categoryName] ?: return null

        val rawAttr = if (atIdx >= 0) spec.substring(atIdx + 1).trim().lowercase(Locale.ROOT) else null
        return if (rawAttr.isNullOrEmpty()) {
            category.match(normalizedDomain)
        } else {
            val negated = rawAttr.startsWith("!")
            val attrKey = if (negated) rawAttr.substring(1).trim() else rawAttr
            if (attrKey.isEmpty()) {
                category.match(normalizedDomain)
            } else {
                category.matchWithAttr(normalizedDomain, attrKey, negated)
            }
        }
    }

    private fun matchesGeoIp(targetIpBytes: ByteArray, rawCode: String): Boolean {
        val code = rawCode.trim().lowercase(Locale.ROOT)
        if (code.isEmpty()) return false
        val cidrs = geoIpCache[code] ?: if (code == "private") DEFAULT_PRIVATE_CIDRS else return false
        return cidrs.any { cidr -> matchesCidr(targetIpBytes, cidr.addressBytes, cidr.prefixLength) }
    }

    companion object {
        private const val TAG = "RoutingRuleMatcher"
        private const val GEOSITE_FILE_NAME = "geosite.dat"
        private const val GEOIP_FILE_NAME = "geoip.dat"

        private val DEFAULT_PRIVATE_CIDRS: List<GeoIpCidrRule> by lazy {
            listOf(
                "0.0.0.0/8",
                "10.0.0.0/8",
                "100.64.0.0/10",
                "127.0.0.0/8",
                "169.254.0.0/16",
                "172.16.0.0/12",
                "192.0.0.0/24",
                "192.0.2.0/24",
                "192.88.99.0/24",
                "192.168.0.0/16",
                "198.18.0.0/15",
                "198.51.100.0/24",
                "203.0.113.0/24",
                "224.0.0.0/4",
                "240.0.0.0/4",
                "::/128",
                "::1/128",
                "fc00::/7",
                "fe80::/10",
                "ff00::/8"
            ).mapNotNull { parseCidr(it) }
        }

        internal fun resolveGeoAssetFile(filesDir: File, fileName: String): File? {
            return listOf(
                File(filesDir, "xray_assets/$fileName"),
                File(filesDir, "xray/$fileName")
            ).firstOrNull { it.isFile && it.length() > 0L }
        }

        private fun computeSourceFingerprint(file: File?, assetName: String): String {
            return if (file != null) {
                "file:${file.absolutePath}:${file.length()}:${file.lastModified()}"
            } else {
                "asset:$assetName"
            }
        }

        private fun openGeoStream(context: Context, file: File?, assetName: String): InputStream {
            return file?.inputStream() ?: context.assets.open(assetName)
        }

        internal fun collectRequiredGeoSiteCategories(settings: AppSettings): Set<String> {
            val result = linkedSetOf<String>()
            if (settings.blockAds) {
                result.add("category-ads-all")
            }
            if (settings.routingMode == RoutingMode.RULE_BYPASS_CN) {
                result.add("private")
                result.add("cn")
            }
            listOf(settings.customBlockRules, settings.customDirectRules, settings.customProxyRules)
                .forEach { raw ->
                    parseCustomRuleTokens(raw).forEach { token ->
                        val lower = token.lowercase(Locale.ROOT)
                        if (lower.startsWith("geosite:")) {
                            val spec = lower.substring(8).trim()
                            val cat = spec.substringBefore('@').trim()
                            if (cat.isNotEmpty()) result.add(cat)
                        }
                    }
                }
            return result
        }

        internal fun collectRequiredGeoIpCategories(settings: AppSettings): Set<String> {
            val result = linkedSetOf<String>()
            if (settings.routingMode == RoutingMode.RULE_BYPASS_CN) {
                result.add("private")
                result.add("cn")
            } else if (settings.routingMode == RoutingMode.GLOBAL_PROXY) {
                result.add("private")
            }
            listOf(settings.customBlockRules, settings.customDirectRules, settings.customProxyRules)
                .forEach { raw ->
                    parseCustomRuleTokens(raw).forEach { token ->
                        val lower = token.lowercase(Locale.ROOT)
                        if (lower.startsWith("geoip:")) {
                            val code = lower.substring(6).trim()
                            if (code.isNotEmpty()) result.add(code)
                        }
                    }
                }
            return result
        }

        internal fun parseCustomRuleTokens(rawText: String): List<String> =
            rawText.lines()
                .flatMap { it.split(',') }
                .map { it.trim() }
                .filter { it.isNotEmpty() && !it.startsWith("#") }

        /**
         * 规范化用户输入的域名 / URL / IP / host:port 字符串，避免误伤裸 IPv6 地址。
         */
        internal fun normalizeTargetInput(rawInput: String): String {
            var s = rawInput.trim()
            if (s.isEmpty()) return ""

            val schemeIdx = s.indexOf("://")
            if (schemeIdx > 0) {
                s = s.substring(schemeIdx + 3)
            }
            val pathIdx = s.indexOfAny(charArrayOf('/', '?', '#'))
            if (pathIdx >= 0) {
                s = s.substring(0, pathIdx)
            }
            val atIdx = s.lastIndexOf('@')
            if (atIdx >= 0) {
                s = s.substring(atIdx + 1)
            }
            if (s.startsWith("[")) {
                val closeIdx = s.indexOf(']')
                if (closeIdx > 1) {
                    return s.substring(1, closeIdx).trim().lowercase(Locale.ROOT)
                }
            }
            val firstColon = s.indexOf(':')
            val lastColon = s.lastIndexOf(':')
            if (firstColon > 0 && firstColon == lastColon) {
                val portPart = s.substring(firstColon + 1)
                if (portPart.isEmpty() || portPart.all { it.isDigit() }) {
                    s = s.substring(0, firstColon)
                }
            }
            return s.trim().trimEnd('.').lowercase(Locale.ROOT)
        }

        internal fun matchesDomainSuffix(domain: String, pattern: String): Boolean {
            if (pattern.isEmpty() || domain.isEmpty()) return false
            return domain == pattern || domain.endsWith(".$pattern")
        }

        private fun matchesRegexSafely(domain: String, pattern: String): Boolean {
            val regex = runCatching { Regex(pattern, RegexOption.IGNORE_CASE) }.getOrNull() ?: return false
            return regex.containsMatchIn(domain)
        }

        internal fun parseCidr(rawCidr: String): GeoIpCidrRule? {
            val slashIdx = rawCidr.indexOf('/')
            if (slashIdx <= 0 || slashIdx == rawCidr.lastIndex) return null
            val ipPart = rawCidr.substring(0, slashIdx).trim()
            val prefixPart = rawCidr.substring(slashIdx + 1).trim()
            val ipBytes = parseIpBytes(ipPart) ?: return null
            val prefix = prefixPart.toIntOrNull() ?: return null
            val maxBits = ipBytes.size * 8
            if (prefix !in 0..maxBits) return null
            return GeoIpCidrRule(ipBytes, prefix)
        }

        internal fun matchesCidr(targetBytes: ByteArray, cidrBytes: ByteArray, prefixLength: Int): Boolean {
            if (targetBytes.size != cidrBytes.size) return false
            val maxBits = targetBytes.size * 8
            if (prefixLength !in 0..maxBits) return false
            val fullBytes = prefixLength / 8
            val remBits = prefixLength % 8
            for (i in 0 until fullBytes) {
                if (targetBytes[i] != cidrBytes[i]) return false
            }
            if (remBits > 0) {
                val mask = (0xFF shl (8 - remBits)) and 0xFF
                if ((targetBytes[fullBytes].toInt() and mask) != (cidrBytes[fullBytes].toInt() and mask)) {
                    return false
                }
            }
            return true
        }

        /**
         * 纯 Kotlin 解析 IPv4 / IPv6 字面量，不触发任何 DNS 解析。
         */
        internal fun parseIpBytes(rawIp: String): ByteArray? {
            val clean = rawIp.trim()
                .removePrefix("[")
                .removeSuffix("]")
                .substringBefore('%')
            if (clean.isEmpty()) return null
            return if (!clean.contains(':')) {
                parseIpv4Bytes(clean)
            } else {
                parseIpv6Bytes(clean)
            }
        }

        private fun parseIpv4Bytes(text: String): ByteArray? {
            val parts = text.split('.')
            if (parts.size != 4) return null
            val out = ByteArray(4)
            for (i in 0 until 4) {
                val part = parts[i]
                if (part.isEmpty() || part.length > 3 || !part.all { it in '0'..'9' }) return null
                val value = part.toIntOrNull() ?: return null
                if (value !in 0..255) return null
                out[i] = value.toByte()
            }
            return out
        }

        private fun parseIpv6Bytes(text: String): ByteArray? {
            if (text.contains(":::")) return null
            val doubleColonIdx = text.indexOf("::")
            val groups = IntArray(8)

            if (doubleColonIdx >= 0) {
                // 不允许出现多个 "::"
                if (text.indexOf("::", doubleColonIdx + 2) >= 0) return null
                val leftStr = text.substring(0, doubleColonIdx)
                val rightStr = text.substring(doubleColonIdx + 2)
                if (leftStr.startsWith(":") || rightStr.endsWith(":")) return null

                val leftParts = if (leftStr.isEmpty()) emptyList() else leftStr.split(':')
                // 仅允许末尾段包含嵌入 IPv4，若右侧为空则左侧也不能含嵌入 IPv4 后接 "::"
                if (leftParts.any { it.contains('.') }) return null
                val leftVals = parseHexGroupList(leftParts) ?: return null

                val rightVals = if (rightStr.isEmpty()) {
                    emptyList()
                } else {
                    parseRightIpv6Groups(rightStr.split(':')) ?: return null
                }

                val totalExplicit = leftVals.size + rightVals.size
                if (totalExplicit > 7) return null
                val zeroCount = 8 - totalExplicit
                var idx = 0
                for (v in leftVals) groups[idx++] = v
                idx += zeroCount
                for (v in rightVals) groups[idx++] = v
            } else {
                if (text.startsWith(":") || text.endsWith(":")) return null
                val parts = text.split(':')
                val parsed = parseRightIpv6Groups(parts) ?: return null
                if (parsed.size != 8) return null
                for (i in 0 until 8) groups[i] = parsed[i]
            }

            val out = ByteArray(16)
            for (i in 0 until 8) {
                out[i * 2] = ((groups[i] ushr 8) and 0xFF).toByte()
                out[i * 2 + 1] = (groups[i] and 0xFF).toByte()
            }
            return out
        }

        private fun parseHexGroupList(parts: List<String>): List<Int>? {
            val out = ArrayList<Int>(parts.size)
            for (part in parts) {
                val value = parseHexHextet(part) ?: return null
                out.add(value)
            }
            return out
        }

        private fun parseRightIpv6Groups(parts: List<String>): List<Int>? {
            if (parts.isEmpty()) return emptyList()
            val out = ArrayList<Int>(parts.size + 1)
            for (i in parts.indices) {
                val part = parts[i]
                if (part.contains('.')) {
                    if (i != parts.lastIndex) return null
                    val ipv4 = parseIpv4Bytes(part) ?: return null
                    out.add(((ipv4[0].toInt() and 0xFF) shl 8) or (ipv4[1].toInt() and 0xFF))
                    out.add(((ipv4[2].toInt() and 0xFF) shl 8) or (ipv4[3].toInt() and 0xFF))
                } else {
                    val value = parseHexHextet(part) ?: return null
                    out.add(value)
                }
            }
            return out
        }

        private fun parseHexHextet(part: String): Int? {
            if (part.isEmpty() || part.length > 4) return null
            for (c in part) {
                val isHex = c in '0'..'9' || c in 'a'..'f' || c in 'A'..'F'
                if (!isHex) return null
            }
            return part.toIntOrNull(16)
        }

        /**
         * 纯 Kotlin Protobuf 线格式读取 `GeoSiteList`，支持仅解析指定分类集合。
         */
        fun parseGeoSiteList(
            bytes: ByteArray,
            filterCategories: Set<String>? = null
        ): Map<String, List<GeoSiteDomainRule>> =
            parseGeoSiteList(ByteArrayInputStream(bytes), filterCategories)

        /**
         * 流式解析 `geosite.dat` (`GeoSiteList` -> `GeoSite(country_code, repeated Domain)`)。
         */
        fun parseGeoSiteList(
            input: InputStream,
            filterCategories: Set<String>? = null
        ): Map<String, List<GeoSiteDomainRule>> {
            val normalizedFilter = filterCategories
                ?.map { it.trim().lowercase(Locale.ROOT) }
                ?.filter { it.isNotEmpty() }
                ?.toSet()
            if (normalizedFilter != null && normalizedFilter.isEmpty()) return emptyMap()

            val reader = ProtoStreamReader(input)
            val result = linkedMapOf<String, MutableList<GeoSiteDomainRule>>()

            while (true) {
                val tag = reader.readTag()
                if (tag == 0) break
                val fieldNumber = tag ushr 3
                val wireType = tag and 0x07
                if (fieldNumber == 1 && wireType == 2) {
                    val entryLen = reader.readLength()
                    val entryEnd = reader.position + entryLen
                    val parsed = parseGeoSiteEntry(reader, entryEnd, normalizedFilter)
                    if (parsed != null) {
                        val (code, rules) = parsed
                        result.getOrPut(code) { mutableListOf() }.addAll(rules)
                    }
                } else {
                    reader.skipField(wireType, Long.MAX_VALUE)
                }
            }
            return result
        }

        private fun parseGeoSiteEntry(
            reader: ProtoStreamReader,
            endPos: Long,
            filterCategories: Set<String>?
        ): Pair<String, List<GeoSiteDomainRule>>? {
            var countryCode = ""
            var fallbackCode = ""
            var domains: MutableList<GeoSiteDomainRule>? = null

            while (reader.position < endPos) {
                val tag = reader.readTag()
                if (tag == 0) throw EOFException("Truncated GeoSite entry")
                val fieldNumber = tag ushr 3
                val wireType = tag and 0x07

                when {
                    fieldNumber == 1 && wireType == 2 -> {
                        countryCode = reader.readString(reader.readLength(endPos))
                            .trim()
                            .lowercase(Locale.ROOT)
                        if (filterCategories != null &&
                            countryCode.isNotEmpty() &&
                            countryCode !in filterCategories
                        ) {
                            val remaining = endPos - reader.position
                            if (remaining > 0L) reader.skipExact(remaining)
                            return null
                        }
                    }
                    fieldNumber == 2 && wireType == 2 -> {
                        val domainLen = reader.readLength(endPos)
                        val domainEnd = reader.position + domainLen
                        val rule = parseDomainMessage(reader, domainEnd)
                        if (rule != null) {
                            (domains ?: mutableListOf<GeoSiteDomainRule>().also { domains = it }).add(rule)
                        }
                    }
                    fieldNumber == 4 && wireType == 2 -> {
                        fallbackCode = reader.readString(reader.readLength(endPos))
                            .trim()
                            .lowercase(Locale.ROOT)
                    }
                    else -> reader.skipField(wireType, endPos)
                }
            }

            val resolvedCode = countryCode.ifEmpty { fallbackCode }
            if (resolvedCode.isEmpty()) return null
            if (filterCategories != null && resolvedCode !in filterCategories) return null
            return resolvedCode to (domains ?: emptyList())
        }

        private fun parseDomainMessage(
            reader: ProtoStreamReader,
            endPos: Long
        ): GeoSiteDomainRule? {
            var type = GeoSiteDomainType.PLAIN
            var rawValue = ""
            var attrs: MutableSet<String>? = null

            while (reader.position < endPos) {
                val tag = reader.readTag()
                if (tag == 0) throw EOFException("Truncated GeoSite Domain message")
                val fieldNumber = tag ushr 3
                val wireType = tag and 0x07

                when {
                    fieldNumber == 1 && wireType == 0 -> {
                        type = GeoSiteDomainType.fromProto(reader.readVarint64().toInt())
                    }
                    fieldNumber == 2 && wireType == 2 -> {
                        rawValue = reader.readString(reader.readLength(endPos)).trim()
                    }
                    fieldNumber == 3 && wireType == 2 -> {
                        val attrLen = reader.readLength(endPos)
                        val attrEnd = reader.position + attrLen
                        val attrKey = parseAttributeKey(reader, attrEnd)
                        if (attrKey != null) {
                            (attrs ?: linkedSetOf<String>().also { attrs = it }).add(attrKey)
                        }
                    }
                    else -> reader.skipField(wireType, endPos)
                }
            }

            if (rawValue.isEmpty()) return null
            val normalizedValue = when (type) {
                GeoSiteDomainType.REGEX -> rawValue
                GeoSiteDomainType.ROOT_DOMAIN, GeoSiteDomainType.FULL ->
                    rawValue.trimStart('.').trimEnd('.').lowercase(Locale.ROOT)
                GeoSiteDomainType.PLAIN -> rawValue.lowercase(Locale.ROOT)
            }
            if (normalizedValue.isEmpty()) return null
            return GeoSiteDomainRule(
                type = type,
                value = normalizedValue,
                attributes = attrs ?: emptySet()
            )
        }

        private fun parseAttributeKey(
            reader: ProtoStreamReader,
            endPos: Long
        ): String? {
            var key = ""
            var boolVal: Boolean? = null
            var intVal: Long? = null

            while (reader.position < endPos) {
                val tag = reader.readTag()
                if (tag == 0) throw EOFException("Truncated Domain Attribute message")
                val fieldNumber = tag ushr 3
                val wireType = tag and 0x07

                when {
                    fieldNumber == 1 && wireType == 2 -> {
                        key = reader.readString(reader.readLength(endPos)).trim().lowercase(Locale.ROOT)
                    }
                    fieldNumber == 2 && wireType == 0 -> {
                        boolVal = reader.readVarint64() != 0L
                    }
                    fieldNumber == 3 && wireType == 0 -> {
                        intVal = reader.readVarint64()
                    }
                    else -> reader.skipField(wireType, endPos)
                }
            }

            return key.takeIf { it.isNotEmpty() && boolVal != false && (intVal == null || intVal != 0L) }
        }

        /**
         * 纯 Kotlin Protobuf 线格式读取 `GeoIPList` (`GeoIP(country_code, repeated CIDR)`)。
         */
        fun parseGeoIpList(
            bytes: ByteArray,
            filterCategories: Set<String>? = null
        ): Map<String, List<GeoIpCidrRule>> =
            parseGeoIpList(ByteArrayInputStream(bytes), filterCategories)

        fun parseGeoIpList(
            input: InputStream,
            filterCategories: Set<String>? = null
        ): Map<String, List<GeoIpCidrRule>> {
            val normalizedFilter = filterCategories
                ?.map { it.trim().lowercase(Locale.ROOT) }
                ?.filter { it.isNotEmpty() }
                ?.toSet()
            if (normalizedFilter != null && normalizedFilter.isEmpty()) return emptyMap()

            val reader = ProtoStreamReader(input)
            val result = linkedMapOf<String, MutableList<GeoIpCidrRule>>()

            while (true) {
                val tag = reader.readTag()
                if (tag == 0) break
                val fieldNumber = tag ushr 3
                val wireType = tag and 0x07
                if (fieldNumber == 1 && wireType == 2) {
                    val entryLen = reader.readLength()
                    val entryEnd = reader.position + entryLen
                    val parsed = parseGeoIpEntry(reader, entryEnd, normalizedFilter)
                    if (parsed != null) {
                        val (code, cidrs) = parsed
                        result.getOrPut(code) { mutableListOf() }.addAll(cidrs)
                    }
                } else {
                    reader.skipField(wireType, Long.MAX_VALUE)
                }
            }
            return result
        }

        private fun parseGeoIpEntry(
            reader: ProtoStreamReader,
            endPos: Long,
            filterCategories: Set<String>?
        ): Pair<String, List<GeoIpCidrRule>>? {
            var countryCode = ""
            var cidrs: MutableList<GeoIpCidrRule>? = null

            while (reader.position < endPos) {
                val tag = reader.readTag()
                if (tag == 0) throw EOFException("Truncated GeoIP entry")
                val fieldNumber = tag ushr 3
                val wireType = tag and 0x07

                when {
                    fieldNumber == 1 && wireType == 2 -> {
                        countryCode = reader.readString(reader.readLength(endPos))
                            .trim()
                            .lowercase(Locale.ROOT)
                        if (filterCategories != null &&
                            countryCode.isNotEmpty() &&
                            countryCode !in filterCategories
                        ) {
                            val remaining = endPos - reader.position
                            if (remaining > 0L) reader.skipExact(remaining)
                            return null
                        }
                    }
                    fieldNumber == 2 && wireType == 2 -> {
                        val cidrLen = reader.readLength(endPos)
                        val cidrEnd = reader.position + cidrLen
                        val cidr = parseCidrMessage(reader, cidrEnd)
                        if (cidr != null) {
                            (cidrs ?: mutableListOf<GeoIpCidrRule>().also { cidrs = it }).add(cidr)
                        }
                    }
                    else -> reader.skipField(wireType, endPos)
                }
            }

            if (countryCode.isEmpty()) return null
            if (filterCategories != null && countryCode !in filterCategories) return null
            return countryCode to (cidrs ?: emptyList())
        }

        private fun parseCidrMessage(
            reader: ProtoStreamReader,
            endPos: Long
        ): GeoIpCidrRule? {
            var ipBytes: ByteArray? = null
            var prefix = 0

            while (reader.position < endPos) {
                val tag = reader.readTag()
                if (tag == 0) throw EOFException("Truncated GeoIP CIDR message")
                val fieldNumber = tag ushr 3
                val wireType = tag and 0x07

                when {
                    fieldNumber == 1 && wireType == 2 -> {
                        ipBytes = reader.readBytes(reader.readLength(endPos))
                    }
                    fieldNumber == 2 && wireType == 0 -> {
                        prefix = reader.readVarint64().toInt()
                    }
                    else -> reader.skipField(wireType, endPos)
                }
            }

            val bytes = ipBytes ?: return null
            val valid = (bytes.size == 4 && prefix in 0..32) || (bytes.size == 16 && prefix in 0..128)
            return if (valid) GeoIpCidrRule(bytes, prefix) else null
        }
    }

    private class CompiledGeoSiteCategory(
        private val fullDomains: Set<String>,
        private val rootDomains: Set<String>,
        private val keywords: List<String>,
        private val regexRules: List<Pair<String, Lazy<Regex?>>>,
        private val allRules: List<GeoSiteDomainRule>
    ) {
        fun match(domain: String): String? {
            if (domain in fullDomains) {
                return "full:$domain"
            }
            if (rootDomains.isNotEmpty()) {
                var offset = 0
                while (offset <= domain.length) {
                    val candidate = if (offset == 0) domain else domain.substring(offset)
                    if (candidate in rootDomains) {
                        return "domain:$candidate"
                    }
                    val nextDot = domain.indexOf('.', offset)
                    if (nextDot < 0) break
                    offset = nextDot + 1
                }
            }
            for (kw in keywords) {
                if (domain.contains(kw, ignoreCase = true)) {
                    return "keyword:$kw"
                }
            }
            for ((pattern, lazyRegex) in regexRules) {
                if (lazyRegex.value?.containsMatchIn(domain) == true) {
                    return "regexp:$pattern"
                }
            }
            return null
        }

        fun matchWithAttr(domain: String, attrKey: String, negated: Boolean): String? {
            for (rule in allRules) {
                val hasAttr = attrKey in rule.attributes
                val attrMatch = if (negated) !hasAttr else hasAttr
                if (!attrMatch) continue

                val hit = when (rule.type) {
                    GeoSiteDomainType.FULL -> domain == rule.value
                    GeoSiteDomainType.ROOT_DOMAIN -> matchesDomainSuffix(domain, rule.value)
                    GeoSiteDomainType.PLAIN -> domain.contains(rule.value, ignoreCase = true)
                    GeoSiteDomainType.REGEX -> matchesRegexSafely(domain, rule.value)
                }
                if (hit) {
                    val prefix = when (rule.type) {
                        GeoSiteDomainType.FULL -> "full"
                        GeoSiteDomainType.ROOT_DOMAIN -> "domain"
                        GeoSiteDomainType.PLAIN -> "keyword"
                        GeoSiteDomainType.REGEX -> "regexp"
                    }
                    return "$prefix:${rule.value}"
                }
            }
            return null
        }

        companion object {
            fun fromRules(rules: List<GeoSiteDomainRule>): CompiledGeoSiteCategory {
                val fullSet = HashSet<String>()
                val rootSet = HashSet<String>()
                val kwList = ArrayList<String>()
                val regexList = ArrayList<Pair<String, Lazy<Regex?>>>()

                for (rule in rules) {
                    when (rule.type) {
                        GeoSiteDomainType.FULL -> fullSet.add(rule.value)
                        GeoSiteDomainType.ROOT_DOMAIN -> rootSet.add(rule.value)
                        GeoSiteDomainType.PLAIN -> kwList.add(rule.value)
                        GeoSiteDomainType.REGEX -> {
                            val pat = rule.value
                            regexList.add(pat to lazy { runCatching { Regex(pat, RegexOption.IGNORE_CASE) }.getOrNull() })
                        }
                    }
                }
                return CompiledGeoSiteCategory(
                    fullDomains = fullSet,
                    rootDomains = rootSet,
                    keywords = kwList,
                    regexRules = regexList,
                    allRules = rules
                )
            }
        }
    }

    /**
     * 轻量缓冲 Protobuf 线格式流读取器（64KB 缓冲，避免整文件一次性读入堆内存）。
     */
    private class ProtoStreamReader(
        input: InputStream,
        bufferSize: Int = 65536
    ) {
        private val stream = if (input is BufferedInputStream) input else BufferedInputStream(input, bufferSize)
        private val skipScratch = ByteArray(8192)
        var position: Long = 0L
            private set

        private fun readByte(): Int {
            val b = stream.read()
            if (b < 0) return -1
            position++
            return b
        }

        fun readTag(): Int {
            val first = readByte()
            if (first < 0) return 0
            return readVarint64Tail(first).toInt()
        }

        fun readVarint64(): Long {
            val first = readByte()
            if (first < 0) throw EOFException("Unexpected EOF while reading protobuf varint")
            return readVarint64Tail(first)
        }

        private fun readVarint64Tail(first: Int): Long {
            if ((first and 0x80) == 0) return first.toLong()
            var result = (first and 0x7F).toLong()
            var shift = 7
            while (shift < 64) {
                val b = readByte()
                if (b < 0) throw EOFException("Truncated protobuf varint")
                result = result or ((b and 0x7F).toLong() shl shift)
                if ((b and 0x80) == 0) return result
                shift += 7
            }
            throw IllegalArgumentException("Malformed protobuf varint (>10 bytes)")
        }

        fun readLength(maxLimit: Long = Long.MAX_VALUE): Int {
            val len = readVarint64()
            if (len < 0L || len > Int.MAX_VALUE.toLong() || len > maxLimit - position) {
                throw IllegalArgumentException("Invalid protobuf length $len at pos=$position (limit=$maxLimit)")
            }
            return len.toInt()
        }

        fun readBytes(length: Int): ByteArray {
            if (length == 0) return ByteArray(0)
            val out = ByteArray(length)
            var offset = 0
            while (offset < length) {
                val n = stream.read(out, offset, length - offset)
                if (n <= 0) {
                    throw EOFException("Truncated protobuf bytes (expected=$length, actual=$offset)")
                }
                offset += n
                position += n
            }
            return out
        }

        fun readString(length: Int): String {
            if (length == 0) return ""
            return String(readBytes(length), StandardCharsets.UTF_8)
        }

        fun skipExact(length: Long) {
            var remaining = length
            while (remaining > 0L) {
                val toRead = minOf(remaining, skipScratch.size.toLong()).toInt()
                val n = stream.read(skipScratch, 0, toRead)
                if (n <= 0) {
                    throw EOFException("Truncated protobuf while skipping $length bytes")
                }
                remaining -= n
                position += n
            }
        }

        fun skipField(wireType: Int, limit: Long) {
            when (wireType) {
                0 -> readVarint64()
                1 -> {
                    if (8L > limit - position) throw EOFException("Truncated fixed64 field")
                    skipExact(8L)
                }
                2 -> {
                    val len = readLength(limit)
                    skipExact(len.toLong())
                }
                3 -> skipGroup(limit)
                5 -> {
                    if (4L > limit - position) throw EOFException("Truncated fixed32 field")
                    skipExact(4L)
                }
                else -> throw IllegalArgumentException("Unsupported protobuf wireType: $wireType")
            }
            if (position > limit) {
                throw EOFException("Protobuf field exceeded submessage boundary")
            }
        }

        private fun skipGroup(limit: Long) {
            while (position < limit) {
                val tag = readTag()
                if (tag == 0) throw EOFException("Unexpected EOF inside protobuf group")
                val wireType = tag and 0x07
                if (wireType == 4) return
                skipField(wireType, limit)
            }
            throw EOFException("Unterminated protobuf group")
        }
    }
}
