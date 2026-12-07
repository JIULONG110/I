package com.iproxy.app.ui.edex

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

/**
 * Silent eDEX-style boot crawl. No logo, and no stdout / theme / typing sounds.
 */
private val BOOT_LINES = listOf(
    "I proxy boot sequence",
    "[    0.000000] bringing up virtual console",
    "[  OK  ] mounted sysfs on /sys",
    "[  OK  ] mounted procfs on /proc",
    "[  OK  ] started udev device manager",
    "[  OK  ] started system logger",
    "[  OK  ] configured loopback interface",
    "[  OK  ] started network service",
    "[  OK  ] loaded world view tiles",
    "[  OK  ] started traffic monitor",
    "[  OK  ] started cpu monitor",
    "[  OK  ] opened proxy shell",
    "[  OK  ] reached target graphical interface"
)

private val BootBg = Color(0xFF05080D)
private val BootFg = Color(0xFFAACFD1)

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
        BootCrawl(onFinished = onFinished)
    }
}

@Composable
private fun BootCrawl(onFinished: () -> Unit) {
    val fonts = rememberEdexFonts()
    val vh = LocalConfiguration.current.screenHeightDp.dp / 100f
    var shown by remember { mutableIntStateOf(0) }
    val scroll = rememberScrollState()
    LaunchedEffect(Unit) {
        for (index in BOOT_LINES.indices) {
            shown = index + 1
            delay(32)
            scroll.animateScrollTo(scroll.maxValue)
            delay(120)
        }
        delay(420)
        onFinished()
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(BootBg)
            .padding(horizontal = vh * 2.2f, vertical = vh * 4f)
    ) {
        Text(
            text = buildString {
                BOOT_LINES.take(shown).forEach { line ->
                    append(line)
                    append('\n')
                }
                if (shown in 1..BOOT_LINES.size) append('_')
            },
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(scroll),
            style = TextStyle(
                fontFamily = fonts.mono,
                fontSize = (vh.value * 1.35f).sp,
                lineHeight = (vh.value * 2.05f).sp,
                letterSpacing = (vh.value * 0.04f).sp,
                color = BootFg,
                shadow = Shadow(BootFg.copy(alpha = 0.35f), blurRadius = 8f),
                platformStyle = PlatformTextStyle(includeFontPadding = false)
            )
        )
    }
}
