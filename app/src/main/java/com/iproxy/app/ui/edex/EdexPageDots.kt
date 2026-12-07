package com.iproxy.app.ui.edex

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

private val DotOn = Color(0xFFAACFD1)
private val DotOff = Color(0x40AACFD1)

@Composable
fun EdexPageDots(
    page: Int,
    pageCount: Int,
    modifier: Modifier = Modifier
) {
    val screenH = LocalConfiguration.current.screenHeightDp.dp
    val vh = screenH / 100f
    Row(
        modifier = modifier
            .semantics {
                contentDescription = "第 ${page + 1} 页，共 $pageCount 页"
            },
        horizontalArrangement = Arrangement.spacedBy(vh * 0.7f),
        verticalAlignment = Alignment.CenterVertically
    ) {
        repeat(pageCount) { index ->
            Box(
                modifier = Modifier
                    .width(vh * 1.6f)
                    .height(vh * 0.18f)
                    .clip(RectangleShape)
                    .background(if (index == page) DotOn else DotOff)
            )
        }
    }
}
