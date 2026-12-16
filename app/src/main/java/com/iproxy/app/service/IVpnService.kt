package com.iproxy.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.net.TrafficStats
import android.widget.RemoteViews
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.google.gson.JsonParser
import com.iproxy.app.BuildConfig
import com.iproxy.app.R
import com.iproxy.app.core.util.CoreLogBuffer
import com.iproxy.app.core.util.FormatUtils
import com.iproxy.app.core.util.ReconnectPolicy
import com.iproxy.app.core.xray.XrayConfigGenerator
import com.iproxy.app.core.singbox.SingBoxConfigGenerator
import com.iproxy.app.core.singbox.SingBoxEngine
import com.iproxy.app.data.local.AppStorage
import com.iproxy.app.data.model.AppSettings
import com.iproxy.app.data.model.PerAppMode
import com.iproxy.app.data.model.ProxyCore
import com.iproxy.app.data.model.ProtocolType
import com.iproxy.app.data.model.RoutingMode
import com.iproxy.app.data.model.ServerNode
import com.iproxy.app.data.model.VpnRuntimeState
import com.iproxy.app.data.model.VpnStatus
import com.iproxy.app.ui.MainActivity
import com.wgtunnel.hevtunnel.TProxyService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import libv2ray.CoreCallbackHandler
import libv2ray.CoreController
import libv2ray.Libv2ray
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.atomic.AtomicLong

/**
 * 「I」核心 VPN 前台服务
 *
 * 负责协调：
 * 1. Xray-core (libv2ray) 内核初始化、配置启动与实时流量采样
 * 2. Android VpnService TUN 虚拟网卡建立、防 IPv6 直连泄漏与分应用路由规则
 * 3. hev-socks5-tunnel JNI 隧道与物理网络切换自动自愈漫游
 */
class IVpnService : VpnService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lifecycleMutex = Mutex()
    private val commandTicket = AtomicLong(0L)
    private val coreGenerationCounter = AtomicLong(0L)
    private val reconnectWakeChannel = Channel<Unit>(Channel.CONFLATED)

    private var vpnInterface: ParcelFileDescriptor? = null
    private var coreController: CoreController? = null
    private var singBoxEngine: SingBoxEngine? = null

    @Volatile private var activeCoreGeneration: Long = 0L
    @Volatile private var hevRunning = false
    private var statsJob: Job? = null
    private var reconnectJob: Job? = null
    private var networkRecoveryJob: Job? = null

    @Volatile private var reconnectLoopActive: Boolean = false
    @Volatile private var reconnectPreserveTun: Boolean = false
    @Volatile private var plannedSwitch: Boolean = false
    @Volatile private var userRequestedStop: Boolean = false

    private val networkMonitorLock = Any()
    private val physicalNetworks = LinkedHashMap<Long, Network>()
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    @Volatile private var activeUnderlyingNetwork: Network? = null
    private val networkHistory = PhysicalNetworkHistory()
    @Volatile private var lastRoamingRecoveryMs: Long = 0L

    override fun onCreate() {
        super.onCreate()
        serviceContext = applicationContext
        runtimeEpoch = VpnProcessBridge.epoch(this)
        CoreLogBuffer.setRelay { level, tag, message ->
            VpnProcessBridge.publishLog(applicationContext, level, tag, message)
        }
        ensureNotificationChannel()
        registerPhysicalNetworkMonitor()
        // 不在服务创建时预加载 Xray；连接时只加载用户选择的内核。
        CoreLogBuffer.i(TAG, "IVpnService 已创建")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CORE_SWITCH_STOP -> {
                stopForCoreSwitch()
                return START_NOT_STICKY
            }
            ACTION_STOP -> {
                val ticket = commandTicket.incrementAndGet()
                stopVpnTunnel(ticket)
                return START_NOT_STICKY
            }
            ACTION_REAPPLY -> {
                if (!VpnProcessBridge.connectionDesired(applicationContext)) {
                    stopVpnTunnel(commandTicket.incrementAndGet())
                    return START_NOT_STICKY
                }
                // 计划内重建隧道（设置变更 / 规则库更新 / 订阅同步热重载）：先置位，
                // 重启期间 shutdown 回调、看门狗与重连循环都不把它当成意外掉线或泄漏。
                userRequestedStop = false
                plannedSwitch = true
                val ticket = commandTicket.incrementAndGet()
                if (!startForegroundSafely()) return START_NOT_STICKY
                launchTunnelStart(ticket)
                return START_STICKY
            }
            ACTION_START, SERVICE_INTERFACE, null -> {
                if (!VpnProcessBridge.connectionDesired(applicationContext)) {
                    stopVpnTunnel(commandTicket.incrementAndGet())
                    return START_NOT_STICKY
                }
                userRequestedStop = false
                val ticket = commandTicket.incrementAndGet()
                if (!startForegroundSafely()) return START_NOT_STICKY
                launchTunnelStart(ticket)
                return START_STICKY
            }
        }
        return START_NOT_STICKY
    }

    /**
     * 把本次生效的 Mux / TFO 写进运行日志（分流页“运行日志”可见），方便在手机上
     * 核对配置是否真写进去了；只读已生成的配置字符串，解析失败不影响建隧道。
     */
    private fun logProxyTuning(configJson: String) {
        runCatching {
            val root = JsonParser.parseString(configJson).asJsonObject
            val outbounds = root.getAsJsonArray("outbounds") ?: return
            val proxy = outbounds.firstOrNull {
                it.isJsonObject && it.asJsonObject.get("tag")?.asString == "proxy"
            }?.asJsonObject ?: return
            val mux = proxy.getAsJsonObject("mux")
            val muxText = if (mux != null && mux.get("enabled")?.asBoolean == true) {
                "开启，并发 ${mux.get("concurrency")?.asInt ?: "?"}"
            } else {
                "关闭"
            }
            val tfo = proxy.getAsJsonObject("streamSettings")
                ?.getAsJsonObject("sockopt")
                ?.get("tcpFastOpen")?.asBoolean == true
            CoreLogBuffer.i(TAG, "Mux 多路复用：$muxText；TCP Fast Open：${if (tfo) "开启" else "关闭"}")
        }
    }

    private fun launchTunnelStart(ticket: Long) {
        serviceScope.launch {
            lifecycleMutex.withLock {
                if (userRequestedStop || commandTicket.get() != ticket ||
                    !VpnProcessBridge.connectionDesired(applicationContext)) {
                    return@withLock
                }
                try {
                    startVpnTunnelInternal(retry = false)
                } catch (error: Throwable) {
                    if (error is CancellationException) throw error
                    CoreLogBuffer.e(TAG, "启动 VPN 服务时发生未处理错误", error)
                    updateState(
                        VpnRuntimeState(
                            status = VpnStatus.ERROR,
                            lastError = error.message ?: "VPN 服务启动失败"
                        )
                    )
                    terminateServiceCleanly()
                }
            }
        }
    }

    override fun onRevoke() {
        CoreLogBuffer.w(TAG, "系统撤销了 VPN 权限，停止服务")
        VpnProcessBridge.setConnectionDesired(applicationContext, false)
        stopVpnTunnel(commandTicket.incrementAndGet())
    }

    override fun onDestroy() {
        unregisterPhysicalNetworkMonitor()
        networkRecoveryJob?.cancel()
        reconnectJob?.cancel()
        reconnectWakeChannel.close()
        stopVpnTunnelSync()
        CoreLogBuffer.setRelay(null)
        serviceContext = null
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun startVpnTunnelInternal(retry: Boolean = false) {
        if (!retry) {
            reconnectJob?.cancel()
            reconnectJob = null
            reconnectLoopActive = false
            reconnectPreserveTun = false
            userRequestedStop = false
        }

        val storage = AppStorage(applicationContext)
        val node = storage.getSelectedNodeSync()
        val settings = storage.readSettingsSnapshotSync()

        if (node == null) {
            val msg = "未选择任何可用节点，请先导入节点或订阅"
            CoreLogBuffer.e(TAG, msg)
            updateState(
                VpnRuntimeState(
                    status = VpnStatus.ERROR,
                    lastError = msg
                )
            )
            terminateServiceCleanly()
            return
        }

        val perAppPolicyError = validatePerAppPolicyError(settings, packageName) { pkg ->
            runCatching {
                packageManager.getApplicationInfo(pkg, 0)
                true
            }.getOrDefault(false)
        }
        if (perAppPolicyError != null) {
            CoreLogBuffer.e(TAG, perAppPolicyError)
            reconnectLoopActive = false
            reconnectPreserveTun = false
            stopVpnTunnelSync(resetState = false)
            updateState(
                VpnRuntimeState(
                    status = VpnStatus.ERROR,
                    activeNodeId = node.id,
                    activeNodeName = node.name,
                    activeNodeProtocol = node.badgeText(),
                    lastError = perAppPolicyError
                )
            )
            terminateServiceCleanly()
            return
        }

        // 重连只停转发层，TUN 保留；全新启动才安全关闭旧实例。
        // 只有网络锁循环才复用 TUN，无锁重连每次重建 TUN。
        if (retry && reconnectPreserveTun) {
            stopForwardingSync()
        } else {
            stopVpnTunnelSync(resetState = false)
        }

        updateState(
            VpnRuntimeState(
                status = VpnStatus.CONNECTING,
                activeNodeId = node.id,
                activeNodeName = node.name,
                activeNodeProtocol = node.badgeText(),
                reconnectAttempt = if (retry) _runtimeState.value.reconnectAttempt else 0,
                coreVersion = if (settings.proxyCore == ProxyCore.SING_BOX) "sing-box" else "Xray"
            )
        )
        proxyOnlyMode = settings.proxyOnlyMode
        refreshTubeNotification(_runtimeState.value)

        try {
            val generation = coreGenerationCounter.incrementAndGet()
            activeCoreGeneration = generation
            val allNodes = storage.readNodesSync()
            val resolvedHosts = resolveProxyServerHosts(node, settings, allNodes)
            val coreConfig = if (settings.proxyCore == ProxyCore.SING_BOX) {
                SingBoxConfigGenerator.generate(
                    node, settings, resolvedHosts, ensureSingBoxRuleDirectory(), allNodes
                )
            } else {
                val assetDir = ensureXrayAssetsDirectory(applicationContext)
                Libv2ray.initCoreEnv(assetDir.absolutePath, "")
                XrayConfigGenerator.generateConfig(node, settings, resolvedHosts, allNodes).also(::logProxyTuning)
            }
            CoreLogBuffer.i(TAG, "启动节点 [${node.name}] (${node.badgeText()})，内核: ${settings.proxyCore.title}，模式: ${settings.routingMode.title}")

            // 建立 Android VPN TUN（纯本地代理模式则跳过）。
            // 网络锁重连复用已保存的 TUN fd，只有 fd 无效时才重建。
            var tunFd = -1
            if (!settings.proxyOnlyMode) {
                if (prepare(this) != null) {
                    error("尚未获得系统 VPN 授权")
                }
                if (retry && reconnectPreserveTun) {
                    val savedFd = vpnInterface?.fd ?: -1
                    tunFd = if (savedFd > 0) {
                        savedFd
                    } else {
                        val pfd = establishVpnInterface(settings)
                        vpnInterface = pfd
                        pfd.fd
                    }
                } else {
                    val pfd = establishVpnInterface(settings)
                    vpnInterface = pfd
                    tunFd = pfd.fd
                }
                syncUnderlyingNetworkToVpn()
            }

            // 先启动核心：sing-box 通过 openTun 原生直通接管 vpnInterface，Xray 则稍后经 hev-socks5-tunnel 转发。
            val singBoxSelected = settings.proxyCore == ProxyCore.SING_BOX
            if (singBoxSelected) {
                SingBoxEngine(
                    service = this,
                    physicalNetwork = { activeUnderlyingNetwork },
                    tunFdProvider = { vpnInterface },
                    onUnexpectedStop = {
                        if (generation == activeCoreGeneration && !userRequestedStop && !plannedSwitch) {
                            serviceScope.launch { lifecycleMutex.withLock { handleUnexpectedDisconnect("sing-box 内核已停止") } }
                        }
                    }
                ).also { engine ->
                    singBoxEngine = engine
                    engine.start(coreConfig)
                }
            } else {
                Libv2ray.newCoreController(createCoreCallback(generation)).also { controller ->
                    coreController = controller
                    controller.startLoop(coreConfig, 0)
                }
            }
            verifySocksInboundReady(
                settings.socksPort,
                if (singBoxSelected) "sing-box" else "Xray",
                if (singBoxSelected) SING_BOX_SOCKS_PROBE_TIMEOUT_MS else SOCKS_PROBE_TIMEOUT_MS
            )

            // 仅 Xray 需要启动 hev-socks5-tunnel 将 TUN 数据包喂给本地 SOCKS5；sing-box 已原生直通 TUN
            if (!singBoxSelected && !settings.proxyOnlyMode && tunFd > 0) {
                val hevOk = startHevTunnel(settings, tunFd)
                if (!hevOk) {
                    error("hev-socks5-tunnel 启动失败：TUN 流量未能桥接到本地代理，常见原因是安装包架构与设备不匹配，或本地端口被占用")
                }
            }

            // 用户在本次尝试进行中点了停止：手动停止优先，不宣告已连接
            if (userRequestedStop || !VpnProcessBridge.connectionDesired(applicationContext)) {
                stopVpnTunnelSync(resetState = false)
                return
            }

            val connectedAt = System.currentTimeMillis()
            updateState(
                _runtimeState.value.copy(
                    status = VpnStatus.CONNECTED,
                    connectedSinceMs = connectedAt,
                    reconnectAttempt = 0,
                    lastError = null
                )
            )
            plannedSwitch = false
            refreshTubeNotification(_runtimeState.value)
            startTrafficStatsPolling(settings.socksPort, singBoxSelected)
            IQuickTileService.requestTileSync(applicationContext)
        } catch (e: UnsatisfiedLinkError) {
            handleStartFailure(
                node = node,
                userMessage = ABI_MISMATCH_ERROR,
                logMessage = "启动代理连接失败（原生库架构不匹配）",
                throwable = e,
                retry = retry
            )
        } catch (e: LinkageError) {
            handleStartFailure(
                node = node,
                userMessage = ABI_MISMATCH_ERROR,
                logMessage = "启动代理连接失败（原生库链接异常）",
                throwable = e,
                retry = retry
            )
        } catch (t: Throwable) {
            val isLinkageCause = generateSequence(t.cause) { it.cause }.any { it is LinkageError }
            handleStartFailure(
                node = node,
                userMessage = if (isLinkageCause) ABI_MISMATCH_ERROR else (t.message ?: "启动失败"),
                logMessage = "启动代理连接失败",
                throwable = t,
                retry = retry
            )
        }
    }

    private fun establishVpnInterface(settings: AppSettings): ParcelFileDescriptor {
        val attemptCatchIpv6 = settings.enableIpv6 || settings.routingMode != RoutingMode.DIRECT
        if (attemptCatchIpv6 && !settings.enableIpv6) {
            // 关闭 IPv6 支持时也接管 ::/0 以防双栈流量绕过 TUN 直连泄漏；若极少数设备内核不支持 IPv6 TUN，自动回退纯 IPv4 建立
            runCatching { return buildVpnInterface(settings, attachIpv6Route = true) }
                .onFailure { CoreLogBuffer.w(TAG, "IPv6 泄漏防护路由回退为纯 IPv4 模式: ${it.message}") }
            return buildVpnInterface(settings, attachIpv6Route = false)
        }
        return buildVpnInterface(settings, attachIpv6Route = settings.enableIpv6)
    }

    private fun buildVpnInterface(
        settings: AppSettings,
        attachIpv6Route: Boolean
    ): ParcelFileDescriptor {
        val builder = Builder().apply {
            setSession("I")
            setMtu(settings.vpnMtu)
            addAddress(VPN_IPV4_CLIENT, 30)
            addRoute("0.0.0.0", 0)

            if (attachIpv6Route) {
                addAddress(VPN_IPV6_CLIENT, 126)
                addRoute("::", 0)
            }

            val preferredDns = if (settings.routingMode == RoutingMode.DIRECT) {
                listOf(settings.directDns)
            } else {
                listOf(settings.remoteDns)
            }
            val dnsList = preferredDns
                .map { it.trim() }
                .filter { FormatUtils.isIpLiteral(it) && (settings.enableIpv6 || !it.contains(':')) }
                .distinct()
                .ifEmpty {
                    if (settings.routingMode == RoutingMode.DIRECT) {
                        listOf("223.5.5.5")
                    } else {
                        listOf("1.1.1.1")
                    }
                }
            dnsList.forEach { addDnsServer(it) }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                setMetered(false)
            }

            configurePerAppRouting(this, settings)
        }

        return builder.establish() ?: error("VpnService.Builder.establish() 返回空句柄")
    }

    private fun configurePerAppRouting(builder: Builder, settings: AppSettings) {
        val selfPkg = packageName
        val selected = settings.selectedAppPackages
        when (settings.perAppMode) {
            PerAppMode.DISABLED -> {
                runCatching { builder.addDisallowedApplication(selfPkg) }
            }
            PerAppMode.BYPASS_SELECTED -> {
                (selected + selfPkg).forEach { pkg ->
                    try {
                        builder.addDisallowedApplication(pkg)
                    } catch (_: PackageManager.NameNotFoundException) {
                    }
                }
            }
            PerAppMode.ONLY_PROXY_SELECTED -> {
                val targets = selected.filter { it != selfPkg }
                var addedCount = 0
                targets.forEach { pkg ->
                    try {
                        builder.addAllowedApplication(pkg)
                        addedCount++
                    } catch (_: PackageManager.NameNotFoundException) {
                    }
                }
                if (addedCount == 0) {
                    error("已开启「仅代理选中的应用」，但未匹配到有效已安装应用，已拒绝放行全部流量")
                }
            }
        }
    }

    /**
     * 单次 SOCKS5 noauth 握手探测（不循环），看门狗复用。
     */
    private fun probeSocksOnce(port: Int, timeoutMs: Int): Boolean {
        return try {
            Socket().use { socket ->
                socket.soTimeout = timeoutMs.coerceAtLeast(150)
                socket.connect(InetSocketAddress("127.0.0.1", port), timeoutMs)
                val out = socket.getOutputStream()
                out.write(byteArrayOf(0x05, 0x01, 0x00))
                out.flush()
                val inp = socket.getInputStream()
                val reply = ByteArray(2)
                var readTotal = 0
                while (readTotal < 2) {
                    val n = inp.read(reply, readTotal, 2 - readTotal)
                    if (n <= 0) break
                    readTotal += n
                }
                readTotal == 2 && reply[0] == 0x05.toByte() && reply[1] == 0x00.toByte()
            }
        } catch (_: Exception) {
            false
        }
    }

    /**
     * 探测内核本地 SOCKS5 入站是否真正监听且接受 noauth 握手，区分内核未就绪与 TUN 桥接失败
     */
    private fun verifySocksInboundReady(port: Int, coreName: String, timeoutMs: Int) {
        val deadlineMs = System.currentTimeMillis() + timeoutMs
        var backoffMs = 20L
        while (true) {
            if (userRequestedStop || Thread.currentThread().isInterrupted) {
                error("连接已取消")
            }
            val remainingMs = (deadlineMs - System.currentTimeMillis()).toInt()
            if (probeSocksOnce(port, remainingMs.coerceIn(50, timeoutMs))) {
                CoreLogBuffer.i(TAG, "$coreName 本地 SOCKS5 入站已就绪 (127.0.0.1:$port, noauth=OK)")
                return
            }
            val nowMs = System.currentTimeMillis()
            if (nowMs >= deadlineMs) {
                break
            }
            val sleepMs = minOf(backoffMs, (deadlineMs - nowMs).coerceAtLeast(1L))
            try {
                Thread.sleep(sleepMs)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                error("连接已取消")
            }
            backoffMs = (backoffMs * 2L).coerceAtMost(80L)
        }
        error("$coreName 本地入站未就绪 (127.0.0.1:$port)：连接失败")
    }

    private fun handleStartFailure(
        node: ServerNode,
        userMessage: String,
        logMessage: String,
        throwable: Throwable,
        retry: Boolean = false
    ) {
        CoreLogBuffer.e(TAG, logMessage, throwable)
        // 计划内重建失败：清掉标志，否则后续真掉线也会被当成计划内切换而忽略。
        plannedSwitch = false
        if (retry && reconnectLoopActive) {
            // 重连循环中的一次尝试失败：不停止服务，只更新状态，
            // 由循环按退避再试。锁仍适用则回锁定态，否则降级为无锁。
            stopForwardingSync()
            if (lockApplies()) {
                enterLockedState(userMessage)
            } else {
                reconnectPreserveTun = false
                closeTunnelSync()
                updateState(
                    _runtimeState.value.copy(
                        status = VpnStatus.CONNECTING,
                        lastError = userMessage
                    )
                )
            }
            return
        }
        stopVpnTunnelSync(resetState = false)
        updateState(
            VpnRuntimeState(
                status = VpnStatus.ERROR,
                activeNodeId = node.id,
                activeNodeName = node.name,
                activeNodeProtocol = node.badgeText(),
                lastError = userMessage
            )
        )
        terminateServiceCleanly()
    }

    /**
     * 网络锁是否适用：用户开了网络锁 + 断线重连，且当前是 VPN 模式（纯本地代理没有 TUN 可锁）。
     */
    private fun lockApplies(): Boolean {
        if (userRequestedStop || plannedSwitch) return false
        if (proxyOnlyMode) return false
        val settings = AppStorage(applicationContext).readSettingsSnapshotSync()
        return settings.isNetworkLockEffective() && settings.autoReconnect
    }

    /**
     * 进入锁定态：只停转发层，TUN 保持开启继续拦截流量。
     * 不启动循环——循环由 handleUnexpectedDisconnect 启动，失败时由它继续驱动。
     */
    private fun enterLockedState(reason: String) {
        stopForwardingSync()
        updateState(
            _runtimeState.value.copy(
                status = VpnStatus.LOCKED,
                lastError = reason
            )
        )
        IQuickTileService.requestTileSync(applicationContext)
        CoreLogBuffer.w(TAG, "网络已锁定，重连中：$reason")
    }

    /**
     * 统一重连循环（网络锁与无锁共用）：每次尝试前重读设置，
     * 用户关掉网络锁/重连立即生效；支持物理网络恢复瞬间唤醒重连。
     * preserveTun=true 时保持 TUN 开启（网络锁），否则每次重建 TUN。
     */
    private fun startReconnectLoop(preserveTun: Boolean) {
        reconnectJob?.cancel()
        reconnectLoopActive = true
        reconnectPreserveTun = preserveTun
        reconnectJob = serviceScope.launch {
            try {
                var lockedMode = preserveTun
                while (isActive) {
                    val settings = AppStorage(applicationContext).readSettingsSnapshotSync()
                    if (userRequestedStop || plannedSwitch ||
                        !VpnProcessBridge.connectionDesired(applicationContext)) break
                    if (!settings.autoReconnect) {
                        lifecycleMutex.withLock {
                            stopVpnTunnelSync()
                            updateState(
                                VpnRuntimeState(
                                    status = VpnStatus.ERROR,
                                    activeNodeId = _runtimeState.value.activeNodeId,
                                    activeNodeName = _runtimeState.value.activeNodeName,
                                    activeNodeProtocol = _runtimeState.value.activeNodeProtocol,
                                    lastError = _runtimeState.value.lastError
                                )
                            )
                            terminateServiceCleanly()
                        }
                        break
                    }
                    val keepTun = lockedMode && settings.isNetworkLockEffective() && !settings.proxyOnlyMode
                    if (lockedMode && !keepTun) {
                        lockedMode = false
                        reconnectPreserveTun = false
                        closeTunnelSync()
                        updateState(_runtimeState.value.copy(status = VpnStatus.CONNECTING))
                    }
                    val attempt = _runtimeState.value.reconnectAttempt + 1
                    updateState(_runtimeState.value.copy(reconnectAttempt = attempt))
                    if (_runtimeState.value.status == VpnStatus.LOCKED) {
                        refreshTubeNotification(_runtimeState.value)
                    }
                    while (reconnectWakeChannel.tryReceive().isSuccess) {
                        // 清空陈旧唤醒信号，仅响应本轮等待期间到达的网络恢复事件
                    }
                    withTimeoutOrNull(ReconnectPolicy.nextDelayMs(attempt)) {
                        reconnectWakeChannel.receive()
                    }
                    if (!isActive || userRequestedStop || plannedSwitch ||
                        !VpnProcessBridge.connectionDesired(applicationContext)) break
                    lifecycleMutex.withLock {
                        if (isActive && !userRequestedStop && !plannedSwitch &&
                            VpnProcessBridge.connectionDesired(applicationContext)) {
                            startVpnTunnelInternal(retry = true)
                        }
                    }
                    if (_runtimeState.value.status == VpnStatus.CONNECTED) break
                    if (_runtimeState.value.status == VpnStatus.ERROR) break
                    if (userRequestedStop || plannedSwitch ||
                        !VpnProcessBridge.connectionDesired(applicationContext)) break
                }
            } finally {
                reconnectLoopActive = false
            }
        }
    }

    /**
     * 看门狗入口：连接态下核心/隧道意外死亡时触发（需在 lifecycleMutex 保护下调用）。
     */
    private fun handleUnexpectedDisconnect(reason: String) {
        if (userRequestedStop || plannedSwitch ||
            !VpnProcessBridge.connectionDesired(applicationContext)) return
        if (_runtimeState.value.status != VpnStatus.CONNECTED) return
        val settings = AppStorage(applicationContext).readSettingsSnapshotSync()
        if (!settings.autoReconnect) {
            stopVpnTunnelSync()
            updateState(
                _runtimeState.value.copy(
                    status = VpnStatus.ERROR,
                    lastError = reason
                )
            )
            terminateServiceCleanly()
            return
        }
        if (settings.isNetworkLockEffective() && !settings.proxyOnlyMode) {
            enterLockedState(reason)
            startReconnectLoop(preserveTun = true)
            return
        }
        stopVpnTunnelSync(resetState = false)
        updateState(
            _runtimeState.value.copy(
                status = VpnStatus.CONNECTING,
                reconnectAttempt = 0,
                lastError = reason
            )
        )
        startReconnectLoop(preserveTun = false)
    }

    private fun startHevTunnel(settings: AppSettings, tunFd: Int): Boolean {
        // 不使用 HevTunnelConfig 默认模板，避免写入空 username: '' / password: ''
        // 导致 hev-socks5-tunnel 错误启用 0x02 账密认证与 Xray noauth 冲突。
        val confFile = File(cacheDir, "tproxy.conf")
        confFile.writeText(buildHevTunnelConfigYaml(settings))

        val started = TProxyService.TProxyStartService(confFile.absolutePath, tunFd)
        var running = false
        if (started) {
            val pollDeadlineMs = SystemClock.elapsedRealtime() + 160L
            while (SystemClock.elapsedRealtime() < pollDeadlineMs && !userRequestedStop) {
                if (runCatching { TProxyService.TProxyIsRunning() }.getOrDefault(false)) {
                    running = true
                    break
                }
                try {
                    Thread.sleep(20L)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    break
                }
            }
        }
        hevRunning = started && running
        CoreLogBuffer.i(
            TAG,
            "hev-socks5-tunnel 启动状态: $hevRunning (started=$started, running=$running, fd=$tunFd, socks=${settings.socksPort})"
        )
        return hevRunning
    }

    private fun ensureSingBoxRuleDirectory(): File {
        val directory = File(filesDir, "sing-box/rules").apply { mkdirs() }
        val expectedFiles = listOf("geoip-cn.srs", "geosite-cn.srs", "geosite-category-ads-all.srs")
        val stampFile = File(directory, ".srs_version")
        val expectedStamp = com.iproxy.app.BuildConfig.VERSION_CODE.toString()
        val cacheValid = runCatching {
            stampFile.exists() &&
                stampFile.readText().trim() == expectedStamp &&
                expectedFiles.all { File(directory, it).let { f -> f.exists() && f.length() > 0L } }
        }.getOrDefault(false)
        if (cacheValid) return directory

        expectedFiles.forEach { name ->
            val outFile = File(directory, name)
            val tmpFile = File(directory, "$name.tmp")
            assets.open("singbox/$name").use { input ->
                tmpFile.outputStream().use { output -> input.copyTo(output) }
            }
            if (!tmpFile.renameTo(outFile)) {
                tmpFile.copyTo(outFile, overwrite = true)
                tmpFile.delete()
            }
        }
        runCatching { stampFile.writeText(expectedStamp) }
        return directory
    }

    /**
     * 在 VPN 接口启动前通过当前底层物理网卡 DNS 预解析代理节点域名（避免已连接 TUN/锁定态下走入环路或读取陈旧缓存）
     */
    private fun resolveProxyServerHosts(
        node: ServerNode,
        settings: AppSettings,
        allNodes: List<ServerNode>
    ): Map<String, List<String>> {
        val candidateHosts = XrayConfigGenerator.collectTargetHosts(node, allNodes, settings)
            .filter { !FormatUtils.isIpLiteral(it) }
        if (candidateHosts.isEmpty()) return emptyMap()

        val result = linkedMapOf<String, List<String>>()
        val physicalNet = activeUnderlyingNetwork
        candidateHosts.forEach { host ->
            val resolvedFromNet = if (physicalNet != null) {
                runCatching { physicalNet.getAllByName(host).toList() }.getOrNull().orEmpty()
            } else {
                emptyList()
            }
            val addresses = resolvedFromNet.ifEmpty {
                runCatching { InetAddress.getAllByName(host).toList() }.getOrDefault(emptyList())
            }
            val ips = addresses
                .mapNotNull { it.hostAddress }
                .filter { settings.enableIpv6 || !it.contains(':') }
                .distinct()
            if (ips.isNotEmpty()) {
                result[host] = ips
                CoreLogBuffer.i(TAG, "已预解析节点域名 ${FormatUtils.maskHostForLog(host)} (${ips.size} 条地址)")
            }
        }
        return result
    }

    private fun startTrafficStatsPolling(socksPort: Int, isSingBox: Boolean) {
        statsJob?.cancel()
        statsJob = serviceScope.launch {
            var totalUp = 0L
            var totalDown = 0L
            var previousTx = TrafficStats.getUidTxBytes(Process.myUid())
            var previousRx = TrafficStats.getUidRxBytes(Process.myUid())
            val generation = activeCoreGeneration
            var lastWatchdogMs = SystemClock.elapsedRealtime()
            val powerManager = getSystemService(PowerManager::class.java)
            var lastHadTraffic = true

            while (isActive) {
                val isInteractive = runCatching { powerManager?.isInteractive != false }.getOrDefault(true)
                delay(if (isInteractive) STATS_POLL_INTERVAL_MS else IDLE_STATS_POLL_INTERVAL_MS)

                val controller = coreController
                if (generation != activeCoreGeneration || (controller == null && singBoxEngine == null)) break
                val rawStats = controller?.let { runCatching { it.queryAllOutboundTrafficStats() }.getOrNull() }.orEmpty()
                var sampleUp = 0L
                var sampleDown = 0L
                if (rawStats.isNotEmpty()) {
                    rawStats.split(';').forEach { segment ->
                        val parts = segment.split(',')
                        if (parts.size == 3) {
                            val tag = parts[0]
                            val dir = parts[1]
                            val value = parts[2].toLongOrNull() ?: 0L
                            if (tag == "proxy" || tag.startsWith("proxy-") || tag == "ai-proxy" || tag == "direct") {
                                if (dir == "uplink") sampleUp += value
                                if (dir == "downlink") sampleDown += value
                            }
                        }
                    }
                }
                if (controller == null) {
                    val tx = TrafficStats.getUidTxBytes(Process.myUid())
                    val rx = TrafficStats.getUidRxBytes(Process.myUid())
                    sampleUp = if (tx >= 0 && previousTx >= 0) (tx - previousTx).coerceAtLeast(0) else 0
                    sampleDown = if (rx >= 0 && previousRx >= 0) (rx - previousRx).coerceAtLeast(0) else 0
                    previousTx = tx
                    previousRx = rx
                }
                totalUp += sampleUp
                totalDown += sampleDown

                val hasTraffic = sampleUp > 0L || sampleDown > 0L
                if (hasTraffic || lastHadTraffic) {
                    lastHadTraffic = hasTraffic
                    updateState(
                        _runtimeState.value.copy(
                            uplinkSpeedBps = sampleUp,
                            downlinkSpeedBps = sampleDown,
                            totalUplinkBytes = totalUp,
                            totalDownlinkBytes = totalDown
                        )
                    )
                    if (isInteractive) {
                        refreshTubeNotification(_runtimeState.value)
                    }
                }

                // 看门狗：按固定时间窗口确认转发链路与 SOCKS 入站存活（sing-box 原生直通校验引擎存活，Xray 校验 hev）
                val now = SystemClock.elapsedRealtime()
                if (now - lastWatchdogMs >= WATCHDOG_INTERVAL_MS) {
                    lastWatchdogMs = now
                    val singBoxRunning = if (isSingBox) singBoxEngine != null else false
                    val hevOk = if (proxyOnlyMode || isSingBox) {
                        false
                    } else {
                        runCatching { TProxyService.TProxyIsRunning() }.getOrDefault(false)
                    }
                    val healthy = isWatchdogHealthy(
                        proxyOnlyMode = proxyOnlyMode,
                        hevRunning = hevOk,
                        isSingBox = isSingBox,
                        singBoxRunning = singBoxRunning
                    ) {
                        probeSocksOnce(socksPort, WATCHDOG_PROBE_TIMEOUT_MS)
                    }
                    if (!healthy) {
                        CoreLogBuffer.w(
                            TAG,
                            "看门狗：隧道存活探测失败 (proxyOnly=$proxyOnlyMode, isSingBox=$isSingBox, hev=$hevOk, singBox=$singBoxRunning)"
                        )
                        lifecycleMutex.withLock {
                            if (generation == activeCoreGeneration && isActive) {
                                handleUnexpectedDisconnect("隧道存活探测失败")
                            }
                        }
                        break
                    }
                }
            }
        }
    }

    private fun stopVpnTunnel(ticket: Long) {
        userRequestedStop = true
        plannedSwitch = false
        networkRecoveryJob?.cancel()
        networkRecoveryJob = null
        reconnectJob?.cancel()
        reconnectJob = null
        reconnectLoopActive = false
        reconnectPreserveTun = false
        serviceScope.launch {
            lifecycleMutex.withLock {
                if (commandTicket.get() != ticket) return@withLock
                stopVpnTunnelSync(resetState = true)
                terminateServiceCleanly(expectedTicket = ticket)
            }
            // The native TUN owner may retain a dup fd after closeService(). This process owns
            // only the VPN core, so exiting it releases every descriptor still held by JNI/Go.
            if (commandTicket.get() == ticket &&
                !VpnProcessBridge.connectionDesired(applicationContext) &&
                VpnProcessBridge.isCurrentVpnProcess(this@IVpnService)) {
                Process.killProcess(Process.myPid())
            }
        }
    }

    /** Releases the TUN and native core before recycling only the VPN process. */
    private fun stopForCoreSwitch() {
        userRequestedStop = true
        plannedSwitch = true
        networkRecoveryJob?.cancel()
        reconnectJob?.cancel()
        serviceScope.launch {
            lifecycleMutex.withLock {
                stopVpnTunnelSync(resetState = false)
                stopForegroundCompat()
                stopSelf()
                VpnProcessBridge.announceSwitchExit(applicationContext)
                if (VpnProcessBridge.isCurrentVpnProcess(this@IVpnService)) {
                    Process.killProcess(Process.myPid())
                }
            }
        }
    }

    /** 只停转发层（hev + Xray 核心），TUN 不动，用于网络锁重连。 */
    private fun stopForwardingSync() {
        statsJob?.cancel()
        statsJob = null
        activeCoreGeneration = 0L

        if (hevRunning) {
            runCatching { TProxyService.TProxyStopService() }
            hevRunning = false
        }

        runCatching { coreController?.stopLoop() }
            .onFailure { CoreLogBuffer.e(TAG, "停止 Xray 内核失败", it) }
        coreController = null
        runCatching { singBoxEngine?.stop() }
            .onFailure { CoreLogBuffer.e(TAG, "停止 sing-box 内核失败", it) }
        singBoxEngine = null
    }

    /** 只关闭 TUN。 */
    private fun closeTunnelSync() {
        runCatching { vpnInterface?.close() }
            .onFailure { CoreLogBuffer.e(TAG, "关闭 Android VPN TUN 失败", it) }
        vpnInterface = null
    }

    private fun stopVpnTunnelSync(resetState: Boolean = true) {
        // Revoke the OS VPN route before waiting for either native core to shut down.
        activeCoreGeneration = 0L
        closeTunnelSync()
        stopForwardingSync()

        if (resetState) {
            updateState(VpnRuntimeState(status = VpnStatus.DISCONNECTED))
            CoreLogBuffer.i(TAG, "代理连接已断开")
        }
    }

    private fun terminateServiceCleanly(expectedTicket: Long? = null) {
        if (expectedTicket != null && commandTicket.get() != expectedTicket) return
        IQuickTileService.requestTileSync(applicationContext)
        stopForegroundCompat()
        stopSelf()
    }

    // region 物理网络漫游监听与自动自愈
    private fun registerPhysicalNetworkMonitor() {
        val cm = getSystemService(ConnectivityManager::class.java) ?: return
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                updatePhysicalNetworkState(cm, network, removed = false)
            }

            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                if (networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                    networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                ) {
                    updatePhysicalNetworkState(cm, network, removed = false)
                }
            }

            override fun onLost(network: Network) {
                updatePhysicalNetworkState(cm, network, removed = true)
            }
        }
        networkCallback = callback
        runCatching { cm.registerNetworkCallback(request, callback) }
            .onFailure { CoreLogBuffer.w(TAG, "注册底层网络变化监听失败: ${it.message}") }
    }

    private fun unregisterPhysicalNetworkMonitor() {
        val cb = networkCallback ?: return
        networkCallback = null
        runCatching { getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(cb) }
    }

    private fun updatePhysicalNetworkState(cm: ConnectivityManager, network: Network, removed: Boolean) {
        val preferred: Network?
        val shouldRecover: Boolean
        val previousNetwork: Network?
        synchronized(networkMonitorLock) {
            if (removed) {
                physicalNetworks.remove(network.networkHandle)
            } else {
                physicalNetworks[network.networkHandle] = network
            }

            preferred = physicalNetworks.values.lastOrNull { candidate ->
                runCatching {
                    cm.getNetworkCapabilities(candidate)
                        ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
                }.getOrDefault(false)
            } ?: physicalNetworks.values.lastOrNull()

            previousNetwork = activeUnderlyingNetwork
            activeUnderlyingNetwork = preferred
            shouldRecover = networkHistory.update(preferred?.networkHandle)
        }

        if (previousNetwork != preferred) {
            CoreLogBuffer.i(TAG, if (preferred == null) "底层网络断开" else "底层网络连接或切换")
        }
        syncUnderlyingNetworkToVpn()
        singBoxEngine?.updateDefaultNetwork()
        if (preferred != null && shouldRecover && !userRequestedStop) {
            scheduleRoamingRecovery(preferred)
        }
    }

    private fun syncUnderlyingNetworkToVpn() {
        if (proxyOnlyMode || vpnInterface == null) return
        val net = activeUnderlyingNetwork
        runCatching {
            setUnderlyingNetworks(if (net != null) arrayOf(net) else emptyArray<Network>())
        }
    }

    private fun scheduleRoamingRecovery(targetNetwork: Network) {
        val status = _runtimeState.value.status
        if (status == VpnStatus.LOCKED || status == VpnStatus.CONNECTING) {
            reconnectWakeChannel.trySend(Unit)
            return
        }
        if (status != VpnStatus.CONNECTED) return

        val ticket = commandTicket.get()
        val generation = activeCoreGeneration
        networkRecoveryJob?.cancel()
        networkRecoveryJob = serviceScope.launch {
            val cooldownRemaining = lastRoamingRecoveryMs + ROAMING_COOLDOWN_MS - SystemClock.elapsedRealtime()
            delay(maxOf(ROAMING_SETTLE_DELAY_MS, cooldownRemaining))
            lifecycleMutex.withLock {
                if (!isActive || userRequestedStop || plannedSwitch || commandTicket.get() != ticket ||
                    activeUnderlyingNetwork != targetNetwork || activeCoreGeneration != generation ||
                    _runtimeState.value.status != VpnStatus.CONNECTED
                ) return@withLock
                lastRoamingRecoveryMs = SystemClock.elapsedRealtime()
                if (lockApplies()) {
                    handleUnexpectedDisconnect("底层网络变化，保留 VPN 接口并重连")
                    return@withLock
                }
                plannedSwitch = true
                CoreLogBuffer.i(TAG, "底层网络已恢复或切换，重新建立转发连接")
                startVpnTunnelInternal(retry = false)
            }
        }
    }
    // endregion

    // region CoreCallbackHandler 回调
    private fun createCoreCallback(generation: Long): CoreCallbackHandler = object : CoreCallbackHandler {
        override fun startup(): Long {
            CoreLogBuffer.i(TAG, "Xray 核心回调: Startup 成功 (gen=$generation)")
            return 0L
        }

        override fun shutdown(): Long {
            CoreLogBuffer.i(TAG, "Xray 核心回调: Shutdown 完成 (gen=$generation)")
            if (generation == activeCoreGeneration &&
                _runtimeState.value.status == VpnStatus.CONNECTED &&
                !plannedSwitch &&
                !userRequestedStop
            ) {
                serviceScope.launch {
                    lifecycleMutex.withLock {
                        if (generation == activeCoreGeneration) {
                            handleUnexpectedDisconnect("Xray 核心意外停止")
                        }
                    }
                }
            }
            return 0L
        }

        override fun onEmitStatus(status: Long, message: String?): Long {
            if (!message.isNullOrBlank()) {
                CoreLogBuffer.i(TAG, "Xray 状态 [$status]: $message")
            }
            return 0L
        }
    }
    // endregion

    // region 通知管理
    private fun ensureNotificationChannel() {
        ensureTubeNotificationChannel(this)
    }

    private fun startForegroundWithNotification() {
        if (tubeAnimStartMs == 0L) tubeAnimStartMs = System.currentTimeMillis()
        val notification = buildTubeNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun startForegroundSafely(): Boolean = runCatching {
        startForegroundWithNotification()
        true
    }.getOrElse { error ->
        CoreLogBuffer.e(TAG, "启动 VPN 前台服务失败", error)
        updateState(VpnRuntimeState(status = VpnStatus.ERROR, lastError = error.message ?: "无法启动 VPN 服务"))
        stopSelf()
        false
    }

    private fun stopForegroundCompat() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
    }

    /**
     * VPN 前台服务通知：使用节点列表同款朴素玻璃胶囊样式与字号，不使用 DecoratedCustomViewStyle()。
     * 管内动效为 10 秒循环（notif_tube_00..79，125ms 一帧），折叠态使用轻量关键帧。
     * 注意：targetSdk 31+（以及部分厂商系统如 HyperOS/MIUI/EMUI）会在自定义视图外保留系统标题栏与外层通知卡片，应用侧无法强行移除。
     *
     * 保证 10 秒播满、循环不断：每次 notify 都按流逝时间把 ViewFlipper 指到
     * 应有的帧（setDisplayedChild），这样即使系统重建通知视图，动画也不会
     * 被打回第一帧，而是从 10 秒循环里正确的位置继续播。
     */
    private fun buildTubeNotification(nodeText: String? = null, speedText: String? = null, frameIndex: Int = 0): Notification =
        buildTubeNotification(
            context = this,
            nodeText = nodeText,
            speedText = speedText,
            frameIndex = frameIndex
        )

    private var lastTubeText: Pair<String, String>? = null
    private var lastTubeNotifyMs = 0L
    private var tubeAnimStartMs = 0L
    private var proxyOnlyMode = false

    /**
     * 刷新试管通知里的节点名和速率（连接中 / 已连接时）。
     * 文字没变就不刷；速率最多 2 秒刷一次，避免无谓 notify。
     */
    private fun refreshTubeNotification(state: VpnRuntimeState) {
        val (nodeText, speedText) = when (state.status) {
            VpnStatus.CONNECTING -> {
                val name = state.activeNodeName?.takeIf { it.isNotBlank() } ?: "安全加密通道"
                name to "正在连接…"
            }
            VpnStatus.CONNECTED -> {
                val name = state.activeNodeName?.takeIf { it.isNotBlank() } ?: "安全加密通道"
                val copy = VpnNotificationFormatter.formatConnected(
                    nodeName = name,
                    protocolBadge = state.activeNodeProtocol ?: "",
                    uplinkBps = state.uplinkSpeedBps,
                    downlinkBps = state.downlinkSpeedBps,
                    proxyOnlyMode = proxyOnlyMode
                )
                name to copy.speedLine
            }
            VpnStatus.LOCKED -> {
                val name = state.activeNodeName?.takeIf { it.isNotBlank() } ?: "安全加密通道"
                val copy = VpnNotificationFormatter.formatLocked(
                    nodeName = name,
                    attempt = state.reconnectAttempt
                )
                name to copy.speedLine
            }
            else -> return
        }
        val text = nodeText to speedText
        if (lastTubeText == text) return
        val powerManager = getSystemService(PowerManager::class.java)
        val isInteractive = runCatching { powerManager?.isInteractive != false }.getOrDefault(true)
        if (!isInteractive && state.status == VpnStatus.CONNECTED) return
        val now = System.currentTimeMillis()
        if (lastTubeText != null && now - lastTubeNotifyMs < TUBE_TEXT_MIN_INTERVAL_MS) return
        lastTubeText = text
        lastTubeNotifyMs = now
        if (tubeAnimStartMs == 0L) tubeAnimStartMs = now
        // 10 秒循环里的当前帧：刷新文字时也把动画指到正确位置，保证播满 10 秒
        val frameIndex = (((now - tubeAnimStartMs) / 125) % 80).toInt()
        val manager = getSystemService(NotificationManager::class.java)
        runCatching { manager.notify(NOTIFICATION_ID, buildTubeNotification(nodeText, speedText, frameIndex)) }
    }
    // endregion

    companion object {
        private const val TAG = "IVpnService"
        private const val CHANNEL_ID = "i_vpn_channel"
        private const val NOTIFICATION_ID = 1001
        private const val BOOT_FALLBACK_NOTIFICATION_ID = 1002
        private const val VPN_IPV4_CLIENT = "10.0.0.2"
        private const val VPN_IPV6_CLIENT = "fd00::2"
        private const val SOCKS_PROBE_TIMEOUT_MS = 500
        private const val SING_BOX_SOCKS_PROBE_TIMEOUT_MS = 3_000
        private const val WATCHDOG_PROBE_TIMEOUT_MS = 800
        private const val HEV_TASK_STACK_SIZE = 86016
        private const val STATS_POLL_INTERVAL_MS = 1000L
        private const val IDLE_STATS_POLL_INTERVAL_MS = 3000L
        private const val WATCHDOG_INTERVAL_MS = 5000L
        private const val TUBE_TEXT_MIN_INTERVAL_MS = 2000L

        internal suspend fun isWatchdogHealthy(
            proxyOnlyMode: Boolean,
            hevRunning: Boolean,
            isSingBox: Boolean = false,
            singBoxRunning: Boolean = false,
            probeSocks: () -> Boolean
        ): Boolean {
            if (!proxyOnlyMode) {
                val tunnelReady = if (isSingBox) singBoxRunning else hevRunning
                if (!tunnelReady) return false
            }
            if (probeSocks()) return true
            // 给繁忙的本地 SOCKS 监听器一次重试机会，避免一次超时打断所有播放连接。
            delay(250L)
            return probeSocks()
        }

        internal fun resolveValidAllowedPackages(
            settings: AppSettings,
            selfPackageName: String,
            isPackageInstalled: (String) -> Boolean
        ): List<String> = settings.selectedAppPackages
            .asSequence()
            .filter { it.isNotBlank() && it != selfPackageName }
            .distinct()
            .filter(isPackageInstalled)
            .toList()

        internal fun validatePerAppPolicyError(
            settings: AppSettings,
            selfPackageName: String,
            isPackageInstalled: (String) -> Boolean
        ): String? {
            if (settings.proxyOnlyMode || settings.perAppMode != PerAppMode.ONLY_PROXY_SELECTED) {
                return null
            }
            val validTargets = resolveValidAllowedPackages(settings, selfPackageName, isPackageInstalled)
            return if (validTargets.isEmpty()) {
                "已开启「仅代理选中的应用」，但未选择有效已安装应用；为防止全部流量被放行，已阻止启动，请先选择目标应用"
            } else {
                null
            }
        }
        private const val ROAMING_SETTLE_DELAY_MS = 600L
        private const val ROAMING_COOLDOWN_MS = 3000L
        private const val ABI_MISMATCH_ERROR = "当前安装包架构与设备不匹配，请改装 arm64-v8a 或 universal 版本"
        internal const val TUBE_NOTIFICATION_ID = NOTIFICATION_ID
        internal const val EXPANDED_TUBE_FRAME_COUNT = 80
        internal val COMPACT_TUBE_FRAMES = intArrayOf(
            R.drawable.notif_tube_compact_00,
            R.drawable.notif_tube_compact_01,
            R.drawable.notif_tube_compact_02,
            R.drawable.notif_tube_compact_03,
            R.drawable.notif_tube_compact_04,
            R.drawable.notif_tube_compact_05,
            R.drawable.notif_tube_compact_06,
            R.drawable.notif_tube_compact_07
        )

        internal fun ensureTubeNotificationChannel(context: Context) {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            // 渠道重要性创建后不可修改：只有 IMPORTANCE_DEFAULT 才能让通知
            // 排在通知栏上方（LOW 会被归入底部静默区）。已建的旧渠道先删掉再重建，
            // 只在重要性不符时删，避免每次启动都重置用户的渠道设置。
            // 再配合 setSilent(true) / setOnlyAlertOnce(true)：只置顶，不响铃不震动。
            if (manager.getNotificationChannel(CHANNEL_ID)?.importance != NotificationManager.IMPORTANCE_DEFAULT) {
                runCatching { manager.deleteNotificationChannel(CHANNEL_ID) }
            }
            val channel = NotificationChannel(
                CHANNEL_ID,
                "I 代理运行状态",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "持续显示当前 VPN 连接状态与实时网速"
                setShowBadge(false)
            }
            manager.createNotificationChannel(channel)
        }

        internal fun buildTubeNotification(
            context: Context,
            nodeText: String? = null,
            speedText: String? = null,
            frameIndex: Int = 0
        ): Notification {
            val openIntent = PendingIntent.getActivity(
                context,
                0,
                Intent(context, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val safeFrameIndex = frameIndex.coerceIn(0, EXPANDED_TUBE_FRAME_COUNT - 1)
            val compactBgRes = COMPACT_TUBE_FRAMES[(safeFrameIndex / 10).coerceIn(0, COMPACT_TUBE_FRAMES.lastIndex)]
            val tubeViewsCompact = RemoteViews(context.packageName, R.layout.notification_vpn_tube_compact).apply {
                if (nodeText != null) setTextViewText(R.id.tv_tube_node, nodeText)
                if (speedText != null) setTextViewText(R.id.tv_tube_speed, speedText)
                setImageViewResource(R.id.iv_tube_bg, compactBgRes)
            }
            val tubeViewsBig = RemoteViews(context.packageName, R.layout.notification_vpn_tube).apply {
                if (nodeText != null) setTextViewText(R.id.tv_tube_node, nodeText)
                if (speedText != null) setTextViewText(R.id.tv_tube_speed, speedText)
                setInt(R.id.vf_tube, "setDisplayedChild", safeFrameIndex)
            }

            return NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_i)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setShowWhen(false)
                .setPriority(NotificationCompat.PRIORITY_MAX)
                .setCategory(NotificationCompat.CATEGORY_SERVICE)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setContentIntent(openIntent)
                .setColor(android.graphics.Color.TRANSPARENT)
                .setColorized(false)
                .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
                .setCustomContentView(tubeViewsCompact)
                .setCustomBigContentView(tubeViewsBig)
                .build()
        }

        internal fun buildHevTunnelConfigYaml(settings: AppSettings): String {
            return buildString {
                appendLine("tunnel:")
                appendLine("  mtu: ${settings.vpnMtu}")
                appendLine("  ipv4: $VPN_IPV4_CLIENT")
                if (settings.enableIpv6) {
                    appendLine("  ipv6: '$VPN_IPV6_CLIENT'")
                }
                appendLine("socks5:")
                appendLine("  port: ${settings.socksPort}")
                appendLine("  address: 127.0.0.1")
                appendLine("  udp: 'udp'")
                appendLine("misc:")
                appendLine("  task-stack-size: $HEV_TASK_STACK_SIZE")
                appendLine("  tcp-read-write-timeout: 300000")
                appendLine("  udp-read-write-timeout: 60000")
                appendLine("  log-level: warn")
            }
        }

        const val ACTION_START = "com.iproxy.app.action.START"
        const val ACTION_STOP = "com.iproxy.app.action.STOP"
        const val ACTION_REAPPLY = "com.iproxy.app.action.REAPPLY"
        const val ACTION_CORE_SWITCH_STOP = "com.iproxy.app.action.CORE_SWITCH_STOP"
        private const val STOP_WATCHDOG_MS = 5_000L

        private val _runtimeState = MutableStateFlow(VpnRuntimeState())
        val runtimeState: StateFlow<VpnRuntimeState> = _runtimeState.asStateFlow()
        private val stopWatchdogScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        @Volatile private var serviceContext: Context? = null
        @Volatile private var runtimeEpoch: Long = 0L

        private fun updateState(newState: VpnRuntimeState) {
            _runtimeState.value = newState
            serviceContext?.let { context ->
                runCatching { VpnProcessBridge.publishState(context, newState, runtimeEpoch) }
                    .onFailure { CoreLogBuffer.w(TAG, "跨进程状态同步失败: ${it.message}") }
            }
        }

        internal fun acceptRemoteState(state: VpnRuntimeState) {
            _runtimeState.value = state
        }

        fun restoreRuntimeState(context: Context) {
            _runtimeState.value = VpnProcessBridge.restoredState(context)
        }

        fun showSwitchingState() {
            _runtimeState.value = _runtimeState.value.copy(
                status = VpnStatus.CONNECTING,
                uplinkSpeedBps = 0,
                downlinkSpeedBps = 0
            )
        }

        fun stopForCoreSwitch(context: Context) {
            context.startService(Intent(context, IVpnService::class.java).apply {
                action = ACTION_CORE_SWITCH_STOP
            })
        }

        fun start(context: Context) {
            VpnProcessBridge.setConnectionDesired(context.applicationContext, true)
            val intent = Intent(context, IVpnService::class.java).apply {
                action = ACTION_START
            }
            context.startForegroundService(intent)
        }

        /** 计划内重建隧道：用新设置/新规则库重启一次，重启期间不触发网络锁与重连循环。 */
        fun reapply(context: Context) {
            if (VpnCoreSwitcher.isSwitching() ||
                !VpnProcessBridge.connectionDesired(context.applicationContext)) return
            val intent = Intent(context, IVpnService::class.java).apply {
                action = ACTION_REAPPLY
            }
            context.startForegroundService(intent)
        }

        fun stop(context: Context) {
            val appContext = context.applicationContext
            VpnProcessBridge.setConnectionDesired(appContext, false)
            val oldPid = VpnProcessBridge.vpnProcessPid(appContext)
            val intent = Intent(appContext, IVpnService::class.java).apply {
                action = ACTION_STOP
            }
            val delivery = runCatching {
                requireNotNull(appContext.startService(intent)) { "系统未接收 VPN 停止命令" }
            }
            delivery.onFailure {
                CoreLogBuffer.e(TAG, "发送 VPN 停止命令失败", it)
                runCatching { appContext.stopService(Intent(appContext, IVpnService::class.java)) }
            }
            if (oldPid != null && oldPid != Process.myPid()) {
                stopWatchdogScope.launch {
                    delay(STOP_WATCHDOG_MS)
                    if (!VpnProcessBridge.connectionDesired(appContext) &&
                        VpnProcessBridge.vpnProcessPid(appContext) == oldPid) {
                        CoreLogBuffer.w(TAG, "VPN 进程停止超时，强制释放系统隧道")
                        Process.killProcess(oldPid)
                        acceptRemoteState(VpnRuntimeState(status = VpnStatus.DISCONNECTED))
                    }
                }
            }
            delivery.getOrThrow()
        }

        /**
         * Android 14/15 开机广播受后台 FGS 限制拦截时，降级发送一条高优点击即连通知（点击通知启动 FGS 合法豁免）
         */
        fun postBootConnectFallbackNotification(context: Context) {
            val appContext = context.applicationContext
            val manager = appContext.getSystemService(NotificationManager::class.java) ?: return
            val channel = NotificationChannel(
                CHANNEL_ID,
                "I 代理运行状态",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "持续显示当前 VPN 连接状态与实时网速"
                setShowBadge(false)
            }
            runCatching { manager.createNotificationChannel(channel) }
            val startIntent = Intent(appContext, IVpnService::class.java).apply {
                action = ACTION_START
            }
            val actionPending = PendingIntent.getForegroundService(
                appContext,
                BOOT_FALLBACK_NOTIFICATION_ID,
                startIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val notification = NotificationCompat.Builder(appContext, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_i)
                .setContentTitle("轻触恢复 I 代理连接")
                .setContentText("系统限制开机后台直接拉起 VPN，点击即可自动重连")
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_SERVICE)
                .setAutoCancel(true)
                .setContentIntent(actionPending)
                .build()
            runCatching { manager.notify(BOOT_FALLBACK_NOTIFICATION_ID, notification) }
        }

        /**
         * 确保应用私有目录内存在 geoip.dat / geosite.dat：
         * 首次安装直接释放；App 覆盖升级时若本地文件未在线更新到更新版，自动同步 APK 内置新版规则库。
         */
        fun ensureXrayAssetsDirectory(context: Context): File {
            val appContext = context.applicationContext
            val dir = File(appContext.filesDir, "xray_assets").apply { mkdirs() }
            val storage = AppStorage(appContext)
            val currentAppVersion = BuildConfig.VERSION_CODE.toLong()
            val savedAssetVersion = storage.getGeoAssetsAppVersionSync()
            val lastOnlineUpdateMs = storage.getGeoDbLastUpdatedAtSync()
            val apkInstalledAtMs = runCatching {
                appContext.packageManager.getPackageInfo(appContext.packageName, 0).lastUpdateTime
            }.getOrDefault(0L)
            val shouldRefreshFromUpgrade = savedAssetVersion in 1L until currentAppVersion &&
                (lastOnlineUpdateMs == 0L || apkInstalledAtMs >= lastOnlineUpdateMs)

            var syncedAll = true
            listOf("geoip.dat", "geosite.dat").forEach { fileName ->
                val target = File(dir, fileName)
                if (!target.exists() || target.length() == 0L || shouldRefreshFromUpgrade) {
                    runCatching {
                        val tmp = File(dir, "$fileName.asset.tmp")
                        appContext.assets.open(fileName).use { input ->
                            tmp.outputStream().use { output -> input.copyTo(output) }
                        }
                        if (target.exists()) target.delete()
                        if (!tmp.renameTo(target)) {
                            tmp.copyTo(target, overwrite = true)
                            tmp.delete()
                        }
                    }.onFailure {
                        syncedAll = false
                        CoreLogBuffer.w(TAG, "从 assets 复制 $fileName 失败: ${it.message}")
                    }
                }
            }
            if (syncedAll && savedAssetVersion != currentAppVersion &&
                (savedAssetVersion == 0L || shouldRefreshFromUpgrade)
            ) {
                storage.setGeoAssetsAppVersionSync(currentAppVersion)
            }
            return dir
        }
    }
}

// Called under networkMonitorLock. Only a real loss after an observed link counts as an outage.
internal class PhysicalNetworkHistory {
    private var lastAvailable: Long? = null
    private var offline = false

    fun update(handle: Long?): Boolean {
        val previous = lastAvailable
        if (handle == null) {
            offline = previous != null
            return false
        }
        val needsRecovery = previous != null && (offline || previous != handle)
        lastAvailable = handle
        offline = false
        return needsRecovery
    }
}
