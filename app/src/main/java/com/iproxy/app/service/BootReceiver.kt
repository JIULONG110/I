package com.iproxy.app.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.VpnService
import com.iproxy.app.data.local.AppStorage

/**
 * 开机自动连接：收到 BOOT_COMPLETED 后，若用户开启了“开机自动连接”且已有
 * 上次选中的节点、且 VPN 授权仍有效，直接拉起 IVpnService。
 * 只做 MMKV 同步读 + startForegroundService，不做任何网络请求或核心初始化。
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val storage = AppStorage(context.applicationContext)
        if (!storage.readSettingsSnapshotSync().autoBootConnect) return
        if (storage.getSelectedNodeSync() == null) return
        if (VpnService.prepare(context) != null) return
        IVpnService.start(context)
    }
}
