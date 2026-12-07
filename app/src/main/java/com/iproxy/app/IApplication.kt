package com.iproxy.app

import android.app.Application
import android.os.Build
import com.iproxy.app.worker.SubscriptionSyncWorker
import com.iproxy.app.service.IVpnService
import com.iproxy.app.service.VpnCoreSwitcher
import com.tencent.mmkv.MMKV
import java.io.File

/**
 * 应用程序入口：初始化多进程 MMKV 存储并注册定时订阅同步任务
 */
class IApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        val processName = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            getProcessName()
        } else {
            runCatching { File("/proc/self/cmdline").readText().trim('\u0000') }.getOrNull()
        }
        if (processName != null && processName != packageName) return
        MMKV.initialize(this)
        IVpnService.restoreRuntimeState(this)
        VpnCoreSwitcher.resumePending(this)
        SubscriptionSyncWorker.schedule(this, intervalHours = 12L)
    }
}
