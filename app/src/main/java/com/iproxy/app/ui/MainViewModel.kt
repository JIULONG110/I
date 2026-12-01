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
import com.iproxy.app.data.model.AppSettings
import com.iproxy.app.data.model.LogEntry
import com.iproxy.app.data.model.RoutingMode
import com.iproxy.app.core.util.IpPurity
import com.iproxy.app.data.model.ServerNode
import com.iproxy.app.data.model.Subscription
import com.iproxy.app.data.model.ThemeMode
import com.iproxy.app.data.model.VpnRuntimeState
import com.iproxy.app.data.model.VpnStatus
import com.iproxy.app.data.repository.AppRepository
import com.iproxy.app.data.repository.InstalledAppInfo
import com.iproxy.app.data.repository.LeakCheckResult
import com.iproxy.app.service.IQuickTileService
import com.iproxy.app.service.IVpnService
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.File

/**
 * 全局共享 ViewModel，统一向各个页面暴露状态与操作方法
 */
class MainViewModel(application: Application) : AndroidViewModel(application) {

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

    private val _isTestingLatency = MutableStateFlow(false)
    val isTestingLatency: StateFlow<Boolean> = _isTestingLatency.asStateFlow()

    private val _isCheckingUnlock = MutableStateFlow(false)
    val isCheckingUnlock: StateFlow<Boolean> = _isCheckingUnlock.asStateFlow()

    private val _isCheckingLeak = MutableStateFlow(false)
    val isCheckingLeak: StateFlow<Boolean> = _isCheckingLeak.asStateFlow()

    private val _leakCheckResult = MutableStateFlow<LeakCheckResult?>(null)
    val leakCheckResult: StateFlow<LeakCheckResult?> = _leakCheckResult.asStateFlow()

    private val _leakCheckError = MutableStateFlow<String?>(null)
    val leakCheckError: StateFlow<String?> = _leakCheckError.asStateFlow()

    // 上一次做过泄漏自检的节点 id；切换节点后自动重测，用的就是它来判断
    private var lastAutoLeakCheckNodeId: String? = null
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
        // 启动时补查纯净度与信任分：还有没测过的、或有纯净度没分数的节点就刷一次，直连查不走代理。
        viewModelScope.launch {
            val unknownIds = repository.nodesFlow.value
                .filter { it.ipPurity == IpPurity.UNKNOWN || it.ipTrustScore == null }
                .map { it.id }
            if (unknownIds.isNotEmpty()) {
                runCatching { repository.refreshNodesPurity(unknownIds) }
            }
        }
        // 启动时自动刷新过期的订阅（顺带更新剩余流量）：开启自动更新、
        // 且从没刷过或超过更新间隔的订阅，打开 APP 就自动刷一次，不用手动点。
        viewModelScope.launch {
            val staleIds = repository.subscriptionsFlow.value
                .filter { sub ->
                    sub.autoUpdateEnabled && (
                        sub.lastUpdatedAt <= 0L ||
                        System.currentTimeMillis() - sub.lastUpdatedAt > sub.updateIntervalHours * 3600_000L
                    )
                }
                .map { it.id }
            staleIds.forEach { id ->
                runCatching { repository.refreshSubscription(id) }
            }
        }
        viewModelScope.launch {
            runtimeState.collect { state ->
                if (state.status == VpnStatus.CONNECTED && initialCheckFailed && !hasCompletedUpdateCheck) {
                    checkForAppUpdate(silentIfLatest = true)
                }
            }
        }
        // 切换节点后自动重测泄漏：连上新节点就立刻刷新自检结果，不用再手动点
        viewModelScope.launch {
            runtimeState.collect { state ->
                val nodeId = state.activeNodeId
                if (state.status == VpnStatus.CONNECTED && nodeId != null && nodeId != lastAutoLeakCheckNodeId) {
                    autoLeakCheckJob?.cancel()
                    autoLeakCheckJob = viewModelScope.launch {
                        while (_isCheckingLeak.value) delay(500)
                        if (runtimeState.value.status == VpnStatus.CONNECTED
                            && runtimeState.value.activeNodeId == nodeId
                            && lastAutoLeakCheckNodeId != nodeId
                        ) {
                            runLeakCheck()
                        }
                    }
                }
            }
        }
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

    fun cycleThemeMode() {
        updateSettings { current ->
            val next = when (current.themeMode) {
                ThemeMode.SYSTEM -> ThemeMode.LIGHT
                ThemeMode.LIGHT -> ThemeMode.DARK
                ThemeMode.DARK -> ThemeMode.SYSTEM
            }
            current.copy(themeMode = next)
        }
    }

    fun selectNode(nodeId: String) {
        repository.selectNode(nodeId)
        IQuickTileService.requestTileSync(getApplication())
        // 若当前已处于连接状态，切换节点后自动热重连以立即生效；
        // 锁定态同样热重连（服务侧会先取消锁的重连循环）
        val status = runtimeState.value.status
        if (status == VpnStatus.CONNECTED || status == VpnStatus.CONNECTING || status == VpnStatus.LOCKED) {
            startConnectionFlow()
        }
    }

    fun toggleConnection() {
        val current = runtimeState.value.status
        if (current == VpnStatus.CONNECTED || current == VpnStatus.CONNECTING || current == VpnStatus.LOCKED) {
            IVpnService.stop(getApplication())
        } else {
            startConnectionFlow()
        }
    }

    fun startConnectionFlow() {
        val node = selectedNode.value
        if (node == null) {
            emitToast("请先导入或添加一个节点")
            return
        }
        val app = getApplication<Application>()
        val curSettings = settings.value
        if (!curSettings.proxyOnlyMode && VpnService.prepare(app) != null) {
            _requestVpnPermissionEvent.tryEmit(Unit)
            return
        }
        IVpnService.start(app)
    }

    fun onVpnPermissionGranted() {
        IVpnService.start(getApplication())
    }

    fun refreshBatteryOptimizationState() {
        val app = getApplication<Application>()
        val pm = app.getSystemService(Context.POWER_SERVICE) as PowerManager
        _batteryOptimizationIgnored.value = pm.isIgnoringBatteryOptimizations(app.packageName)
    }

    fun requestBatteryOptimization() {
        _requestBatteryOptimizationEvent.tryEmit(Unit)
    }

    fun setRoutingMode(mode: RoutingMode) {
        updateSettings { it.copy(routingMode = mode) }
        if (runtimeState.value.status == VpnStatus.CONNECTED) {
            emitToast("已切换分流模式为「${mode.title}」，正在应用...")
            startConnectionFlow()
        }
    }

    fun updateSettings(transform: (AppSettings) -> AppSettings) {
        viewModelScope.launch {
            repository.storage.updateSettings(transform)
        }
    }

    fun importFromText(raw: String) {
        viewModelScope.launch {
            _isRefreshingSubs.value = true
            repository.importFromText(raw)
                .onSuccess { count ->
                    emitToast("成功导入 $count 个节点")
                }
                .onFailure { err ->
                    emitToast(err.message ?: "导入失败")
                }
            _isRefreshingSubs.value = false
        }
    }

    fun saveNode(node: ServerNode) {
        repository.upsertNode(node)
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
                .onSuccess { count -> emitToast("订阅添加成功，共拉取 $count 个节点") }
                .onFailure { err -> emitToast("订阅拉取失败: ${err.message}") }
            _isRefreshingSubs.value = false
        }
    }

    fun refreshSubscription(subId: String) {
        viewModelScope.launch {
            _isRefreshingSubs.value = true
            repository.refreshSubscription(subId)
                .onSuccess { count -> emitToast("订阅已更新，$count 个节点") }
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
            emitToast("全部订阅刷新完成，共更新 $count 个节点")
            _isRefreshingSubs.value = false
        }
    }

    fun deleteSubscription(subId: String) {
        repository.deleteSubscription(subId, removeNodes = true)
        emitToast("已移除订阅及其下属节点")
    }

    /** 点测速：全部节点真连接测速，测完按延迟从快到慢排序，显示最新速度。 */
    fun measureAllNodes() {
        viewModelScope.launch {
            if (nodes.value.isEmpty()) {
                emitToast("暂无节点可测速")
                return@launch
            }
            _isTestingLatency.value = true
            repository.measureNodesDelay()
            repository.sortNodesByLatency()
            _isTestingLatency.value = false
            emitToast("全部节点测速完成，住宅在前、快的在前")
        }
    }

    fun measureSingleNode(nodeId: String) {
        viewModelScope.launch {
            _isTestingLatency.value = true
            repository.measureNodesDelay(listOf(nodeId))
            _isTestingLatency.value = false
        }
    }

    /** 解锁检测：测全部节点能打开 GPT / Claude / Gemini / Netflix 中的哪些，图标标在节点行里。 */
    fun checkUnlockServices() {
        if (_isCheckingUnlock.value) return
        viewModelScope.launch {
            if (nodes.value.isEmpty()) {
                emitToast("暂无节点可检测")
                return@launch
            }
            _isCheckingUnlock.value = true
            repository.checkUnlockServices()
            _isCheckingUnlock.value = false
            emitToast("解锁检测完成")
        }
    }

    fun runLeakCheck() {
        if (_isCheckingLeak.value) return
        viewModelScope.launch {
            if (runtimeState.value.status != VpnStatus.CONNECTED) {
                _leakCheckError.value = "未连接，无法检测"
                return@launch
            }
            // 记下这次测的是哪个节点，手动点了也不用再自动重测一次
            lastAutoLeakCheckNodeId = runtimeState.value.activeNodeId
            autoLeakCheckJob?.cancel()
            _isCheckingLeak.value = true
            _leakCheckError.value = null
            try {
                repository.runLeakCheck()
                    .onSuccess { _leakCheckResult.value = it }
                    .onFailure { err -> _leakCheckError.value = err.message ?: "检测失败" }
            } finally {
                _isCheckingLeak.value = false
            }
        }
    }

    fun sortByLatency() {
        repository.sortNodesByLatency()
        emitToast("已排序：住宅在前，快的在前")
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
                    if (runtimeState.value.status == VpnStatus.CONNECTED) {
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
            if (runtimeState.value.status == VpnStatus.CONNECTED) {
                IVpnService.reapply(getApplication())
                emitToast(if (enabled) "已开启广告拦截，正在重新应用..." else "已关闭广告拦截，正在重新应用...")
            }
        }
    }

    /** Mux 开关：写设置后若正在连接，热重建一次隧道让新配置立即生效。 */
    fun setMuxEnabled(enabled: Boolean) {
        viewModelScope.launch {
            repository.storage.updateSettings { it.copy(enableMux = enabled) }
            if (runtimeState.value.status == VpnStatus.CONNECTED) {
                IVpnService.reapply(getApplication())
                emitToast(if (enabled) "已开启 Mux 多路复用，正在重新应用..." else "已关闭 Mux 多路复用，正在重新应用...")
            }
        }
    }

    /** TCP Fast Open 开关：写设置后若正在连接，热重建一次隧道让新配置立即生效。 */
    fun setTcpFastOpen(enabled: Boolean) {
        viewModelScope.launch {
            repository.storage.updateSettings { it.copy(tcpFastOpen = enabled) }
            if (runtimeState.value.status == VpnStatus.CONNECTED) {
                IVpnService.reapply(getApplication())
                emitToast(if (enabled) "已开启 TCP Fast Open，正在重新应用..." else "已关闭 TCP Fast Open，正在重新应用...")
            }
        }
    }

    /**
     * 刷新各节点出口 IP 纯净度（机房/住宅）：直连查，不走代理。
     * 节点页打开时补查还没测过的，订阅更新后由仓库直接刷。
     */
    fun refreshNodesPurity() {
        viewModelScope.launch {
            runCatching { repository.refreshNodesPurity() }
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
            if (runtimeState.value.status == VpnStatus.CONNECTED) {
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
