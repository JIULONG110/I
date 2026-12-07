package com.iproxy.app.service

import android.content.Context
import android.net.VpnService
import android.os.Process
import com.iproxy.app.core.util.CoreLogBuffer
import com.iproxy.app.data.local.AppStorage
import com.iproxy.app.data.model.ProxyCore
import com.iproxy.app.data.model.VpnRuntimeState
import com.iproxy.app.data.model.VpnStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean

/** Keeps the UI process alive while recycling the process that owns the native core. */
object VpnCoreSwitcher {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val switching = AtomicBoolean(false)

    fun isSwitching(): Boolean = switching.get()

    fun request(context: Context, previousCore: ProxyCore, reconnect: Boolean): Boolean {
        if (!switching.compareAndSet(false, true)) return false
        val app = context.applicationContext
        try {
            VpnProcessBridge.savePendingSwitch(app, VpnProcessBridge.PendingSwitch(previousCore, reconnect))
        } catch (error: Throwable) {
            switching.set(false)
            CoreLogBuffer.e("CoreSwitch", "无法保存切换状态", error)
            return false
        }
        launchSwitch(app, previousCore, reconnect)
        return true
    }

    /** Continues an interrupted switch when the UI process is recreated. */
    fun resumePending(context: Context) {
        if (!switching.compareAndSet(false, true)) return
        val app = context.applicationContext
        val pending = VpnProcessBridge.pendingSwitch(app)
        if (pending == null || pending.recoveryAttempts >= 2) {
            VpnProcessBridge.clearPendingSwitch(app)
            switching.set(false)
            return
        }
        VpnProcessBridge.savePendingSwitch(app, pending.copy(recoveryAttempts = pending.recoveryAttempts + 1))
        launchSwitch(app, pending.previousCore, pending.reconnect)
    }

    private fun launchSwitch(app: Context, previousCore: ProxyCore, reconnect: Boolean) {
        scope.launch {
            try {
                switch(app, previousCore, reconnect)
            } catch (error: Throwable) {
                CoreLogBuffer.e("CoreSwitch", "内核切换失败", error)
                try {
                    AppStorage(app).updateSettings { it.copy(proxyCore = previousCore) }
                } catch (restoreError: Throwable) {
                    CoreLogBuffer.e("CoreSwitch", "恢复原内核设置失败", restoreError)
                }
                IVpnService.acceptRemoteState(VpnRuntimeState(
                    status = VpnStatus.ERROR,
                    lastError = "内核切换失败：${error.message ?: "请重试"}"
                ))
            } finally {
                VpnProcessBridge.clearPendingSwitch(app)
                switching.set(false)
            }
        }
    }

    private suspend fun switch(context: Context, previousCore: ProxyCore, reconnect: Boolean) {
        VpnProcessBridge.advanceEpoch(context)
        if (reconnect) IVpnService.showSwitchingState()
        stopOldProcess(context)
        if (!reconnect) {
            IVpnService.acceptRemoteState(VpnRuntimeState())
            return
        }

        val newResult = connectAndAwait(context)
        if (newResult == VpnStatus.CONNECTED) return

        val newError = IVpnService.runtimeState.value.lastError ?: "连接超时"
        CoreLogBuffer.w("CoreSwitch", "新内核连接失败：$newError；尝试恢复原内核")
        VpnProcessBridge.advanceEpoch(context)
        IVpnService.showSwitchingState()
        stopOldProcess(context)
        withContext(Dispatchers.IO) {
            AppStorage(context).updateSettings { it.copy(proxyCore = previousCore) }
        }
        val rollback = connectAndAwait(context)
        if (rollback == VpnStatus.CONNECTED) {
            CoreLogBuffer.w("CoreSwitch", "新内核连接失败，已恢复原内核：$newError")
        } else {
            IVpnService.acceptRemoteState(VpnRuntimeState(
                status = VpnStatus.ERROR,
                lastError = "切换失败且恢复连接未成功：$newError"
            ))
        }
    }

    private suspend fun connectAndAwait(context: Context): VpnStatus? {
        val settings = AppStorage(context).readSettingsSnapshotSync()
        if (!settings.proxyOnlyMode && VpnService.prepare(context) != null) {
            IVpnService.acceptRemoteState(VpnRuntimeState(
                status = VpnStatus.ERROR,
                lastError = "VPN 授权已失效，请重新授权后连接"
            ))
            return VpnStatus.ERROR
        }
        try {
            IVpnService.start(context)
        } catch (error: Throwable) {
            IVpnService.acceptRemoteState(VpnRuntimeState(
                status = VpnStatus.ERROR,
                lastError = "无法启动 VPN 服务：${error.message ?: "系统拒绝启动"}"
            ))
            return VpnStatus.ERROR
        }
        val result = withTimeoutOrNull(35_000L) {
            IVpnService.runtimeState.first {
                it.status == VpnStatus.CONNECTED || it.status == VpnStatus.ERROR ||
                    it.status == VpnStatus.DISCONNECTED
            }
        }
        return result?.status
    }

    private suspend fun stopOldProcess(context: Context) {
        val oldPid = VpnProcessBridge.vpnProcessPid(context) ?: return
        runCatching { IVpnService.stopForCoreSwitch(context) }
            .onFailure { CoreLogBuffer.w("CoreSwitch", "请求旧内核退出失败：${it.message}") }
        val stopped = withTimeoutOrNull(8_000L) {
            while (VpnProcessBridge.vpnProcessPid(context) == oldPid) delay(50)
            true
        } == true
        if (stopped) return
        // The PID was verified as this app's :vpn process; never terminate the UI process.
        if (VpnProcessBridge.vpnProcessPid(context) == oldPid && oldPid != Process.myPid()) {
            Process.killProcess(oldPid)
        }
        val killed = withTimeoutOrNull(2_000L) {
            while (VpnProcessBridge.vpnProcessPid(context) == oldPid) delay(50)
            true
        } == true
        check(killed) { "旧内核进程未退出" }
    }
}
