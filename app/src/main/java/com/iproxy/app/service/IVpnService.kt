package com.iproxy.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.StrictMode
import android.widget.RemoteViews
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.iproxy.app.R
import com.iproxy.app.core.util.BestNodeSelector
import com.iproxy.app.core.util.CoreLogBuffer
import com.iproxy.app.core.util.FormatUtils
import com.iproxy.app.core.util.ReconnectPolicy
import com.iproxy.app.core.xray.XrayConfigGenerator
import com.iproxy.app.data.local.AppStorage
import com.iproxy.app.data.model.AppSettings
import com.iproxy.app.data.model.PerAppMode
import com.iproxy.app.data.model.ProtocolType
import com.iproxy.app.data.model.RoutingMode
import com.iproxy.app.data.model.ServerNode
import com.iproxy.app.data.model.VpnRuntimeState
import com.iproxy.app.data.model.VpnStatus
import com.iproxy.app.data.repository.AppRepository
import com.iproxy.app.ui.MainActivity
import com.wgtunnel.hevtunnel.TProxyService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import libv2ray.CoreCallbackHandler
import libv2ray.CoreController
import libv2ray.Libv2ray
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 「I」核心 VPN 前台服务
 *
 * 负责协调：
 * 1. Xray-core (libv2ray) 内核初始化、配置启动与实时流量采样
 * 2. Android VpnService TUN 虚拟网卡建立与分应用路由规则
 * 3. hev-socks5-tunnel JNI 隧道将 TUN 数据包转发到本地 SOCKS5 入站
 */
class IVpnService : VpnService(), CoreCallbackHandler {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var vpnInterface: ParcelFileDescriptor? = null
    private var coreController: CoreController? = null
    private var hevRunning = false
    private var statsJob: Job? = null
    private var reconnectJob: Job? = null
    private var reconnectLoopActive: Boolean = false
    private var reconnectPreserveTun: Boolean = false
    private var plannedSwitch: Boolean = false
    private var userRequestedStop: Boolean = false
    private var autoSwitchJob: Job? = null
    private var probeJob: Job? = null
    private var lastAutoSwitchMs: Long = 0L
    private var lastAutoSwitchEvalMs: Long = 0L
    private var baselineLatencyMs: Long? = null
    private var badProbeStreak: Int = 0
    private val reconnectEntries = mutableListOf<Long>()
    private val transitionLock = AtomicBoolean(false)

    override fun onCreate() {
        super.onCreate()
        val policy = StrictMode.ThreadPolicy.Builder().permitAll().build()
        StrictMode.setThreadPolicy(policy)
        ensureNotificationChannel()
        CoreLogBuffer.i(TAG, "IVpnService 已创建，核心版本: ${runCatching { Libv2ray.checkVersionX() }.getOrDefault("unknown")}")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopVpnTunnel()
                return START_NOT_STICKY
            }
            ACTION_START, SERVICE_INTERFACE, null -> {
                startForegroundWithNotification()
                if (transitionLock.compareAndSet(false, true)) {
                    serviceScope.launch {
                        try {
                            startVpnTunnelInternal()
                        } finally {
                            transitionLock.set(false)
                        }
                    }
                }
                return START_STICKY
            }
        }
        return START_NOT_STICKY
    }

    override fun onRevoke() {
        CoreLogBuffer.w(TAG, "系统撤销了 VPN 权限，停止服务")
        stopVpnTunnel()
    }

    override fun onDestroy() {
        stopVpnTunnelSync()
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
            stopSelf()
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
                coreVersion = runCatching { Libv2ray.checkVersionX() }.getOrDefault("")
            )
        )
        proxyOnlyMode = settings.proxyOnlyMode
        refreshTubeNotification(_runtimeState.value)

        try {
            val assetDir = ensureXrayAssetsDirectory(applicationContext)
            Libv2ray.initCoreEnv(assetDir.absolutePath, "")

            val controller = Libv2ray.newCoreController(this)
            coreController = controller

            val allNodes = storage.readNodesSync()
            val resolvedHosts = resolveProxyServerHosts(node, settings, allNodes)
            val xrayConfig = XrayConfigGenerator.generateConfig(node, settings, resolvedHosts, allNodes)
            CoreLogBuffer.i(TAG, "启动节点 [${node.name}] (${node.badgeText()})，模式: ${settings.routingMode.title}")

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
            }

            // 先启动 Xray 本地入站监听（tunFd = 0 表示使用 hev-socks5-tunnel 转发 TUN 流量）
            controller.startLoop(xrayConfig, 0)
            verifySocksInboundReady(settings.socksPort)

            // 再启动 hev-socks5-tunnel 将 TUN 数据包喂给本地 SOCKS5
            if (!settings.proxyOnlyMode && tunFd > 0) {
                val hevOk = startHevTunnel(settings, tunFd)
                if (!hevOk) {
                    error("hev-socks5-tunnel 启动失败：TUN 流量未能桥接到本地代理，常见原因是安装包架构与设备不匹配，或本地端口被占用")
                }
            }

            // 用户在本次尝试进行中点了停止：手动停止优先，不宣告已连接
            if (userRequestedStop) {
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
            // 连接时基线：当前节点的最近一次测速延迟，供运行中劣化探测比较；
            // 从未测速则基线为空，只靠探测失败触发。
            baselineLatencyMs = node.latencyMs
            badProbeStreak = 0
            refreshTubeNotification(_runtimeState.value)
            startTrafficStatsPolling(settings.socksPort)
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
        val builder = Builder().apply {
            setSession("I")
            setMtu(settings.vpnMtu)
            addAddress(VPN_IPV4_CLIENT, 30)
            addRoute("0.0.0.0", 0)

            if (settings.enableIpv6) {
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
                .filter { FormatUtils.isIpLiteral(it) }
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
                if (targets.isEmpty()) {
                    runCatching { builder.addDisallowedApplication(selfPkg) }
                } else {
                    targets.forEach { pkg ->
                        try {
                            builder.addAllowedApplication(pkg)
                        } catch (_: PackageManager.NameNotFoundException) {
                        }
                    }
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
     * 探测 Xray 本地 SOCKS5 入站是否真正监听且接受 noauth 握手，区分内核未就绪与 TUN 桥接失败
     */
    private fun verifySocksInboundReady(port: Int, timeoutMs: Int = SOCKS_PROBE_TIMEOUT_MS) {
        val deadlineMs = System.currentTimeMillis() + timeoutMs
        while (true) {
            val remainingMs = (deadlineMs - System.currentTimeMillis()).toInt()
            if (probeSocksOnce(port, remainingMs.coerceIn(50, timeoutMs))) {
                CoreLogBuffer.i(TAG, "Xray 本地 SOCKS5 入站已就绪 (127.0.0.1:$port, noauth=OK)")
                return
            }
            if (System.currentTimeMillis() >= deadlineMs) {
                break
            }
            Thread.sleep(50L)
        }
        error("Xray 本地入站未就绪 (127.0.0.1:$port)：连接失败")
    }

    private fun handleStartFailure(
        node: ServerNode,
        userMessage: String,
        logMessage: String,
        throwable: Throwable,
        retry: Boolean = false
    ) {
        CoreLogBuffer.e(TAG, logMessage, throwable)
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
        IQuickTileService.requestTileSync(applicationContext)
        if (plannedSwitch) {
            // 计划内切换（自动选节点）失败：不 stopSelf，留给切换流程恢复重连
            CoreLogBuffer.w(TAG, "计划内切换失败，保留服务以恢复重连")
            return
        }
        stopSelf()
    }

    /**
     * 网络锁是否适用：用户开了网络锁 + 断线重连，且当前是 VPN 模式（纯本地代理没有 TUN 可锁）。
     */
    private fun lockApplies(): Boolean {
        if (userRequestedStop || plannedSwitch) return false
        if (proxyOnlyMode) return false
        val settings = AppStorage(applicationContext).readSettingsSnapshotSync()
        return settings.killSwitch && settings.autoReconnect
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
     * 用户关掉网络锁/重连立即生效；成功则退出，手动停止则退出。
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
                    if (userRequestedStop || plannedSwitch) break
                    if (!settings.autoReconnect) {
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
                        IQuickTileService.requestTileSync(applicationContext)
                        stopSelf()
                        break
                    }
                    val keepTun = lockedMode && settings.killSwitch && !settings.proxyOnlyMode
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
                    delay(ReconnectPolicy.nextDelayMs(attempt))
                    if (!isActive || userRequestedStop || plannedSwitch) break
                    startVpnTunnelInternal(retry = true)
                    if (_runtimeState.value.status == VpnStatus.CONNECTED ||
                        _runtimeState.value.status == VpnStatus.ERROR
                    ) break
                    if (userRequestedStop || plannedSwitch) break
                }
            } finally {
                reconnectLoopActive = false
            }
        }
    }

    /**
     * 看门狗入口：连接态下核心/隧道意外死亡时触发。
     * 10 分钟内第 3 次意外断开且开了自动选节点时，先评估换节点，不直接进重连循环；
     * 已有换节点评估在跑时同样由它收尾，这里不再另起重连循环。
     * 否则走常规重连处理。
     */
    private fun handleUnexpectedDisconnect(reason: String) {
        if (userRequestedStop || plannedSwitch) return
        if (_runtimeState.value.status != VpnStatus.CONNECTED) return
        recordReconnectEntry()
        val settings = AppStorage(applicationContext).readSettingsSnapshotSync()
        if (autoSwitchJob?.isActive == true) {
            updateState(_runtimeState.value.copy(status = VpnStatus.CONNECTING, lastError = reason))
            return
        }
        if (settings.autoSelectBestNode && shouldEvaluateAutoSwitch()) {
            updateState(_runtimeState.value.copy(status = VpnStatus.CONNECTING, lastError = reason))
            launchAutoSwitchEvaluation(reason)
            return
        }
        beginReconnect(reason, settings)
    }

    /** 记录一次意外断开，供“10 分钟内重连 ≥ 3 次”触发换节点评估使用。 */
    private fun recordReconnectEntry() {
        val now = System.currentTimeMillis()
        reconnectEntries.add(now)
        reconnectEntries.removeAll { now - it > RECONNECT_COUNT_WINDOW_MS }
    }

    /** 是否到了评估换节点的时机：10 分钟内意外断开 ≥ 3 次，且距上次评估 ≥ 5 分钟。 */
    private fun shouldEvaluateAutoSwitch(): Boolean {
        if (reconnectEntries.size < RECONNECT_COUNT_THRESHOLD) return false
        return System.currentTimeMillis() - lastAutoSwitchEvalMs >= BestNodeSelector.SWITCH_COOLDOWN_MS
    }

    /**
     * 意外断开后的常规处理：没开重连则停服报错；开了网络锁且 TUN 还在则进锁定态重连；
     * 否则无锁重连。锁的前提是 TUN 还开着——TUN 已关时锁不住，改走无锁重连。
     */
    private fun beginReconnect(reason: String, settings: AppSettings) {
        if (!settings.autoReconnect) {
            stopVpnTunnelSync()
            updateState(
                _runtimeState.value.copy(
                    status = VpnStatus.ERROR,
                    lastError = reason
                )
            )
            IQuickTileService.requestTileSync(applicationContext)
            stopSelf()
            return
        }
        if (settings.killSwitch && !settings.proxyOnlyMode && vpnInterface != null) {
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
        val running = if (started) {
            Thread.sleep(80L)
            runCatching { TProxyService.TProxyIsRunning() }.getOrDefault(false)
        } else {
            false
        }
        hevRunning = started && running
        CoreLogBuffer.i(
            TAG,
            "hev-socks5-tunnel 启动状态: $hevRunning (started=$started, running=$running, fd=$tunFd, socks=${settings.socksPort})"
        )
        return hevRunning
    }

    /**
     * 在 VPN 接口启动前通过系统底层 DNS 预解析代理节点域名，避免 Android Go 运行时缺少 /etc/resolv.conf 引发解析失败或环路
     */
    private fun resolveProxyServerHosts(
        node: ServerNode,
        settings: AppSettings,
        allNodes: List<ServerNode>
    ): Map<String, List<String>> {
        val candidateHosts = XrayConfigGenerator.collectTargetHosts(node, allNodes)
            .filter { !FormatUtils.isIpLiteral(it) }
        if (candidateHosts.isEmpty()) return emptyMap()

        val result = linkedMapOf<String, List<String>>()
        candidateHosts.forEach { host ->
            val resolved = runCatching {
                InetAddress.getAllByName(host)
                    .mapNotNull { it.hostAddress }
                    .filter { settings.enableIpv6 || !it.contains(':') }
                    .distinct()
            }.getOrDefault(emptyList())
            if (resolved.isNotEmpty()) {
                result[host] = resolved
                CoreLogBuffer.i(TAG, "已预解析节点域名 $host -> ${resolved.joinToString(", ")}")
            }
        }
        return result
    }

    private fun startTrafficStatsPolling(socksPort: Int) {
        statsJob?.cancel()
        statsJob = serviceScope.launch {
            var totalUp = 0L
            var totalDown = 0L
            var sampleCount = 0

            while (isActive) {
                delay(STATS_POLL_INTERVAL_MS)

                val controller = coreController ?: break
                val rawStats = runCatching { controller.queryAllOutboundTrafficStats() }.getOrNull().orEmpty()
                var sampleUp = 0L
                var sampleDown = 0L
                if (rawStats.isNotEmpty()) {
                    rawStats.split(';').forEach { segment ->
                        val parts = segment.split(',')
                        if (parts.size == 3) {
                            val tag = parts[0]
                            val dir = parts[1]
                            val value = parts[2].toLongOrNull() ?: 0L
                            if (tag == "proxy" || tag.startsWith("proxy-") || tag == "direct") {
                                if (dir == "uplink") sampleUp += value
                                if (dir == "downlink") sampleDown += value
                            }
                        }
                    }
                }
                totalUp += sampleUp
                totalDown += sampleDown

                updateState(
                    _runtimeState.value.copy(
                        uplinkSpeedBps = sampleUp,
                        downlinkSpeedBps = sampleDown,
                        totalUplinkBytes = totalUp,
                        totalDownlinkBytes = totalDown
                    )
                )
                refreshTubeNotification(_runtimeState.value)

                // 看门狗：每 5 次采样确认隧道还活着，死了就走断线处理
                sampleCount++
                if (sampleCount % 5 == 0) {
                    val hevOk = runCatching { TProxyService.TProxyIsRunning() }.getOrDefault(false)
                    val socksOk = hevOk && probeSocksOnce(socksPort, WATCHDOG_PROBE_TIMEOUT_MS)
                    if (!hevOk || !socksOk) {
                        CoreLogBuffer.w(TAG, "看门狗：隧道存活探测失败 (hev=$hevOk, socks=$socksOk)")
                        handleUnexpectedDisconnect("隧道存活探测失败")
                        break
                    }
                }

                // 延迟劣化探测：每 60 次采样对当前节点做一次单点测速
                if (sampleCount % LATENCY_PROBE_INTERVAL_SAMPLES == 0) {
                    launchLatencyProbe()
                }
            }
        }
    }

    /**
     * 单点延迟探测：用测速最小配置对当前节点做一次真连接测速（无本地入站监听，
     * 不会抢占运行中实例的 SOCKS 端口）。连续两次异常（失败，或比连接时基线
     * 差 50% 以上）才触发换节点评估，单次抖动不触发。
     */
    private fun launchLatencyProbe() {
        if (probeJob?.isActive == true) return
        probeJob = serviceScope.launch {
            val storage = AppStorage(applicationContext)
            val settings = storage.readSettingsSnapshotSync()
            if (!settings.autoSelectBestNode) return@launch
            if (_runtimeState.value.status != VpnStatus.CONNECTED) return@launch
            val allNodes = storage.readNodesSync()
            val node = allNodes.firstOrNull { it.id == _runtimeState.value.activeNodeId }
                ?: storage.getSelectedNodeSync() ?: return@launch
            if (node.isGroupNode()) return@launch
            val delayMs = runCatching {
                val cfg = XrayConfigGenerator.generateSpeedTestConfig(node, settings, allNodes)
                Libv2ray.measureOutboundDelay(cfg, settings.speedTestUrl)
            }.getOrElse { -1L }
            val baseline = baselineLatencyMs
            val bad = delayMs <= 0 || (baseline != null && baseline > 0 && delayMs > baseline * 3 / 2)
            if (!bad) {
                badProbeStreak = 0
                return@launch
            }
            badProbeStreak++
            CoreLogBuffer.w(TAG, "当前节点延迟探测异常（延迟=${delayMs}ms，基线=${baseline}ms，连续 $badProbeStreak 次）")
            if (badProbeStreak >= BAD_PROBE_STREAK_TO_TRIGGER) {
                badProbeStreak = 0
                launchAutoSwitchEvaluation("当前节点延迟劣化")
            }
        }
    }

    private fun launchAutoSwitchEvaluation(reason: String) {
        if (autoSwitchJob?.isActive == true) return
        autoSwitchJob = serviceScope.launch { runAutoSwitchEvaluation(reason) }
    }

    /**
     * 换节点评估：全量测速后挑最优节点，满足“比当前快 30% 以上 + 冷却 5 分钟”才切。
     * 切之前置 plannedSwitch，切换不触发网络锁；切完无论成败都清标志。
     * 不切且隧道已死时，恢复常规重连流程。
     */
    private suspend fun runAutoSwitchEvaluation(reason: String) {
        lastAutoSwitchEvalMs = System.currentTimeMillis()
        var switched = false
        try {
            val storage = AppStorage(applicationContext)
            val settings = storage.readSettingsSnapshotSync()
            if (!settings.autoSelectBestNode) return
            val currentNode = storage.getSelectedNodeSync() ?: return
            if (currentNode.isGroupNode()) return
            try {
                AppRepository(applicationContext).measureNodesDelay()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // 测速失败不中断评估：用已有延迟数据继续判断
            }
            val nodes = storage.readNodesSync()
            val best = BestNodeSelector.pickBest(nodes) ?: return
            val current = nodes.firstOrNull { it.id == currentNode.id } ?: currentNode
            if (best.id == current.id) return
            val now = System.currentTimeMillis()
            if (!BestNodeSelector.shouldSwitch(current.latencyMs, best.latencyMs, lastAutoSwitchMs, now)) return
            plannedSwitch = true
            storage.setSelectedNodeIdSync(best.id)
            startVpnTunnelInternal()
            if (_runtimeState.value.status == VpnStatus.CONNECTED) {
                switched = true
                lastAutoSwitchMs = now
                val note = "已自动切换到更优节点「${best.name}」（延迟 ${best.latencyMs} ms）"
                updateState(_runtimeState.value.copy(lastAutoSwitchNote = note))
                CoreLogBuffer.i(TAG, note)
            }
        } finally {
            plannedSwitch = false
            if (!switched) {
                val st = _runtimeState.value.status
                if (st != VpnStatus.CONNECTED && !userRequestedStop) {
                    beginReconnect(reason, AppStorage(applicationContext).readSettingsSnapshotSync())
                }
            }
        }
    }

    private fun stopVpnTunnel() {
        userRequestedStop = true
        reconnectJob?.cancel()
        reconnectJob = null
        reconnectLoopActive = false
        reconnectPreserveTun = false
        autoSwitchJob?.cancel()
        autoSwitchJob = null
        probeJob?.cancel()
        probeJob = null
        serviceScope.launch {
            stopVpnTunnelSync(resetState = true)
            IQuickTileService.requestTileSync(applicationContext)
            stopForegroundCompat()
            stopSelf()
        }
    }

    /** 只停转发层（hev + Xray 核心），TUN 不动，用于网络锁重连。 */
    private fun stopForwardingSync() {
        statsJob?.cancel()
        statsJob = null

        if (hevRunning) {
            runCatching { TProxyService.TProxyStopService() }
            hevRunning = false
        }

        runCatching { coreController?.stopLoop() }
        coreController = null
    }

    /** 只关闭 TUN。 */
    private fun closeTunnelSync() {
        runCatching { vpnInterface?.close() }
        vpnInterface = null
    }

    private fun stopVpnTunnelSync(resetState: Boolean = true) {
        stopForwardingSync()
        closeTunnelSync()

        if (resetState) {
            updateState(VpnRuntimeState(status = VpnStatus.DISCONNECTED))
            CoreLogBuffer.i(TAG, "代理连接已断开")
        }
    }

    // region CoreCallbackHandler 回调
    override fun startup(): Long {
        CoreLogBuffer.i(TAG, "Xray 核心回调: Startup 成功")
        return 0L
    }

    override fun shutdown(): Long {
        CoreLogBuffer.i(TAG, "Xray 核心回调: Shutdown 完成")
        if (_runtimeState.value.status == VpnStatus.CONNECTED && !plannedSwitch && !userRequestedStop) {
            serviceScope.launch { handleUnexpectedDisconnect("Xray 核心意外停止") }
        }
        return 0L
    }

    override fun onEmitStatus(status: Long, message: String?): Long {
        if (!message.isNullOrBlank()) {
            CoreLogBuffer.i(TAG, "Xray 状态 [$status]: $message")
        }
        return 0L
    }
    // endregion

    // region 通知管理
    private fun ensureNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java)
        // 渠道重要性创建后不可修改：只有 IMPORTANCE_DEFAULT 才能让试管通知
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

    private fun stopForegroundCompat() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
    }

    /**
     * VPN 前台服务通知：只有实体试管，没有其他边框和卡片。
     * 管内动效是 10 秒原片逐帧（notif_tube_00..79，125ms 一帧，循环 10 秒），
     * logo + 节点名和实时速率直接叠在试管里面。
     * targetSdk 31+ 时系统仍会强制加上标准标题栏（小图标 + 应用名），应用无法去掉。
     *
     * 保证 10 秒播满、循环不断：每次 notify 都按流逝时间把 ViewFlipper 指到
     * 应有的帧（setDisplayedChild），这样即使系统重建通知视图，动画也不会
     * 被打回第一帧，而是从 10 秒循环里正确的位置继续播。
     */
    private fun buildTubeNotification(nodeText: String? = null, speedText: String? = null, frameIndex: Int = 0): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val tubeViews = RemoteViews(packageName, R.layout.notification_vpn_tube).apply {
            if (nodeText != null) setTextViewText(R.id.tv_tube_node, nodeText)
            if (speedText != null) setTextViewText(R.id.tv_tube_speed, speedText)
            setInt(R.id.vf_tube, "setDisplayedChild", frameIndex)
        }
        val tubeViewsBig = RemoteViews(packageName, R.layout.notification_vpn_tube).apply {
            if (nodeText != null) setTextViewText(R.id.tv_tube_node, nodeText)
            if (speedText != null) setTextViewText(R.id.tv_tube_speed, speedText)
            setInt(R.id.vf_tube, "setDisplayedChild", frameIndex)
        }

        return NotificationCompat.Builder(this, CHANNEL_ID)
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
            .setCustomContentView(tubeViews)
            .setCustomBigContentView(tubeViewsBig)
            .build()
    }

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
        private const val VPN_IPV4_CLIENT = "10.0.0.2"
        private const val VPN_IPV6_CLIENT = "fd00::2"
        private const val SOCKS_PROBE_TIMEOUT_MS = 500
        private const val WATCHDOG_PROBE_TIMEOUT_MS = 800
        private const val HEV_TASK_STACK_SIZE = 86016
        private const val STATS_POLL_INTERVAL_MS = 1000L
        private const val TUBE_TEXT_MIN_INTERVAL_MS = 2000L
        private const val RECONNECT_COUNT_WINDOW_MS = 10 * 60 * 1000L
        private const val RECONNECT_COUNT_THRESHOLD = 3
        private const val LATENCY_PROBE_INTERVAL_SAMPLES = 60
        private const val BAD_PROBE_STREAK_TO_TRIGGER = 2
        private const val ABI_MISMATCH_ERROR = "当前安装包架构与设备不匹配，请改装 arm64-v8a 或 universal 版本"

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

        private val _runtimeState = MutableStateFlow(VpnRuntimeState())
        val runtimeState: StateFlow<VpnRuntimeState> = _runtimeState.asStateFlow()

        private fun updateState(newState: VpnRuntimeState) {
            _runtimeState.value = newState
        }

        fun start(context: Context) {
            val intent = Intent(context, IVpnService::class.java).apply {
                action = ACTION_START
            }
            context.startForegroundService(intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, IVpnService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }

        /**
         * 确保应用私有目录内存在 geoip.dat / geosite.dat，首次从 APK assets 复制
         */
        fun ensureXrayAssetsDirectory(context: Context): File {
            val dir = File(context.filesDir, "xray_assets").apply { mkdirs() }
            listOf("geoip.dat", "geosite.dat").forEach { fileName ->
                val target = File(dir, fileName)
                if (!target.exists() || target.length() == 0L) {
                    runCatching {
                        context.assets.open(fileName).use { input ->
                            target.outputStream().use { output -> input.copyTo(output) }
                        }
                    }.onFailure {
                        CoreLogBuffer.w(TAG, "从 assets 复制 $fileName 失败: ${it.message}")
                    }
                }
            }
            return dir
        }
    }
}
