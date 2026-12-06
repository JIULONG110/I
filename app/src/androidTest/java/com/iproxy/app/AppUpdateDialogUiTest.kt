package com.iproxy.app

import android.os.ParcelFileDescriptor
import android.provider.Settings
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.iproxy.app.core.update.AppUpdateInfo
import com.iproxy.app.core.update.ReleaseAsset
import com.iproxy.app.ui.components.AppUpdateDialog
import com.iproxy.app.ui.theme.IProxyTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.junit.runners.model.Statement

@RunWith(AndroidJUnit4::class)
class AppUpdateDialogUiTest {

    private val composeRule = createComposeRule()

    private val pauseAnimationsRule = TestRule { base, _ ->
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
        .outerRule(pauseAnimationsRule)
        .around(composeRule)

    @Test
    fun appUpdateDialog_doesNotRenderHeaderCornerTubeLogo() {
        composeRule.setContent {
            IProxyTheme {
                AppUpdateDialog(
                    updateInfo = AppUpdateInfo(
                        tagName = "v1.0.62",
                        versionName = "1.0.62",
                        title = "发现新版本 v1.0.62",
                        releaseNotes = "移除更新弹窗右上角小图标",
                        releasePageUrl = "https://github.com/JIULONG110/I/releases/tag/v1.0.62",
                        apkAsset = ReleaseAsset(
                            name = "app-arm64-v8a-release.apk",
                            downloadUrl = "https://example.com/app-arm64-v8a-release.apk",
                            sizeBytes = 12_345_678L
                        )
                    ),
                    isDownloading = false,
                    downloadProgress = null,
                    downloadError = null,
                    hasPendingInstallApk = false,
                    signatureMismatch = null,
                    onDownloadAndInstall = {},
                    onRetryInstall = {},
                    onExportBackup = {},
                    onSaveApkAndUninstall = {},
                    onRetryCheck = {},
                    onDismiss = {}
                )
            }
        }

        composeRule.waitUntil(timeoutMillis = 10_000L) {
            composeRule.onAllNodesWithText("立即下载更新").fetchSemanticsNodes().isNotEmpty()
        }

        composeRule.onAllNodesWithText("发现新版本 v1.0.62").fetchSemanticsNodes().let { nodes ->
            assertTrue("Expected update dialog title to be present", nodes.isNotEmpty())
        }
        composeRule.onNodeWithText("立即下载更新").assertIsDisplayed()
        composeRule.onNodeWithText("暂不更新").assertIsDisplayed()
        composeRule.onNode(hasContentDescription("实体试管 Logo")).assertDoesNotExist()
    }
}
