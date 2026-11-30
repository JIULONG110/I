package com.iproxy.app.core.util

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class IpPurityTest {

    @Test
    fun `hosting为真就是机房IP`() {
        val result = IpPurity.decide(hosting = true, proxy = false)
        assertEquals(IpPurity.DATACENTER, result.purity)
        assertEquals("机房 IP（托管/数据中心），部分服务可能限制访问", result.reason)
    }

    @Test
    fun `hosting为假且不是代理就是住宅IP`() {
        val result = IpPurity.decide(hosting = false, proxy = false)
        assertEquals(IpPurity.RESIDENTIAL, result.purity)
        assertEquals("住宅 IP（住宅/商业宽带），纯净度较高", result.reason)
    }

    @Test
    fun `住宅IP但被标记为代理时注明`() {
        val result = IpPurity.decide(hosting = false, proxy = true)
        assertEquals(IpPurity.RESIDENTIAL, result.purity)
        assertEquals("住宅 IP，但该 IP 被标记为已知代理", result.reason)
    }

    @Test
    fun `hosting拿不到就是未测出_不许猜类型`() {
        val result = IpPurity.decide(hosting = null, proxy = false)
        assertEquals(IpPurity.UNKNOWN, result.purity)
        assertEquals("未测出 IP 属性", result.reason)
    }
}
