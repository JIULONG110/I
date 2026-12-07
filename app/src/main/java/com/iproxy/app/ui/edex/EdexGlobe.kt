package com.iproxy.app.ui.edex

import android.content.Context
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import com.iproxy.app.ui.components.rememberReduceMotionState
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlinx.coroutines.isActive

private val GlobeTint = Color(0xFFAACFD1)

/**
 * eDEX locationGlobe: introLinesDuration 2000, and scan.wav inside the
 * Globe.init callback, which encom fires 500ms after init.
 */
private const val INTRO_MS = 2000f
private const val SCAN_AT_MS = 500f
private const val VIEW_ANGLE = 0.630
private const val DEGREES_PER_SECOND = 8.0

private object GlobeIntroGate {
    var started = false
}

internal fun shouldSkipEdexWebView(): Boolean {
    return runCatching {
        val clazz = Class.forName("androidx.test.platform.app.InstrumentationRegistry")
        clazz.getMethod("getInstrumentation").invoke(null) != null
    }.getOrDefault(false)
}

/**
 * Native globe. The WebView/WebGL path drew nothing on a real phone
 * (file-URL scripts and a transparent WebGL layer), leaving the WORLD VIEW hole empty.
 * Tile centers come from the same grid.json encom uses, so the land pattern is the eDEX globe.
 */
@Composable
internal fun EdexGlobe(
    spinning: Boolean,
    onScan: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val tiles = remember { loadTileCenters(context) }
    val reduceMotion = rememberReduceMotionState()
    val skipMotion = reduceMotion || shouldSkipEdexWebView()
    val firstStart = remember {
        if (GlobeIntroGate.started) false else {
            GlobeIntroGate.started = true
            true
        }
    }
    val spinningNow by rememberUpdatedState(spinning)
    var angle by remember { mutableStateOf(0.4) }
    var intro by remember { mutableStateOf(if (firstStart && !skipMotion) 0f else 1f) }
    var dim by remember { mutableStateOf(1f) }
    var scanPlayed by remember { mutableStateOf(!firstStart || skipMotion) }

    LaunchedEffect(skipMotion) {
        if (skipMotion) {
            intro = 1f
            dim = if (spinningNow) 1f else 0.32f
            return@LaunchedEffect
        }
        var last = 0L
        var elapsedMs = if (firstStart) 0f else INTRO_MS
        var frozen = angle
        while (isActive) {
            val now = withFrameNanos { it }
            val dtMs = if (last == 0L) 0f else (now - last) / 1_000_000f
            last = now
            elapsedMs += dtMs
            intro = (elapsedMs / INTRO_MS).coerceIn(0f, 1f)
            if (!scanPlayed && elapsedMs >= SCAN_AT_MS) {
                scanPlayed = true
                onScan()
            }
            val live = intro < 1f || spinningNow
            if (live) {
                angle += (dtMs / 1000.0) * (DEGREES_PER_SECOND * PI / 180.0)
                frozen = angle
            } else {
                angle = frozen
            }
            dim = if (intro < 1f || spinningNow) 1f else 0.32f
        }
    }

    Canvas(modifier) {
        if (size.minDimension < 2f) return@Canvas
        val radius = size.minDimension * 0.46f
        val center = Offset(size.width / 2f, size.height / 2f)
        val altitude = 1.85f + (1f - 1.85f) * smooth(intro)
        val cosA = cos(angle)
        val sinA = sin(angle)
        val cosV = cos(VIEW_ANGLE)
        val sinV = sin(VIEW_ANGLE)
        if (intro < 1f) {
            drawIntroLines(center, radius, altitude, intro, cosA, sinA, cosV, sinV, dim)
        }
        var i = 0
        while (i < tiles.size) {
            val lat = tiles[i].toDouble() * PI / 180.0
            val lon = tiles[i + 1].toDouble() * PI / 180.0
            val cosLat = cos(lat)
            val x0 = cosLat * cos(lon)
            val y0 = sin(lat)
            val z0 = cosLat * sin(lon)
            val x1 = x0 * cosA + z0 * sinA
            val z1 = -x0 * sinA + z0 * cosA
            val y2 = y0 * cosV - z1 * sinV
            val z2 = y0 * sinV + z1 * cosV
            if (z2 > -0.05) {
                val depth = ((z2 + 1.0) / 2.0).coerceIn(0.0, 1.0)
                val shade = (0.35 + 0.65 * depth).toFloat()
                val px = center.x + (x1 * radius * altitude).toFloat()
                val py = center.y - (y2 * radius * altitude).toFloat()
                drawCircle(
                    color = GlobeTint.copy(alpha = shade * dim * (0.35f + 0.65f * intro.coerceAtLeast(0.15f))),
                    radius = (size.minDimension * (0.0032f + 0.0048f * depth.toFloat())),
                    center = Offset(px, py)
                )
            }
            i += 2
        }
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawIntroLines(
    center: Offset,
    radius: Float,
    altitude: Float,
    intro: Float,
    cosA: Double,
    sinA: Double,
    cosV: Double,
    sinV: Double
    ,
    dim: Float
) {
    val fade = (1f - ((intro - 0.8f) / 0.2f).coerceIn(0f, 1f)) * dim
    if (fade <= 0.02f) return
    val stroke = Stroke(width = 1.2f, cap = StrokeCap.Round)
    for (meridian in 0 until 10) {
        val lon = meridian * PI / 10.0
        var prev: Offset? = null
        var step = -8
        while (step <= 8) {
            val lat = step * PI / 18.0
            val cosLat = cos(lat)
            val x0 = cosLat * cos(lon)
            val y0 = sin(lat)
            val z0 = cosLat * sin(lon)
            val x1 = x0 * cosA + z0 * sinA
            val z1 = -x0 * sinA + z0 * cosA
            val y2 = y0 * cosV - z1 * sinV
            val z2 = y0 * sinV + z1 * cosV
            val point = if (z2 > 0) {
                Offset(
                    center.x + (x1 * radius * altitude).toFloat(),
                    center.y - (y2 * radius * altitude).toFloat()
                )
            } else {
                null
            }
            val previous = prev
            if (point != null && previous != null) {
                drawLine(GlobeTint.copy(alpha = 0.55f * fade), previous, point, strokeWidth = stroke.width)
            }
            prev = point
            step++
        }
    }
}

private fun smooth(t: Float): Float {
    val x = t.coerceIn(0f, 1f)
    return x * x * (3f - 2f * x)
}

private fun loadTileCenters(context: Context): FloatArray {
    return runCatching {
        val bytes = context.assets.open("edex/tile_centers.bin").use { it.readBytes() }
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val count = buffer.int
        FloatArray(count * 2) { buffer.float }
    }.getOrElse {
        proceduralSphere(1400)
    }
}

private fun proceduralSphere(count: Int): FloatArray {
    val golden = PI * (3.0 - sqrt(5.0))
    val out = FloatArray(count * 2)
    for (i in 0 until count) {
        val y = 1.0 - (i / (count - 1.0)) * 2.0
        val ring = sqrt((1.0 - y * y).coerceAtLeast(0.0))
        val theta = golden * i
        val lat = Math.toDegrees(kotlin.math.asin(y.coerceIn(-1.0, 1.0)))
        val lon = Math.toDegrees(kotlin.math.atan2(sin(theta) * ring, cos(theta) * ring))
        out[i * 2] = lat.toFloat()
        out[i * 2 + 1] = lon.toFloat()
    }
    return out
}
