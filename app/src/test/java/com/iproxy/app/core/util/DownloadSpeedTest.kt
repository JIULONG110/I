package com.iproxy.app.core.util

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class DownloadSpeedTest {

    @Test
    fun `10MB in 2s is 5 MB per s`() {
        assertEquals(5.0, computeSpeedMBps(10L * 1024 * 1024, 2000L), 1e-9)
    }

    @Test
    fun `zero bytes or zero time is zero`() {
        assertEquals(0.0, computeSpeedMBps(0L, 1000L), 0.0)
        assertEquals(0.0, computeSpeedMBps(1024L, 0L), 0.0)
    }

    @Test
    fun `format at or above 1MB uses MB per s with one decimal`() {
        assertEquals("8.5 MB/s", formatDownloadSpeed(8.5))
        assertEquals("12.0 MB/s", formatDownloadSpeed(12.0))
        assertEquals("1.0 MB/s", formatDownloadSpeed(1.0))
    }

    @Test
    fun `format below 1MB uses KB per s`() {
        assertEquals("512 KB/s", formatDownloadSpeed(0.5))
        assertEquals("0 KB/s", formatDownloadSpeed(0.0))
    }
}
