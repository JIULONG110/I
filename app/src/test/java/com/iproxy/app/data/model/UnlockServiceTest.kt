package com.iproxy.app.data.model

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class UnlockServiceTest {

    @Test
    fun `2xx和3xx算能打开`() {
        assertTrue(UnlockService.isAccessible(200))
        assertTrue(UnlockService.isAccessible(204))
        assertTrue(UnlockService.isAccessible(302))
    }

    @Test
    fun `403和451算被挡`() {
        assertFalse(UnlockService.isAccessible(403))
        assertFalse(UnlockService.isAccessible(451))
    }

    @Test
    fun `5xx算未测出`() {
        assertFalse(UnlockService.isAccessible(500))
        assertFalse(UnlockService.isAccessible(503))
    }

    @Test
    fun `Claude回200但页面写着仅限部分地区也算被挡`() {
        val body = "<html><body>Claude is only available in certain regions right now.</body></html>"
        assertFalse(UnlockService.isAccessible(UnlockService.CLAUDE, 200, body))
        // 同一个页面，GPT 没有这条被挡词，不受影响。
        assertTrue(UnlockService.isAccessible(UnlockService.GPT, 200, body))
    }

    @Test
    fun `撞上Cloudflare人机验证算未测出`() {
        val body = "<html><head><title>Just a moment...</title></head></html>"
        assertFalse(UnlockService.isAccessible(UnlockService.CLAUDE, 403, body))
        assertFalse(UnlockService.isAccessible(UnlockService.GPT, 200, body))
    }

    @Test
    fun `正常首页回200算能打开`() {
        val body = "<html><head><title>Claude</title></head><body>Log in to Claude</body></html>"
        assertTrue(UnlockService.isAccessible(UnlockService.CLAUDE, 200, body))
    }

    @Test
    fun `四个服务都有测的地址`() {
        assertTrue(UnlockService.entries.size == 4)
        UnlockService.entries.forEach { service ->
            assertTrue(service.url.startsWith("https://"))
            assertTrue(service.label.isNotBlank())
        }
    }
}
