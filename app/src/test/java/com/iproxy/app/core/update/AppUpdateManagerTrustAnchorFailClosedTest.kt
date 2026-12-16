package com.iproxy.app.core.update

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AppUpdateManagerTrustAnchorFailClosedTest {

    private val expectedAnchor = "F9824C445C379D297B1F4149D6A9C3BA5069DA24AAF31A114970B54531AA72A2"

    @Test
    fun `signerMatchesTrustAnchor fails closed when expected anchor or signers are missing`() {
        assertFalse(
            AppUpdateManager.signerMatchesTrustAnchor(setOf(expectedAnchor), ""),
            "签名信任锚缺失时必须 fail-closed 拒绝放行"
        )
        assertFalse(
            AppUpdateManager.signerMatchesTrustAnchor(setOf(expectedAnchor), "   "),
            "空白信任锚必须 fail-closed"
        )
        assertFalse(
            AppUpdateManager.signerMatchesTrustAnchor(emptySet(), expectedAnchor),
            "空签名集合必须 fail-closed"
        )
        assertFalse(
            AppUpdateManager.signerMatchesTrustAnchor(setOf("DEAD0000"), expectedAnchor),
            "签名指纹不一致必须拒绝"
        )
        assertTrue(
            AppUpdateManager.signerMatchesTrustAnchor(setOf(expectedAnchor.lowercase()), expectedAnchor),
            "匹配正式发布签名（忽略大小写）应通过"
        )
    }

    @Test
    fun `resolveExpectedSignerSha256 refuses blank build config fail-closed`() {
        assertEquals("", AppUpdateManager.resolveExpectedSignerSha256(sdkInt = 34, configuredExpected = ""))
        assertEquals("", AppUpdateManager.resolveExpectedSignerSha256(sdkInt = 26, configuredExpected = "  "))
        assertEquals(
            expectedAnchor,
            AppUpdateManager.resolveExpectedSignerSha256(sdkInt = 34, configuredExpected = "abcdef".takeIf { false } ?: expectedAnchor.lowercase())
        )
    }
}
