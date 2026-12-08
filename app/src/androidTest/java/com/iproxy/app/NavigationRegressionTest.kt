package com.iproxy.app

import android.Manifest
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.Settings
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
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

    private fun clickNavTab(label: String) {
        composeRule.onNode(hasText(label) and hasClickAction()).performClick()
        composeRule.waitForIdle()
    }

    @Test
    fun openAllFourTabs_switchRepeatedly_andClickCommonControls_doesNotCrash() {
        composeRule.waitUntil(timeoutMillis = 20_000L) {
            composeRule.onAllNodes(hasContentDescription("玻璃试管主体，点击切换连接"))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        dismissOptionalUpdateDialog()

        // 1. 首页普通点击：点击主试管、分流按钮、当前节点弹窗
        composeRule.onNodeWithContentDescription("玻璃试管主体，点击切换连接").performClick()
        composeRule.waitForIdle()

        composeRule.onNode(hasText("全局代理") and hasClickAction()).performClick()
        composeRule.waitForIdle()
        composeRule.onNode(hasText("直连") and hasClickAction()).performClick()
        composeRule.waitForIdle()
        composeRule.onNode(hasText("绕过大陆") and hasClickAction()).performClick()
        composeRule.waitForIdle()

        composeRule.onNode(hasText("暂无节点", substring = true)).performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithText("选择节点").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()
        SystemClock.sleep(200L)
        Espresso.pressBack()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithText("选择节点").fetchSemanticsNodes().isEmpty()
        }

        // 2. 节点页：打开与操作筛选 / 添加菜单与弹窗
        clickNavTab("节点")
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithText("手动导入").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNode(hasText("手动导入") and hasClickAction()).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("添加节点或订阅").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithText("从剪贴板导入分享链接").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()
        SystemClock.sleep(250L)
        Espresso.pressBack()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithText("从剪贴板导入分享链接").fetchSemanticsNodes().isEmpty()
        }

        // 3. 分流页：切换分流规则 / 运行日志、广告开关与自定义规则保存
        clickNavTab("分流")
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithText("智能分流").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNode(hasText("运行日志", substring = true) and hasClickAction()).performClick()
        composeRule.waitForIdle()
        composeRule.onNode(hasText("分流规则") and hasClickAction()).performClick()
        composeRule.waitForIdle()
        composeRule.onNode(hasText("拦截常见广告域名", substring = true)).performClick()
        composeRule.waitForIdle()
        composeRule.onNode(hasText("拦截常见广告域名", substring = true)).performClick()
        composeRule.waitForIdle()
        // 先滚动到更下方的输入框或底部，使「保存自定义规则」按钮高出悬浮底栏
        composeRule.onNode(hasText("保存自定义规则") and hasClickAction()).performScrollTo()
        composeRule.waitForIdle()

        // 4. 设置页：验证开关、网络参数保存（含端口校验）、备份弹窗及关于页
        clickNavTab("设置")
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithText("暗黑界面 · 核心参数与备份").fetchSemanticsNodes().isNotEmpty()
        }
        // 先滚动到下方开关，使「FakeDNS 加速」高出悬浮底栏，避免点击落入底部导航栏
        composeRule.onNode(hasText("TLS Fragment 分片防阻断", substring = true)).performScrollTo()
        composeRule.waitForIdle()
        composeRule.onNode(hasText("FakeDNS 加速", substring = true)).performClick()
        composeRule.waitForIdle()
        composeRule.onNode(hasText("FakeDNS 加速", substring = true)).performClick()
        composeRule.waitForIdle()

        // 滚动到系统 VPN 锁网按钮上方，使「开启 AI 防封护盾」开关避开悬浮底栏后验活切回关闭态
        composeRule.onNode(hasText("打开系统 VPN 锁网设置", substring = true)).performScrollTo()
        composeRule.waitForIdle()
        composeRule.onNode(hasText("开启 AI 防封护盾", substring = true)).performClick()
        composeRule.waitForIdle()
        composeRule.onNode(hasText("开启 AI 防封护盾", substring = true)).performClick()
        composeRule.waitForIdle()

        // 先滚动到「核心引擎」行，使上方的「保存网络参数」按钮位于 ~200dp 高度以上，彻底避开底部悬浮导航栏
        composeRule.onNode(hasText("核心引擎:", substring = true)).performScrollTo()
        composeRule.waitForIdle()
        composeRule.onNode(hasText("保存网络参数") and hasClickAction()).performClick()
        composeRule.waitForIdle()

        // 再滚动到底部关于卡片，使上方的备份操作行位于悬浮底栏和 Snackbar 之上
        // 不依赖「检查软件更新」文案，避免后台检查更新处于「正在检查版本更新...」状态时匹配失败
        composeRule.onNode(hasText("快捷开关栏编辑按钮", substring = true)).performScrollTo()
        composeRule.waitForIdle()

        composeRule.onNode(hasText("导出全部节点与配置备份")).performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNode(hasText("从备份 JSON 恢复配置")).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNode(hasText("取消") and hasClickAction()).performClick()
        composeRule.waitForIdle()

        composeRule.onNode(hasText("关于软件 I")).performScrollTo()
        composeRule.waitForIdle()
        composeRule.onNode(hasContentDescription("实体试管 Logo")).assertDoesNotExist()

        // 5. 反复切换四个 Tab 3 轮，回归状态保持与重组稳定性
        repeat(3) {
            clickNavTab("连接")
            clickNavTab("节点")
            clickNavTab("分流")
            clickNavTab("设置")
        }
        clickNavTab("连接")
    }
}
