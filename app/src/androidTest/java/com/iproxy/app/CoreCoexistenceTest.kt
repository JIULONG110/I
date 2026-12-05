package com.iproxy.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import io.nekohasekai.libbox.Libbox
import libv2ray.Libv2ray
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Both Go JNI runtimes must load in one Android app process. */
@RunWith(AndroidJUnit4::class)
class CoreCoexistenceTest {
    @Test
    fun xrayAndSingBoxLoadTogether() {
        assertTrue(Libv2ray.checkVersionX().isNotBlank())
        assertTrue(Libbox.version().isNotBlank())
        assertTrue(Libv2ray.checkVersionX().isNotBlank())
    }
}
