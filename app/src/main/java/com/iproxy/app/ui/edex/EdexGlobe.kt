package com.iproxy.app.ui.edex

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color as AndroidColor
import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.delay
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.isActive
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

private val GlobeTint = Color(0xFFAACFD1)

/**
 * UI 测试里不拉起 WebGL。真机与模拟器侧载仍走 encom-globe。
 */
internal fun shouldSkipEdexWebView(): Boolean {
    return runCatching {
        val clazz = Class.forName("androidx.test.platform.app.InstrumentationRegistry")
        clazz.getMethod("getInstrumentation").invoke(null) != null
    }.getOrDefault(false)
}

@Composable
internal fun EdexGlobe(
    spinning: Boolean,
    onStarted: () -> Unit,
    modifier: Modifier = Modifier
) {
    val skipWeb = remember { shouldSkipEdexWebView() }
    var announced by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    fun announce() {
        if (announced) return
        announced = true
        onStarted()
    }
    if (skipWeb || failed) {
        LaunchedEffect(Unit) { announce() }
        EdexGlobeFallback(spinning = spinning, modifier = modifier)
    } else {
        EdexGlobeWeb(
            spinning = spinning,
            onFailed = { failed = true },
            onReady = { announce() },
            modifier = modifier
        )
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun EdexGlobeWeb(
    spinning: Boolean,
    onFailed: () -> Unit,
    onReady: () -> Unit,
    modifier: Modifier = Modifier
) {
    var ready by remember { mutableStateOf(false) }
    var posted by remember { mutableStateOf<Boolean?>(null) }
    val bridge = remember {
        EdexGlobeBridge(
            onReady = {
                ready = true
                onReady()
            },
            onError = { onFailed() }
        )
    }
    LaunchedEffect(ready) {
        if (ready) return@LaunchedEffect
        delay(8_000)
        if (!ready) onFailed()
    }
    AndroidView(
        modifier = modifier,
        factory = { context -> createGlobeWebView(context, bridge) },
        update = { web ->
            if (ready && posted != spinning) {
                posted = spinning
                web.evaluateJavascript("window.setSpinning($spinning)", null)
            }
        },
        onRelease = { web ->
            web.removeJavascriptInterface("Android")
            web.stopLoading()
            web.destroy()
        }
    )
}

@SuppressLint("SetJavaScriptEnabled")
private fun createGlobeWebView(context: Context, bridge: EdexGlobeBridge): WebView {
    return WebView(context).apply {
        setBackgroundColor(AndroidColor.TRANSPARENT)
        isHorizontalScrollBarEnabled = false
        isVerticalScrollBarEnabled = false
        isNestedScrollingEnabled = false
        setOnLongClickListener { true }
        isHapticFeedbackEnabled = false
        isClickable = false
        isFocusable = false
        isFocusableInTouchMode = false
        settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = false
            allowFileAccess = true
            allowContentAccess = false
            cacheMode = WebSettings.LOAD_NO_CACHE
            mediaPlaybackRequiresUserGesture = true
            setSupportZoom(false)
            builtInZoomControls = false
            displayZoomControls = false
        }
        addJavascriptInterface(bridge, "Android")
        webViewClient = WebViewClient()
        loadUrl("file:///android_asset/edex/globe.html")
    }
}

class EdexGlobeBridge(
    private val onReady: () -> Unit,
    private val onError: (String) -> Unit
) {
    private val main = Handler(Looper.getMainLooper())

    @JavascriptInterface
    fun onReady() {
        main.post { onReady.invoke() }
    }

    @JavascriptInterface
    fun onError(message: String?) {
        main.post { onError.invoke(message ?: "globe") }
    }
}

/**
 * WebGL 不可用时的点阵球体。转速同样按时间计算：360° / 45s = 8°/s。
 */
@Composable
private fun EdexGlobeFallback(
    spinning: Boolean,
    modifier: Modifier = Modifier
) {
    val points = remember { fibonacciSphere(780) }
    var angle by remember { mutableStateOf(0.6f) }
    LaunchedEffect(spinning) {
        if (!spinning) return@LaunchedEffect
        var last = 0L
        while (isActive) {
            val now = withFrameNanos { it }
            if (last != 0L) {
                val dt = (now - last) / 1_000_000_000f
                angle += dt * (8f * PI.toFloat() / 180f)
            }
            last = now
        }
    }
    Canvas(modifier) {
        val radius = size.minDimension * 0.42f
        val center = Offset(size.width / 2f, size.height / 2f)
        val alpha = if (spinning) 1f else 0.32f
        drawCircle(
            color = GlobeTint.copy(alpha = 0.16f * alpha),
            radius = radius * 1.04f,
            center = center,
            style = Stroke(width = 1.2f)
        )
        val cosA = cos(angle)
        val sinA = sin(angle)
        points.forEach { (x0, y, z0) ->
            val x = x0 * cosA + z0 * sinA
            val z = -x0 * sinA + z0 * cosA
            if (z < -0.05f) return@forEach
            val px = center.x + x * radius
            val py = center.y - y * radius
            val depth = ((z + 1f) / 2f).coerceIn(0f, 1f)
            drawCircle(
                color = GlobeTint.copy(alpha = (0.25f + 0.75f * depth) * alpha),
                radius = 1.1f + depth * 1.3f,
                center = Offset(px, py)
            )
        }
    }
}

private fun fibonacciSphere(count: Int): List<Triple<Float, Float, Float>> {
    val golden = PI * (3.0 - sqrt(5.0))
    return List(count) { i ->
        val y = 1.0 - (i / (count - 1.0)) * 2.0
        val ring = sqrt(1.0 - y * y)
        val theta = golden * i
        Triple(
            (cos(theta) * ring).toFloat(),
            y.toFloat(),
            (sin(theta) * ring).toFloat()
        )
    }
}
