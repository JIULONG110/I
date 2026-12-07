package com.iproxy.app.ui.edex

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.SoundPool
import android.os.Handler
import android.os.Looper

/**
 * 只播放随设计附带的 eDEX 音效：scan / stdin / granted / denied。不播主题音乐。
 */
internal class EdexSounds(context: Context) {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private val main = Handler(Looper.getMainLooper())
    private val pool = SoundPool.Builder()
        .setMaxStreams(4)
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
        )
        .build()
    private val ids = HashMap<String, Int>()
    private val ready = HashSet<String>()
    private val pending = ArrayDeque<String>()

    init {
        pool.setOnLoadCompleteListener { _, sampleId, status ->
            if (status != 0) return@setOnLoadCompleteListener
            val name = ids.entries.firstOrNull { it.value == sampleId }?.key ?: return@setOnLoadCompleteListener
            ready += name
            if (pending.remove(name)) playNow(name)
        }
        listOf("scan", "stdin", "granted", "denied").forEach { name ->
            runCatching {
                context.assets.openFd("edex/audio/$name.wav").use { afd ->
                    ids[name] = pool.load(afd, 1)
                }
            }
        }
    }

    fun play(name: String) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            enqueue(name)
        } else {
            main.post { enqueue(name) }
        }
    }

    fun release() {
        runCatching { pool.release() }
    }

    private fun enqueue(name: String) {
        if (name !in ids) return
        if (name in ready) playNow(name) else pending.addLast(name)
    }

    private fun playNow(name: String) {
        val audio = audioManager ?: return
        if (audio.ringerMode != AudioManager.RINGER_MODE_NORMAL ||
            audio.getStreamVolume(AudioManager.STREAM_SYSTEM) == 0
        ) return
        val id = ids[name] ?: return
        pool.play(id, 1f, 1f, 1, 0, 1f)
    }
}
