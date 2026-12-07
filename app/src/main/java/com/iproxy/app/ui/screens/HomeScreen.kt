package com.iproxy.app.ui.screens

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.iproxy.app.data.model.ServerNode
import com.iproxy.app.data.model.VpnRuntimeState
import com.iproxy.app.data.model.VpnStatus
import com.iproxy.app.ui.edex.EdexFonts
import com.iproxy.app.ui.edex.EdexGlobe
import com.iproxy.app.ui.edex.EdexHomeLogic
import com.iproxy.app.ui.edex.EdexSeries
import com.iproxy.app.ui.edex.EdexSounds
import com.iproxy.app.ui.edex.EdexTrace
import com.iproxy.app.ui.edex.rememberEdexFonts
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.delay

private val EdexBg = Color(0xFF05080D)
private val EdexFg = Color(0xFFAACFD1)
private val Rule = Color(0x4DAACFD1)

/**
 * Connect / home. The globe is the only power switch. Other pages stay on the pager.
 */
@Composable
fun HomeScreen(
    runtimeState: VpnRuntimeState,
    selectedNode: ServerNode?,
    onToggleConnect: () -> Unit
) {
    val context = LocalContext.current
    val fonts = rememberEdexFonts()
    val sounds = remember(context) { EdexSounds(context.applicationContext) }
    DisposableEffect(sounds) { onDispose { sounds.release() } }

    val spinning = EdexHomeLogic.spins(runtimeState.status)
    val stateLabel = EdexHomeLogic.stateLabel(runtimeState.status)
    var previousStatus by remember { mutableStateOf<VpnStatus?>(null) }
    LaunchedEffect(runtimeState.status) {
        EdexHomeLogic.soundsFor(previousStatus, runtimeState.status).forEach { sounds.play(it) }
        previousStatus = runtimeState.status
    }

    val upSeries = remember { EdexSeries() }
    val downSeries = remember { EdexSeries() }
    val upBps by rememberUpdatedState(runtimeState.uplinkSpeedBps)
    val downBps by rememberUpdatedState(runtimeState.downlinkSpeedBps)
    var clock by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        var lastTraffic = 0L
        while (true) {
            val now = System.currentTimeMillis()
            clock = now
            if (now - lastTraffic >= 1000L) {
                lastTraffic = now
                upSeries.append(now, EdexHomeLogic.mbps(upBps).toFloat())
                downSeries.append(now, -EdexHomeLogic.mbps(downBps).toFloat())
            }
            delay(1000)
        }
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(EdexBg)
    ) {
        val vh = maxHeight / 100f
        val navPad = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        val globeH = minOf(maxWidth * 0.72f, maxHeight * 0.34f)
        val connected = runtimeState.status == VpnStatus.CONNECTED || runtimeState.status == VpnStatus.LOCKED
        val channel = when (runtimeState.status) {
            VpnStatus.CONNECTED, VpnStatus.LOCKED -> {
                val elapsed = (System.currentTimeMillis() - runtimeState.connectedSinceMs).coerceAtLeast(0L)
                "ACTIVE ${com.iproxy.app.core.util.FormatUtils.formatDuration(elapsed)}"
            }
            VpnStatus.CONNECTING -> "LINKING"
            VpnStatus.DISCONNECTING -> "CLOSING"
            VpnStatus.ERROR -> "ERROR"
            VpnStatus.DISCONNECTED -> "STANDBY"
        }
        val nodeLine = selectedNode?.let { "${it.name} · ${it.protocol.scheme.uppercase()}" } ?: "--"
        val latency = EdexHomeLogic.pingLabel(
            runtimeState.status,
            selectedNode?.latencyMs ?: runtimeState.lastLatencyMs
        ).replace("ms", " ms")
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(bottom = navPad + 28.dp)
                .padding(horizontal = 10.dp)
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                ModuleRule(vh)
                Row(Modifier.fillMaxWidth().padding(horizontal = vh * 0.3f)) {
                    Text("WORLD VIEW", style = titleStyle(fonts, vh, 1.25f), modifier = Modifier.weight(1f))
                    Text("GLOBAL NETWORK MAP", style = bodyStyle(fonts, vh, 1.0f, 0.5f))
                }
                Row(Modifier.fillMaxWidth().padding(horizontal = vh * 0.3f, vertical = vh * 0.15f)) {
                    Text("ENDPOINT LAT/LON", style = bodyStyle(fonts, vh, 1.0f, 0.5f), modifier = Modifier.weight(1f))
                    Text(EdexHomeLogic.endpointLabel(runtimeState.status), style = bodyStyle(fonts, vh, 1.0f, 0.75f))
                }
                WorldView(
                    vh = vh,
                    globeH = globeH,
                    spinning = spinning,
                    stateLabel = stateLabel,
                    sounds = sounds,
                    onToggle = onToggleConnect,
                    modifier = Modifier.height(globeH)
                )
                TrafficPanel(
                    fonts = fonts,
                    vh = vh,
                    clock = clock,
                    upSeries = upSeries,
                    downSeries = downSeries,
                    upBps = runtimeState.uplinkSpeedBps,
                    downBps = runtimeState.downlinkSpeedBps,
                    upBytes = runtimeState.totalUplinkBytes,
                    downBytes = runtimeState.totalDownlinkBytes,
                    modifier = Modifier.padding(top = vh * 0.4f)
                )
                Row(
                    Modifier.fillMaxWidth().padding(top = vh * 0.7f),
                    horizontalArrangement = Arrangement.spacedBy(vh * 0.7f)
                ) {
                    HomeStat("CHANNEL", channel, fonts, vh, Modifier.weight(1f))
                    HomeStat("NODE", nodeLine, fonts, vh, Modifier.weight(1.3f))
                    HomeStat("LATENCY", latency, fonts, vh, Modifier.weight(0.9f))
                }
                Row(
                    Modifier.fillMaxWidth().padding(top = vh * 0.6f),
                    horizontalArrangement = Arrangement.spacedBy(vh * 0.55f)
                ) {
                    HomeAction(
                        label = "DISCONNECT",
                        emphasized = false,
                        fonts = fonts,
                        vh = vh,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            sounds.play("stdin")
                            if (connected) onToggleConnect()
                        }
                    )
                    HomeAction(
                        label = if (connected) "CONNECTED" else "CONNECT",
                        emphasized = true,
                        fonts = fonts,
                        vh = vh,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            sounds.play("stdin")
                            if (!connected) onToggleConnect()
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun WorldView(
    vh: Dp,
    globeH: Dp,
    spinning: Boolean,
    stateLabel: String,
    sounds: EdexSounds,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier
) {
    var ripple by remember { mutableIntStateOf(0) }
    val rippleAnim = remember { Animatable(0f) }
    LaunchedEffect(ripple) {
        if (ripple == 0) return@LaunchedEffect
        rippleAnim.snapTo(0f)
        rippleAnim.animateTo(1f, tween(750))
    }
    Box(modifier = modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        val side = globeH.coerceAtMost(androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp.dp * 0.92f)
        Box(modifier = Modifier.size(side), contentAlignment = Alignment.Center) {
            EdexGlobe(
                spinning = spinning,
                onScan = { sounds.play("scan") },
                modifier = Modifier.fillMaxSize()
            )
            if (rippleAnim.value > 0f && rippleAnim.value < 1f) {
                val radius = side * (0.08f + 0.84f * rippleAnim.value)
                Canvas(modifier = Modifier.size(radius)) {
                    drawCircle(
                        color = Color.White.copy(alpha = 1f - rippleAnim.value),
                        style = Stroke(width = 2.dp.toPx())
                    )
                }
            }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .testTag("globe_power_switch")
                    .semantics {
                        role = Role.Button
                        contentDescription = "地球仪电源开关，点击切换连接"
                        stateDescription = stateLabel
                    }
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {
                            ripple++
                            sounds.play("stdin")
                            onToggle()
                        }
                    )
            )
        }
    }
}

@Composable
private fun HomeStat(label: String, value: String, fonts: EdexFonts, vh: Dp, modifier: Modifier) {
    Column(
        modifier = modifier
            .border(width = 1.dp, color = EdexFg.copy(alpha = 0.28f))
            .padding(horizontal = vh * 0.7f, vertical = vh * 0.55f)
    ) {
        Text(label, style = bodyStyle(fonts, vh, 0.85f, 0.55f), maxLines = 1)
        Text(value, style = titleStyle(fonts, vh, 1.15f), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun HomeAction(
    label: String,
    emphasized: Boolean,
    fonts: EdexFonts,
    vh: Dp,
    modifier: Modifier,
    onClick: () -> Unit
) {
    Box(
        modifier = modifier
            .border(1.dp, if (emphasized) EdexFg else EdexFg.copy(alpha = 0.45f))
            .background(if (emphasized) EdexFg.copy(alpha = 0.18f) else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(vertical = vh * 0.85f),
        contentAlignment = Alignment.Center
    ) {
        Text(label, style = titleStyle(fonts, vh, 1.05f, if (emphasized) 1f else 0.55f))
    }
}

@Composable
private fun TrafficPanel(
    fonts: EdexFonts,
    vh: Dp,
    clock: Long,
    upSeries: EdexSeries,
    downSeries: EdexSeries,
    upBps: Long,
    downBps: Long,
    upBytes: Long,
    downBytes: Long,
    modifier: Modifier = Modifier
) {
    var widthPx by remember { mutableIntStateOf(0) }
    Column(modifier = modifier.fillMaxWidth()) {
        ModuleRule(vh)
        Row(modifier = Modifier.fillMaxWidth().padding(horizontal = vh * 0.35f)) {
            Text("NETWORK TRAFFIC", style = titleStyle(fonts, vh, 1.3f), modifier = Modifier.weight(1f))
            Text(
                EdexHomeLogic.trafficHeader(upBps, downBps),
                style = bodyStyle(fonts, vh, 1.0f, 0.7f),
                maxLines = 1
            )
        }
        Row(modifier = Modifier.fillMaxWidth().padding(horizontal = vh * 0.35f)) {
            Text("TOTAL", style = bodyStyle(fonts, vh, 1.0f, 0.5f), modifier = Modifier.weight(1f))
            Text(EdexHomeLogic.trafficTotal(upBytes, downBytes), style = bodyStyle(fonts, vh, 1.0f, 0.55f))
        }
        val window = (widthPx * 70L).coerceAtLeast(8_000L)
        val up = upSeries.points(clock, window, 1000L)
        val down = downSeries.points(clock, window, 1000L)
        val peak = maxOf(
            up.maxOfOrNull { it.second } ?: 0f,
            down.maxOfOrNull { -it.second } ?: 0f,
            0.5f
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(84.dp)
                .padding(top = 4.dp)
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .onSizeChanged { widthPx = it.width }
            ) {
                EdexTrace(
                    series = listOf(up),
                    nowMs = clock,
                    windowMs = window,
                    minY = 0f,
                    maxY = peak,
                    showGrid = true,
                    millisPerLine = 5000L,
                    topDashed = true,
                    bottomDashed = false,
                    topSolid = false,
                    modifier = Modifier.fillMaxWidth().height(42.dp)
                )
                EdexTrace(
                    series = listOf(down),
                    nowMs = clock,
                    windowMs = window,
                    minY = -peak,
                    maxY = 0f,
                    showGrid = true,
                    millisPerLine = 5000L,
                    topDashed = false,
                    bottomDashed = true,
                    topSolid = true,
                    modifier = Modifier.fillMaxWidth().height(42.dp)
                )
            }
            Column(
                modifier = Modifier.width(52.dp).fillMaxHeight().padding(start = 4.dp),
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                Text(formatPeak(peak), style = bodyStyle(fonts, vh, 0.85f, 0.8f))
                Text("0.00", style = bodyStyle(fonts, vh, 0.85f, 0.8f))
                Text(formatPeak(-peak), style = bodyStyle(fonts, vh, 0.85f, 0.8f))
            }
        }
    }
}

@Composable
private fun ModuleRule(vh: Dp) {
    Canvas(modifier = Modifier.fillMaxWidth().height(vh * 0.9f)) {
        val stroke = (vh * 0.092f).toPx().coerceAtLeast(1f)
        val tick = (vh * 0.833f).toPx()
        drawLine(Rule, Offset(0f, stroke / 2f), Offset(size.width, stroke / 2f), stroke)
        drawLine(Rule, Offset(stroke / 2f, 0f), Offset(stroke / 2f, tick), stroke)
        drawLine(Rule, Offset(size.width - stroke / 2f, 0f), Offset(size.width - stroke / 2f, tick), stroke)
    }
}

private fun titleStyle(fonts: EdexFonts, vh: Dp, sizeVh: Float, alpha: Float = 1f) = TextStyle(
    fontFamily = fonts.medium,
    fontSize = (vh.value * sizeVh).sp,
    letterSpacing = (vh.value * 0.09f).sp,
    color = EdexFg.copy(alpha = alpha),
    shadow = Shadow(EdexFg.copy(alpha = 0.35f * alpha), blurRadius = vh.value * 5f),
    platformStyle = PlatformTextStyle(includeFontPadding = false)
)

private fun bodyStyle(fonts: EdexFonts, vh: Dp, sizeVh: Float, alpha: Float) = TextStyle(
    fontFamily = fonts.light,
    fontSize = (vh.value * sizeVh).sp,
    letterSpacing = (vh.value * 0.08f).sp,
    color = EdexFg.copy(alpha = alpha),
    platformStyle = PlatformTextStyle(includeFontPadding = false)
)

private fun formatPeak(value: Float): String = String.format(Locale.US, "%.2f", value)
