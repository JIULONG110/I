package com.iproxy.app.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.material3.LocalTextStyle
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily

internal const val TerminalPresentation = true

/** Shared terminal backdrop for the four main pages. */
@Composable
fun EdexBackdrop(content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize()) {
        Canvas(Modifier.fillMaxSize()) {
            drawRect(Color(0xFF070B12))
            val spacing = 24f * density
            var x = spacing / 2f
            while (x < size.width) {
                var y = spacing / 2f
                while (y < size.height) {
                    drawCircle(Color(0x284F7A84), radius = 1f * density, center = Offset(x, y))
                    y += spacing
                }
                x += spacing
            }
        }
        CompositionLocalProvider(
            LocalTextStyle provides TextStyle(fontFamily = FontFamily.Monospace, color = Color(0xFFD4EBEA))
        ) {
            content()
        }
    }
}
