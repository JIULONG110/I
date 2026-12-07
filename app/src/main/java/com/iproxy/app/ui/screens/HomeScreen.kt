package com.iproxy.app.ui.screens

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.statusBars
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
import androidx.compose.ui.draw.drawBehind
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
import com.iproxy.app.data.model.VpnRuntimeState
import com.iproxy.app.data.model.VpnStatus
import com.iproxy.app.ui.edex.DeviceSample
import com.iproxy.app.ui.edex.DeviceTelemetry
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val EdexBg = Color(0xFF05080D)
private val EdexFg = Color(0xFFAACFD1)
private val EdexGrey = Color(0xFF262828)
private val Rule = Color(0x4DAACFD1)

/**
 * Connect / home. The globe is the only power switch. Other pages stay on the pager.
 */
@Composable
fun HomeScreen(
    runtimeState: VpnRuntimeState,
    onToggleConnect: () -> Unit
) {
    val context = LocalContext.current
    val fonts = rememberEdexFonts()
    val sounds = remember(context) { EdexSounds(context.applicationContext) }
    DisposableEffect(sounds) { onDispose { sounds.release() } }

    val sample = rememberDeviceSample(wantTun = false)
    val spinning = EdexHomeLogic.spins(runtimeState.status)
    val stateLabel = EdexHomeLogic.stateLabel(runtimeState.status)
    var previousStatus by remember { mutableStateOf<VpnStatus?>(null) }
    LaunchedEffect(runtimeState.status) {
        EdexHomeLogic.soundsFor(previousStatus, runtimeState.status).forEach { sounds.play(it) }
        previousStatus = runtimeState.status
    }

    val upSeries = remember { EdexSeries() }
    val downSeries = remember { EdexSeries() }
    val cpuSeries = remember { ArrayList<EdexSeries>() }
    val upBps by rememberUpdatedState(runtimeState.uplinkSpeedBps)
    val downBps by rememberUpdatedState(runtimeState.downlinkSpeedBps)
    val liveSample by rememberUpdatedState(sample)
    var clock by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        var lastTraffic = 0L
        var lastCpu = 0L
        while (true) {
            val now = System.currentTimeMillis()
            clock = now
            if (now - lastTraffic >= 1000L) {
                lastTraffic = now
                upSeries.append(now, EdexHomeLogic.mbps(upBps).toFloat())
                downSeries.append(now, -EdexHomeLogic.mbps(downBps).toFloat())
            }
            val percents = liveSample.corePercents
            if (percents != null && now - lastCpu >= 250L) {
                lastCpu = now
                if (cpuSeries.size != percents.size) {
                    cpuSeries.clear()
                    repeat(percents.size) { cpuSeries.add(EdexSeries()) }
                    val origin = now - 12_000L
                    percents.forEachIndexed { index, value ->
                        cpuSeries[index].append(origin, value)
                    }
                }
                percents.forEachIndexed { index, value -> cpuSeries[index].append(now, value) }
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
        val statusPad = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
        val navPad = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        val bottomGap = vh * 2.6f
        val columnHeight = (maxHeight - statusPad - navPad - bottomGap).coerceAtLeast(vh * 70f)
        val chartFloor = vh * 34f
        val globeH = (maxHeight * 0.40f)
            .coerceAtMost((columnHeight - chartFloor).coerceAtLeast(vh * 28f))
            .coerceAtLeast(vh * 28f)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .edexField(vh * 2.04f)
                .padding(top = statusPad, bottom = navPad + bottomGap)
                .padding(horizontal = vh * 1.05f)
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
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
                    modifier = Modifier
                        .height((columnHeight - globeH) * 0.46f)
                        .padding(top = vh * 1.1f)
                )
                CpuPanel(
                    fonts = fonts,
                    vh = vh,
                    clock = clock,
                    sample = sample,
                    cpuSeries = cpuSeries,
                    modifier = Modifier
                        .weight(1f)
                        .padding(top = vh * 0.9f)
                )
            }
        }
    }
}

private fun Modifier.edexField(cell: Dp): Modifier = drawBehind {
    val step = cell.toPx()
    if (step <= 1f) return@drawBehind
    val dot = (step * 0.09f).coerceAtLeast(1f)
    var y = step
    while (y < size.height) {
        var x = step
        while (x < size.width) {
            drawRect(
                color = EdexGrey,
                topLeft = Offset(x - dot / 2f, y - dot / 2f),
                size = Size(dot, dot)
            )
            x += step
        }
        y += step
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
                .weight(1f)
                .padding(top = vh * 0.2f)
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
                    modifier = Modifier.fillMaxWidth().weight(1f)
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
                    modifier = Modifier.fillMaxWidth().weight(1f)
                )
            }
            Column(
                modifier = Modifier.width(vh * 4.2f).fillMaxHeight().padding(start = vh * 0.2f),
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
private fun CpuPanel(
    fonts: EdexFonts,
    vh: Dp,
    clock: Long,
    sample: DeviceSample,
    cpuSeries: List<EdexSeries>,
    modifier: Modifier = Modifier
) {
    val count = sample.corePercents?.size ?: Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
    val (left, right) = EdexHomeLogic.coreGroups(count)
    Column(modifier = modifier.fillMaxWidth()) {
        ModuleRule(vh)
        Row(modifier = Modifier.fillMaxWidth().padding(horizontal = vh * 0.35f)) {
            Text("CPU USAGE", style = titleStyle(fonts, vh, 1.3f), modifier = Modifier.weight(1f))
            Text(
                sample.cpuLabel,
                style = bodyStyle(fonts, vh, 1.0f, 0.5f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.End,
                modifier = Modifier.weight(1.4f)
            )
        }
        CpuRow(
            label = EdexHomeLogic.coreLabel(left),
            avg = EdexHomeLogic.formatAvg(sample.corePercents?.slice(left).orEmpty()),
            series = left.mapNotNull { cpuSeries.getOrNull(it) },
            clock = clock,
            fonts = fonts,
            vh = vh,
            modifier = Modifier.fillMaxWidth().weight(1f)
        )
        right?.let { range ->
            CpuRow(
                label = EdexHomeLogic.coreLabel(range),
                avg = EdexHomeLogic.formatAvg(sample.corePercents?.slice(range).orEmpty()),
                series = range.mapNotNull { cpuSeries.getOrNull(it) },
                clock = clock,
                fonts = fonts,
                vh = vh,
                modifier = Modifier.fillMaxWidth().weight(1f)
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = vh * 0.25f),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Stat("TEMP", EdexHomeLogic.formatTemp(sample.tempC), fonts, vh)
            Stat("SPD", EdexHomeLogic.formatGhz(sample.speedGhz), fonts, vh)
            Stat("MAX", EdexHomeLogic.formatGhz(sample.maxGhz), fonts, vh)
            Stat("TASKS", EdexHomeLogic.formatTasks(sample.tasks), fonts, vh)
        }
    }
}

@Composable
private fun CpuRow(
    label: String,
    avg: String,
    series: List<EdexSeries>,
    clock: Long,
    fonts: EdexFonts,
    vh: Dp,
    modifier: Modifier
) {
    var widthPx by remember { mutableIntStateOf(0) }
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        Column(modifier = Modifier.width(vh * 8.5f)) {
            Text(label, style = titleStyle(fonts, vh, 1.15f), maxLines = 1)
            Text(avg, style = bodyStyle(fonts, vh, 1.0f, 0.5f), maxLines = 1)
        }
        val window = (widthPx * 50L).coerceAtLeast(6_000L)
        val lines = series.map { it.points(clock, window, 500L) }
        EdexTrace(
            series = lines,
            nowMs = clock,
            windowMs = window,
            minY = 0f,
            maxY = 100f,
            showGrid = false,
            millisPerLine = 0L,
            topDashed = true,
            bottomDashed = true,
            topSolid = false,
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .padding(vertical = vh * 0.25f)
                .onSizeChanged { widthPx = it.width }
        )
    }
}

@Composable
private fun Stat(label: String, value: String, fonts: EdexFonts, vh: Dp) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(label, style = bodyStyle(fonts, vh, 1.0f, 0.85f))
        Text(value, style = bodyStyle(fonts, vh, 1.05f, 0.5f))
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

@Composable
private fun rememberDeviceSample(wantTun: Boolean): DeviceSample {
    var sample by remember {
        mutableStateOf(
            DeviceSample(
                corePercents = null,
                tempC = null,
                speedGhz = null,
                maxGhz = null,
                tasks = null,
                cpuLabel = "--",
                tunName = null
            )
        )
    }
    LaunchedEffect(wantTun) {
        sample = sample.copy(cpuLabel = withContext(Dispatchers.Default) { DeviceTelemetry.cpuLabel() })
        while (true) {
            sample = withContext(Dispatchers.Default) { DeviceTelemetry.sample(wantTun) }
            delay(500)
        }
    }
    return sample
}
