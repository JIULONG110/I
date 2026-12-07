package com.iproxy.app.ui

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.os.PersistableBundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.windowInsetsTopHeight
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import com.iproxy.app.ui.components.AppUpdateDialog
import com.iproxy.app.ui.components.BlueConstellationParticlesCanvas
import com.iproxy.app.ui.components.ColdOpenSplash
import com.iproxy.app.ui.components.ColdOpenSplashGate
import com.iproxy.app.ui.components.LiquidBackdrop
import com.iproxy.app.ui.edex.EdexChrome
import com.iproxy.app.ui.edex.EdexNodesPage
import com.iproxy.app.ui.edex.EdexPageDots
import com.iproxy.app.ui.edex.EdexRoutingPage
import com.iproxy.app.ui.edex.EdexSettingsPage
import com.iproxy.app.ui.edex.EdexSounds
import com.iproxy.app.ui.components.drawGlassCapsule3D
import com.iproxy.app.ui.components.rememberReduceMotionState
import com.iproxy.app.ui.screens.HomeScreen
import com.iproxy.app.ui.screens.NodesScreen
import com.iproxy.app.ui.screens.PerAppSelectorScreen
import com.iproxy.app.ui.screens.QrScanScreen
import com.iproxy.app.ui.screens.RulesAndLogsScreen
import com.iproxy.app.ui.screens.SettingsScreen
import com.iproxy.app.ui.theme.IProxyTheme
import kotlinx.coroutines.launch

/**
 * 「I」主界面 Activity
 */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            IProxyAppRoot()
        }
    }
}

@Composable
fun IProxyAppRoot(viewModel: MainViewModel = viewModel()) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    val settings by viewModel.settings.collectAsState()
    val nodes by viewModel.nodes.collectAsState()
    val subscriptions by viewModel.subscriptions.collectAsState()
    val selectedNode by viewModel.selectedNode.collectAsState()
    val selectedNodeId by viewModel.selectedNodeId.collectAsState()
    val runtimeState by viewModel.runtimeState.collectAsState()
    val logs by viewModel.logs.collectAsState()
    val isTestingLatency by viewModel.isTestingLatency.collectAsState()
    val latencyTestProgress by viewModel.latencyTestProgress.collectAsState()
    val playbackCapture by viewModel.playbackCapture.collectAsState()
    val playbackReports by viewModel.playbackReports.collectAsState()
    val isRefreshingSubs by viewModel.isRefreshingSubs.collectAsState()
    val isUpdatingGeo by viewModel.isUpdatingGeo.collectAsState()
    val installedApps by viewModel.installedApps.collectAsState()
    val isLoadingApps by viewModel.isLoadingApps.collectAsState()

    val availableUpdate by viewModel.availableUpdate.collectAsState()
    val isCheckingUpdate by viewModel.isCheckingUpdate.collectAsState()
    val batteryOptimizationIgnored by viewModel.batteryOptimizationIgnored.collectAsState()
    val isCheckingLeak by viewModel.isCheckingLeak.collectAsState()
    val leakCheckResult by viewModel.leakCheckResult.collectAsState()
    val leakCheckError by viewModel.leakCheckError.collectAsState()
    val isCheckingNetflix by viewModel.isCheckingNetflix.collectAsState()
    val netflixReachability by viewModel.netflixReachability.collectAsState()
    val netflixCheckError by viewModel.netflixCheckError.collectAsState()
    val isDownloadingUpdate by viewModel.isDownloadingUpdate.collectAsState()
    val updateDownloadProgress by viewModel.updateDownloadProgress.collectAsState()
    val updateDownloadError by viewModel.updateDownloadError.collectAsState()
    val pendingInstallApk by viewModel.pendingInstallApk.collectAsState()
    val signatureMismatch by viewModel.signatureMismatch.collectAsState()

    val pagerState = rememberPagerState(pageCount = { 4 })
    val pagerSounds = remember { EdexSounds(context.applicationContext) }
    DisposableEffect(pagerSounds) { onDispose { pagerSounds.release() } }
    var lastPagerPage by remember { mutableIntStateOf(0) }
    LaunchedEffect(pagerState.currentPage) {
        if (pagerState.currentPage != lastPagerPage) {
            pagerSounds.play("panels")
            lastPagerPage = pagerState.currentPage
        }
    }
    var pendingPage by remember { mutableStateOf<Int?>(null) }
    var showQrScanner by remember { mutableStateOf(false) }
    var showPerAppSelector by remember { mutableStateOf(false) }
    var openSubDialogOnNodes by remember { mutableStateOf(false) }
    var showColdOpenSplash by remember { mutableStateOf(!ColdOpenSplashGate.finished) }

    // Android 13+ 通知权限引导（用于展示实时网速通知栏）。等开屏视频播完再问，避免挡住整段开屏。
    val notificationPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ -> }

    // 系统 VPN 授权对话框启动器
    val vpnPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            viewModel.onVpnPermissionGranted()
        } else {
            scope.launch {
                snackbarHostState.showSnackbar("需要授予系统 VPN 权限才能建立加密通道")
            }
        }
    }

    // 未知来源安装权限返回后自动继续安装 APK
    val installPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
            context.packageManager.canRequestPackageInstalls()
        ) {
            viewModel.retryInstallPendingApk()
        }
    }

    // 忽略电池优化设置返回后刷新白名单状态
    val batteryOptLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        viewModel.refreshBatteryOptimizationState()
    }

    LaunchedEffect(showQrScanner, showPerAppSelector, showColdOpenSplash, pendingPage) {
        val page = pendingPage ?: return@LaunchedEffect
        if (showQrScanner || showPerAppSelector || showColdOpenSplash) return@LaunchedEffect
        pagerState.scrollToPage(page)
        pendingPage = null
    }

    LaunchedEffect(showColdOpenSplash) {
        if (showColdOpenSplash) return@LaunchedEffect
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    LaunchedEffect(Unit) {
        viewModel.toastEvents.collect { msg ->
            snackbarHostState.showSnackbar(msg)
        }
    }

    LaunchedEffect(Unit) {
        viewModel.requestVpnPermissionEvent.collect {
            val intent = VpnService.prepare(context)
            if (intent != null) {
                vpnPermLauncher.launch(intent)
            } else {
                viewModel.onVpnPermissionGranted()
            }
        }
    }

    LaunchedEffect(Unit) {
        viewModel.requestInstallPermissionEvent.collect {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
                    data = Uri.parse("package:${context.packageName}")
                }
                installPermLauncher.launch(intent)
            }
        }
    }

    LaunchedEffect(Unit) {
        viewModel.requestBatteryOptimizationEvent.collect {
            val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                data = Uri.parse("package:${context.packageName}")
            }
            batteryOptLauncher.launch(intent)
        }
    }

    fun copyToClipboard(text: String, tip: String, sensitive: Boolean = true) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = ClipData.newPlainText("I", text)
        if (sensitive && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            clip.description.extras = PersistableBundle().apply {
                putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
            }
        }
        cm.setPrimaryClip(clip)
        scope.launch { snackbarHostState.showSnackbar(tip) }
    }

    fun importFromClipboard() {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val text = cm.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
        if (text.isBlank()) {
            scope.launch { snackbarHostState.showSnackbar("剪贴板为空，请先复制节点链接或订阅地址") }
            return
        }
        viewModel.importFromText(text)
    }

    fun openExternalUrl(url: String) {
        runCatching {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }.onFailure {
            scope.launch { snackbarHostState.showSnackbar("无法打开浏览器，请手动访问 Release 页面") }
        }
    }

    IProxyTheme {
        if (showColdOpenSplash) {
            ColdOpenSplash(
                onFinished = {
                    ColdOpenSplashGate.finished = true
                    showColdOpenSplash = false
                }
            )
            return@IProxyTheme
        }
        LiquidBackdrop(status = runtimeState.status) {
            Box(modifier = Modifier.fillMaxSize()) {
                when {
                    showQrScanner -> {
                        QrScanScreen(
                            onScanned = { scanned ->
                                showQrScanner = false
                                viewModel.importFromText(scanned)
                                pendingPage = 1
                            },
                            onScanError = { err ->
                                scope.launch { snackbarHostState.showSnackbar(err) }
                            },
                            onBack = { showQrScanner = false }
                        )
                    }
                    showPerAppSelector -> {
                        PerAppSelectorScreen(
                            apps = installedApps,
                            isLoading = isLoadingApps,
                            selectedPackages = settings.selectedAppPackages,
                            onLoadApps = { viewModel.loadInstalledAppsIfNeeded() },
                            onTogglePackage = { viewModel.toggleAppSelection(it) },
                            onBack = { showPerAppSelector = false }
                        )
                    }
                    else -> {
                        Box(modifier = Modifier.fillMaxSize().background(Color(0xFF05080D))) {
                            Box(
                                Modifier
                                    .fillMaxWidth()
                                    .windowInsetsTopHeight(WindowInsets.statusBars),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    "I  ·  PROXY",
                                    color = Color(0xFFAACFD1),
                                    fontSize = 11.sp,
                                    letterSpacing = 1.sp
                                )
                            }
                            Column(Modifier.fillMaxSize().statusBarsPadding()) {
                            EdexChrome(page = pagerState.currentPage)
                            HorizontalPager(
                                state = pagerState,
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxSize()
                                    .testTag("main_pager"),
                                beyondViewportPageCount = 1
                            ) { page ->
                                when (page) {
                                0 -> HomeScreen(
                                    runtimeState = runtimeState,
                                    selectedNode = selectedNode,
                                    onToggleConnect = { viewModel.toggleConnection() }
                                )
                                1 -> EdexNodesPage(
                                    nodes = nodes,
                                    subscriptions = subscriptions,
                                    selectedNodeId = selectedNodeId,
                                    isTestingLatency = isTestingLatency,
                                    latencyTestProgress = latencyTestProgress,
                                    onSelectNode = { viewModel.selectNode(it) },
                                    onSaveNode = { viewModel.saveNode(it) },
                                    onDeleteNode = { viewModel.deleteNode(it) },
                                    onMeasureAll = { viewModel.measureAllNodes() },
                                    onMeasureSingle = { viewModel.measureSingleNode(it) },
                                    onClearUnreachable = { viewModel.clearUnreachableNodes() },
                                    onImportClipboard = { importFromClipboard() },
                                    onImportRawText = { viewModel.importFromText(it) },
                                    onOpenQrScan = { showQrScanner = true },
                                    onAddSubscription = { n, u, a -> viewModel.addSubscription(n, u, a) },
                                    onUpdateSubscription = { id, n, u, a -> viewModel.updateSubscription(id, n, u, a) },
                                    onDeleteSubscription = { viewModel.deleteSubscription(it) },
                                    onRefreshSubscription = { viewModel.refreshSubscription(it) },
                                    onRefreshAllSubscriptions = { viewModel.refreshAllSubscriptions() },
                                    onCopyText = { text, tip -> copyToClipboard(text, tip) },
                                    onShowMessage = { msg -> scope.launch { snackbarHostState.showSnackbar(msg) } },
                                    onExportShareLink = { viewModel.exportNodeShareLink(it) }
                                )
                                2 -> EdexRoutingPage(
                                    settings = settings,
                                    logs = logs,
                                    isUpdatingGeo = isUpdatingGeo,
                                    onUpdateSettings = { viewModel.updateSettings(it) },
                                    onSetRoutingMode = { viewModel.setRoutingMode(it) },
                                    onSetBlockAds = { viewModel.setBlockAds(it) },
                                    onUpdateGeoDatabases = { viewModel.updateGeoDatabases() },
                                    onOpenPerAppSelector = { showPerAppSelector = true },
                                    onCopyLogs = {
                                        val txt = viewModel.exportLogsText()
                                        if (txt.isBlank()) {
                                            scope.launch { snackbarHostState.showSnackbar("当前暂无日志") }
                                        } else {
                                            copyToClipboard(txt, "已复制全部运行日志")
                                        }
                                    },
                                    onClearLogs = { viewModel.clearLogs() }
                                )
                                3 -> EdexSettingsPage(
                                    settings = settings,
                                    isCheckingUpdate = isCheckingUpdate,
                                    batteryOptimizationIgnored = batteryOptimizationIgnored,
                                    isCheckingLeak = isCheckingLeak,
                                    leakCheckResult = leakCheckResult,
                                    leakCheckError = leakCheckError,
                                    runtimeState = runtimeState,
                                    playbackCapture = playbackCapture,
                                    isCheckingNetflix = isCheckingNetflix,
                                    netflixReachability = netflixReachability,
                                    netflixCheckError = netflixCheckError,
                                    onRunLeakCheck = { viewModel.runLeakCheck() },
                                    onRequestBatteryOptimization = { viewModel.requestBatteryOptimization() },
                                    onUpdateSettings = { viewModel.updateSettings(it) },
                                    onSetMuxEnabled = { viewModel.setMuxEnabled(it) },
                                    onSetMuxConcurrency = { viewModel.setMuxConcurrency(it) },
                                    onSetTcpFastOpen = { viewModel.setTcpFastOpen(it) },
                                    onCheckUpdate = { viewModel.checkForAppUpdate(silentIfLatest = false) },
                                    onCheckNetflix = { viewModel.checkNetflixWebsite() },
                                    onStartPlayback = { viewModel.startPlaybackCapture() },
                                    onMarkFirstFrame = { viewModel.markPlaybackFirstFrame() },
                                    onTogglePlaybackBuffer = { viewModel.togglePlaybackBuffer() },
                                    onFinishPlayback = { viewModel.finishPlaybackCapture() },
                                    onPreferBestPlayback = { viewModel.preferBestPlaybackNode() },
                                    onExportBackup = { viewModel.exportBackupJson() },
                                    onImportBackup = { viewModel.importBackupJson(it) },
                                    onCopyText = { text, tip -> copyToClipboard(text, tip) },
                                    onShowMessage = { msg ->
                                        scope.launch { snackbarHostState.showSnackbar(msg) }
                                    }
                                )
                                }
                            }
                            }

                            EdexPageDots(
                                page = pagerState.currentPage,
                                pageCount = 4,
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .navigationBarsPadding()
                                    .padding(bottom = 4.dp)
                            )

                            SnackbarHost(
                                hostState = snackbarHostState,
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .navigationBarsPadding()
                                    .padding(bottom = 36.dp, start = 20.dp, end = 20.dp)
                            ) { data ->
                                val reduceMotion = rememberReduceMotionState()
                                val toastShape = RoundedCornerShape(20.dp)
                                Box(
                                    modifier = Modifier
                                        .widthIn(max = 400.dp)
                                        .clip(toastShape)
                                        .drawBehind {
                                            drawGlassCapsule3D(
                                                cornerRadiusDp = 20.dp,
                                                active = false,
                                                elevated = true,
                                                accentBorder = Color(0xBD9F8EFF),
                                                innerBevelInsetDp = 2.dp
                                            )
                                        },
                                    contentAlignment = Alignment.Center
                                ) {
                                    BlueConstellationParticlesCanvas(
                                        reduceMotion = reduceMotion,
                                        densityMultiplier = 0.65f,
                                        intensity = 0.80f,
                                        modifier = Modifier.matchParentSize()
                                    )
                                    Text(
                                        text = data.visuals.message,
                                        color = Color(0xFFF4EFFF),
                                        fontSize = 12.sp,
                                        textAlign = TextAlign.Center,
                                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
                                    )
                                }
                            }

                        }
                    }
                }

                availableUpdate?.let { update ->
                    AppUpdateDialog(
                        updateInfo = update,
                        isDownloading = isDownloadingUpdate,
                        downloadProgress = updateDownloadProgress,
                        downloadError = updateDownloadError,
                        hasPendingInstallApk = pendingInstallApk != null,
                        signatureMismatch = signatureMismatch,
                        onDownloadAndInstall = { viewModel.downloadAndInstallUpdate() },
                        onRetryInstall = { viewModel.retryInstallPendingApk() },
                        onExportBackup = {
                            scope.launch {
                                val json = viewModel.exportBackupJson()
                                copyToClipboard(json, "已复制全部节点与配置备份 JSON 到剪贴板")
                            }
                        },
                        onSaveApkAndUninstall = { viewModel.savePendingApkAndUninstall() },
                        onRetryCheck = { viewModel.checkForAppUpdate() },
                        onDismiss = { viewModel.dismissUpdateDialog() }
                    )
                }
            }
        }
    }
}
