package com.iproxy.app.ui.components

import android.content.Context
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.Surface
import android.view.TextureView
import android.widget.FrameLayout
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.findViewTreeLifecycleOwner
import com.iproxy.app.R
import kotlinx.coroutines.delay

/**
 * 判断当前是否应跳过硬件/软件视频解码、无缝回退为轻量化 Compose 粒子与品牌落地：
 * 用于 UI 测试环境、无头模拟器（避免 SwiftShader 解码器假死崩溃）以及关闭系统动画的省电/无障碍模式。
 */
internal fun shouldBypassHardwareVideoPlayer(context: Context): Boolean {
    val isInstrumentation = runCatching {
        val clazz = Class.forName("androidx.test.platform.app.InstrumentationRegistry")
        clazz.getMethod("getInstrumentation").invoke(null) != null
    }.getOrDefault(false)
    if (isInstrumentation) return true

    val isEmulator = Build.HARDWARE.contains("ranchu", ignoreCase = true) ||
        Build.HARDWARE.contains("goldfish", ignoreCase = true) ||
        Build.FINGERPRINT.startsWith("generic", ignoreCase = true) ||
        Build.FINGERPRINT.startsWith("unknown", ignoreCase = true) ||
        Build.PRODUCT.contains("sdk_gphone", ignoreCase = true) ||
        Build.MODEL.contains("Emulator", ignoreCase = true) ||
        Build.MODEL.contains("Android SDK built for", ignoreCase = true)
    if (isEmulator) return true

    return runCatching {
        Settings.Global.getFloat(
            context.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            1f
        ) == 0f
    }.getOrDefault(false)
}

/**
 * Plays the approved cold-open splash at most once per process.
 * A warm start (the process is still alive) does not replay it.
 */
internal object ColdOpenSplashGate {
    @Volatile
    var finished: Boolean = false
}

/**
 * Full-screen playback of the first 2 seconds of res/raw/open_splash.
 * The rest of the clip is not played. [onFinished] then opens the normal UI.
 */
@Composable
internal fun ColdOpenSplash(onFinished: () -> Unit) {
    val context = LocalContext.current
    val bypassVideo = remember(context) { shouldBypassHardwareVideoPlayer(context) }

    if (bypassVideo) {
        LaunchedEffect(Unit) {
            delay(120L)
            onFinished()
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black),
            contentAlignment = Alignment.Center
        ) {
            BlackBrandLogo(size = 72.dp)
        }
        return
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                ColdOpenSplashHost(ctx, onFinished)
            }
        )
    }
}

private class ColdOpenSplashHost(
    context: Context,
    private val onFinished: () -> Unit
) : FrameLayout(context) {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val textureView: TextureView
    private var player: MediaPlayer? = null
    private var surface: Surface? = null
    private var sourceSet = false
    private var prepared = false
    private var released = false
    private var completed = false
    private var pausedByLifecycle = false
    private var videoWidth = 0
    private var videoHeight = 0
    private var playbackStartedAt = 0L
    private var pausedAt = 0L
    private var lifecycleOwner: androidx.lifecycle.LifecycleOwner? = null
    private val lifecycleObserver = LifecycleEventObserver { _, event ->
        when (event) {
            Lifecycle.Event.ON_START -> resumeIfNeeded()
            Lifecycle.Event.ON_STOP -> pauseForBackground()
            else -> Unit
        }
    }

    private val prepareWatchdog = Runnable {
        if (!prepared && !completed) finishOnce()
    }
    private val safety = Runnable { checkClipLimit() }

    private fun checkClipLimit() {
        if (completed || released) return
        if (pausedByLifecycle) {
            mainHandler.postDelayed(safety, 100L)
            return
        }
        val positionMs: Int = try {
            player?.currentPosition ?: 0
        } catch (_: RuntimeException) {
            0
        }
        val elapsed = if (playbackStartedAt == 0L) 0L else SystemClock.uptimeMillis() - playbackStartedAt
        val reachedClip = positionMs >= SPLASH_LIMIT_MS
        // Only a stuck player hits this. Normal playback stops on the 2000ms media position.
        val playbackStuck = playbackStartedAt != 0L && positionMs < SPLASH_LIMIT_MS &&
            elapsed >= SPLASH_LIMIT_MS + CLIP_GRACE_MS
        if (reachedClip || playbackStuck) {
            runCatching {
                player?.setVolume(0f, 0f)
                if (player?.isPlaying == true) player?.pause()
            }
            Log.i(TAG, "cold-open splash stopped at ${positionMs}ms (limit ${SPLASH_LIMIT_MS}ms)")
            finishOnce()
        } else {
            val remain = (SPLASH_LIMIT_MS - positionMs).coerceIn(40, 200)
            mainHandler.postDelayed(safety, remain.toLong())
        }
    }

    private val surfaceListener = object : TextureView.SurfaceTextureListener {
        override fun onSurfaceTextureAvailable(surfaceTexture: SurfaceTexture, width: Int, height: Int) {
            arm(surfaceTexture)
        }

        override fun onSurfaceTextureSizeChanged(surfaceTexture: SurfaceTexture, width: Int, height: Int) {
            applyCenterInside()
        }

        override fun onSurfaceTextureDestroyed(surfaceTexture: SurfaceTexture): Boolean {
            runCatching { player?.setSurface(null) }
            surface?.release()
            surface = null
            return true
        }

        override fun onSurfaceTextureUpdated(surfaceTexture: SurfaceTexture) = Unit
    }

    init {
        setBackgroundColor(android.graphics.Color.BLACK)
        textureView = TextureView(context).apply {
            isOpaque = false
            alpha = 0f
            surfaceTextureListener = surfaceListener
        }
        addView(textureView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        mainHandler.postDelayed(prepareWatchdog, PREPARE_WATCHDOG_MS)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        applyCenterInside()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        ensureLifecycle()
        if (lifecycleOwner == null) {
            post {
                if (!isAttachedToWindow) return@post
                ensureLifecycle()
            }
        }
    }

    override fun onDetachedFromWindow() {
        lifecycleOwner?.lifecycle?.removeObserver(lifecycleObserver)
        lifecycleOwner = null
        mainHandler.removeCallbacks(prepareWatchdog)
        mainHandler.removeCallbacks(safety)
        releasePlayback()
        super.onDetachedFromWindow()
    }

    private fun ensureLifecycle() {
        val owner = findViewTreeLifecycleOwner() ?: return
        if (lifecycleOwner === owner) return
        lifecycleOwner?.lifecycle?.removeObserver(lifecycleObserver)
        lifecycleOwner = owner
        owner.lifecycle.addObserver(lifecycleObserver)
    }

    private fun pauseForBackground() {
        pausedByLifecycle = true
        if (pausedAt == 0L) pausedAt = SystemClock.uptimeMillis()
        val mp = player ?: return
        if (!prepared || completed) return
        runCatching {
            if (mp.isPlaying) mp.pause()
        }
    }

    private fun resumeIfNeeded() {
        if (pausedAt != 0L && playbackStartedAt != 0L) {
            playbackStartedAt += SystemClock.uptimeMillis() - pausedAt
        }
        pausedAt = 0L
        pausedByLifecycle = false
        val mp = player ?: return
        if (!prepared || completed || released) return
        val owner = lifecycleOwner
        if (owner != null && !owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return
        runCatching {
            if (!mp.isPlaying) mp.start()
        }
    }

    private fun arm(surfaceTexture: SurfaceTexture) {
        if (released || completed) return
        val playbackSurface = Surface(surfaceTexture)
        surface?.release()
        surface = playbackSurface
        val mp = player ?: MediaPlayer().also { created ->
            created.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                    .build()
            )
            player = created
        }
        runCatching { mp.setSurface(playbackSurface) }
        if (sourceSet) return
        val opened = runCatching {
            val afd = resources.openRawResourceFd(R.raw.open_splash)
            try {
                mp.setDataSource(afd.fileDescriptor, afd.startOffset, afd.length)
            } finally {
                afd.close()
            }
        }
        if (opened.isFailure) {
            finishOnce()
            return
        }
        sourceSet = true
        mp.isLooping = false
        mp.setOnVideoSizeChangedListener { _, width, height ->
            if (width > 0 && height > 0) {
                videoWidth = width
                videoHeight = height
                applyCenterInside()
            }
        }
        mp.setOnPreparedListener {
            if (released || completed || player !== mp) return@setOnPreparedListener
            prepared = true
            mainHandler.removeCallbacks(prepareWatchdog)
            if (mp.videoWidth > 0 && mp.videoHeight > 0) {
                videoWidth = mp.videoWidth
                videoHeight = mp.videoHeight
            }
            applyCenterInside()
            playbackStartedAt = SystemClock.uptimeMillis()
            if (!pausedByLifecycle) {
                runCatching { mp.start() }
            }
            mainHandler.post(safety)
        }
        mp.setOnInfoListener { _, what, _ ->
            if (what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) {
                textureView.alpha = 1f
            }
            false
        }
        mp.setOnCompletionListener {
            if (player !== mp) return@setOnCompletionListener
            Log.i(TAG, "cold-open splash completed durationMs=${runCatching { mp.duration }.getOrDefault(-1)}")
            finishOnce()
        }
        mp.setOnErrorListener { _, what, extra ->
            Log.w(TAG, "cold-open splash playback error what=$what extra=$extra")
            finishOnce()
            true
        }
        runCatching { mp.prepareAsync() }.onFailure {
            finishOnce()
        }
    }

    private fun applyCenterInside() {
        val viewWidth = textureView.width
        val viewHeight = textureView.height
        if (viewWidth <= 0 || viewHeight <= 0 || videoWidth <= 0 || videoHeight <= 0) return
        val videoAspect = videoWidth.toFloat() / videoHeight.toFloat()
        val viewAspect = viewWidth.toFloat() / viewHeight.toFloat()
        val scaleX: Float
        val scaleY: Float
        if (videoAspect > viewAspect) {
            scaleX = 1f
            scaleY = viewAspect / videoAspect
        } else {
            scaleX = videoAspect / viewAspect
            scaleY = 1f
        }
        val matrix = Matrix()
        matrix.setScale(scaleX, scaleY, viewWidth / 2f, viewHeight / 2f)
        textureView.setTransform(matrix)
    }

    private fun finishOnce() {
        if (completed) return
        completed = true
        mainHandler.removeCallbacks(prepareWatchdog)
        mainHandler.removeCallbacks(safety)
        if (Looper.myLooper() == Looper.getMainLooper()) {
            onFinished()
        } else {
            mainHandler.post { onFinished() }
        }
    }

    private fun releasePlayback() {
        released = true
        val mp = player
        player = null
        runCatching { mp?.setSurface(null) }
        surface?.release()
        surface = null
        runCatching { mp?.release() }
    }

    private companion object {
        const val TAG = "ColdOpenSplash"
        const val PREPARE_WATCHDOG_MS = 8_000L
        const val SPLASH_LIMIT_MS = 2_000
        const val CLIP_GRACE_MS = 2_000L
    }
}
