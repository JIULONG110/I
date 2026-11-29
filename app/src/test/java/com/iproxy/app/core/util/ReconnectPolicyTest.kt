package com.iproxy.app.core.util

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ReconnectPolicyTest {

    @Test
    fun `backoff grows then caps at 30s`() {
        assertEquals(2_000L, ReconnectPolicy.nextDelayMs(1))
        assertEquals(4_000L, ReconnectPolicy.nextDelayMs(2))
        assertEquals(8_000L, ReconnectPolicy.nextDelayMs(3))
        assertEquals(15_000L, ReconnectPolicy.nextDelayMs(4))
        assertEquals(30_000L, ReconnectPolicy.nextDelayMs(5))
        assertEquals(30_000L, ReconnectPolicy.nextDelayMs(99))
    }
}
