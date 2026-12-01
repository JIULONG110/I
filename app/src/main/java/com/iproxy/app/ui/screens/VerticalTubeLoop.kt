package com.iproxy.app.ui.screens

import android.content.Context
import android.graphics.Outline
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.findViewTreeLifecycleOwner
import com.iproxy.app.R
import com.iproxy.app.ui.components.BlueConstellationParticlesCanvas
import com.iproxy.app.ui.components.drawGlassCapsule3D
import com.iproxy.app.ui.components.rememberReduceMotionState
import com.iproxy.app.ui.components.shouldBypassHardwareVideoPlayer

/**
 * 首页竖直玻璃试管：优先播放无声循环视频；当处于无头模拟器、UI 测试、
 * 关闭动画模式或设备解码器出错时自动无缝回退为 Compose 3D 实体玻璃与高密粒子流。
 */
@Composable
internal fun VerticalTubeLoop(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val reduceMotion = rememberReduceMotionState()
    val bypassVideo = remember(context) { shouldBypassHardwareVideoPlayer(context) }
    var videoFailed by remember { mutableStateOf(false) }

    if (bypassVideo || videoFailed) {
        Box(
            modifier = modifier
                .clip(CircleShape)
                .drawBehind {
                    drawGlassCapsule3D(
                        cornerRadiusDp = 999.dp,
                        active = true,
                        elevated = true,
                        innerBevelInsetDp = 3.5.dp
                    )
                }
        ) {
            BlueConstellationParticlesCanvas(
                reduceMotion = reduceMotion,
                isHeroTube = true,
                modifier = Modifier.fillMaxSize()
            )
        }
        return
    }

    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            VerticalTubeVideoHost(ctx) {
                videoFailed = true
            }
        }
    )
}

private class VerticalTubeVideoHost(
    context: Context,
    private val onPlaybackError: () -> Unit
) : FrameLayout(context) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val textureView: TextureView
    private var player: MediaPlayer? = null
    private var surface: Surface? = null
    private var sourceSet = false
    private var prepared = false
    private var released = false
    private var notifiedError = false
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
        addView(textureView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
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

    private fun triggerFallback() {
        if (notifiedError) return
        notifiedError = true
        releasePlayback()
        if (Looper.myLooper() == Looper.getMainLooper()) {
            onPlaybackError()
        } else {
            mainHandler.post { onPlaybackError() }
        }
    }

    private fun arm(surfaceTexture: SurfaceTexture) {
        if (released || notifiedError) return
        ensureLifecycle()
        val playbackSurface = Surface(surfaceTexture)
        surface?.release()
        surface = playbackSurface
        val mp = player ?: MediaPlayer().also { player = it }
        if (!sourceSet) {
            val opened = runCatching {
                val afd = resources.openRawResourceFd(R.raw.vertical_glass_tube)
                try {
                    mp.setDataSource(afd.fileDescriptor, afd.startOffset, afd.length)
                } finally {
                    afd.close()
                }
            }
            if (opened.isFailure) {
                triggerFallback()
                return
            }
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
                triggerFallback()
                true
            }
            textureView.alpha = 0f
            runCatching { mp.prepareAsync() }.onFailure { triggerFallback() }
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
