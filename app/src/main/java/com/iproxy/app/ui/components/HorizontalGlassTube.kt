package com.iproxy.app.ui.components

import android.content.Context
import android.graphics.Outline
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.findViewTreeLifecycleOwner
import com.iproxy.app.R
import com.iproxy.app.data.model.VpnRuntimeState

/** Cropped horizontal tube frame, 764×256, particles moving to the right. */
private const val TUBE_FRAME_ASPECT = 764f / 256f

private val TubeTitleColor = Color(0xFFF4EFFF)
private val TubeSpeedColor = Color(0xFF88F2FF)
private val TubeProtocolColor = Color(0xFFC9BEE8)
private val TubePillTextColor = Color(0xFFFFE2FA)
private val TubeActionBrush = Brush.horizontalGradient(
    listOf(Color(0xFF6A4BFF), Color(0xFF3A4DFF), Color(0xFF2F62FF))
)

/**
 * 首页横向玻璃试管。粒子视频只在 VPN 已连接且系统允许动画时循环；断开后停在静帧。
 * 管内名称、协议和网速全部来自当前导入或正在连接的节点。
 */
@Composable
fun HorizontalGlassTubeStatus(
    runtimeState: VpnRuntimeState,
    selectedNodeName: String?,
    selectedProtocolBadge: String?,
    proxyOnlyMode: Boolean,
    onToggleConnect: () -> Unit,
    onRequestImport: () -> Unit,
    modifier: Modifier = Modifier
) {
    val copy = formatHorizontalTubeStatus(
        status = runtimeState.status,
        activeNodeName = runtimeState.activeNodeName,
        activeProtocolBadge = runtimeState.activeNodeProtocol,
        selectedNodeName = selectedNodeName,
        selectedProtocolBadge = selectedProtocolBadge,
        uplinkBps = runtimeState.uplinkSpeedBps,
        downlinkBps = runtimeState.downlinkSpeedBps,
        proxyOnlyMode = proxyOnlyMode,
        lastError = runtimeState.lastError
    )
    val reduceMotion = rememberReduceMotionState()
    val playLoop = copy.particlesRunning && !reduceMotion

    Box(
        modifier = modifier
            .aspectRatio(TUBE_FRAME_ASPECT)
            .clip(RoundedCornerShape(50))
    ) {
        Image(
            painter = painterResource(R.drawable.horizontal_glass_tube_still),
            contentDescription = null,
            contentScale = ContentScale.FillBounds,
            modifier = Modifier.fillMaxSize()
        )
        if (playLoop) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { context -> CapsuleTubeVideoHost(context) }
            )
        }
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val sideInset = (maxHeight * 0.30f).coerceIn(16.dp, 36.dp)
            val verticalInset = (maxHeight * 0.12f).coerceIn(8.dp, 16.dp)
            val iconSize = (maxHeight * 0.50f).coerceIn(40.dp, 64.dp)
            val narrow = maxWidth < 360.dp
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = maxHeight * 0.12f, vertical = maxHeight * 0.08f)
                    .clip(RoundedCornerShape(50))
                    .background(Color(0x22120A28))
            )
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = sideInset, vertical = verticalInset),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val toggleInteraction = remember { MutableInteractionSource() }
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .semantics {
                            contentDescription = "玻璃试管主体，点击切换连接"
                            stateDescription = copy.statusPill
                        }
                        .clickable(
                            interactionSource = toggleInteraction,
                            indication = null,
                            role = Role.Button,
                            onClickLabel = "切换连接状态",
                            onClick = onToggleConnect
                        ),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    BlackBrandLogo(size = iconSize)
                    Spacer(modifier = Modifier.width(if (narrow) 8.dp else 10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = copy.title,
                            color = TubeTitleColor,
                            fontSize = if (narrow) 13.sp else 15.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(modifier = Modifier.height(3.dp))
                        Text(
                            text = copy.speedLine,
                            color = TubeSpeedColor,
                            fontSize = if (narrow) 12.sp else 13.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(modifier = Modifier.height(3.dp))
                        Text(
                            text = copy.protocolLine,
                            color = TubeProtocolColor,
                            fontSize = if (narrow) 10.5.sp else 11.5.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Spacer(modifier = Modifier.width(8.dp))
                Column(
                    modifier = Modifier.fillMaxHeight(),
                    horizontalAlignment = Alignment.End,
                    verticalArrangement = Arrangement.SpaceBetween
                ) {
                    TubeStatusPill(text = copy.statusPill)
                    TubeActionButton(
                        label = copy.actionLabel,
                        enabled = copy.actionEnabled,
                        onClick = if (copy.actionImportsNode) onRequestImport else onToggleConnect
                    )
                }
            }
        }
    }
}

@Composable
private fun TubeStatusPill(text: String) {
    Text(
        text = text,
        color = TubePillTextColor,
        fontSize = 10.5.sp,
        fontWeight = FontWeight.Bold,
        maxLines = 1,
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(Color(0x66301A62))
            .border(0.8.dp, Color(0xB89F8CFF), RoundedCornerShape(10.dp))
            .padding(horizontal = 8.dp, vertical = 3.dp)
    )
}

@Composable
private fun TubeActionButton(
    label: String,
    enabled: Boolean,
    onClick: () -> Unit
) {
    Text(
        text = label,
        color = Color.White,
        fontSize = 12.sp,
        fontWeight = FontWeight.Bold,
        maxLines = 1,
        modifier = Modifier
            .widthIn(min = 76.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(TubeActionBrush)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 7.dp)
    )
}

/**
 * 横向玻璃管视频。只在这个 View 挂到窗口上时播放，离开窗口即释放，避免断开后仍在循环。
 */
private class CapsuleTubeVideoHost(context: Context) : FrameLayout(context) {
    private val textureView: TextureView
    private var player: MediaPlayer? = null
    private var surface: Surface? = null
    private var sourceSet = false
    private var prepared = false
    private var released = false
    private var lifecycleOwner: LifecycleOwner? = null
    private val lifecycleObserver = LifecycleEventObserver { _, event ->
        when (event) {
            Lifecycle.Event.ON_START -> startIfResumed()
            Lifecycle.Event.ON_STOP -> pausePlayback()
            else -> Unit
        }
    }
    private val surfaceListener = object : TextureView.SurfaceTextureListener {
        override fun onSurfaceTextureAvailable(surfaceTexture: SurfaceTexture, width: Int, height: Int) {
            arm(surfaceTexture)
        }

        override fun onSurfaceTextureSizeChanged(surfaceTexture: SurfaceTexture, width: Int, height: Int) = Unit

        override fun onSurfaceTextureDestroyed(surfaceTexture: SurfaceTexture): Boolean {
            runCatching { player?.setSurface(null) }
            surface?.release()
            surface = null
            return false
        }

        override fun onSurfaceTextureUpdated(surfaceTexture: SurfaceTexture) = Unit
    }

    init {
        textureView = TextureView(context).apply {
            isOpaque = false
            alpha = 0f
            surfaceTextureListener = surfaceListener
        }
        addView(
            textureView,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        )
        clipToOutline = true
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, view.height / 2f)
            }
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        invalidateOutline()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        released = false
        ensureLifecycle()
        textureView.surfaceTexture?.let { arm(it) }
        if (lifecycleOwner == null) {
            post {
                if (!isAttachedToWindow) return@post
                ensureLifecycle()
                textureView.surfaceTexture?.let { arm(it) }
            }
        }
    }

    override fun onDetachedFromWindow() {
        lifecycleOwner?.lifecycle?.removeObserver(lifecycleObserver)
        lifecycleOwner = null
        releasePlayback()
        super.onDetachedFromWindow()
    }

    private fun ensureLifecycle() {
        val owner = findViewTreeLifecycleOwner() ?: return
        if (lifecycleOwner === owner) return
        lifecycleOwner?.lifecycle?.removeObserver(lifecycleObserver)
        lifecycleOwner = owner
        owner.lifecycle.addObserver(lifecycleObserver)
        startIfResumed()
    }

    private fun arm(surfaceTexture: SurfaceTexture) {
        if (released) return
        ensureLifecycle()
        val playbackSurface = Surface(surfaceTexture)
        surface?.release()
        surface = playbackSurface
        val mp = player ?: MediaPlayer().also { player = it }
        if (!sourceSet) {
            val opened = runCatching {
                val afd = resources.openRawResourceFd(R.raw.horizontal_glass_tube)
                try {
                    mp.setDataSource(afd.fileDescriptor, afd.startOffset, afd.length)
                } finally {
                    afd.close()
                }
            }
            if (opened.isFailure) return
            sourceSet = true
            runCatching { mp.setSurface(playbackSurface) }
            mp.isLooping = true
            mp.setVolume(0f, 0f)
            mp.setOnPreparedListener {
                if (released || player !== mp) return@setOnPreparedListener
                prepared = true
                startIfResumed()
            }
            mp.setOnInfoListener { _, what, _ ->
                if (what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) {
                    textureView.post { textureView.alpha = 1f }
                }
                false
            }
            mp.setOnErrorListener { _, _, _ ->
                prepared = false
                textureView.post { textureView.alpha = 0f }
                true
            }
            textureView.alpha = 0f
            runCatching { mp.prepareAsync() }
        } else {
            runCatching { mp.setSurface(playbackSurface) }
            startIfResumed()
        }
    }

    private fun startIfResumed() {
        val mp = player ?: return
        if (released || !prepared) return
        val owner = lifecycleOwner ?: return
        if (!owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return
        runCatching {
            if (!mp.isPlaying) mp.start()
        }
    }

    private fun pausePlayback() {
        val mp = player ?: return
        if (!prepared) return
        runCatching {
            if (mp.isPlaying) mp.pause()
        }
    }

    private fun releasePlayback() {
        released = true
        sourceSet = false
        prepared = false
        val mp = player
        player = null
        runCatching { mp?.setSurface(null) }
        surface?.release()
        surface = null
        runCatching { mp?.release() }
        textureView.alpha = 0f
    }
}
