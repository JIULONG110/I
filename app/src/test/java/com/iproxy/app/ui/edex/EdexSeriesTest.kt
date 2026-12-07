package com.iproxy.app.ui.edex

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class EdexSeriesTest {

    @Test
    fun `empty history is a flat zero across the whole window`() {
        val series = EdexSeries()
        val points = series.points(nowMs = 10_000L, windowMs = 5_000L, stepMs = 1_000L)
        assertTrue(points.size >= 5)
        assertTrue(points.all { it.second == 0f })
        assertTrue(points.first().first <= 5_000L)
        assertTrue(points.last().first <= 10_000L)
    }

    @Test
    fun `a real sample is extended flat instead of a random wave`() {
        val series = EdexSeries()
        series.append(10_000L, 4f)
        val points = series.points(nowMs = 10_000L, windowMs = 4_000L, stepMs = 1_000L)
        assertTrue(points.all { it.second == 4f })
        assertEquals(4f, points.last().second)
    }
}

class ProcStatParserTest {

    @Test
    fun `usage comes from the delta and ignores the aggregate cpu line`() {
        val previous = ProcStatParser.parse(
            """
            cpu  100 0 100 800 0 0 0 0
            cpu0 40 0 10 50 0 0 0 0
            cpu1 10 0 10 80 0 0 0 0
            procs_running 3
            """.trimIndent()
        )
        val next = ProcStatParser.parse(
            """
            cpu  200 0 200 1400 0 0 0 0
            cpu0 80 0 20 100 0 0 0 0
            cpu1 20 0 20 160 0 0 0 0
            """.trimIndent()
        )
        val usage = ProcStatParser.percents(previous, next)
        assertEquals(2, usage?.size)
        // cpu0: total delta 100, idle delta 50 -> 50%
        assertEquals(50f, usage!![0])
        // cpu1: total delta 100, idle delta 80 -> 20%
        assertEquals(20f, usage[1])
    }

    @Test
    fun `mismatched snapshots are unreadable`() {
        val one = ProcStatParser.parse("cpu0 1 0 1 1 0 0 0 0")
        val two = ProcStatParser.parse("cpu0 1 0 1 1 0 0 0 0\ncpu1 1 0 1 1 0 0 0 0")
        assertNull(ProcStatParser.percents(one, two))
    }

    @Test
    fun `temperature parser rejects nonsense and keeps cpu zones`() {
        assertNull(DeviceTelemetry.parseTemp("nope"))
        assertNull(DeviceTelemetry.parseTemp("-40000"))
        assertEquals(40f, DeviceTelemetry.parseTemp("40000"))
        assertEquals(36.5f, DeviceTelemetry.parseTemp("36.5"))
        assertTrue(DeviceTelemetry.isCpuZone("cpu-0-0-usr"))
        assertTrue(!DeviceTelemetry.isCpuZone("battery"))
    }
}
