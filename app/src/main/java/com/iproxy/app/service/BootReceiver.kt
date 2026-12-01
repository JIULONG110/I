package com.iproxy.app.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.VpnService
import com.iproxy.app.core.util.CoreLogBuffer
import com.iproxy.app.data.local.AppStorage

/**
 * 开机自动连接：收到 BOOT_COMPLETED 后，若用户开启了“开机自动连接”且已有
 * 上次选中的节点、且 VPN 授权仍有效，安全拉起 IVpnService。
 * 在 Android 14/15 后台 FGS 启动受限时自动捕获异常并降级发送一键连接通知，绝不崩溃。
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val appContext = context.applicationContext
        val storage = AppStorage(appContext)
        if (!storage.readSettingsSnapshotSync().autoBootConnect) return
        if (storage.getSelectedNodeSync() == null) return
        if (VpnService.prepare(appContext) != null) return
        try {
            IVpnService.start(appContext)
        } catch (t: Throwable) {
            CoreLogBuffer.e("BootReceiver", "开机自动启动前台 VPN 服务受限，转为通知一键重连", t)
            IVpnService.postBootConnectFallbackNotification(appContext)
        }
    }
}
