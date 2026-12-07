package com.iproxy.app.ui.edex

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke

private val TraceColor = Color(0xFFAACFD1)

@Composable
internal fun EdexTrace(
    series: List<List<Pair<Long, Float>>>,
    nowMs: Long,
    windowMs: Long,
    minY: Float,
    maxY: Float,
    showGrid: Boolean,
    millisPerLine: Long,
    topDashed: Boolean,
    bottomDashed: Boolean,
    topSolid: Boolean,
    modifier: Modifier = Modifier
) {
    Canvas(modifier) {
        val span = (maxY - minY).takeIf { it > 0.0001f } ?: 1f
        val window = windowMs.coerceAtLeast(1L).toFloat()
        val start = nowMs - windowMs
        if (showGrid && millisPerLine > 0L) {
            val grid = TraceColor.copy(alpha = 0.28f)
            var mark = (start / millisPerLine) * millisPerLine
            if (mark < start) mark += millisPerLine
            while (mark <= nowMs) {
                val x = ((mark - start) / window) * size.width
                drawLine(grid, Offset(x, 0f), Offset(x, size.height), strokeWidth = 1f)
                mark += millisPerLine
            }
            val row = size.height / 3f
            drawLine(grid, Offset(0f, row), Offset(size.width, row), strokeWidth = 1f)
            drawLine(grid, Offset(0f, row * 2f), Offset(size.width, row * 2f), strokeWidth = 1f)
        }
        val dash = PathEffect.dashPathEffect(floatArrayOf(6f, 5f), 0f)
        val border = TraceColor.copy(alpha = 0.45f)
        if (topDashed) {
            drawLine(border, Offset(0f, 0.5f), Offset(size.width, 0.5f), strokeWidth = 1.2f, pathEffect = dash)
        }
        if (topSolid) {
            drawLine(TraceColor.copy(alpha = 0.7f), Offset(0f, 1f), Offset(size.width, 1f), strokeWidth = 1.6f)
        }
        if (bottomDashed) {
            drawLine(
                border,
                Offset(0f, size.height - 0.5f),
                Offset(size.width, size.height - 0.5f),
                strokeWidth = 1.2f,
                pathEffect = dash
            )
        }
        series.forEach { points ->
            if (points.size < 2) return@forEach
            val path = Path()
            points.forEachIndexed { index, (time, value) ->
                val x = ((time - start).toFloat() / window) * size.width
                val y = (((maxY - value) / span) * size.height).coerceIn(1.5f, size.height - 1.5f)
                if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            drawPath(
                path,
                TraceColor.copy(alpha = 0.28f),
                style = Stroke(width = 4.2f, cap = StrokeCap.Round)
            )
            drawPath(
                path,
                TraceColor,
                style = Stroke(width = 1.7f, cap = StrokeCap.Round)
            )
        }
    }
}
