package com.iproxy.app.core.util

import com.google.gson.Gson
import com.iproxy.app.data.model.AppSettings
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs

class AiShieldPolicyTest {

    @Test
    fun `xrayAiDomains covers Claude ChatGPT Gemini and shared verification domains in deduplicated order`() {
        val base = AiShieldPolicy.xrayAiDomains(includeGoogleAuth = false)
        assertTrue(base.contains("domain:claude.ai"))
        assertTrue(base.contains("domain:anthropic.com"))
        assertTrue(base.contains("domain:claude.com"))
        assertTrue(base.contains("domain:openai.com"))
        assertTrue(base.contains("domain:chatgpt.com"))
        assertTrue(base.contains("domain:sora.com"))
        assertTrue(base.contains("domain:gemini.google.com"))
        assertTrue(base.contains("domain:aistudio.google.com"))
        assertTrue(base.contains("domain:aisandbox-pa.googleapis.com"))
        assertTrue(base.contains("domain:challenges.cloudflare.com"))
        assertTrue(base.contains("domain:api.stripe.com"))
        assertFalse(base.contains("domain:accounts.google.com"))
        assertFalse(base.contains("domain:oauth2.googleapis.com"))
        assertEquals(base.distinct(), base)

        val withGoogleAuth = AiShieldPolicy.xrayAiDomains(includeGoogleAuth = true)
        assertTrue(withGoogleAuth.contains("domain:accounts.google.com"))
        assertTrue(withGoogleAuth.contains("domain:oauth2.googleapis.com"))
        assertEquals(withGoogleAuth.distinct(), withGoogleAuth)
        assertEquals(base.size + 2, withGoogleAuth.size)
    }

    @Test
    fun `leak port constants match QUIC STUN and DoT specs`() {
        assertEquals("443,3478,5349,19302", AiShieldPolicy.BLOCKED_UDP_PORTS_SPEC)
        assertEquals(listOf(443, 3478, 5349, 19302), AiShieldPolicy.BLOCKED_UDP_PORTS)
        assertEquals("853", AiShieldPolicy.BLOCKED_TCP_PORTS_SPEC)
        assertEquals(listOf(853), AiShieldPolicy.BLOCKED_TCP_PORTS)
    }

    @Test
    fun `isUnsupportedRegion recognizes blocked regions across Chinese English and ISO codes`() {
        val unsupported = listOf(
            "CN", "cn", "China", "Mainland China", "中国", "中国大陆", "中华人民共和国",
            "HK", "Hong Kong", "Hong Kong SAR", "香港", "中国香港",
            "MO", "Macao", "Macau", "澳门", "澳門", "中国澳门", "中國澳門",
            "RU", "Russia", "Russian Federation", "俄罗斯",
            "BY", "Belarus", "白俄罗斯",
            "KP", "North Korea", "DPRK", "朝鲜",
            "IR", "Iran", "Islamic Republic of Iran", "伊朗",
            "SY", "Syria", "叙利亚",
            "CU", "Cuba", "古巴",
            "VE", "Venezuela", "委内瑞拉"
        )
        unsupported.forEach { region ->
            assertTrue(AiShieldPolicy.isUnsupportedRegion(region), "Expected unsupported: $region")
        }

        val supported = listOf(
            "", " ", "US", "United States", "美国", "Japan", "JP", "日本",
            "Singapore", "SG", "新加坡", "Taiwan", "TW", "台湾", "台灣", "臺灣", "中国台湾",
            "South Korea", "KR", "韩国", "United Kingdom", "GB", "Germany", "DE",
            "Cyprus", "Ireland", "Iraq", "Mongolia", "Monaco"
        )
        supported.forEach { region ->
            assertFalse(AiShieldPolicy.isUnsupportedRegion(region), "Expected supported: $region")
        }
    }

    @Test
    fun `evaluateExitRisk differentiates SAFE CAUTION HIGH_RISK and UNKNOWN`() {
        val safe = AiShieldPolicy.evaluateExitRisk(
            country = "United States",
            ipPurity = IpPurity.RESIDENTIAL,
            ipTrustScore = 88,
            dnsVerdict = DnsVerdict.NOT_LEAKED,
            leakVerdict = LeakVerdict.NOT_LEAKED
        )
        assertEquals(AiRiskLevel.SAFE, safe.level)
        assertTrue(safe.title.isNotBlank() && safe.reason.isNotBlank() && safe.advice.isNotBlank())

        val datacenterCaution = AiShieldPolicy.evaluateExitRisk(
            country = "Japan",
            ipPurity = IpPurity.DATACENTER,
            ipTrustScore = 80,
            dnsVerdict = DnsVerdict.NOT_LEAKED,
            leakVerdict = LeakVerdict.NOT_LEAKED
        )
        assertEquals(AiRiskLevel.CAUTION, datacenterCaution.level)

        val lowTrustHighRisk = AiShieldPolicy.evaluateExitRisk(
            country = "United States",
            ipPurity = IpPurity.RESIDENTIAL,
            ipTrustScore = 25,
            dnsVerdict = DnsVerdict.NOT_LEAKED,
            leakVerdict = LeakVerdict.NOT_LEAKED
        )
        assertEquals(AiRiskLevel.HIGH_RISK, lowTrustHighRisk.level)

        val hkHighRisk = AiShieldPolicy.evaluateExitRisk(
            country = "Hong Kong",
            ipPurity = IpPurity.RESIDENTIAL,
            ipTrustScore = 90,
            dnsVerdict = DnsVerdict.NOT_LEAKED,
            leakVerdict = LeakVerdict.NOT_LEAKED
        )
        assertEquals(AiRiskLevel.HIGH_RISK, hkHighRisk.level)

        val dnsLeakHighRisk = AiShieldPolicy.evaluateExitRisk(
            country = "United States",
            ipPurity = IpPurity.RESIDENTIAL,
            ipTrustScore = 90,
            dnsVerdict = DnsVerdict.LEAK_DETECTED,
            leakVerdict = LeakVerdict.NOT_LEAKED
        )
        assertEquals(AiRiskLevel.HIGH_RISK, dnsLeakHighRisk.level)

        val unknown = AiShieldPolicy.evaluateExitRisk(
            country = "",
            ipPurity = IpPurity.UNKNOWN,
            ipTrustScore = null,
            dnsVerdict = DnsVerdict.NOT_MEASURED,
            leakVerdict = LeakVerdict.UNKNOWN
        )
        assertEquals(AiRiskLevel.UNKNOWN, unknown.level)
    }

    @Test
    fun `evaluateCircuitTripReason catches restricted region and exit IP drift`() {
        assertNull(AiShieldPolicy.evaluateCircuitTripReason("United States", "203.0.113.10", ""))
        assertNull(AiShieldPolicy.evaluateCircuitTripReason("United States", "203.0.113.10", "203.0.113.10"))

        val regionTrip = AiShieldPolicy.evaluateCircuitTripReason("Hong Kong", "203.0.113.10", "")
        assertNotNull(regionTrip)

        val driftTrip = AiShieldPolicy.evaluateCircuitTripReason("United States", "203.0.113.20", "203.0.113.10")
        assertNotNull(driftTrip)
        assertTrue(driftTrip!!.contains("AI 出口 IP 发生漂移"))
        assertFalse(driftTrip.contains("203.0.113."), "Circuit reason should not leak raw IPs")
    }

    @Test
    fun `inspectDeviceEnvironment detects Chinese timezone or zh-CN locale`() {
        val shanghai = AiShieldPolicy.inspectDeviceEnvironment(Locale.US, "Asia/Shanghai")
        assertNotNull(shanghai)
        assertTrue(shanghai!!.contains("Asia/Shanghai"))

        val zhCn = AiShieldPolicy.inspectDeviceEnvironment(Locale.forLanguageTag("zh-CN"), "America/Los_Angeles")
        assertNotNull(zhCn)

        val cleanUs = AiShieldPolicy.inspectDeviceEnvironment(Locale.US, "America/Los_Angeles")
        assertNull(cleanUs)
    }

    @Test
    fun `AppSettings legacy JSON deserialization keeps safe defaults and tracks AI tunnel reapply changes`() {
        val legacyJson = """{"remoteDns":"1.1.1.1","socksPort":10808}"""
        val restored = Gson().fromJson(legacyJson, AppSettings::class.java).sanitized()
        assertFalse(restored.aiShieldEnabled)
        assertEquals("", restored.aiDedicatedNodeId)
        assertFalse(restored.blockQuicAndLeakPorts)
        assertFalse(restored.aiIncludeGoogleAuthDomains)
        assertTrue(restored.aiHardFailClosed)
        assertEquals("", restored.aiPinnedExitIp)
        assertFalse(restored.aiCircuitTripped)
        assertEquals("", restored.aiCircuitTrippedReason)

        val base = AppSettings()
        assertTrue(base.copy(aiShieldEnabled = true).requiresTunnelReapplyComparedTo(base))
        assertTrue(base.copy(aiDedicatedNodeId = "us-1").requiresTunnelReapplyComparedTo(base))
        assertTrue(base.copy(blockQuicAndLeakPorts = true).requiresTunnelReapplyComparedTo(base))
        assertTrue(base.copy(aiIncludeGoogleAuthDomains = true).requiresTunnelReapplyComparedTo(base))
        assertTrue(base.copy(aiCircuitTripped = true).requiresTunnelReapplyComparedTo(base))
        assertFalse(base.copy(aiPinnedExitIp = "203.0.113.10").requiresTunnelReapplyComparedTo(base))
    }

    @Test
    fun `buildAlignmentPlan generates accurate city offset and diff for supported countries and returns null for restricted regions`() {
        val shanghaiTz = TimeZone.getTimeZone("Asia/Shanghai")
        val zhCn = Locale.forLanguageTag("zh-CN")

        val krPlan = AiShieldPolicy.buildAlignmentPlan(
            country = "South Korea",
            exitTimezone = "Asia/Seoul",
            currentLocale = zhCn,
            currentTimeZone = shanghaiTz
        )
        assertNotNull(krPlan)
        assertEquals("Asia/Seoul", krPlan!!.targetTimeZoneId)
        assertEquals("首尔", krPlan.targetCityLabel)
        assertEquals("GMT+09:00", krPlan.targetUtcOffset)
        assertEquals("Asia/Shanghai", krPlan.currentTimeZoneId)
        assertEquals("GMT+08:00", krPlan.currentUtcOffset)
        assertEquals(1, krPlan.offsetDiffHours)
        assertTrue(krPlan.needsTimeZoneFix)
        assertTrue(krPlan.needsLocaleFix)
        assertTrue(krPlan.recommendedLocaleLabel.contains("ko-KR"))

        val jpPlan = AiShieldPolicy.buildAlignmentPlan(
            country = "Japan",
            exitTimezone = "",
            currentLocale = Locale.US,
            currentTimeZone = shanghaiTz
        )
        assertNotNull(jpPlan)
        assertEquals("Asia/Tokyo", jpPlan!!.targetTimeZoneId)
        assertEquals("东京", jpPlan.targetCityLabel)
        assertEquals("GMT+09:00", jpPlan.targetUtcOffset)
        assertEquals(1, jpPlan.offsetDiffHours)
        assertTrue(jpPlan.needsTimeZoneFix)
        assertFalse(jpPlan.needsLocaleFix)

        val usPlan = AiShieldPolicy.buildAlignmentPlan(
            country = "United States",
            exitTimezone = "America/Los_Angeles",
            currentLocale = zhCn,
            currentTimeZone = shanghaiTz
        )
        assertNotNull(usPlan)
        assertEquals("America/Los_Angeles", usPlan!!.targetTimeZoneId)
        assertEquals("洛杉矶", usPlan.targetCityLabel)
        val laNowOffsetMin = TimeZone.getTimeZone("America/Los_Angeles").getOffset(System.currentTimeMillis()) / 60_000
        val shNowOffsetMin = shanghaiTz.getOffset(System.currentTimeMillis()) / 60_000
        val expectedUsDiffHours = abs(laNowOffsetMin - shNowOffsetMin) / 60
        assertEquals(expectedUsDiffHours, usPlan.offsetDiffHours)
        assertTrue(usPlan.targetUtcOffset.startsWith("GMT-0"))
        assertTrue(usPlan.needsTimeZoneFix)
        assertTrue(usPlan.needsLocaleFix)

        // 同属 GMT+08:00 但本机仍在 Asia/Shanghai 时，新加坡仍需提示修改时区
        val sgFromShanghai = AiShieldPolicy.buildAlignmentPlan(
            country = "SG",
            exitTimezone = "Asia/Singapore",
            currentLocale = Locale.US,
            currentTimeZone = shanghaiTz
        )
        assertNotNull(sgFromShanghai)
        assertEquals("新加坡", sgFromShanghai!!.targetCityLabel)
        assertEquals(0, sgFromShanghai.offsetDiffHours)
        assertTrue(sgFromShanghai.needsTimeZoneFix)
        assertFalse(sgFromShanghai.needsLocaleFix)

        // 本机已完整对齐时不需提示修复
        val alreadyAligned = AiShieldPolicy.buildAlignmentPlan(
            country = "KR",
            exitTimezone = "Asia/Seoul",
            currentLocale = Locale.US,
            currentTimeZone = TimeZone.getTimeZone("Asia/Seoul")
        )
        assertNotNull(alreadyAligned)
        assertFalse(alreadyAligned!!.needsTimeZoneFix)
        assertFalse(alreadyAligned.needsLocaleFix)

        // 中国大陆、香港、澳门及空串直接返回 null
        listOf("", " ", "CN", "China", "中国", "HK", "Hong Kong", "香港", "MO", "Macao", "Macau", "澳门", "澳門")
            .forEach { blocked ->
                assertNull(
                    AiShieldPolicy.buildAlignmentPlan(blocked, "", zhCn, shanghaiTz),
                    "Expected null alignment plan for: $blocked"
                )
            }
    }
}
