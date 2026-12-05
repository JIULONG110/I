package com.iproxy.app

import android.util.Log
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
        Log.e("CoreCoexistenceTest", "Loading Xray JNI")
        assertTrue(Libv2ray.checkVersionX().isNotBlank())
        Log.e("CoreCoexistenceTest", "Loading sing-box JNI")
        assertTrue(Libbox.version().isNotBlank())
        Log.e("CoreCoexistenceTest", "Rechecking Xray JNI")
        assertTrue(Libv2ray.checkVersionX().isNotBlank())
        Log.e("CoreCoexistenceTest", "Both JNI runtimes loaded")
    }
}
