package com.iproxy.app.service

import android.app.ActivityManager
import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Process
import com.google.gson.Gson
import com.iproxy.app.core.util.CoreLogBuffer
import com.iproxy.app.data.model.ProxyCore
import com.iproxy.app.data.model.VpnRuntimeState
import com.tencent.mmkv.MMKV
import java.io.File

/** Shares VPN state with the UI process without loading either Go runtime there. */
internal object VpnProcessBridge {
    const val PROCESS_SUFFIX = ":vpn"
    private const val STORE_ID = "vpn_process_bridge"
    private const val KEY_EPOCH = "epoch"
    private const val KEY_STATE = "state"
    private const val KEY_STATE_ENVELOPE = "state_envelope"
    private const val KEY_PID = "pid"
    private const val KEY_STATE_EPOCH = "state_epoch"
    private const val KEY_PENDING_SWITCH = "pending_switch"
    private const val KEY_CONNECTION_DESIRED = "connection_desired"
    private const val ACTION_STATE = "com.iproxy.app.VPN_STATE"
    private const val ACTION_LOG = "com.iproxy.app.VPN_LOG"
    private const val ACTION_SWITCH_EXITING = "com.iproxy.app.VPN_SWITCH_EXITING"
    private const val EXTRA_EPOCH = "epoch"
    private const val EXTRA_STATE = "state"
    private const val EXTRA_LEVEL = "level"
    private const val EXTRA_TAG = "tag"
    private const val EXTRA_MESSAGE = "message"
    private val gson = Gson()

    data class PendingSwitch(
        val previousCore: ProxyCore,
        val reconnect: Boolean,
        val recoveryAttempts: Int = 0
    )

    private data class PublishedStateEnvelope(
        val epoch: Long,
        val pid: Int,
        val state: VpnRuntimeState
    )

    private fun store(context: Context): MMKV {
        MMKV.initialize(context.applicationContext)
        return MMKV.mmkvWithID(STORE_ID, MMKV.MULTI_PROCESS_MODE)
    }

    fun epoch(context: Context): Long = store(context).decodeLong(KEY_EPOCH, 0L)

    /** Defaults to true so an existing installed session keeps its pre-upgrade behavior. */
    fun connectionDesired(context: Context): Boolean =
        store(context).decodeBool(KEY_CONNECTION_DESIRED, true)

    fun setConnectionDesired(context: Context, desired: Boolean) {
        store(context).encode(KEY_CONNECTION_DESIRED, desired)
    }

    fun advanceEpoch(context: Context): Long {
        val next = epoch(context) + 1L
        store(context).encode(KEY_EPOCH, next)
        return next
    }

    fun savePendingSwitch(context: Context, pending: PendingSwitch) {
        store(context).encode(KEY_PENDING_SWITCH, gson.toJson(pending))
    }

    fun pendingSwitch(context: Context): PendingSwitch? = runCatching {
        store(context).decodeString(KEY_PENDING_SWITCH)?.let {
            gson.fromJson(it, PendingSwitch::class.java)
        }
    }.getOrNull()

    fun clearPendingSwitch(context: Context) {
        store(context).removeValueForKey(KEY_PENDING_SWITCH)
    }

    fun announceSwitchExit(context: Context) {
        context.sendBroadcast(Intent(context, VpnProcessEventReceiver::class.java).apply {
            action = ACTION_SWITCH_EXITING
        })
    }

    fun publishState(context: Context, state: VpnRuntimeState, epoch: Long) {
        val pid = Process.myPid()
        val envelopeJson = gson.toJson(PublishedStateEnvelope(epoch = epoch, pid = pid, state = state))
        val json = gson.toJson(state)
        // 先单 key 原子写入完整信封，彻底消除并发跨进程读到半更新撕裂状态的竞态
        store(context).encode(KEY_STATE_ENVELOPE, envelopeJson)
        context.sendBroadcast(Intent(context, VpnProcessEventReceiver::class.java).apply {
            action = ACTION_STATE
            putExtra(EXTRA_EPOCH, epoch)
            putExtra(EXTRA_STATE, json)
        })
    }

    fun publishLog(context: Context, level: String, tag: String, message: String) {
        context.sendBroadcast(Intent(context, VpnProcessEventReceiver::class.java).apply {
            action = ACTION_LOG
            putExtra(EXTRA_LEVEL, level)
            putExtra(EXTRA_TAG, tag)
            putExtra(EXTRA_MESSAGE, message.take(3_000))
        })
    }

    fun restoredState(context: Context): VpnRuntimeState {
        val kv = store(context)
        val currentEpoch = epoch(context)
        kv.decodeString(KEY_STATE_ENVELOPE)?.let { rawEnvelope ->
            val envelope = runCatching {
                gson.fromJson(rawEnvelope, PublishedStateEnvelope::class.java)
            }.getOrNull()
            if (envelope != null &&
                envelope.epoch == currentEpoch &&
                envelope.pid > 0 &&
                isVpnProcessAlive(context, envelope.pid)
            ) {
                return envelope.state
            }
            return VpnRuntimeState()
        }
        if (kv.decodeLong(KEY_STATE_EPOCH, -1L) != currentEpoch) return VpnRuntimeState()
        val pid = kv.decodeInt(KEY_PID, -1)
        if (pid <= 0 || !isVpnProcessAlive(context, pid)) return VpnRuntimeState()
        return runCatching {
            gson.fromJson(kv.decodeString(KEY_STATE), VpnRuntimeState::class.java)
        }.getOrNull() ?: VpnRuntimeState()
    }

    fun vpnProcessPid(context: Context): Int? {
        val manager = context.getSystemService(ActivityManager::class.java) ?: return null
        return manager.runningAppProcesses?.firstOrNull {
            it.processName == context.packageName + PROCESS_SUFFIX && it.uid == Process.myUid()
        }?.pid
    }

    fun isCurrentVpnProcess(context: Context): Boolean {
        val name = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            Application.getProcessName()
        } else {
            runCatching { File("/proc/self/cmdline").readText().trim('\u0000') }.getOrNull()
        }
        return name == context.packageName + PROCESS_SUFFIX
    }

    private fun isVpnProcessAlive(context: Context, pid: Int): Boolean = vpnProcessPid(context) == pid

    fun decodeState(json: String?): VpnRuntimeState? = runCatching {
        gson.fromJson(json, VpnRuntimeState::class.java)
    }.getOrNull()

    internal fun receive(context: Context, intent: Intent) {
        when (intent.action) {
            ACTION_STATE -> {
                if (intent.getLongExtra(EXTRA_EPOCH, -1L) != epoch(context)) return
                decodeState(intent.getStringExtra(EXTRA_STATE))?.let { state ->
                    val old = IVpnService.runtimeState.value
                    IVpnService.acceptRemoteState(state)
                    if (old.status != state.status || old.activeNodeId != state.activeNodeId) {
                        IQuickTileService.requestTileSync(context)
                    }
                }
            }
            ACTION_LOG -> CoreLogBuffer.append(
                intent.getStringExtra(EXTRA_LEVEL).orEmpty(),
                intent.getStringExtra(EXTRA_TAG).orEmpty(),
                intent.getStringExtra(EXTRA_MESSAGE).orEmpty()
            )
            ACTION_SWITCH_EXITING -> VpnCoreSwitcher.resumePending(context)
        }
    }
}

class VpnProcessEventReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        VpnProcessBridge.receive(context, intent)
    }
}
