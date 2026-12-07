package com.iproxy.app.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.min

/** 节点选择与管理共用的横向实体玻璃试管；内容与点击操作留在上层。 */
@Composable
internal fun HorizontalNodeTube(
    nodeId: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
    content: @Composable ColumnScope.() -> Unit
) {
    val seedOffsetSec = ((nodeId.hashCode() and Int.MAX_VALUE) % 600) / 100f
    HorizontalGlassTube(
        active = selected,
        modifier = modifier,
        densityMultiplier = 0.13f,
        timeOffsetSec = seedOffsetSec,
        intensity = if (selected) 0.95f else 0.76f,
        radiusScale = 0.78f,
        onClick = onClick
    ) {
        Column(modifier = Modifier.fillMaxWidth(), content = content)
    }
}

/** 设置与分流页的单项操作，复用节点试管的半圆管壁和横向粒子。 */
@Composable
internal fun GlassTubeRow(
    modifier: Modifier = Modifier,
    minHeight: Dp = 58.dp,
    active: Boolean = false,
    seedOffsetSec: Float = 0f,
    onClick: (() -> Unit)? = null,
    content: @Composable BoxScope.() -> Unit
) {
    HorizontalGlassTube(
        active = active,
        modifier = modifier.fillMaxWidth().heightIn(min = minHeight),
        densityMultiplier = 0.13f,
        timeOffsetSec = seedOffsetSec,
        intensity = if (active) 0.95f else 0.76f,
        radiusScale = 0.78f,
        onClick = onClick,
        content = content
    )
}

/** 半圆封口、双层管壁及左向右粒子流；密度和管腔暗度按使用场景配置。 */
@Composable
internal fun HorizontalGlassTube(
    active: Boolean,
    modifier: Modifier = Modifier,
    densityMultiplier: Float = 0.38f,
    timeOffsetSec: Float = 0f,
    intensity: Float = 0.82f,
    radiusScale: Float = 0.78f,
    darkness: Float = 1f,
    bevelInset: Dp = 4.dp,
    accentBorder: Color? = if (active) Color(0xEB9F5EFF) else null,
    onClick: (() -> Unit)? = null,
    clickEnabled: Boolean = true,
    clickRole: Role? = null,
    content: @Composable BoxScope.() -> Unit
) {
    val terminalShape = RoundedCornerShape(4.dp)
    if (TerminalPresentation) {
        val terminalClick = if (onClick != null) {
            Modifier.clickable(enabled = clickEnabled, role = clickRole, onClick = onClick)
        } else Modifier
        Box(
            modifier = modifier.clip(terminalShape)
                .background(if (active) Color(0xFF10202B) else Color(0xE80A111A))
                .border(1.dp, if (active) Color(0xFF7ED9E0) else Color(0x9A668E9A), terminalShape)
                .then(terminalClick),
            content = content
        )
        return
    }
    val reduceMotion = rememberReduceMotionState()
    val clickModifier = if (onClick != null) {
        Modifier.clickable(enabled = clickEnabled, role = clickRole, onClick = onClick)
    } else {
        Modifier
    }

    Box(
        modifier = modifier
            .clip(CircleShape)
            .drawBehind {
                drawGlassCapsule3D(
                    cornerRadiusDp = 999.dp,
                    active = active,
                    elevated = active,
                    accentBorder = accentBorder,
                    innerBevelInsetDp = bevelInset
                )
                drawRoundRect(
                    color = Color(0xFF030615).copy(alpha = (0.36f * darkness).coerceAtMost(0.72f)),
                    cornerRadius = CornerRadius(min(size.width, size.height) * 0.5f)
                )
            }
            .then(clickModifier)
    ) {
        BlueConstellationParticlesCanvas(
            reduceMotion = reduceMotion,
            flowAxis = ParticleFlowAxis.HORIZONTAL,
            denseParticles = true,
            densityMultiplier = densityMultiplier,
            timeOffsetSec = timeOffsetSec,
            intensity = intensity,
            radiusScale = radiusScale,
            modifier = Modifier
                .matchParentSize()
                .clip(CircleShape)
        )

        // 端部弧光和双层管壁叠在粒子上方，管腔遮光留在粒子下方。
        Canvas(modifier = Modifier.matchParentSize()) {
            val w = size.width
            val h = size.height
            if (w <= 0f || h <= 0f) return@Canvas
            val radius = min(w, h) * 0.5f
            drawCircle(
                brush = Brush.radialGradient(
                    listOf(Color(0x2676DFFF), Color.Transparent),
                    center = Offset(radius * 0.45f, radius),
                    radius = radius * 0.95f
                ),
                radius = radius * 0.95f,
                center = Offset(radius * 0.45f, radius)
            )
            drawCircle(
                brush = Brush.radialGradient(
                    listOf(Color(0x249D5EFF), Color.Transparent),
                    center = Offset(w - radius * 0.45f, radius),
                    radius = radius * 0.95f
                ),
                radius = radius * 0.95f,
                center = Offset(w - radius * 0.45f, radius)
            )
            val outerStrokePx = (if (active || accentBorder != null) 1.55.dp else 1.5.dp).toPx()
            val halfOuter = outerStrokePx * 0.5f
            val outerBrush = when {
                accentBorder != null -> Brush.verticalGradient(
                    listOf(Color(0xE8F2EDFF), accentBorder.copy(alpha = 0.88f), accentBorder.copy(alpha = 0.92f))
                )
                active -> Brush.verticalGradient(
                    listOf(Color(0xF2F5EEFF), Color(0xCC9E7FFF), Color(0xDF72D8FF))
                )
                else -> Brush.verticalGradient(
                    listOf(Color(0xDCEBE7FF), Color(0xB48AA8FF), Color(0xC8967EF5))
                )
            }
            if (w > outerStrokePx && h > outerStrokePx) {
                drawRoundRect(
                    brush = outerBrush,
                    topLeft = Offset(halfOuter, halfOuter),
                    size = Size(w - outerStrokePx, h - outerStrokePx),
                    cornerRadius = CornerRadius((radius - halfOuter).coerceAtLeast(1f)),
                    style = Stroke(width = outerStrokePx)
                )
            }
            val inset = bevelInset.toPx().coerceAtMost(min(w, h) * 0.18f)
            if (inset >= 1f && w > inset * 2f + 2f && h > inset * 2f + 2f) {
                drawRoundRect(
                    brush = Brush.verticalGradient(
                        listOf(
                            if (active) Color(0x82FFFFFF) else Color(0x74FFFFFF),
                            Color(0x526CC6FF),
                            Color(0x647A9EFF)
                        )
                    ),
                    topLeft = Offset(inset, inset),
                    size = Size(w - inset * 2f, h - inset * 2f),
                    cornerRadius = CornerRadius((radius - inset).coerceAtLeast(1f)),
                    style = Stroke(width = 0.9.dp.toPx())
                )
            }
        }

        content()
    }
}
