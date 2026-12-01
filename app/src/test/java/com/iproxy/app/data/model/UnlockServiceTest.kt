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
    fun `四个服务都有测的地址`() {
        assertTrue(UnlockService.entries.size == 4)
        UnlockService.entries.forEach { service ->
            assertTrue(service.url.startsWith("https://"))
            assertTrue(service.label.isNotBlank())
        }
    }
}
