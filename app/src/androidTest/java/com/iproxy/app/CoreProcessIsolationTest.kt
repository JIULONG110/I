package com.iproxy.app

import android.content.ComponentName
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.iproxy.app.ui.CoreSwitchRestartActivity
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** 切换内核时由独立进程重启主进程，不在同一进程加载两个 Go 运行时。 */
@RunWith(AndroidJUnit4::class)
class CoreProcessIsolationTest {
    @Test
    fun coreSwitchRestartRunsInSeparateProcess() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val component = ComponentName(context, CoreSwitchRestartActivity::class.java)
        val info = context.packageManager.getActivityInfo(component, 0)
        assertEquals("${context.packageName}:core_switch", info.processName)
    }
}
