package com.iproxy.app.ui.components

import android.content.Context
import android.os.Build
import android.provider.Settings
import androidx.compose.runtime.Composable
import com.iproxy.app.ui.edex.EdexBootScreen

/**
 * 判断当前是否应跳过硬件/软件视频解码、无缝回退为轻量化 Compose 粒子与品牌落地：
 * 用于 UI 测试环境、无头模拟器（避免 SwiftShader 解码器假死崩溃）以及关闭系统动画的省电/无障碍模式。
 */
internal fun shouldBypassHardwareVideoPlayer(context: Context): Boolean {
    val isInstrumentation = runCatching {
        val clazz = Class.forName("androidx.test.platform.app.InstrumentationRegistry")
        clazz.getMethod("getInstrumentation").invoke(null) != null
    }.getOrDefault(false)
    if (isInstrumentation) return true

    val isEmulator = Build.HARDWARE.contains("ranchu", ignoreCase = true) ||
        Build.HARDWARE.contains("goldfish", ignoreCase = true) ||
        Build.FINGERPRINT.startsWith("generic", ignoreCase = true) ||
        Build.FINGERPRINT.startsWith("unknown", ignoreCase = true) ||
        Build.PRODUCT.contains("sdk_gphone", ignoreCase = true) ||
        Build.MODEL.contains("Emulator", ignoreCase = true) ||
        Build.MODEL.contains("Android SDK built for", ignoreCase = true)
    if (isEmulator) return true

    return runCatching {
        Settings.Global.getFloat(
            context.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            1f
        ) == 0f
    }.getOrDefault(false)
}

/**
 * Cold start plays the silent boot log once per process.
 * A warm start (the process is still alive) does not replay it.
 */
internal object ColdOpenSplashGate {
    @Volatile
    var finished: Boolean = false
}

@Composable
internal fun ColdOpenSplash(onFinished: () -> Unit) {
    EdexBootScreen(onFinished = onFinished)
}
