package com.iproxy.app.data.model

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class SubscriptionTest {

    @Test
    fun `剩余流量等于总量减已用`() {
        val sub = Subscription(
            name = "Test",
            url = "https://example.com/sub",
            uploadBytes = 10L * 1024 * 1024 * 1024,
            downloadBytes = 20L * 1024 * 1024 * 1024,
            totalBytes = 100L * 1024 * 1024 * 1024
        )
        assertEquals(30L * 1024 * 1024 * 1024, sub.usedBytes)
        assertEquals(70L * 1024 * 1024 * 1024, sub.remainingBytes)
    }

    @Test
    fun `没给总量时剩余未知`() {
        val sub = Subscription(
            name = "Test",
            url = "https://example.com/sub",
            uploadBytes = 10L,
            downloadBytes = 20L
        )
        assertEquals(30L, sub.usedBytes)
        assertEquals(-1L, sub.remainingBytes)
    }

    @Test
    fun `用超了剩余按零算`() {
        val sub = Subscription(
            name = "Test",
            url = "https://example.com/sub",
            uploadBytes = 60L,
            downloadBytes = 50L,
            totalBytes = 100L
        )
        assertEquals(0L, sub.remainingBytes)
    }
}
