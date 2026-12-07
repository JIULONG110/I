package com.iproxy.app.ui.edex

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.pow
import kotlinx.coroutines.delay

/**
 * eDEX-UI displayLine() from src/_renderer.js, using src/assets/misc/boot_log.txt.
 * The letter crawl is silent: no stdout, granted, or theme. The glitch logo
 * (displayTitleScreen) is skipped; 300ms after the log, home opens.
 */
private val BootBg = Color(0xFF000000)
private val BootFg = Color(0xFFAACFD1)
private const val EDEX_VERSION = "2.2.8"

@Composable
internal fun EdexBootScreen(onFinished: () -> Unit) {
    val skip = remember { shouldSkipEdexWebView() }
    if (skip) {
        LaunchedEffect(Unit) {
            delay(60)
            onFinished()
        }
        Box(modifier = Modifier.fillMaxSize().background(BootBg))
    } else {
        BootLog(onFinished = onFinished)
    }
}

@Composable
private fun BootLog(onFinished: () -> Unit) {
    val context = LocalContext.current
    val fonts = rememberEdexFonts()
    val vh = LocalConfiguration.current.screenHeightDp.dp / 100f
    val log = remember {
        context.assets.open("edex/boot_log.txt").bufferedReader().use { it.readText() }
            .replace("\r\n", "\n")
            .split('\n')
    }
    val kernelStamp = remember {
        val now = Date()
        val zone = TimeZone.getDefault()
        val whenText = SimpleDateFormat("EEE MMM dd yyyy HH:mm:ss 'GMT'Z", Locale.US).apply {
            timeZone = zone
        }.format(now)
        val zoneName = zone.getDisplayName(zone.inDaylightTime(now), TimeZone.LONG, Locale.US)
        "I Kernel boot at $whenText ($zoneName); root:xnu-proxy/RELEASE_AARCH64"
    }
    var text by remember { mutableStateOf("") }
    LaunchedEffect(log) {
        val shown = StringBuilder()
        var i = 0
        while (true) {
            if (i >= log.size) {
                delay(300)
                onFinished()
                return@LaunchedEffect
            }
            val line = if (i == 0) "Welcome to I · proxy core" else decodeBoot(log[i])
            if (i == 2) shown.append(kernelStamp).append('\n')
            shown.append(line).append('\n')
            i++
            text = shown.toString()
            delay(bootDelayMs(i, log.size))
        }
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(BootBg)
            .clipToBounds()
            .padding(start = vh * 0.4f, bottom = vh * 0.4f),
        contentAlignment = Alignment.BottomStart
    ) {
        Text(
            text = text,
            modifier = Modifier.fillMaxWidth(),
            style = TextStyle(
                fontFamily = fonts.mono,
                fontSize = (vh.value * 0.95f).sp,
                lineHeight = (vh.value * 1.28f).sp,
                color = BootFg,
                platformStyle = PlatformTextStyle(includeFontPadding = false)
            ),
            overflow = TextOverflow.Clip
        )
    }
}

/** Delays from the preview scene bootTick, which mirrors eDEX displayLine. */
internal fun bootDelayMs(i: Int, length: Int): Long {
    var delay = ((1.0 - i / 1000.0).pow(3.0) * 25.0).toLong().coerceAtLeast(1L)
    delay = when {
        i == 4 -> 500L
        i > 4 && i < 25 -> 30L
        i == 25 -> 400L
        i == 42 -> 300L
        i > 42 && i < 82 -> 25L
        i == 83 -> 25L
        i >= length - 2 -> 300L
        else -> delay
    }
    return delay
}

internal fun decodeBoot(line: String): String {
    return line
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#039;", "'")
        .replace("&amp;", "&")
}
