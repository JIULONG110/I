package com.iproxy.app.core.xray

import android.content.Context
import android.content.res.AssetManager
import com.iproxy.app.data.model.AppSettings
import com.iproxy.app.data.model.RoutingMode
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetAddress
import java.nio.charset.StandardCharsets

class RoutingRuleMatcherTest {

    @TempDir
    lateinit var tempDir: File

    private fun sampleGeoSiteMap(): Map<String, List<GeoSiteDomainRule>> = mapOf(
        "category-ads-all" to listOf(
            GeoSiteDomainRule(GeoSiteDomainType.ROOT_DOMAIN, "doubleclick.net"),
            GeoSiteDomainRule(GeoSiteDomainType.FULL, "ad.example.org"),
            GeoSiteDomainRule(GeoSiteDomainType.PLAIN, "adservice")
        ),
        "private" to listOf(
            GeoSiteDomainRule(GeoSiteDomainType.FULL, "localhost"),
            GeoSiteDomainRule(GeoSiteDomainType.ROOT_DOMAIN, "local")
        ),
        "cn" to listOf(
            GeoSiteDomainRule(GeoSiteDomainType.ROOT_DOMAIN, "baidu.com"),
            GeoSiteDomainRule(GeoSiteDomainType.FULL, "cn-exact.example.net"),
            GeoSiteDomainRule(GeoSiteDomainType.REGEX, """^cdn\d+\.cn\.example\.com$""")
        ),
        "google" to listOf(
            GeoSiteDomainRule(GeoSiteDomainType.ROOT_DOMAIN, "google.cn", attributes = setOf("cn")),
            GeoSiteDomainRule(GeoSiteDomainType.ROOT_DOMAIN, "google.com")
        )
    )

    private fun sampleGeoIpMap(): Map<String, List<GeoIpCidrRule>> = mapOf(
        "cn" to listOf(
            GeoIpCidrRule(InetAddress.getByName("114.114.114.0").address, 24),
            GeoIpCidrRule(InetAddress.getByName("223.5.5.0").address, 24),
            GeoIpCidrRule(InetAddress.getByName("2400:3200::").address, 32)
        ),
        "us" to listOf(
            GeoIpCidrRule(InetAddress.getByName("8.8.8.0").address, 24)
        )
    )

    @Test
    fun `enforces exact XrayConfigGenerator rule precedence across tiers`() {
        val matcher = RoutingRuleMatcher(
            geoSiteCategories = sampleGeoSiteMap(),
            geoIpCategories = sampleGeoIpMap()
        )
        val settings = AppSettings(
            routingMode = RoutingMode.RULE_BYPASS_CN,
            blockAds = true,
            customBlockRules = "full:blocked-and-direct.com\nbaidu.com",
            customDirectRules = "doubleclick.net\ndirect-and-proxy.com",
            customProxyRules = "direct-and-proxy.com\nmap.baidu.com\ncn-proxy.baidu.cn"
        )

        // (a) customBlockRules beats customDirectRules, customProxyRules, and geosite:cn
        val blockedCn = matcher.match("www.baidu.com", settings)
        assertEquals(RouteAction.BLOCK, blockedCn.action)
        assertEquals("baidu.com", blockedCn.matchedRule)

        val blockedDirect = matcher.match("blocked-and-direct.com", settings)
        assertEquals(RouteAction.BLOCK, blockedDirect.action)

        // (b) blockAds beats customDirectRules & customProxyRules & DIRECT mode
        val adBlocked = matcher.match("stats.doubleclick.net", settings)
        assertEquals(RouteAction.BLOCK, adBlocked.action)
        assertTrue(adBlocked.matchedRule.contains("geosite:category-ads-all"))

        val adBlockedEvenInDirectMode = matcher.match(
            "stats.doubleclick.net",
            settings.copy(routingMode = RoutingMode.DIRECT)
        )
        assertEquals(RouteAction.BLOCK, adBlockedEvenInDirectMode.action)

        // Turning off blockAds allows customDirectRules to take effect
        val adDirectWhenDisabled = matcher.match(
            "stats.doubleclick.net",
            settings.copy(blockAds = false)
        )
        assertEquals(RouteAction.DIRECT, adDirectWhenDisabled.action)
        assertEquals("doubleclick.net", adDirectWhenDisabled.matchedRule)

        // (c) customDirectRules beats customProxyRules
        val directOverProxy = matcher.match("direct-and-proxy.com", settings)
        assertEquals(RouteAction.DIRECT, directOverProxy.action)
        assertEquals("direct-and-proxy.com", directOverProxy.matchedRule)

        // (d) customProxyRules beats RULE_BYPASS_CN (geosite:cn) and DIRECT mode
        val proxyOverCn = matcher.match(
            "map.baidu.com",
            settings.copy(customBlockRules = "")
        )
        assertEquals(RouteAction.PROXY, proxyOverCn.action)
        assertEquals("map.baidu.com", proxyOverCn.matchedRule)

        val proxyInDirectMode = matcher.match(
            "cn-proxy.baidu.cn",
            settings.copy(routingMode = RoutingMode.DIRECT)
        )
        assertEquals(RouteAction.PROXY, proxyInDirectMode.action)
    }

    @Test
    fun `supports full domain keyword regexp geosite geoip cidr and bare suffix syntaxes`() {
        val matcher = RoutingRuleMatcher(
            geoSiteCategories = sampleGeoSiteMap(),
            geoIpCategories = sampleGeoIpMap()
        )
        val settings = AppSettings(
            routingMode = RoutingMode.GLOBAL_PROXY,
            blockAds = false,
            customDirectRules = """
                # comment line should be ignored
                full:exact.example.com, domain:sub.example.org
                keyword:internal-corp
                regexp:^api-\d+\.edge\.net$
                geosite:google@cn
                geoip:us
                198.51.100.0/24
                2001:db8:abcd::/48
                9.9.9.9
                bare-suffix.org
            """.trimIndent(),
            customProxyRules = "geosite:google@!cn"
        )

        // full: matches exact only
        assertEquals(RouteAction.DIRECT, matcher.match("exact.example.com", settings).action)
        assertEquals(RouteAction.PROXY, matcher.match("www.exact.example.com", settings).action)

        // domain: matches domain and subdomains, not lookalike prefix
        assertEquals(RouteAction.DIRECT, matcher.match("sub.example.org", settings).action)
        assertEquals(RouteAction.DIRECT, matcher.match("a.b.sub.example.org", settings).action)
        assertEquals(RouteAction.PROXY, matcher.match("notsub.example.org", settings).action)

        // keyword: substring match
        assertEquals(RouteAction.DIRECT, matcher.match("portal.internal-corp.io", settings).action)

        // regexp: regex match (and invalid regex doesn't crash)
        assertEquals(RouteAction.DIRECT, matcher.match("api-42.edge.net", settings).action)
        assertEquals(RouteAction.PROXY, matcher.match("api-xx.edge.net", settings).action)
        val badRegexSettings = settings.copy(customBlockRules = "regexp:[unclosed")
        assertEquals(RouteAction.DIRECT, matcher.match("exact.example.com", badRegexSettings).action)

        // geosite with attributes (@cn vs @!cn)
        assertEquals(RouteAction.DIRECT, matcher.match("maps.google.cn", settings).action)
        assertEquals(RouteAction.PROXY, matcher.match("www.google.com", settings).action)

        // geoip:us
        assertEquals(RouteAction.DIRECT, matcher.match("8.8.8.8", settings).action)

        // IPv4/IPv6 CIDR & literals
        assertEquals(RouteAction.DIRECT, matcher.match("198.51.100.42", settings).action)
        assertEquals(RouteAction.DIRECT, matcher.match("2001:db8:abcd::1234", settings).action)
        assertEquals(RouteAction.DIRECT, matcher.match("9.9.9.9", settings).action)

        // Bare domain suffix matching
        assertEquals(RouteAction.DIRECT, matcher.match("bare-suffix.org", settings).action)
        assertEquals(RouteAction.DIRECT, matcher.match("cdn.bare-suffix.org", settings).action)
        assertEquals(RouteAction.PROXY, matcher.match("notbare-suffix.org", settings).action)
    }

    @Test
    fun `handles all three routing modes ipv6 block rule and IPIfNonMatch runtime note`() {
        val matcher = RoutingRuleMatcher(
            geoSiteCategories = sampleGeoSiteMap(),
            geoIpCategories = sampleGeoIpMap()
        )

        // 1. DIRECT mode
        val directSettings = AppSettings(routingMode = RoutingMode.DIRECT, blockAds = false, enableIpv6 = false)
        assertEquals(RouteAction.DIRECT, matcher.match("google.com", directSettings).action)
        assertEquals(RouteAction.DIRECT, matcher.match("2001:4860:4860::8888", directSettings).action)

        // 2. GLOBAL_PROXY mode
        val globalNoV6 = AppSettings(routingMode = RoutingMode.GLOBAL_PROXY, blockAds = false, enableIpv6 = false)
        assertEquals(RouteAction.DIRECT, matcher.match("192.168.1.1", globalNoV6).action)
        assertEquals(RouteAction.DIRECT, matcher.match("10.0.0.5", globalNoV6).action)
        assertEquals(RouteAction.DIRECT, matcher.match("172.16.8.9", globalNoV6).action)
        assertEquals(RouteAction.DIRECT, matcher.match("::1", globalNoV6).action)
        assertEquals(RouteAction.DIRECT, matcher.match("fd00::2", globalNoV6).action)
        val blockedPublicV6 = matcher.match("2001:4860:4860::8888", globalNoV6)
        assertEquals(RouteAction.BLOCK, blockedPublicV6.action)
        assertEquals("::/0", blockedPublicV6.matchedRule)

        val globalWithV6 = globalNoV6.copy(enableIpv6 = true)
        assertEquals(RouteAction.PROXY, matcher.match("2001:4860:4860::8888", globalWithV6).action)
        assertEquals(RouteAction.PROXY, matcher.match("baidu.com", globalWithV6).action)

        // 3. RULE_BYPASS_CN mode
        val bypassCnNoV6 = AppSettings(routingMode = RoutingMode.RULE_BYPASS_CN, blockAds = true, enableIpv6 = false)
        assertEquals(RouteAction.DIRECT, matcher.match("192.168.50.1", bypassCnNoV6).action)
        assertEquals(RouteAction.DIRECT, matcher.match("localhost", bypassCnNoV6).action)
        assertEquals(RouteAction.DIRECT, matcher.match("printer.local", bypassCnNoV6).action)
        assertEquals(RouteAction.DIRECT, matcher.match("114.114.114.114", bypassCnNoV6).action)
        assertEquals(RouteAction.DIRECT, matcher.match("www.baidu.com", bypassCnNoV6).action)
        assertEquals(RouteAction.DIRECT, matcher.match("cdn12.cn.example.com", bypassCnNoV6).action)
        assertEquals(RouteAction.BLOCK, matcher.match("doubleclick.net", bypassCnNoV6).action)

        // Public IPv6 (even CN IPv6) is blocked by ::/0 before geoip:cn when !enableIpv6, and DIRECT when enableIpv6
        assertEquals(RouteAction.BLOCK, matcher.match("2400:3200::1", bypassCnNoV6).action)
        assertEquals(RouteAction.DIRECT, matcher.match("2400:3200::1", bypassCnNoV6.copy(enableIpv6 = true)).action)

        // Unmatched domain in RULE_BYPASS_CN falls back to PROXY and notes IPIfNonMatch -> geoip:cn
        val unmatchedDomain = matcher.match("example.org", bypassCnNoV6)
        assertEquals(RouteAction.PROXY, unmatchedDomain.action)
        assertTrue(unmatchedDomain.mayHitGeoIpAtRuntime)
        assertTrue(unmatchedDomain.explanation.contains("IPIfNonMatch"))
        assertTrue(unmatchedDomain.explanation.contains("geoip:cn"))

        // Unmatched public IPv4 does not set domain IPIfNonMatch note
        val unmatchedIp = matcher.match("1.1.1.1", bypassCnNoV6)
        assertEquals(RouteAction.PROXY, unmatchedIp.action)
        assertFalse(unmatchedIp.mayHitGeoIpAtRuntime)
    }

    @Test
    fun `normalizes URLs ports brackets and rejects blank targets`() {
        val matcher = RoutingRuleMatcher(geoSiteCategories = sampleGeoSiteMap())
        val settings = AppSettings(routingMode = RoutingMode.RULE_BYPASS_CN, blockAds = true, enableIpv6 = false)

        val urlResult = matcher.match("https://user:pass@WWW.Baidu.COM:443/s?wd=test#frag", settings)
        assertEquals("www.baidu.com", urlResult.normalizedTarget)
        assertEquals(RouteAction.DIRECT, urlResult.action)

        val bracketedV6 = matcher.match("http://[2001:4860:4860::8888]:8443/dns-query", settings)
        assertEquals("2001:4860:4860::8888", bracketedV6.normalizedTarget)
        assertTrue(bracketedV6.isIpTarget)
        assertEquals(RouteAction.BLOCK, bracketedV6.action)

        assertThrows(IllegalArgumentException::class.java) {
            matcher.match("   ", settings)
        }
    }

    @Test
    fun `parses protobuf geosite and geoip wire format including unknown fields and large streams`() {
        // Generate > 70KB payload across multiple entries to cross BufferedInputStream 64KB buffer
        val bulkDomains = (1..2500).map { idx ->
            ProtoDomain(type = GeoSiteDomainType.ROOT_DOMAIN.protoValue, value = "site-$idx.example.cn")
        }
        val bytes = encodeGeoSiteList(
            listOf(
                ProtoGeoSite(
                    countryCode = "EXTRA-SKIPPED",
                    domains = bulkDomains,
                    includeUnknownFields = true
                ),
                ProtoGeoSite(
                    countryCode = "CN",
                    domains = listOf(
                        ProtoDomain(type = null, value = "taobao-plain"), // omitted type defaults to PLAIN (0)
                        ProtoDomain(type = GeoSiteDomainType.REGEX.protoValue, value = """^s\d+\.cn\.org$"""),
                        ProtoDomain(type = GeoSiteDomainType.ROOT_DOMAIN.protoValue, value = "qq.com"),
                        ProtoDomain(type = GeoSiteDomainType.FULL.protoValue, value = "exact.cn.net")
                    ),
                    includeUnknownFields = true
                ),
                ProtoGeoSite(
                    countryCode = "GOOGLE",
                    domains = listOf(
                        ProtoDomain(
                            type = GeoSiteDomainType.ROOT_DOMAIN.protoValue,
                            value = "google.cn",
                            attributes = listOf("cn")
                        ),
                        ProtoDomain(
                            type = GeoSiteDomainType.ROOT_DOMAIN.protoValue,
                            value = "google.com"
                        )
                    ),
                    domainBeforeCountryCode = true // out-of-order protobuf fields
                )
            )
        )

        // Filtered load excludes EXTRA-SKIPPED cleanly
        val filtered = RoutingRuleMatcher.parseGeoSiteList(
            bytes = bytes,
            filterCategories = setOf("cn", "google")
        )
        assertEquals(setOf("cn", "google"), filtered.keys)
        assertEquals(4, filtered["cn"]?.size)
        assertEquals(GeoSiteDomainType.PLAIN, filtered["cn"]?.get(0)?.type)
        assertEquals("taobao-plain", filtered["cn"]?.get(0)?.value)
        assertEquals(GeoSiteDomainType.REGEX, filtered["cn"]?.get(1)?.type)
        assertEquals(GeoSiteDomainType.ROOT_DOMAIN, filtered["cn"]?.get(2)?.type)
        assertEquals(GeoSiteDomainType.FULL, filtered["cn"]?.get(3)?.type)
        assertEquals(setOf("cn"), filtered["google"]?.get(0)?.attributes)

        // Full unfiltered load includes all 3 categories
        val all = RoutingRuleMatcher.parseGeoSiteList(bytes)
        assertEquals(2500, all["extra-skipped"]?.size)

        // GeoIP protobuf wire parsing
        val geoIpBytes = encodeGeoIpList(
            listOf(
                "CN" to listOf(
                    InetAddress.getByName("223.5.5.0").address to 24,
                    InetAddress.getByName("240e::").address to 20
                ),
                "US" to listOf(
                    InetAddress.getByName("8.8.8.0").address to 24
                )
            )
        )
        val parsedGeoIp = RoutingRuleMatcher.parseGeoIpList(geoIpBytes, filterCategories = setOf("cn"))
        assertEquals(setOf("cn"), parsedGeoIp.keys)
        assertEquals(2, parsedGeoIp["cn"]?.size)
        assertEquals(24, parsedGeoIp["cn"]?.get(0)?.prefixLength)
        assertEquals(20, parsedGeoIp["cn"]?.get(1)?.prefixLength)
    }

    @Test
    fun `lazily loads geosite from xray_assets or xray dir with asset fallback and caching`() = runBlocking {
        val assetGeoSiteBytes = encodeGeoSiteList(
            listOf(
                ProtoGeoSite("CATEGORY-ADS-ALL", listOf(ProtoDomain(2, "doubleclick.net"))),
                ProtoGeoSite("CN", listOf(ProtoDomain(2, "baidu.com")))
            )
        )
        val assetGeoIpBytes = encodeGeoIpList(
            listOf("CN" to listOf(InetAddress.getByName("223.5.5.0").address to 24))
        )

        val assetManager = mockk<AssetManager>()
        every { assetManager.open("geosite.dat") } answers { ByteArrayInputStream(assetGeoSiteBytes) }
        every { assetManager.open("geoip.dat") } answers { ByteArrayInputStream(assetGeoIpBytes) }

        val context = mockk<Context>(relaxed = true)
        every { context.applicationContext } returns context
        every { context.filesDir } returns tempDir
        every { context.assets } returns assetManager

        val matcher = RoutingRuleMatcher(context)
        val settings = AppSettings(routingMode = RoutingMode.RULE_BYPASS_CN, blockAds = true)

        // 1. Falls back to assets when filesDir has no geosite.dat
        assertEquals(RouteAction.BLOCK, matcher.evaluate("doubleclick.net", settings).action)
        assertEquals(RouteAction.DIRECT, matcher.evaluate("www.baidu.com", settings).action)
        assertEquals(RouteAction.DIRECT, matcher.evaluate("223.5.5.5", settings).action)
        verify(exactly = 1) { assetManager.open("geosite.dat") }
        verify(exactly = 1) { assetManager.open("geoip.dat") }

        // 2. Writes filesDir/xray/geosite.dat (should invalidate cache & read from file)
        val xrayDir = File(tempDir, "xray").apply { mkdirs() }
        File(xrayDir, "geosite.dat").writeBytes(
            encodeGeoSiteList(
                listOf(
                    ProtoGeoSite("CN", listOf(ProtoDomain(2, "xray-only.cn")))
                )
            )
        )
        assertEquals(RouteAction.DIRECT, matcher.evaluate("sub.xray-only.cn", settings).action)
        assertEquals(RouteAction.PROXY, matcher.evaluate("www.baidu.com", settings).action)

        // 3. Writes filesDir/xray_assets/geosite.dat (takes precedence over xray/geosite.dat)
        val xrayAssetsDir = File(tempDir, "xray_assets").apply { mkdirs() }
        File(xrayAssetsDir, "geosite.dat").writeBytes(
            encodeGeoSiteList(
                listOf(
                    ProtoGeoSite("CN", listOf(ProtoDomain(2, "assets-updated.cn")))
                )
            )
        )
        assertEquals(RouteAction.DIRECT, matcher.evaluate("assets-updated.cn", settings).action)
        assertEquals(RouteAction.PROXY, matcher.evaluate("sub.xray-only.cn", settings).action)
    }

    // region Protobuf test encoder helpers

    private data class ProtoDomain(
        val type: Int?,
        val value: String,
        val attributes: List<String> = emptyList()
    )

    private data class ProtoGeoSite(
        val countryCode: String,
        val domains: List<ProtoDomain>,
        val includeUnknownFields: Boolean = false,
        val domainBeforeCountryCode: Boolean = false
    )

    private fun encodeGeoSiteList(entries: List<ProtoGeoSite>): ByteArray {
        val out = ByteArrayOutputStream()
        entries.forEach { entry ->
            val entryBytes = encodeGeoSite(entry)
            writeLengthDelimited(out, fieldNumber = 1, payload = entryBytes)
        }
        return out.toByteArray()
    }

    private fun encodeGeoSite(entry: ProtoGeoSite): ByteArray {
        val out = ByteArrayOutputStream()
        fun writeCode() {
            writeString(out, fieldNumber = 1, value = entry.countryCode)
        }
        fun writeDomains() {
            entry.domains.forEach { dom ->
                writeLengthDelimited(out, fieldNumber = 2, payload = encodeDomain(dom, entry.includeUnknownFields))
            }
        }
        if (entry.domainBeforeCountryCode) {
            writeDomains()
            writeCode()
        } else {
            writeCode()
            writeDomains()
        }
        if (entry.includeUnknownFields) {
            // wireType 2 unknown field #99
            writeString(out, fieldNumber = 99, value = "ignored-meta")
            // wireType 0 unknown field #98
            writeTag(out, 98, 0)
            writeVarint(out, 123456L)
        }
        return out.toByteArray()
    }

    private fun encodeDomain(dom: ProtoDomain, includeUnknownFields: Boolean): ByteArray {
        val out = ByteArrayOutputStream()
        if (dom.type != null) {
            writeTag(out, fieldNumber = 1, wireType = 0)
            writeVarint(out, dom.type.toLong())
        }
        writeString(out, fieldNumber = 2, value = dom.value)
        dom.attributes.forEach { attrKey ->
            val attrOut = ByteArrayOutputStream()
            writeString(attrOut, fieldNumber = 1, value = attrKey)
            writeTag(attrOut, fieldNumber = 2, wireType = 0)
            writeVarint(attrOut, 1L)
            writeLengthDelimited(out, fieldNumber = 3, payload = attrOut.toByteArray())
        }
        if (includeUnknownFields) {
            // wireType 5 (32-bit)
            writeTag(out, 15, 5)
            out.write(byteArrayOf(1, 2, 3, 4))
            // wireType 1 (64-bit)
            writeTag(out, 16, 1)
            out.write(byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8))
        }
        return out.toByteArray()
    }

    private fun encodeGeoIpList(entries: List<Pair<String, List<Pair<ByteArray, Int>>>>): ByteArray {
        val out = ByteArrayOutputStream()
        entries.forEach { (code, cidrs) ->
            val entryOut = ByteArrayOutputStream()
            writeString(entryOut, fieldNumber = 1, value = code)
            cidrs.forEach { (ip, prefix) ->
                val cidrOut = ByteArrayOutputStream()
                writeLengthDelimited(cidrOut, fieldNumber = 1, payload = ip)
                writeTag(cidrOut, fieldNumber = 2, wireType = 0)
                writeVarint(cidrOut, prefix.toLong())
                writeLengthDelimited(entryOut, fieldNumber = 2, payload = cidrOut.toByteArray())
            }
            writeLengthDelimited(out, fieldNumber = 1, payload = entryOut.toByteArray())
        }
        return out.toByteArray()
    }

    private fun writeString(out: ByteArrayOutputStream, fieldNumber: Int, value: String) {
        writeLengthDelimited(out, fieldNumber, value.toByteArray(StandardCharsets.UTF_8))
    }

    private fun writeLengthDelimited(out: ByteArrayOutputStream, fieldNumber: Int, payload: ByteArray) {
        writeTag(out, fieldNumber, wireType = 2)
        writeVarint(out, payload.size.toLong())
        out.write(payload)
    }

    private fun writeTag(out: ByteArrayOutputStream, fieldNumber: Int, wireType: Int) {
        writeVarint(out, ((fieldNumber shl 3) or wireType).toLong())
    }

    private fun writeVarint(out: ByteArrayOutputStream, raw: Long) {
        var v = raw
        while (true) {
            if ((v and 0x7FL.inv()) == 0L) {
                out.write(v.toInt())
                return
            }
            out.write(((v.toInt() and 0x7F) or 0x80))
            v = v ushr 7
        }
    }

    // endregion
}
