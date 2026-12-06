package com.iproxy.app.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** 节点选择与管理共用的横向实体玻璃试管；内容与点击操作留在上层。 */
@Composable
internal fun HorizontalNodeTube(
    nodeId: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 999.dp,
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
        cornerRadius = cornerRadius,
        onClick = onClick
    ) {
        Column(modifier = Modifier.fillMaxWidth(), content = content)
    }
}

/**
 * 横向实体玻璃胶囊：背景、流光粒子与玻璃边框共享同一圆角形状，
 * 背景仅向内缩一个边框宽度并紧贴边框内侧，消除上下缘和两端圆弧处的深色缝隙。
 */
@Suppress("UNUSED_PARAMETER")
@Composable
internal fun HorizontalGlassTube(
    active: Boolean,
    modifier: Modifier = Modifier,
    densityMultiplier: Float = 0.38f,
    timeOffsetSec: Float = 0f,
    intensity: Float = 0.82f,
    radiusScale: Float = 0.78f,
    darkness: Float = 1f,
    bevelInset: Dp = 1.25.dp,
    cornerRadius: Dp = 999.dp,
    accentBorder: Color? = if (active) Color(0xEB9F5EFF) else null,
    onClick: (() -> Unit)? = null,
    clickEnabled: Boolean = true,
    clickRole: Role? = null,
    content: @Composable BoxScope.() -> Unit
) {
    val reduceMotion = rememberReduceMotionState()
    val borderWidth = if (active || accentBorder != null) 1.3.dp else 1.1.dp
    val outerShape = outerCapsuleShape(cornerRadius)
    val innerShape = insetCapsuleShape(cornerRadius = cornerRadius, inset = borderWidth)

    val clickModifier = if (onClick != null) {
        Modifier.clickable(enabled = clickEnabled, role = clickRole, onClick = onClick)
    } else {
        Modifier
    }

    Box(
        modifier = modifier
            .clip(outerShape)
            .drawBehind {
                drawGlassCapsuleFill(
                    cornerRadiusDp = cornerRadius,
                    active = active,
                    elevated = active,
                    darkness = darkness,
                    borderWidthDp = borderWidth
                )
            }
            .then(clickModifier)
    ) {
        // 粒子与渐变背景严格限制在“向内缩一个边框宽度”的同心形状内，铺满至玻璃边框内侧
        Box(
            modifier = Modifier
                .matchParentSize()
                .clip(innerShape)
        ) {
            BlueConstellationParticlesCanvas(
                reduceMotion = reduceMotion,
                flowAxis = ParticleFlowAxis.HORIZONTAL,
                denseParticles = true,
                fullEdgeFill = true,
                densityMultiplier = densityMultiplier,
                timeOffsetSec = timeOffsetSec,
                intensity = intensity,
                radiusScale = radiusScale,
                modifier = Modifier.matchParentSize()
            )
            Canvas(modifier = Modifier.matchParentSize()) {
                val w = size.width
                val h = size.height
                if (w <= 0f || h <= 0f) return@Canvas
                val radius = (h * 0.5f).coerceAtLeast(1f)
                val endGlowRadius = (radius * 1.18f).coerceAtLeast(4f)
                drawCircle(
                    brush = Brush.radialGradient(
                        listOf(Color(0x2E76DFFF), Color.Transparent),
                        center = Offset(radius * 0.42f, radius),
                        radius = endGlowRadius
                    ),
                    radius = endGlowRadius,
                    center = Offset(radius * 0.42f, radius)
                )
                drawCircle(
                    brush = Brush.radialGradient(
                        listOf(Color(0x2C9D5EFF), Color.Transparent),
                        center = Offset(w - radius * 0.42f, radius),
                        radius = endGlowRadius
                    ),
                    radius = endGlowRadius,
                    center = Offset(w - radius * 0.42f, radius)
                )
            }
        }

        // 外层玻璃高光弧带与边框描边（统一同圆角形状，无 4dp 双环黑缝）
        Canvas(modifier = Modifier.matchParentSize()) {
            drawGlassCapsuleBorder(
                cornerRadiusDp = cornerRadius,
                active = active,
                accentBorder = accentBorder,
                borderWidthDp = borderWidth
            )
        }

        content()
    }
}
