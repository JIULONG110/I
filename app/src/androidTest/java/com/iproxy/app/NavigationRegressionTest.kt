package com.iproxy.app

import android.Manifest
import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.Settings
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.iproxy.app.ui.MainActivity
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.junit.runners.model.Statement

@RunWith(AndroidJUnit4::class)
class NavigationRegressionTest {

    private val composeRule = createAndroidComposeRule<MainActivity>()

    private val grantPermissionsAndPauseContinuousAnimRule = TestRule { base, _ ->
        object : Statement() {
            override fun evaluate() {
                val instrumentation = InstrumentationRegistry.getInstrumentation()
                val uiAutomation = instrumentation.uiAutomation
                val resolver = instrumentation.targetContext.contentResolver
                val previousAnimScale = runCatching {
                    Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
                }.getOrDefault(1f)

                fun runShellSync(cmd: String) {
                    runCatching {
                        val pfd = uiAutomation.executeShellCommand(cmd)
                        ParcelFileDescriptor.AutoCloseInputStream(pfd).use { it.readBytes() }
                    }
                }

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    runCatching {
                        uiAutomation.grantRuntimePermission(
                            instrumentation.targetContext.packageName,
                            Manifest.permission.POST_NOTIFICATIONS
                        )
                    }
                }
                if (previousAnimScale > 0f) {
                    runShellSync("settings put global animator_duration_scale 0")
                }
                try {
                    base.evaluate()
                } finally {
                    if (previousAnimScale > 0f) {
                        runShellSync("settings put global animator_duration_scale $previousAnimScale")
                    }
                }
            }
        }
    }

    @get:Rule
    val ruleChain: RuleChain = RuleChain
        .outerRule(grantPermissionsAndPauseContinuousAnimRule)
        .around(composeRule)

    private fun dismissOptionalUpdateDialog() {
        val later = composeRule.onAllNodesWithText("暂不更新").fetchSemanticsNodes()
        if (later.isNotEmpty()) {
            composeRule.onNode(hasText("暂不更新") and hasClickAction()).performClick()
            composeRule.waitForIdle()
        }
    }

    private fun swipePager(forward: Boolean) {
        composeRule.onNodeWithTag("main_pager").performTouchInput {
            if (forward) swipeLeft() else swipeRight()
        }
        composeRule.waitForIdle()
    }

    @Test
    fun openAllFourTabs_switchRepeatedly_andClickCommonControls_doesNotCrash() {
        composeRule.waitUntil(timeoutMillis = 20_000L) {
            composeRule.onAllNodes(hasContentDescription("地球仪电源开关，点击切换连接"))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        dismissOptionalUpdateDialog()

        // 1. 首页只剩地球仪这一个连接开关
        composeRule.onNodeWithContentDescription("地球仪电源开关，点击切换连接").performClick()
        composeRule.waitForIdle()

        // 2. 左滑到节点页：打开与操作筛选 / 添加菜单与弹窗
        swipePager(forward = true)
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithText("NODE LIST").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNode(hasText("SPEEDTEST") and hasClickAction()).performClick()
        composeRule.waitForIdle()
        composeRule.onNode(hasText("+") and hasClickAction()).performClick()
        composeRule.waitForIdle()
        Espresso.pressBack()

        swipePager(forward = true)
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithText("ROUTING").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNode(hasText("全局代理") and hasClickAction()).performClick()
        composeRule.waitForIdle()
        composeRule.onNode(hasText("直连") and hasClickAction()).performClick()
        composeRule.waitForIdle()
        composeRule.onNode(hasText("绕过大陆") and hasClickAction()).performClick()
        composeRule.waitForIdle()
        composeRule.onNode(hasText("拦截常见广告域名", substring = true)).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNode(hasText("保存自定义规则") and hasClickAction()).performScrollTo().performClick()
        composeRule.waitForIdle()

        swipePager(forward = true)
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithText("SETTINGS").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNode(hasText("FakeDNS 加速", substring = true)).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNode(hasText("保存并应用参数") and hasClickAction()).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNode(hasText("检查软件更新", substring = true)).performScrollTo()
        composeRule.waitForIdle()
        composeRule.onNode(hasContentDescription("实体试管 Logo")).assertDoesNotExist()

        // 5. 反复左右滑三个来回，确认分页不会把进程打崩，最后回到连接页
        repeat(3) {
            swipePager(forward = false)
            swipePager(forward = false)
            swipePager(forward = false)
            swipePager(forward = true)
            swipePager(forward = true)
            swipePager(forward = true)
        }
        swipePager(forward = false)
        swipePager(forward = false)
        swipePager(forward = false)
        composeRule.onNodeWithContentDescription("地球仪电源开关，点击切换连接").assertIsDisplayed()
    }
}
