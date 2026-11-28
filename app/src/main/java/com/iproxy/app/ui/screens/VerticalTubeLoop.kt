package com.iproxy.app.ui.screens

import android.content.Context
import android.graphics.Outline
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.findViewTreeLifecycleOwner
import com.iproxy.app.R

/**
 * 首页竖直玻璃试管视频。无声循环，离开窗口即释放。
 */
@Composable
internal fun VerticalTubeLoop(modifier: Modifier = Modifier) {
    AndroidView(
        modifier = modifier,
        factory = { context -> VerticalTubeVideoHost(context) }
    )
}

private class VerticalTubeVideoHost(context: Context) : FrameLayout(context) {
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

    private fun arm(surfaceTexture: SurfaceTexture) {
        if (released) return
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
