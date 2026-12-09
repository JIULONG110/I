package com.iproxy.app.core.singbox

import android.net.Network
import android.net.VpnService
import android.os.ParcelFileDescriptor
import com.iproxy.app.BuildConfig
import io.nekohasekai.libbox.CommandServer
import io.nekohasekai.libbox.CommandServerHandler
import io.nekohasekai.libbox.Libbox
import io.nekohasekai.libbox.OverrideOptions
import io.nekohasekai.libbox.SetupOptions
import io.nekohasekai.libbox.SystemProxyStatus

/** 官方 libbox 的应用内实例。支持 Android 原生 TUN 直通与本地 SOCKS/HTTP 入站。 */
internal class SingBoxEngine(
    private val service: VpnService,
    physicalNetwork: () -> Network?,
    tunFdProvider: () -> ParcelFileDescriptor?,
    private val onUnexpectedStop: () -> Unit
) {
    private val platform = SingBoxPlatform(service, physicalNetwork, tunFdProvider)
    private var server: CommandServer? = null

    fun start(config: String) {
        ensureSetup()
        Libbox.checkConfig(config)
        val handler = object : CommandServerHandler {
            override fun serviceStop() = onUnexpectedStop()
            override fun serviceReload() = Unit
            override fun getSystemProxyStatus(): SystemProxyStatus? = null
            override fun setSystemProxyEnabled(enabled: Boolean) = Unit
            override fun triggerNativeCrash(): Unit = error("禁用原生崩溃触发")
            override fun writeDebugMessage(message: String) = Unit
            override fun connectSSHAgent(): Int = error("未启用 SSH Agent")
        }
        val instance = CommandServer(handler, platform)
        try {
            instance.start()
            instance.startOrReloadService(config, OverrideOptions())
            server = instance
        } catch (t: Throwable) {
            instance.close()
            throw t
        }
    }

    fun updateDefaultNetwork() = platform.updateDefaultNetwork()

    fun stop() {
        val old = server ?: return
        server = null
        runCatching { old.closeService() }
        old.close()
    }

    companion object {
        @Volatile private var setupDone = false
        val version: String get() = Libbox.version()

        @Synchronized
        private fun VpnService.ensureSetup() {
            if (setupDone) return
            val root = filesDir.resolve("sing-box").apply { mkdirs() }
            val work = root.resolve("work").apply { mkdirs() }
            val temp = cacheDir.resolve("sing-box").apply { mkdirs() }
            Libbox.setup(SetupOptions().apply {
                basePath = root.absolutePath
                workingPath = work.absolutePath
                tempPath = temp.absolutePath
                logMaxLines = 200
                debug = BuildConfig.DEBUG
                crashReportSource = "I"
                appVersion = BuildConfig.VERSION_CODE.toString()
                appMarketingVersion = BuildConfig.VERSION_NAME
            })
            setupDone = true
        }
    }

    private fun ensureSetup() = service.ensureSetup()
}
