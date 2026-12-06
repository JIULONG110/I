package com.iproxy.app.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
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
                    cornerRadius = CornerRadius(size.height / 2f)
                )
                drawRoundRect(
                    brush = Brush.horizontalGradient(
                        0f to Color(0xFF05091C).copy(alpha = (0.34f * darkness).coerceAtMost(0.78f)),
                        0.5f to Color(0xFF040919).copy(alpha = (0.24f * darkness).coerceAtMost(0.68f)),
                        1f to Color(0xFF05091C).copy(alpha = (0.34f * darkness).coerceAtMost(0.78f))
                    ),
                    cornerRadius = CornerRadius(size.height / 2f),
                    style = Stroke(width = 1.8.dp.toPx())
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
                .padding(bevelInset)
                .clip(CircleShape)
        )

        // 端部弧光和双层管壁叠在粒子上方，管腔遮光留在粒子下方。
        Canvas(modifier = Modifier.matchParentSize()) {
            val w = size.width
            val h = size.height
            if (w <= 0f || h <= 0f) return@Canvas
            val radius = h * 0.5f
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
            drawRoundRect(
                brush = Brush.verticalGradient(
                    listOf(Color(0xB8EBE7FF), Color(0x3859DFFF), Color(0x786E52E8))
                ),
                cornerRadius = CornerRadius(radius),
                style = Stroke(width = 1.3.dp.toPx())
            )
            drawRoundRect(
                brush = Brush.verticalGradient(
                    listOf(Color(0xCCFFFFFF), Color(0x514BE8FF), Color(0xB06E52E8))
                ),
                cornerRadius = CornerRadius(radius),
                style = Stroke(width = 2.dp.toPx())
            )
            val inset = 4.dp.toPx()
            if (w > inset * 2f && h > inset * 2f) {
                drawRoundRect(
                    brush = Brush.verticalGradient(
                        listOf(Color(0x69FFFFFF), Color(0x164BE8FF), Color(0x4462A9FF))
                    ),
                    topLeft = Offset(inset, inset),
                    size = Size(w - inset * 2f, h - inset * 2f),
                    cornerRadius = CornerRadius(radius - inset),
                    style = Stroke(width = 0.9.dp.toPx())
                )
            }
        }

        content()
    }
}
