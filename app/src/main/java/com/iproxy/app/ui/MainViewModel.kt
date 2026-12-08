package com.iproxy.app.ui

import android.app.Application
import android.content.Context
import android.net.VpnService
import android.os.PowerManager
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.iproxy.app.core.update.AppUpdateInfo
import com.iproxy.app.core.update.AppUpdateManager
import com.iproxy.app.core.update.InstallLaunchResult
import com.iproxy.app.core.util.CoreLogBuffer
import com.iproxy.app.core.util.CoreNodeEligibility
import com.iproxy.app.core.util.PlaybackReport
import com.iproxy.app.core.util.NetflixReachability
import com.iproxy.app.core.util.PlaybackSessionTracker
import com.iproxy.app.data.model.AppSettings
import com.iproxy.app.data.model.LogEntry
import com.iproxy.app.data.model.ProxyCore
import com.iproxy.app.data.model.RoutingMode
import com.iproxy.app.data.model.ServerNode
import com.iproxy.app.data.model.Subscription
import com.iproxy.app.data.model.VpnRuntimeState
import com.iproxy.app.data.model.VpnStatus
import com.iproxy.app.data.repository.AppRepository
import com.iproxy.app.data.repository.InstalledAppInfo
import com.iproxy.app.data.repository.LatencyTestProgress
import com.iproxy.app.data.repository.LeakCheckResult
import com.iproxy.app.service.IQuickTileService
import com.iproxy.app.service.VpnCoreSwitcher
import com.iproxy.app.service.IVpnService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.util.Locale

/**
 * 全局共享 ViewModel，统一向各个页面暴露状态与操作方法
 */
class MainViewModel(application: Application) : AndroidViewModel(application) {

    data class PlaybackCaptureState(
        val nodeName: String,
        val elapsedMs: Long,
        val firstFrameMarked: Boolean,
        val buffering: Boolean
    )

    private val repository = AppRepository(application)
    private val updateManager = AppUpdateManager(application)

    val nodes: StateFlow<List<ServerNode>> = repository.nodesFlow
    val subscriptions: StateFlow<List<Subscription>> = repository.subscriptionsFlow
    val selectedNodeId: StateFlow<String?> = repository.selectedNodeIdFlow
    val runtimeState: StateFlow<VpnRuntimeState> = IVpnService.runtimeState
    val logs: StateFlow<List<LogEntry>> = CoreLogBuffer.logsFlow

    val settings: StateFlow<AppSettings> = repository.settingsFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = repository.storage.readSettingsSnapshotSync()
    )

    val selectedNode: StateFlow<ServerNode?> = combine(nodes, selectedNodeId) { list, id ->
        list.firstOrNull { it.id == id } ?: list.firstOrNull()
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    private var playbackTracker: PlaybackSessionTracker? = null
    private val _playbackCapture = MutableStateFlow<PlaybackCaptureState?>(null)
    val playbackCapture: StateFlow<PlaybackCaptureState?> = _playbackCapture.asStateFlow()
    private val _playbackReports = MutableStateFlow(repository.recentPlaybackReports())
    val playbackReports: StateFlow<List<PlaybackReport>> = _playbackReports.asStateFlow()

    private val _isTestingLatency = MutableStateFlow(false)
    val isTestingLatency: StateFlow<Boolean> = _isTestingLatency.asStateFlow()

    private val _latencyTestProgress = MutableStateFlow<LatencyTestProgress?>(null)
    val latencyTestProgress: StateFlow<LatencyTestProgress?> = _latencyTestProgress.asStateFlow()

    private var latencyTestJob: Job? = null

    private val _isCheckingLeak = MutableStateFlow(false)
    val isCheckingLeak: StateFlow<Boolean> = _isCheckingLeak.asStateFlow()

    private val _leakCheckResult = MutableStateFlow<LeakCheckResult?>(null)
    val leakCheckResult: StateFlow<LeakCheckResult?> = _leakCheckResult.asStateFlow()

    private val _leakCheckError = MutableStateFlow<String?>(null)
    val leakCheckError: StateFlow<String?> = _leakCheckError.asStateFlow()
    private val _isCheckingNetflix = MutableStateFlow(false)
    val isCheckingNetflix: StateFlow<Boolean> = _isCheckingNetflix.asStateFlow()
    private val _netflixReachability = MutableStateFlow<NetflixReachability?>(null)
    val netflixReachability: StateFlow<NetflixReachability?> = _netflixReachability.asStateFlow()
    private val _netflixCheckError = MutableStateFlow<String?>(null)
    val netflixCheckError: StateFlow<String?> = _netflixCheckError.asStateFlow()

    // 上一次做过泄漏自检的连接会话签名（节点 + 连接时间 + 关键网络/DNS/分流配置）；切换任意一项都会自动重测
    private var lastAutoLeakCheckSignature: String? = null
    private var autoLeakCheckJob: Job? = null

    private val _isRefreshingSubs = MutableStateFlow(false)
    val isRefreshingSubs: StateFlow<Boolean> = _isRefreshingSubs.asStateFlow()

    private val _isUpdatingGeo = MutableStateFlow(false)
    val isUpdatingGeo: StateFlow<Boolean> = _isUpdatingGeo.asStateFlow()

    private val _installedApps = MutableStateFlow<List<InstalledAppInfo>>(emptyList())
    val installedApps: StateFlow<List<InstalledAppInfo>> = _installedApps.asStateFlow()

    private val _isLoadingApps = MutableStateFlow(false)
    val isLoadingApps: StateFlow<Boolean> = _isLoadingApps.asStateFlow()

    private val _availableUpdate = MutableStateFlow<AppUpdateInfo?>(null)
    val availableUpdate: StateFlow<AppUpdateInfo?> = _availableUpdate.asStateFlow()

    private val _isCheckingUpdate = MutableStateFlow(false)
    val isCheckingUpdate: StateFlow<Boolean> = _isCheckingUpdate.asStateFlow()

    private val _isDownloadingUpdate = MutableStateFlow(false)
    val isDownloadingUpdate: StateFlow<Boolean> = _isDownloadingUpdate.asStateFlow()

    private val _updateDownloadProgress = MutableStateFlow<Float?>(null)
    val updateDownloadProgress: StateFlow<Float?> = _updateDownloadProgress.asStateFlow()

    private val _updateDownloadError = MutableStateFlow<String?>(null)
    val updateDownloadError: StateFlow<String?> = _updateDownloadError.asStateFlow()

    private val _pendingInstallApk = MutableStateFlow<File?>(null)
    val pendingInstallApk: StateFlow<File?> = _pendingInstallApk.asStateFlow()

    private val _signatureMismatch = MutableStateFlow<InstallLaunchResult.SignatureMismatch?>(null)
    val signatureMismatch: StateFlow<InstallLaunchResult.SignatureMismatch?> = _signatureMismatch.asStateFlow()

    private val _toastEvents = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val toastEvents: SharedFlow<String> = _toastEvents.asSharedFlow()

    private val _requestVpnPermissionEvent = MutableSharedFlow<Unit>(extraBufferCapacity = 2)
    val requestVpnPermissionEvent: SharedFlow<Unit> = _requestVpnPermissionEvent.asSharedFlow()

    private val _requestInstallPermissionEvent = MutableSharedFlow<Unit>(extraBufferCapacity = 2)
    val requestInstallPermissionEvent: SharedFlow<Unit> = _requestInstallPermissionEvent.asSharedFlow()

    private val _requestBatteryOptimizationEvent = MutableSharedFlow<Unit>(extraBufferCapacity = 2)
    val requestBatteryOptimizationEvent: SharedFlow<Unit> = _requestBatteryOptimizationEvent.asSharedFlow()

    private val _batteryOptimizationIgnored = MutableStateFlow<Boolean?>(null)
    val batteryOptimizationIgnored: StateFlow<Boolean?> = _batteryOptimizationIgnored.asStateFlow()

    private var initialCheckFailed = false
    private var hasCompletedUpdateCheck = false

    init {
        refreshBatteryOptimizationState()
        checkForAppUpdate(silentIfLatest = true)
        // 订阅到期 / 流量耗尽清理：启动时按已存数据检查一次，命中则清除全部节点与订阅 URL
        viewModelScope.launch {
            runCatching { repository.clearAllIfAnySubscriptionExhaustedOrExpired() }
        }
        viewModelScope.launch {
            runtimeState.collect { state ->
                if (state.activeNodeId != null && state.activeNodeId != selectedNodeId.value) {
                    repository.storage.refreshFromMmkv()
                }
                playbackTracker?.let { tracker ->
                    tracker.sample(state, System.currentTimeMillis())
                    updatePlaybackCapture()
                }
                if (state.status == VpnStatus.CONNECTED && initialCheckFailed && !hasCompletedUpdateCheck) {
                    checkForAppUpdate(silentIfLatest = true)
                }
            }
        }
        // 监听连接会话与关键 DNS/分流参数变化：断开时清除陈旧自检结论，连上或热重载后自动防抖重测。
        viewModelScope.launch {
            combine(runtimeState, settings) { state, curSettings ->
                val sig = if (state.status == VpnStatus.CONNECTED && state.activeNodeId != null) {
                    buildLeakCheckSignature(state, curSettings)
                } else {
                    null
                }
                state.status to sig
            }
                .distinctUntilChanged()
                .collect { (status, signature) ->
                    when (status) {
                        VpnStatus.DISCONNECTED, VpnStatus.ERROR -> {
                            autoLeakCheckJob?.cancel()
                            lastAutoLeakCheckSignature = null
                            _leakCheckResult.value = null
                            _leakCheckError.value = null
                        }
                        VpnStatus.CONNECTING, VpnStatus.DISCONNECTING, VpnStatus.LOCKED -> {
                            autoLeakCheckJob?.cancel()
                            _leakCheckResult.value = null
                            _leakCheckError.value = null
                        }
                        VpnStatus.CONNECTED -> {
                            if (signature != null && signature != lastAutoLeakCheckSignature) {
                                autoLeakCheckJob?.cancel()
                                autoLeakCheckJob = viewModelScope.launch {
                                    delay(800L)
                                    while (_isCheckingLeak.value) delay(400L)
                                    val latestSig = buildLeakCheckSignature(runtimeState.value, settings.value)
                                    if (runtimeState.value.status == VpnStatus.CONNECTED &&
                                        latestSig == signature &&
                                        lastAutoLeakCheckSignature != signature
                                    ) {
                                        runLeakCheck(expectedSignature = signature)
                                    }
                                }
                            }
                        }
                    }
                }
        }
    }

    private fun updatePlaybackCapture() {
        _playbackCapture.value = playbackTracker?.let { tracker ->
            PlaybackCaptureState(
                tracker.nodeName,
                (System.currentTimeMillis() - tracker.startedAtMs).coerceAtLeast(0),
                tracker.hasFirstFrame,
                tracker.isBuffering
            )
        }
    }

    fun startPlaybackCapture() {
        val state = runtimeState.value
        if (state.status != VpnStatus.CONNECTED || state.activeNodeId == null) {
            emitToast("请先连接节点，再开始播放体验记录")
            return
        }
        if (playbackTracker != null) return
        playbackTracker = PlaybackSessionTracker(
            state.activeNodeId, state.activeNodeName.orEmpty(),
            state.coreVersion, System.currentTimeMillis(), state.totalDownlinkBytes
        )
        updatePlaybackCapture()
        emitToast("开始记录；看到首帧和发生缓冲时请手动标记")
    }

    fun markPlaybackFirstFrame() {
        playbackTracker?.firstFrame(System.currentTimeMillis())
        updatePlaybackCapture()
    }

    fun togglePlaybackBuffer() {
        playbackTracker?.let { tracker ->
            if (tracker.isBuffering) tracker.endBuffer(System.currentTimeMillis())
            else tracker.startBuffer(System.currentTimeMillis())
        }
        updatePlaybackCapture()
    }

    fun finishPlaybackCapture() {
        val tracker = playbackTracker ?: return
        val now = System.currentTimeMillis()
        tracker.sample(runtimeState.value, now)
        val report = tracker.finish(now)
        playbackTracker = null
        _playbackCapture.value = null
        repository.recordPlaybackReport(report)
        _playbackReports.value = repository.recentPlaybackReports()
        emitToast("播放体验已保存；可用“播放优选”比较节点")
    }

    fun preferBestPlaybackNode() {
        val wasConnected = runtimeState.value.status == VpnStatus.CONNECTED
        val best = repository.preferBestPlaybackNode()
        emitToast(when {
            best == null -> "请先完成节点测速"
            wasConnected -> "已按播放稳定性排序；当前连接不会被切换"
            else -> "已优选节点：${best.name}"
        })
    }

    private fun buildLeakCheckSignature(state: VpnRuntimeState, curSettings: AppSettings): String? {
        val nodeId = state.activeNodeId ?: return null
        if (state.status != VpnStatus.CONNECTED) return null
        return listOf(
            nodeId,
            state.connectedSinceMs.toString(),
            curSettings.routingMode.name,
            curSettings.remoteDns.trim(),
            curSettings.directDns.trim(),
            curSettings.enableFakeDns.toString(),
            curSettings.enableIpv6.toString(),
            curSettings.proxyOnlyMode.toString()
        ).joinToString("|")
    }

    fun checkForAppUpdate(silentIfLatest: Boolean = false) {
        if (_isCheckingUpdate.value) return
        viewModelScope.launch {
            _isCheckingUpdate.value = true
            updateManager.checkForUpdate()
                .onSuccess { info ->
                    hasCompletedUpdateCheck = true
                    initialCheckFailed = false
                    if (info != null) {
                        _updateDownloadError.value = null
                        _updateDownloadProgress.value = null
                        _pendingInstallApk.value = null
                        _signatureMismatch.value = null
                        _availableUpdate.value = info
                    } else if (!silentIfLatest) {
                        emitToast("当前已是最新版本")
                    }
                }
                .onFailure { err ->
                    initialCheckFailed = true
                    if (!silentIfLatest) {
                        emitToast("检查更新失败: ${err.message ?: "请检查网络"}")
                    }
                }
            _isCheckingUpdate.value = false
        }
    }

    fun dismissUpdateDialog() {
        if (_isDownloadingUpdate.value) return
        _availableUpdate.value = null
        _updateDownloadProgress.value = null
        _updateDownloadError.value = null
        _pendingInstallApk.value = null
        _signatureMismatch.value = null
    }

    fun downloadAndInstallUpdate() {
        val update = _availableUpdate.value ?: return
        val asset = update.apkAsset ?: return
        if (_isDownloadingUpdate.value) return

        viewModelScope.launch {
            _isDownloadingUpdate.value = true
            _updateDownloadError.value = null
            _updateDownloadProgress.value = null
            _signatureMismatch.value = null

            updateManager.downloadApk(asset) { downloaded, total ->
                _updateDownloadProgress.value = if (total > 0L) {
                    (downloaded.toFloat() / total.toFloat()).coerceIn(0f, 1f)
                } else {
                    null
                }
            }.onSuccess { apkFile ->
                _pendingInstallApk.value = apkFile
                handleInstallLaunchResult(updateManager.launchApkInstaller(apkFile))
            }.onFailure { err ->
                _updateDownloadError.value = "下载失败: ${err.message ?: "网络异常"}"
            }

            _isDownloadingUpdate.value = false
        }
    }

    fun retryInstallPendingApk() {
        val apkFile = _pendingInstallApk.value ?: return
        handleInstallLaunchResult(updateManager.launchApkInstaller(apkFile))
    }

    fun savePendingApkAndUninstall() {
        val apkFile = _pendingInstallApk.value ?: return
        viewModelScope.launch {
            updateManager.saveApkToPublicDownloads(apkFile)
                .onSuccess { savedRelPath ->
                    emitToast("安装包已保存到 $savedRelPath，卸载后请在文件管理中打开安装")
                    updateManager.launchUninstallCurrentApp()
                        .onFailure { err ->
                            _updateDownloadError.value = "无法拉起卸载界面: ${err.message}"
                        }
                }
                .onFailure { err ->
                    _updateDownloadError.value = err.message ?: "保存安装包失败，请点击「浏览器下载」"
                }
        }
    }

    private fun handleInstallLaunchResult(result: InstallLaunchResult) {
        when (result) {
            InstallLaunchResult.Launched -> {
                _updateDownloadError.value = null
                _signatureMismatch.value = null
            }
            InstallLaunchResult.NeedsInstallPermission -> {
                emitToast("请先开启「允许来自此来源的应用」安装权限")
                _requestInstallPermissionEvent.tryEmit(Unit)
            }
            is InstallLaunchResult.SignatureMismatch -> {
                _updateDownloadError.value = null
                _signatureMismatch.value = result
            }
            is InstallLaunchResult.Failed -> {
                _updateDownloadError.value = "启动安装失败: ${result.reason}"
            }
        }
    }

    fun selectNode(nodeId: String) {
        repository.selectNode(nodeId)
        IQuickTileService.requestTileSync(getApplication())
        if (VpnCoreSwitcher.isSwitching()) return
        // 若当前已处于连接状态，切换节点后自动热重连以立即生效；
        // 锁定态同样热重连（服务侧会先取消锁的重连循环）
        if (isTunnelActive()) {
            settingsReapplyJob?.cancel()
            IVpnService.reapply(getApplication())
        }
    }

    fun toggleConnection() {
        if (VpnCoreSwitcher.isSwitching()) {
            emitToast("内核正在切换，请稍候")
            return
        }
        val current = runtimeState.value.status
        if (current == VpnStatus.CONNECTED || current == VpnStatus.CONNECTING || current == VpnStatus.LOCKED) {
            settingsReapplyJob?.cancel()
            IVpnService.stop(getApplication())
        } else {
            startConnectionFlow()
        }
    }

    fun startConnectionFlow() {
        if (VpnCoreSwitcher.isSwitching()) return
        val curSettings = settings.value
        if (curSettings.autoPreferPlaybackNode) {
            repository.preferBestPlaybackNode()
        }
        val node = repository.storage.getSelectedNodeSync()
        if (node == null) {
            emitToast("请先导入或添加一个节点")
            return
        }
        val app = getApplication<Application>()
        if (!curSettings.proxyOnlyMode && VpnService.prepare(app) != null) {
            _requestVpnPermissionEvent.tryEmit(Unit)
            return
        }
        runCatching { IVpnService.start(app) }
            .onFailure { emitToast("无法启动 VPN 服务: ${it.message ?: "系统拒绝启动"}") }
    }

    fun onVpnPermissionGranted() {
        runCatching { IVpnService.start(getApplication()) }
            .onFailure { emitToast("无法启动 VPN 服务: ${it.message ?: "系统拒绝启动"}") }
    }

    fun refreshBatteryOptimizationState() {
        val app = getApplication<Application>()
        val pm = app.getSystemService(Context.POWER_SERVICE) as PowerManager
        _batteryOptimizationIgnored.value = pm.isIgnoringBatteryOptimizations(app.packageName)
    }

    fun requestBatteryOptimization() {
        _requestBatteryOptimizationEvent.tryEmit(Unit)
    }

    private fun isTunnelActive(): Boolean {
        val s = runtimeState.value.status
        return s == VpnStatus.CONNECTED || s == VpnStatus.CONNECTING || s == VpnStatus.LOCKED
    }

    private var settingsReapplyJob: Job? = null
    private var autoOptimizeJob: Job? = null

    private fun scheduleAutoOptimizeNodes() {
        autoOptimizeJob?.cancel()
        autoOptimizeJob = viewModelScope.launch {
            runCatching { repository.measureAndPromoteNodes() }
        }
    }

    fun setRoutingMode(mode: RoutingMode) {
        viewModelScope.launch {
            if (VpnCoreSwitcher.isSwitching()) return@launch
            repository.storage.updateSettings { it.copy(routingMode = mode) }
            if (isTunnelActive()) {
                settingsReapplyJob?.cancel()
                IVpnService.reapply(getApplication())
                emitToast("已切换分流模式为「${mode.title}」，正在热重载...")
            }
        }
    }

    private val settingsUpdateMutex = Mutex()

    fun updateSettings(transform: (AppSettings) -> AppSettings) {
        viewModelScope.launch {
            settingsUpdateMutex.withLock {
                if (VpnCoreSwitcher.isSwitching()) {
                    emitToast("内核正在切换，请稍候")
                    return@withLock
                }
                var changedRequiresReapply = false
                var coreChanged = false
                var previousCore = ProxyCore.XRAY
                val wasTunnelActive = isTunnelActive()
                val currentSettings = settings.value
                val requestedSettings = transform(currentSettings).sanitized()
                if (currentSettings.proxyCore != requestedSettings.proxyCore &&
                    requestedSettings.proxyCore == ProxyCore.SING_BOX) {
                    val selected = repository.storage.getSelectedNodeSync()
                    if (selected != null && !CoreNodeEligibility.supports(selected, ProxyCore.SING_BOX)) {
                        emitToast("当前节点暂不支持 sing-box，请先切换到兼容节点")
                        return@withLock
                    }
                    if (requestedSettings.enableFakeDns ||
                        (requestedSettings.aiShieldEnabled && requestedSettings.aiDedicatedNodeId.isNotBlank()) ||
                        requestedSettings.customDirectRules.isNotBlank() ||
                        requestedSettings.customProxyRules.isNotBlank() ||
                        requestedSettings.customBlockRules.isNotBlank()
                    ) {
                        emitToast("sing-box 暂不支持 FakeDNS、自定义规则与独立 AI 出口，请先关闭或清空")
                        return@withLock
                    }
                }
                repository.storage.updateSettings { cur ->
                    val rawNext = transform(cur).sanitized()
                    val next = if (rawNext.aiDedicatedNodeId != cur.aiDedicatedNodeId) {
                        rawNext.copy(
                            aiPinnedExitIp = "",
                            aiCircuitTripped = false,
                            aiCircuitTrippedReason = ""
                        )
                    } else {
                        rawNext
                    }
                    previousCore = cur.proxyCore
                    if (next.requiresTunnelReapplyComparedTo(cur)) {
                        changedRequiresReapply = true
                    }
                    coreChanged = next.proxyCore != cur.proxyCore
                    next
                }
                if (coreChanged) {
                    settingsReapplyJob?.cancel()
                    val app = getApplication<Application>()
                    if (!VpnCoreSwitcher.request(app, previousCore, wasTunnelActive)) {
                        emitToast("内核正在切换，请稍候")
                    }
                    return@withLock
                }
                if (changedRequiresReapply && isTunnelActive()) {
                    settingsReapplyJob?.cancel()
                    settingsReapplyJob = viewModelScope.launch {
                        delay(450)
                        if (isTunnelActive()) {
                            IVpnService.reapply(getApplication())
                            emitToast("新配置已热重载生效")
                        }
                    }
                }
            }
        }
    }

    fun importFromText(raw: String) {
        viewModelScope.launch {
            _isRefreshingSubs.value = true
            repository.importFromText(raw)
                .onSuccess { outcome ->
                    val count = outcome.count
                    if (count == 0) {
                        emitToast("节点已存在，已自动去重")
                    } else {
                        emitToast("已导入 $count 个节点，后台自动测速优选")
                        scheduleAutoOptimizeNodes()
                    }
                    if (outcome.warnings.isNotEmpty()) {
                        emitToast(outcome.warnings.joinToString("；"))
                    }
                }
                .onFailure { err ->
                    emitToast(err.message ?: "导入失败")
                }
            _isRefreshingSubs.value = false
        }
    }

    fun saveNode(node: ServerNode) {
        repository.upsertNode(node)
        if (isTunnelActive() && node.id == selectedNode.value?.id) {
            IVpnService.reapply(getApplication())
        }
        emitToast("节点「${node.name}」已保存")
    }

    fun deleteNode(nodeId: String) {
        repository.deleteNode(nodeId)
        emitToast("已删除节点")
    }

    fun addSubscription(name: String, url: String, autoUpdate: Boolean) {
        viewModelScope.launch {
            _isRefreshingSubs.value = true
            val sub = Subscription(
                name = name.ifBlank { "我的订阅" },
                url = url.trim(),
                autoUpdateEnabled = autoUpdate
            )
            repository.addAndRefreshSubscription(sub)
                .onSuccess { count ->
                    emitToast("订阅添加成功，$count 个节点已自动测速优选")
                    scheduleAutoOptimizeNodes()
                }
                .onFailure { err -> emitToast("订阅拉取失败: ${err.message}") }
            _isRefreshingSubs.value = false
        }
    }

    fun updateSubscription(subId: String, name: String, url: String, autoUpdate: Boolean) {
        viewModelScope.launch {
            _isRefreshingSubs.value = true
            try {
                repository.updateSubscription(
                    subId = subId,
                    name = name,
                    url = url,
                    autoUpdateEnabled = autoUpdate,
                    refreshIfUrlChanged = true
                ).onSuccess { count ->
                    if (count != null) {
                        emitToast("订阅已更新（$count 个节点），正在后台测速")
                        scheduleAutoOptimizeNodes()
                    } else {
                        emitToast("订阅配置已更新")
                    }
                }.onFailure { err ->
                    emitToast("更新订阅失败: ${err.message ?: "请检查订阅地址"}")
                }
            } finally {
                _isRefreshingSubs.value = false
            }
        }
    }

    fun refreshSubscription(subId: String) {
        viewModelScope.launch {
            _isRefreshingSubs.value = true
            repository.refreshSubscription(subId)
                .onSuccess { count ->
                    emitToast("订阅已更新（$count 个节点），正在后台测速")
                    scheduleAutoOptimizeNodes()
                }
                .onFailure { err -> emitToast("更新失败: ${err.message}") }
            _isRefreshingSubs.value = false
        }
    }

    fun refreshAllSubscriptions() {
        viewModelScope.launch {
            if (subscriptions.value.isEmpty()) {
                emitToast("暂无订阅可更新")
                return@launch
            }
            _isRefreshingSubs.value = true
            val count = repository.refreshAllSubscriptions()
            emitToast("全部订阅刷新完成，共 $count 个节点")
            scheduleAutoOptimizeNodes()
            _isRefreshingSubs.value = false
        }
    }

    fun deleteSubscription(subId: String) {
        repository.deleteSubscription(subId, removeNodes = true)
        emitToast("已移除订阅及其下属节点")
    }

    /** 点测速：全部节点真连接测速，测完按纯延迟从快到慢排序。 */
    fun measureAllNodes() {
        if (_isTestingLatency.value) return
        val currentNodes = nodes.value
        if (currentNodes.isEmpty()) {
            emitToast("暂无节点可测速")
            return
        }
        val previousAutoOptimizeJob = autoOptimizeJob
        previousAutoOptimizeJob?.cancel()
        val previousJob = latencyTestJob
        _isTestingLatency.value = true
        _latencyTestProgress.value = LatencyTestProgress(completed = 0, total = currentNodes.size)
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            val self = coroutineContext[Job]
            try {
                previousAutoOptimizeJob?.join()
                previousJob?.cancelAndJoin()
                repository.measureNodesDelay { progress ->
                    if (latencyTestJob === self && self?.isActive == true) {
                        _latencyTestProgress.value = progress
                    }
                }
                if (latencyTestJob === self && self?.isActive == true) {
                    repository.sortNodesByLatency()
                    emitToast("全部节点测速完成，已按延迟从快到慢排序")
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                if (latencyTestJob === self && self?.isActive == true) {
                    emitToast("测速失败: ${err.message ?: "请稍后重试"}")
                }
            } finally {
                if (latencyTestJob === self) {
                    _isTestingLatency.value = false
                    _latencyTestProgress.value = null
                    latencyTestJob = null
                }
            }
        }
        latencyTestJob = job
        job.start()
    }

    fun measureSingleNode(nodeId: String) {
        if (_isTestingLatency.value) return
        autoOptimizeJob?.cancel()
        val previousJob = latencyTestJob
        _isTestingLatency.value = true
        _latencyTestProgress.value = LatencyTestProgress(completed = 0, total = 1)
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            val self = coroutineContext[Job]
            try {
                previousJob?.cancelAndJoin()
                repository.measureNodesDelay(listOf(nodeId)) { progress ->
                    if (latencyTestJob === self && self?.isActive == true) {
                        _latencyTestProgress.value = progress
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                if (latencyTestJob === self && self?.isActive == true) {
                    emitToast("测速失败: ${err.message ?: "请稍后重试"}")
                }
            } finally {
                if (latencyTestJob === self) {
                    _isTestingLatency.value = false
                    _latencyTestProgress.value = null
                    latencyTestJob = null
                }
            }
        }
        latencyTestJob = job
        job.start()
    }

    fun runLeakCheck(expectedSignature: String? = null) {
        if (_isCheckingLeak.value) return
        viewModelScope.launch {
            if (runtimeState.value.status != VpnStatus.CONNECTED) {
                _leakCheckError.value = "未连接，无法检测"
                return@launch
            }
            val currentSig = buildLeakCheckSignature(runtimeState.value, settings.value)
            lastAutoLeakCheckSignature = expectedSignature ?: currentSig
            autoLeakCheckJob?.cancel()
            _isCheckingLeak.value = true
            _leakCheckError.value = null
            try {
                repository.runLeakCheck()
                    .onSuccess { result ->
                        if (runtimeState.value.status == VpnStatus.CONNECTED) {
                            _leakCheckResult.value = result
                        }
                    }
                    .onFailure { err ->
                        if (runtimeState.value.status == VpnStatus.CONNECTED) {
                            _leakCheckError.value = err.message ?: "检测失败"
                        }
                    }
            } finally {
                _isCheckingLeak.value = false
            }
        }
    }

    fun checkNetflixWebsite() {
        if (_isCheckingNetflix.value) return
        viewModelScope.launch {
            _isCheckingNetflix.value = true
            _netflixReachability.value = null
            _netflixCheckError.value = null
            try {
                repository.checkNetflixReachability()
                    .onSuccess { result ->
                        if (runtimeState.value.activeNodeId == result.nodeId) {
                            _netflixReachability.value = result
                        }
                    }
                    .onFailure { _netflixCheckError.value = it.message ?: "Netflix 网站检测失败" }
            } finally {
                _isCheckingNetflix.value = false
            }
        }
    }

    fun clearUnreachableNodes() {
        repository.clearUnreachableNodes()
        emitToast("已清理超时不可用节点")
    }

    fun updateGeoDatabases() {
        viewModelScope.launch {
            _isUpdatingGeo.value = true
            repository.updateGeoDatabases()
                .onSuccess { info ->
                    repository.storage.updateSettings {
                        it.copy(geoDbVersion = info.tag, geoDbUpdatedAtMs = info.updatedAtMs)
                    }
                    if (isTunnelActive()) {
                        settingsReapplyJob?.cancel()
                        IVpnService.reapply(getApplication())
                        emitToast("规则库已更新，正在重新连接以生效")
                    } else {
                        emitToast("规则库已更新，下次连接时生效")
                    }
                }
                .onFailure { err -> emitToast("规则库更新失败: ${err.message}") }
            _isUpdatingGeo.value = false
        }
    }

    /** 广告拦截开关：写设置后若正在连接，热重建一次隧道让新配置立即生效。 */
    fun setBlockAds(enabled: Boolean) {
        viewModelScope.launch {
            repository.storage.updateSettings { it.copy(blockAds = enabled) }
            if (isTunnelActive()) {
                settingsReapplyJob?.cancel()
                IVpnService.reapply(getApplication())
                emitToast(if (enabled) "已开启广告拦截，正在重新应用..." else "已关闭广告拦截，正在重新应用...")
            }
        }
    }

    /** Mux 开关：写设置后若正在连接，热重建一次隧道让新配置立即生效。 */
    fun setMuxEnabled(enabled: Boolean) {
        viewModelScope.launch {
            repository.storage.updateSettings { it.copy(enableMux = enabled) }
            if (isTunnelActive()) {
                settingsReapplyJob?.cancel()
                IVpnService.reapply(getApplication())
                emitToast(if (enabled) "已开启 Mux 多路复用，正在重新应用..." else "已关闭 Mux 多路复用，正在重新应用...")
            }
        }
    }

    /** TCP Fast Open 开关：写设置后若正在连接，热重建一次隧道让新配置立即生效。 */
    fun setTcpFastOpen(enabled: Boolean) {
        viewModelScope.launch {
            repository.storage.updateSettings { it.copy(tcpFastOpen = enabled) }
            if (isTunnelActive()) {
                settingsReapplyJob?.cancel()
                IVpnService.reapply(getApplication())
                emitToast(if (enabled) "已开启 TCP Fast Open，正在重新应用..." else "已关闭 TCP Fast Open，正在重新应用...")
            }
        }
    }

    private var muxConcurrencyReapplyJob: Job? = null

    /**
     * Mux 并发流数：设置立即写（界面数字马上变），重建防抖 800ms——
     * 连点 + / − 时只在停手后重建一次隧道，避免反复闪断。
     */
    fun setMuxConcurrency(value: Int) {
        val clamped = value.coerceIn(1, 128)
        viewModelScope.launch {
            repository.storage.updateSettings { it.copy(muxConcurrency = clamped) }
        }
        muxConcurrencyReapplyJob?.cancel()
        muxConcurrencyReapplyJob = viewModelScope.launch {
            delay(800)
            if (isTunnelActive()) {
                IVpnService.reapply(getApplication())
                emitToast("Mux 并发流数已设为 $clamped，正在重新应用...")
            }
        }
    }

    fun loadInstalledAppsIfNeeded() {
        if (_installedApps.value.isNotEmpty() || _isLoadingApps.value) return
        viewModelScope.launch {
            _isLoadingApps.value = true
            _installedApps.value = repository.loadInstalledApps()
            _isLoadingApps.value = false
        }
    }

    fun toggleAppSelection(packageName: String) {
        updateSettings { cur ->
            val next = cur.selectedAppPackages.toMutableSet()
            if (!next.add(packageName)) {
                next.remove(packageName)
            }
            cur.copy(selectedAppPackages = next)
        }
    }

    fun exportNodeShareLink(node: ServerNode): String = repository.exportNodeShareLink(node)

    suspend fun exportBackupJson(): String = repository.storage.exportBackupJson()

    fun importBackupJson(json: String) {
        viewModelScope.launch {
            val ok = repository.storage.importBackupJson(json)
            emitToast(if (ok) "配置备份已恢复" else "备份格式无效，请检查内容")
        }
    }

    fun clearLogs() {
        CoreLogBuffer.clear()
        emitToast("日志已清空")
    }

    fun exportLogsText(): String = CoreLogBuffer.exportAsText()

    fun getContext(): Context = getApplication()

    private fun emitToast(message: String) {
        _toastEvents.tryEmit(message)
    }
}
