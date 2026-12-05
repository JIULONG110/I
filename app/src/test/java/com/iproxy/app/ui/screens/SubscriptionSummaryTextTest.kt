package com.iproxy.app.ui.screens

import com.iproxy.app.data.model.Subscription
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class SubscriptionSummaryTextTest {

    private val gb = 1024L * 1024L * 1024L

    private fun dateStr(epochSec: Long): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(Date(epochSec * 1000L))

    @Test
    fun `有到期与剩余流量时显示两者`() {
        val expire = 1766323200L // 2025-12-21 12:00 UTC
        val sub = Subscription(
            name = "开心", url = "https://example.com/sub",
            totalBytes = 10 * gb, uploadBytes = 3 * gb, downloadBytes = 2 * gb,
            expireTimestampSec = expire
        )
        assertEquals("到期 ${dateStr(expire)} · 剩余 5.00 GB", subscriptionSummaryText(listOf(sub), false))
    }

    @Test
    fun `只有剩余流量时只显示剩余`() {
        val sub = Subscription(
            name = "开心", url = "https://example.com/sub",
            totalBytes = 10 * gb, uploadBytes = 3 * gb, downloadBytes = 2 * gb,
            expireTimestampSec = -1L
        )
        assertEquals("剩余 5.00 GB", subscriptionSummaryText(listOf(sub), false))
    }

    @Test
    fun `只有到期时间时只显示到期`() {
        val expire = 1766323200L
        val sub = Subscription(
            name = "开心", url = "https://example.com/sub",
            expireTimestampSec = expire
        )
        assertEquals("到期 ${dateStr(expire)}", subscriptionSummaryText(listOf(sub), false))
    }

    @Test
    fun `没有任何已知信息时返回 null`() {
        val sub = Subscription(name = "开心", url = "https://example.com/sub")
        assertNull(subscriptionSummaryText(listOf(sub), false))
        assertNull(subscriptionSummaryText(emptyList(), false))
    }

    @Test
    fun `多个订阅时带名字并用竖线分隔`() {
        val expire = 1766323200L
        val a = Subscription(
            name = "开心", url = "https://example.com/a",
            totalBytes = 10 * gb, uploadBytes = 3 * gb, downloadBytes = 2 * gb,
            expireTimestampSec = expire
        )
        val b = Subscription(
            name = "备用", url = "https://example.com/b",
            totalBytes = 2 * gb, uploadBytes = gb, downloadBytes = 0L,
            expireTimestampSec = -1L
        )
        assertEquals(
            "开心：到期 ${dateStr(expire)} · 剩余 5.00 GB | 备用：剩余 1.00 GB",
            subscriptionSummaryText(listOf(a, b), true)
        )
    }

    @Test
    fun `剩余流量占比等于剩余除以总量`() {
        val sub = Subscription(
            name = "开心", url = "https://example.com/sub",
            totalBytes = 10 * gb, uploadBytes = 3 * gb, downloadBytes = 2 * gb
        )
        assertEquals(0.5f, subscriptionFillFraction(listOf(sub))!!, 0.001f)
    }

    @Test
    fun `流量用完时占比为 0`() {
        val sub = Subscription(
            name = "开心", url = "https://example.com/sub",
            totalBytes = 1000, uploadBytes = 600, downloadBytes = 400
        )
        assertEquals(0f, subscriptionFillFraction(listOf(sub))!!, 0.001f)
    }

    @Test
    fun `无流量数据时占比为 null`() {
        val sub = Subscription(name = "开心", url = "https://example.com/sub")
        assertNull(subscriptionFillFraction(listOf(sub)))
        assertNull(subscriptionFillFraction(emptyList()))
    }
}
