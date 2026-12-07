package com.iproxy.app.ui.screens

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import com.iproxy.app.ui.components.ProtoTextMuted
import com.iproxy.app.ui.theme.ConnectedGreen
import com.iproxy.app.ui.theme.ErrorRed
import com.iproxy.app.ui.theme.WarningAmber

@Composable
fun LatencyBadge(latencyMs: Long?, fontSize: TextUnit = 14.sp) {
    val (text, color) = when {
        latencyMs == null -> "未测速" to ProtoTextMuted
        latencyMs <= 0 -> "超时" to ErrorRed
        latencyMs < 200 -> "$latencyMs ms" to ConnectedGreen
        latencyMs < 500 -> "$latencyMs ms" to WarningAmber
        else -> "$latencyMs ms" to ErrorRed
    }
    Text(
        text = text,
        fontSize = fontSize,
        fontWeight = FontWeight.SemiBold,
        color = color
    )
}
