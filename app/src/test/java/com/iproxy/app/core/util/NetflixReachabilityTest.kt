package com.iproxy.app.core.util

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class NetflixReachabilityTest {
    @Test
    fun `website response does not claim playback access`() {
        for (status in listOf(200, 302, 403, 503)) {
            val summary = NetflixReachability(status, 250, "node").summary
            assertTrue(summary.contains("影片"))
            assertTrue(summary.contains("未验证") || summary.contains("仍需实际验证") || summary.contains("检查节点"))
        }
    }
}
