package com.iproxy.app.ui.edex

import android.net.Uri
import androidx.compose.ui.platform.LocalContext
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.iproxy.app.BuildConfig
import com.iproxy.app.core.util.FormatUtils
import com.iproxy.app.core.xray.RoutingRuleMatcher
import com.iproxy.app.data.model.AppSettings
import com.iproxy.app.data.model.LogEntry
import com.iproxy.app.data.model.PerAppMode
import com.iproxy.app.data.model.ProtocolType
import com.iproxy.app.data.model.ProxyCore
import com.iproxy.app.data.model.RoutingMode
import com.iproxy.app.data.model.ServerNode
import com.iproxy.app.data.model.Subscription
import com.iproxy.app.data.repository.LatencyTestProgress
import com.iproxy.app.data.repository.LeakCheckResult
import com.iproxy.app.ui.screens.ProtocolNodeEditorDialog
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.launch

private sealed interface EdexNodeEditor {
    data class Json(val outbound: Boolean, val node: ServerNode?) : EdexNodeEditor
    data class Policy(val node: ServerNode?) : EdexNodeEditor
    data class Chain(val node: ServerNode?) : EdexNodeEditor
    data class Proto(val protocol: ProtocolType, val node: ServerNode?) : EdexNodeEditor
}

private fun editorFor(node: ServerNode): EdexNodeEditor = when (node.protocol) {
    ProtocolType.POLICY_GROUP -> EdexNodeEditor.Policy(node)
    ProtocolType.PROXY_CHAIN -> EdexNodeEditor.Chain(node)
    ProtocolType.CUSTOM_JSON -> EdexNodeEditor.Json(outbound = false, node = node)
    ProtocolType.CUSTOM_OUTBOUND -> EdexNodeEditor.Json(outbound = true, node = node)
    else -> EdexNodeEditor.Proto(node.protocol, node)
}

private val Fg = Color(0xFFAACFD1)
private val Good = Color(0xFF7DFFA0)
private val Warn = Color(0xFFE6D27A)
private val Bad = Color(0xFFE89A7A)

@Composable
fun EdexChrome(page: Int) {
    val fonts = rememberEdexFonts()
    val titles = listOf(
        "CONNECT" to "WORLD VIEW · NETWORK MAP",
        "NODES" to "ENDPOINT DIRECTORY",
        "ROUTING" to "分流规则 · GEO RULES",
        "SETTINGS" to "CORE · DNS · BACKUP"
    )
    val (title, sub) = titles[page.coerceIn(0, 3)]
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(title, color = Fg, fontFamily = fonts.medium, fontSize = 11.sp, letterSpacing = 1.2.sp, modifier = Modifier.weight(1f))
            Text(
                "PAGE 0${page + 1} / 04",
                color = Fg.copy(alpha = 0.55f),
                fontFamily = fonts.light,
                fontSize = 10.sp,
                letterSpacing = 1.sp
            )
        }
        Row(Modifier.fillMaxWidth()) {
            Text(sub, color = Fg.copy(alpha = 0.45f), fontFamily = fonts.light, fontSize = 9.sp, modifier = Modifier.weight(1f))
            Text("SWIPE  ←  →", color = Fg.copy(alpha = 0.45f), fontFamily = fonts.light, fontSize = 9.sp)
        }
    }
}

@Composable
fun EdexNodesPage(
    nodes: List<ServerNode>,
    subscriptions: List<Subscription>,
    selectedNodeId: String?,
    isTestingLatency: Boolean,
    latencyTestProgress: LatencyTestProgress?,
    onSelectNode: (String) -> Unit,
    onSaveNode: (ServerNode) -> Unit,
    onDeleteNode: (String) -> Unit,
    onMeasureAll: () -> Unit,
    onMeasureSingle: (String) -> Unit,
    onClearUnreachable: () -> Unit,
    onImportClipboard: () -> Unit,
    onImportRawText: (String) -> Unit,
    onOpenQrScan: () -> Unit,
    onAddSubscription: (String, String, Boolean) -> Unit,
    onUpdateSubscription: (String, String, String, Boolean) -> Unit,
    onDeleteSubscription: (String) -> Unit,
    onRefreshSubscription: (String) -> Unit,
    onRefreshAllSubscriptions: () -> Unit,
    onCopyText: (String, String) -> Unit,
    onShowMessage: (String) -> Unit,
    onExportShareLink: (ServerNode) -> String
) {
    val fonts = rememberEdexFonts()
    val context = LocalContext.current
    var query by remember { mutableStateOf("") }
    var showAddMenu by remember { mutableStateOf(false) }
    var editingSub by remember { mutableStateOf<Subscription?>(null) }
    var showSubDialog by remember { mutableStateOf(false) }
    var editor by remember { mutableStateOf<EdexNodeEditor?>(null) }
    var actions by remember { mutableStateOf<ServerNode?>(null) }
    val photoQr = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        com.iproxy.app.ui.QrCodeHelper.decodeFromUri(context, uri)
            .onSuccess { onImportRawText(it) }
            .onFailure { onShowMessage(it.message ?: "读取图片失败") }
    }
    val shown = nodes.filter {
        query.isBlank() || it.name.contains(query, true) || it.server.contains(query, true) ||
            it.protocol.displayName.contains(query, true)
    }
    val sub = subscriptions.maxByOrNull { if (it.totalBytes > 0) 1 else 0 }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 36.dp)
    ) {
        EdexPanelTitle("NODE LIST", "${nodes.size} ENDPOINTS", fonts)
        Text("SELECT · TAP TO SWITCH CURRENT NODE", color = Fg.copy(alpha = 0.5f), fontFamily = fonts.light, fontSize = 11.sp)
        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalArrangement = Arrangement.End) {
            EdexMiniButton(if (isTestingLatency) "TEST ${latencyTestProgress?.completed ?: 0}" else "SPEEDTEST", fonts) { onMeasureAll() }
            EdexMiniButton("REFRESH", fonts) { onRefreshAllSubscriptions() }
            EdexMiniButton("CLEAN", fonts) { onClearUnreachable() }
            EdexMiniButton("+", fonts) { showAddMenu = true }
        }
        BasicTextField(
            value = query,
            onValueChange = { query = it },
            textStyle = TextStyle(color = Fg, fontFamily = fonts.light, fontSize = 11.sp),
            cursorBrush = SolidColor(Fg),
            modifier = Modifier.fillMaxWidth().border(1.dp, Fg.copy(alpha = 0.35f)).padding(8.dp),
            decorationBox = { inner ->
                if (query.isEmpty()) Text("SEARCH NODE / ADDR / PROTOCOL", color = Fg.copy(alpha = 0.45f), fontSize = 11.sp)
                inner()
            }
        )
        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(expireLabel(sub), color = Fg.copy(alpha = 0.55f), fontSize = 9.sp, fontFamily = fonts.mono)
            Text(remainLabel(sub), color = Fg.copy(alpha = 0.55f), fontSize = 9.sp, fontFamily = fonts.mono)
        }
        subscriptions.forEach { item ->
            Row(Modifier.fillMaxWidth().padding(bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(item.name.ifBlank { "subscription" }, color = Fg.copy(alpha = 0.7f), fontSize = 10.sp, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                EdexMiniButton("EDIT", fonts) { editingSub = item; showSubDialog = true }
                EdexMiniButton("SYNC", fonts) { onRefreshSubscription(item.id) }
                EdexMiniButton("DEL", fonts) { onDeleteSubscription(item.id) }
            }
        }
        shown.forEach { node ->
            val selected = node.id == selectedNodeId
            val ms = node.latencyMs
            val color = when {
                ms == null || ms <= 0L -> Fg.copy(alpha = 0.45f)
                ms >= 400L -> Bad
                ms >= 200L -> Warn
                else -> Good
            }
            Row(
                Modifier.fillMaxWidth()
                    .combinedClickable(
                        onClick = { onSelectNode(node.id) },
                        onLongClick = { actions = node }
                    )
                    .padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    Modifier.size(10.dp).border(1.dp, Fg.copy(alpha = 0.6f), androidx.compose.foundation.shape.CircleShape)
                        .background(if (selected) Fg else Color.Transparent, androidx.compose.foundation.shape.CircleShape)
                )
                Column(Modifier.weight(1f).padding(horizontal = 8.dp)) {
                    Text(node.name, color = Fg, fontFamily = fonts.medium, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(node.displayAddressSummary(), color = Fg.copy(alpha = 0.5f), fontSize = 9.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Text(
                    if (ms == null || ms <= 0L) "--" else "$ms ms",
                    color = color,
                    fontFamily = fonts.mono,
                    fontSize = 11.sp,
                    modifier = Modifier.clickable { editor = editorFor(node) }
                )
            }
        }
    }
    if (showAddMenu) {
        Dialog(onDismissRequest = { showAddMenu = false }) {
            Column(
                Modifier.background(Color(0xFF05080D)).border(1.dp, Fg).padding(12.dp).verticalScroll(rememberScrollState())
            ) {
                Text("ADD", color = Fg, fontFamily = fonts.medium)
                listOf(
                    "从剪贴板导入分享链接" to { onImportClipboard() },
                    "扫描相机二维码" to { onOpenQrScan() },
                    "扫描图片中的二维码" to {
                        photoQr.launch(androidx.activity.result.PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                    },
                    "添加订阅链接" to { editingSub = null; showSubDialog = true }
                ).forEach { (label, action) ->
                    Text(label, color = Fg, fontSize = 12.sp, modifier = Modifier.padding(top = 10.dp).clickable {
                        showAddMenu = false
                        action()
                    })
                }
                Text("添加自定义配置", color = Fg, fontSize = 12.sp, modifier = Modifier.padding(top = 10.dp).clickable {
                    showAddMenu = false; editor = EdexNodeEditor.Json(false, null)
                })
                Text("添加策略组", color = Fg, fontSize = 12.sp, modifier = Modifier.padding(top = 10.dp).clickable {
                    showAddMenu = false; editor = EdexNodeEditor.Policy(null)
                })
                Text("添加链式代理", color = Fg, fontSize = 12.sp, modifier = Modifier.padding(top = 10.dp).clickable {
                    showAddMenu = false; editor = EdexNodeEditor.Chain(null)
                })
                Text("添加自定义出站", color = Fg, fontSize = 12.sp, modifier = Modifier.padding(top = 10.dp).clickable {
                    showAddMenu = false; editor = EdexNodeEditor.Json(true, null)
                })
                listOf(
                    ProtocolType.VMESS, ProtocolType.VLESS, ProtocolType.SHADOWSOCKS, ProtocolType.TROJAN,
                    ProtocolType.HYSTERIA2, ProtocolType.WIREGUARD, ProtocolType.MASQUE, ProtocolType.SOCKS, ProtocolType.HTTP
                ).forEach { proto ->
                    Text("添加 [${proto.displayName}]", color = Fg, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp).clickable {
                        showAddMenu = false; editor = EdexNodeEditor.Proto(proto, null)
                    })
                }
            }
        }
    }
    actions?.let { node ->
        Dialog(onDismissRequest = { actions = null }) {
            Column(Modifier.background(Color(0xFF05080D)).border(1.dp, Fg).padding(12.dp)) {
                Text(node.name, color = Fg, maxLines = 2)
                Text("EDIT", color = Fg, modifier = Modifier.padding(top = 12.dp).clickable {
                    editor = editorFor(node); actions = null
                })
                Text("MEASURE", color = Fg, modifier = Modifier.padding(top = 12.dp).clickable {
                    onMeasureSingle(node.id); actions = null
                })
                Text("COPY LINK", color = Fg, modifier = Modifier.padding(top = 12.dp).clickable {
                    onCopyText(onExportShareLink(node), "已复制"); actions = null
                })
                Text("DELETE", color = Bad, modifier = Modifier.padding(top = 12.dp).clickable {
                    onDeleteNode(node.id); actions = null
                })
            }
        }
    }
    if (showSubDialog) {
        com.iproxy.app.ui.screens.AddSubscriptionDialog(
            initial = editingSub,
            onDismiss = { showSubDialog = false; editingSub = null },
            onConfirm = { name, url, auto ->
                val current = editingSub
                if (current != null) onUpdateSubscription(current.id, name, url, auto)
                else onAddSubscription(name, url, auto)
                showSubDialog = false
                editingSub = null
            }
        )
    }
    when (val current = editor) {
        is EdexNodeEditor.Json -> com.iproxy.app.ui.screens.CustomJsonEditorDialog(
            isOutbound = current.outbound,
            initial = current.node,
            onDismiss = { editor = null },
            onSave = { onSaveNode(it); editor = null }
        )
        is EdexNodeEditor.Policy -> com.iproxy.app.ui.screens.PolicyGroupEditorDialog(
            initial = current.node,
            allNodes = nodes,
            subscriptions = subscriptions,
            onDismiss = { editor = null },
            onSave = { onSaveNode(it); editor = null }
        )
        is EdexNodeEditor.Chain -> com.iproxy.app.ui.screens.ProxyChainEditorDialog(
            initial = current.node,
            allNodes = nodes,
            onDismiss = { editor = null },
            onSave = { onSaveNode(it); editor = null }
        )
        is EdexNodeEditor.Proto -> ProtocolNodeEditorDialog(
            initialProtocol = current.protocol,
            initialNode = current.node,
            onDismiss = { editor = null },
            onSave = { onSaveNode(it); editor = null }
        )
        null -> Unit
    }
}

@Composable
fun EdexRoutingPage(
    settings: AppSettings,
    logs: List<LogEntry>,
    isUpdatingGeo: Boolean,
    onSetRoutingMode: (RoutingMode) -> Unit,
    onSetBlockAds: (Boolean) -> Unit,
    onUpdateGeoDatabases: () -> Unit,
    onOpenPerAppSelector: () -> Unit,
    onUpdateSettings: ((AppSettings) -> AppSettings) -> Unit,
    onCopyLogs: () -> Unit,
    onClearLogs: () -> Unit
) {
    val fonts = rememberEdexFonts()
    val context = LocalContext.current
    val matcher = remember(context) { RoutingRuleMatcher(context) }
    val scope = rememberCoroutineScope()
    var direct by remember(settings.customDirectRules) { mutableStateOf(settings.customDirectRules) }
    var proxy by remember(settings.customProxyRules) { mutableStateOf(settings.customProxyRules) }
    var block by remember(settings.customBlockRules) { mutableStateOf(settings.customBlockRules) }
    var probe by remember { mutableStateOf("") }
    var verdict by remember { mutableStateOf("--") }
    var showLogs by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 36.dp)) {
        EdexPanelTitle("ROUTING", "分流规则", fonts)
        Text("MODE · GEOIP / GEOSITE · PER-APP", color = Fg.copy(alpha = 0.5f), fontSize = 11.sp, fontFamily = fonts.light)
        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            RoutingMode.entries.forEach { mode ->
                val label = when (mode) {
                    RoutingMode.RULE_BYPASS_CN -> "绕过大陆"
                    RoutingMode.GLOBAL_PROXY -> "全局代理"
                    RoutingMode.DIRECT -> "直连"
                }
                EdexSeg(label, settings.routingMode == mode, fonts, Modifier.weight(1f)) { onSetRoutingMode(mode) }
            }
        }
        Text(
            when (settings.routingMode) {
                RoutingMode.RULE_BYPASS_CN -> "当前：除局域网外海外流量经当前节点转发"
                RoutingMode.GLOBAL_PROXY -> "当前：除局域网外流量经当前节点转发"
                RoutingMode.DIRECT -> "当前：流量直连"
            },
            color = Fg.copy(alpha = 0.4f),
            fontSize = 9.sp
        )
        EdexSwitchRow("拦截常见广告域名", "BLOCK COMMON AD DOMAINS", settings.blockAds, fonts) { onSetBlockAds(!settings.blockAds) }
        Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("在线更新 GeoIP / GeoSite", color = Fg, fontSize = 11.sp)
                Text(geoStamp(settings), color = Fg.copy(alpha = 0.45f), fontSize = 9.sp)
            }
            EdexMiniButton(if (isUpdatingGeo) "..." else "UPDATE", fonts) { onUpdateGeoDatabases() }
        }
        EdexPanelTitle("PER-APP PROXY", when (settings.perAppMode) {
            PerAppMode.DISABLED -> "分应用代理 · OFF"
            PerAppMode.BYPASS_SELECTED -> "绕过所选"
            PerAppMode.ONLY_PROXY_SELECTED -> "仅代理所选"
        }, fonts)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            EdexSeg("关闭", settings.perAppMode == PerAppMode.DISABLED, fonts, Modifier.weight(1f)) {
                onUpdateSettings { it.copy(perAppMode = PerAppMode.DISABLED) }
            }
            EdexSeg("绕过所选", settings.perAppMode == PerAppMode.BYPASS_SELECTED, fonts, Modifier.weight(1f)) {
                onUpdateSettings { it.copy(perAppMode = PerAppMode.BYPASS_SELECTED) }
                onOpenPerAppSelector()
            }
            EdexSeg("仅代理所选", settings.perAppMode == PerAppMode.ONLY_PROXY_SELECTED, fonts, Modifier.weight(1f)) {
                onUpdateSettings { it.copy(perAppMode = PerAppMode.ONLY_PROXY_SELECTED) }
                onOpenPerAppSelector()
            }
        }
        EdexPanelTitle("CUSTOM RULES", "自定义规则", fonts)
        EdexField(proxy, { proxy = it }, "强制走代理", fonts)
        EdexField(direct, { direct = it }, "强制直连", fonts)
        EdexField(block, { block = it }, "屏蔽拦截", fonts)
        Box(Modifier.fillMaxWidth().padding(top = 6.dp).border(1.dp, Fg.copy(alpha = 0.45f)).clickable {
            onUpdateSettings { it.copy(customDirectRules = direct, customProxyRules = proxy, customBlockRules = block) }
        }.padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
            Text("保存自定义规则", color = Fg, fontFamily = fonts.medium, fontSize = 11.sp)
        }
        EdexPanelTitle("DOMAIN TEST", "域名分流测试", fonts)
        EdexField(probe, { probe = it }, "URL / IP", fonts)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("google.com", "baidu.com", "doubleclick.net").forEach { sample ->
                Text(sample, color = Fg, fontSize = 9.sp, modifier = Modifier.border(1.dp, Fg.copy(alpha = 0.35f)).clickable { probe = sample }.padding(4.dp))
            }
        }
        Box(Modifier.fillMaxWidth().padding(top = 6.dp).border(1.dp, Fg.copy(alpha = 0.45f)).clickable {
            scope.launch {
                verdict = runCatching { matcher.evaluate(probe, settings).action.name }.getOrElse { "--" }
            }
        }.padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
            Text("测试分流走向", color = Fg, fontSize = 11.sp)
        }
        Text(verdict, color = Fg, fontFamily = fonts.mono, fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp))
        Text(if (showLogs) "HIDE LOG" else "运行日志", color = Fg, modifier = Modifier.padding(top = 10.dp).clickable { showLogs = !showLogs })
        if (showLogs) {
            Text("COPY", color = Fg, modifier = Modifier.clickable { onCopyLogs() })
            Text("CLEAR", color = Fg, modifier = Modifier.clickable { onClearLogs() })
            logs.takeLast(30).forEach { entry ->
                Text("${entry.level} ${entry.message}", color = Fg.copy(alpha = 0.8f), fontFamily = fonts.mono, fontSize = 9.sp)
            }
        }
    }
}

@Composable
fun EdexSettingsPage(
    settings: AppSettings,
    isCheckingUpdate: Boolean,
    batteryOptimizationIgnored: Boolean?,
    isCheckingLeak: Boolean,
    leakCheckResult: LeakCheckResult?,
    leakCheckError: String?,
    runtimeState: com.iproxy.app.data.model.VpnRuntimeState,
    playbackCapture: com.iproxy.app.ui.MainViewModel.PlaybackCaptureState?,
    isCheckingNetflix: Boolean,
    netflixReachability: com.iproxy.app.core.util.NetflixReachability?,
    netflixCheckError: String?,
    onRunLeakCheck: () -> Unit,
    onRequestBatteryOptimization: () -> Unit,
    onUpdateSettings: ((AppSettings) -> AppSettings) -> Unit,
    onSetMuxEnabled: (Boolean) -> Unit,
    onSetMuxConcurrency: (Int) -> Unit,
    onSetTcpFastOpen: (Boolean) -> Unit,
    onCheckUpdate: () -> Unit,
    onCheckNetflix: () -> Unit,
    onStartPlayback: () -> Unit,
    onMarkFirstFrame: () -> Unit,
    onTogglePlaybackBuffer: () -> Unit,
    onFinishPlayback: () -> Unit,
    onPreferBestPlayback: () -> Unit,
    onExportBackup: suspend () -> String,
    onImportBackup: (String) -> Unit,
    onCopyText: (String, String) -> Unit,
    onShowMessage: (String) -> Unit
) {
    val fonts = rememberEdexFonts()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var dnsLine by remember(settings.remoteDns, settings.directDns) {
        mutableStateOf("DNS ${settings.remoteDns} · ${settings.directDns}")
    }
    var portLine by remember(settings.socksPort, settings.httpPort) {
        mutableStateOf("SOCKS5 ${settings.socksPort} · HTTP ${settings.httpPort}")
    }
    var checkUrl by remember(settings.speedTestUrl) { mutableStateOf(settings.speedTestUrl) }
    var mtu by remember(settings.vpnMtu) { mutableStateOf(settings.vpnMtu.toString()) }
    var muxN by remember(settings.muxConcurrency) { mutableStateOf(settings.muxConcurrency.toString()) }
    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val json = onExportBackup()
            context.contentResolver.openOutputStream(uri)?.use { it.write(json.toByteArray()) }
            onShowMessage("已导出备份")
        }
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        val text = context.contentResolver.openInputStream(uri)?.bufferedReader()?.readText().orEmpty()
        if (text.isNotBlank()) onImportBackup(text)
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 36.dp)) {
        EdexPanelTitle("SETTINGS", "核心参数与备份", fonts)
        Text("GROUND LEVEL · CORE / DNS / BACKUP", color = Fg.copy(alpha = 0.5f), fontSize = 11.sp)
        Text("路由与内核", color = Fg.copy(alpha = 0.4f), fontSize = 9.sp, modifier = Modifier.padding(top = 8.dp))
        EdexSwitchRow(
            "sing-box 内核",
            if (settings.proxyCore == ProxyCore.SING_BOX) "sing-box" else "Xray-core",
            settings.proxyCore == ProxyCore.SING_BOX,
            fonts
        ) {
            onUpdateSettings { it.copy(proxyCore = if (it.proxyCore == ProxyCore.SING_BOX) ProxyCore.XRAY else ProxyCore.SING_BOX) }
        }
        EdexSwitchRow("绕过局域网", "BYPASS LAN", true, fonts) {
            onShowMessage("局域网地址始终直连")
        }
        EdexSwitchRow("IPv6 防泄漏", "IPV6 LEAK PROTECTION", !settings.enableIpv6, fonts) {
            onUpdateSettings { it.copy(enableIpv6 = !it.enableIpv6) }
        }
        EdexSwitchRow("开机自启", "BOOT ON LAUNCH", settings.autoBootConnect, fonts) {
            onUpdateSettings { it.copy(autoBootConnect = !it.autoBootConnect) }
        }
        EdexSwitchRow("TCP Fast Open", "", settings.tcpFastOpen, fonts) { onSetTcpFastOpen(!settings.tcpFastOpen) }
        EdexSwitchRow("TLS fragment", "", settings.enableFragment, fonts) {
            onUpdateSettings { it.copy(enableFragment = !it.enableFragment) }
        }
        Box(Modifier.fillMaxWidth().padding(vertical = 8.dp).border(1.dp, Fg.copy(alpha = 0.45f)).clickable { onRequestBatteryOptimization() }.padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
            Text(
                if (batteryOptimizationIgnored == true) "已忽略电池优化" else "忽略电池优化",
                color = Fg,
                fontSize = 11.sp
            )
        }
        Text("连接信息", color = Fg.copy(alpha = 0.4f), fontSize = 9.sp)
        Text(
            connectionInfo(leakCheckResult, leakCheckError, isCheckingLeak),
            color = Fg,
            fontFamily = fonts.mono,
            fontSize = 10.sp,
            lineHeight = 14.sp,
            modifier = Modifier.fillMaxWidth().border(1.dp, Fg.copy(alpha = 0.25f)).clickable { onRunLeakCheck() }.padding(8.dp)
        )
        Text("DNS 与本地端口", color = Fg.copy(alpha = 0.4f), fontSize = 9.sp, modifier = Modifier.padding(top = 8.dp))
        EdexField(dnsLine, { dnsLine = it }, "DNS 1.1.1.1 · 223.5.5.5", fonts)
        EdexField(portLine, { portLine = it }, "SOCKS5 10808 · HTTP 10809", fonts)
        EdexField(checkUrl, { checkUrl = it }, "CHECK https://www.gstatic.com/generate_204", fonts)
        Box(Modifier.fillMaxWidth().padding(vertical = 6.dp).border(1.dp, Fg.copy(alpha = 0.45f)).clickable {
            val (remote, direct) = parseDnsLine(dnsLine, settings)
            val (socksPort, httpPort) = parsePortLine(portLine, settings)
            onUpdateSettings {
                it.copy(
                    remoteDns = remote,
                    directDns = direct,
                    socksPort = socksPort,
                    httpPort = httpPort,
                    speedTestUrl = checkUrl.ifBlank { it.speedTestUrl },
                    vpnMtu = mtu.toIntOrNull()?.coerceIn(1280, 9000) ?: it.vpnMtu,
                    muxConcurrency = muxN.toIntOrNull()?.coerceIn(1, 1024) ?: it.muxConcurrency
                )
            }
            muxN.toIntOrNull()?.let { onSetMuxConcurrency(it.coerceIn(1, 1024)) }
            onShowMessage("已保存网络参数")
        }.padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
            Text("保存并应用参数", color = Fg, fontSize = 11.sp)
        }
        Text("配置备份 · 关于 I", color = Fg.copy(alpha = 0.4f), fontSize = 9.sp)
        Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("导出 / 导入 config.json", color = Fg, fontSize = 11.sp, modifier = Modifier.weight(1f))
            EdexMiniButton("IO", fonts) { exportLauncher.launch("config.json") }
            EdexMiniButton("IN", fonts) { importLauncher.launch(arrayOf("application/json", "text/plain", "*/*")) }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(if (isCheckingUpdate) "正在检查软件更新" else "检查软件更新", color = Fg, fontSize = 11.sp, modifier = Modifier.clickable { onCheckUpdate() })
            Text("v${BuildConfig.VERSION_NAME}", color = Fg.copy(alpha = 0.7f), fontSize = 11.sp)
        }
        Text("MORE", color = Fg.copy(alpha = 0.4f), fontSize = 9.sp, modifier = Modifier.padding(top = 14.dp))
        EdexSwitchRow("FakeDNS 加速", if (settings.proxyCore == ProxyCore.SING_BOX) "sing-box 不支持" else "", settings.enableFakeDns, fonts) {
            onUpdateSettings { it.copy(enableFakeDns = !it.enableFakeDns) }
        }
        EdexSwitchRow("Mux 多路复用", "", settings.enableMux, fonts) { onSetMuxEnabled(!settings.enableMux) }
        EdexField(muxN, { muxN = it }, "Mux 并发", fonts)
        EdexSwitchRow("断线自动重连", "", settings.autoReconnect, fonts) {
            onUpdateSettings { it.copy(autoReconnect = !it.autoReconnect) }
        }
        EdexSwitchRow("网络锁", "意外断开时保持拦截", settings.killSwitch, fonts) {
            onUpdateSettings { it.copy(killSwitch = !it.killSwitch) }
        }
        EdexSwitchRow("局域网共享代理", "0.0.0.0 监听", settings.allowLanShare, fonts) {
            onUpdateSettings { it.copy(allowLanShare = !it.allowLanShare) }
        }
        EdexSwitchRow("仅本地代理", "不开 VPN", settings.proxyOnlyMode, fonts) {
            onUpdateSettings { it.copy(proxyOnlyMode = !it.proxyOnlyMode) }
        }
        EdexSwitchRow("连接前优选播放节点", "", settings.autoPreferPlaybackNode, fonts) {
            onUpdateSettings { it.copy(autoPreferPlaybackNode = !it.autoPreferPlaybackNode) }
        }
        EdexSwitchRow("重连失败尝试备用节点", "", settings.autoFallbackNode, fonts) {
            onUpdateSettings { it.copy(autoFallbackNode = !it.autoFallbackNode) }
        }
        EdexField(mtu, { mtu = it }, "MTU", fonts)
        Text("播放体验", color = Fg.copy(alpha = 0.4f), fontSize = 9.sp, modifier = Modifier.padding(top = 8.dp))
        Text(
            playbackCapture?.let { "记录中 ${it.nodeName} · ${it.elapsedMs / 1000}s" } ?: "未在记录",
            color = Fg,
            fontSize = 11.sp
        )
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            EdexMiniButton("开始", fonts, onStartPlayback)
            EdexMiniButton(if (playbackCapture?.firstFrameMarked == true) "已标记首帧" else "首帧", fonts, onMarkFirstFrame)
            EdexMiniButton(if (playbackCapture?.buffering == true) "缓冲结束" else "缓冲", fonts, onTogglePlaybackBuffer)
            EdexMiniButton("结束", fonts, onFinishPlayback)
        }
        Text("按播放稳定性优选", color = Fg, fontSize = 11.sp, modifier = Modifier.padding(top = 8.dp).clickable { onPreferBestPlayback() })
        Text(
            when {
                isCheckingNetflix -> "正在检查 Netflix 网站"
                netflixCheckError != null -> netflixCheckError
                netflixReachability != null -> netflixReachability.summary
                else -> "检查 Netflix 网站连通性"
            },
            color = Fg,
            fontSize = 11.sp,
            modifier = Modifier.padding(top = 8.dp).clickable { onCheckNetflix() }
        )
        Text("复制脱敏诊断报告", color = Fg, fontSize = 11.sp, modifier = Modifier.padding(top = 8.dp).clickable {
            onCopyText(
                com.iproxy.app.core.util.ConnectionDiagnosticReport.create(runtimeState, settings, leakCheckResult, leakCheckError),
                "已复制脱敏连接诊断报告"
            )
        })
        Text("复制备份 JSON", color = Fg, fontSize = 11.sp, modifier = Modifier.padding(top = 8.dp).clickable {
            scope.launch { onCopyText(onExportBackup(), "已复制备份") }
        })
    }
}

@Composable
private fun EdexPanelTitle(left: String, right: String, fonts: EdexFonts) {
    Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(Fg.copy(alpha = 0.3f)))
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(left, color = Fg, fontFamily = fonts.medium, fontSize = 12.sp, letterSpacing = 1.sp)
            Text(right, color = Fg.copy(alpha = 0.5f), fontSize = 10.sp)
        }
    }
}

@Composable
private fun EdexMiniButton(label: String, fonts: EdexFonts, onClick: () -> Unit) {
    Text(
        label,
        color = Fg,
        fontFamily = fonts.medium,
        fontSize = 10.sp,
        modifier = Modifier.padding(start = 6.dp).border(1.dp, Fg.copy(alpha = 0.4f)).clickable(onClick = onClick).padding(horizontal = 8.dp, vertical = 4.dp)
    )
}

@Composable
private fun EdexSeg(label: String, on: Boolean, fonts: EdexFonts, modifier: Modifier, onClick: () -> Unit) {
    Box(
        modifier.border(1.dp, if (on) Fg else Fg.copy(alpha = 0.35f)).background(if (on) Fg.copy(alpha = 0.18f) else Color.Transparent)
            .clickable(onClick = onClick).padding(vertical = 7.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(label, color = Fg.copy(alpha = if (on) 1f else 0.55f), fontFamily = fonts.medium, fontSize = 10.sp, maxLines = 1)
    }
}

@Composable
private fun EdexSwitchRow(title: String, desc: String, on: Boolean, fonts: EdexFonts, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, color = Fg, fontSize = 11.sp, fontFamily = fonts.light)
            if (desc.isNotBlank()) Text(desc, color = Fg.copy(alpha = 0.45f), fontSize = 9.sp)
        }
        Box(Modifier.width(34.dp).height(14.dp).border(1.dp, Fg.copy(alpha = 0.5f))) {
            Box(
                Modifier.padding(1.dp).size(10.dp).align(if (on) Alignment.CenterEnd else Alignment.CenterStart)
                    .background(if (on) Fg else Fg.copy(alpha = 0.35f))
            )
        }
    }
}

@Composable
private fun EdexField(value: String, onChange: (String) -> Unit, hint: String, fonts: EdexFonts) {
    BasicTextField(
        value = value,
        onValueChange = onChange,
        textStyle = TextStyle(color = Fg, fontFamily = fonts.mono, fontSize = 10.sp),
        cursorBrush = SolidColor(Fg),
        modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp).border(1.dp, Fg.copy(alpha = 0.25f)).padding(8.dp),
        decorationBox = { inner ->
            if (value.isEmpty()) Text(hint, color = Fg.copy(alpha = 0.4f), fontSize = 10.sp)
            inner()
        }
    )
}

private fun geoStamp(settings: AppSettings): String {
    val time = if (settings.geoDbUpdatedAtMs > 0L) {
        SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(settings.geoDbUpdatedAtMs))
    } else ""
    val ver = settings.geoDbVersion.trim()
    return when {
        ver.isNotEmpty() && time.isNotEmpty() -> "$ver · $time"
        time.isNotEmpty() -> time
        ver.isNotEmpty() -> ver
        else -> "--"
    }
}

private fun connectionInfo(result: LeakCheckResult?, error: String?, checking: Boolean): String {
    if (checking) return "检测中"
    if (result == null) return error ?: "--"
    val place = listOf(result.country, result.region, result.city).filter { it.isNotBlank() }.joinToString(" · ")
    val asn = result.ipAsn.ifBlank { "--" }
    val purity = result.ipPurityReason.ifBlank { "residential check unavailable" }
    return "IP ${result.publicIp.ifBlank { "--" }}\n${place.ifBlank { "--" }}\nASN $asn / $purity"
}

private fun parseDnsLine(line: String, settings: AppSettings): Pair<String, String> {
    val body = line.removePrefix("DNS").trim()
    val parts = body.split("·", "·").map { it.trim() }.filter { it.isNotEmpty() }
    val remote = parts.getOrNull(0)?.takeIf { it.isNotBlank() } ?: settings.remoteDns
    val direct = parts.getOrNull(1)?.takeIf { it.isNotBlank() } ?: settings.directDns
    return remote to direct
}

private fun parsePortLine(line: String, settings: AppSettings): Pair<Int, Int> {
    val numbers = Regex("\\d+").findAll(line).map { it.value.toIntOrNull() }.filterNotNull().toList()
    val socks = numbers.getOrNull(0)?.takeIf { it in 1..65535 } ?: settings.socksPort
    val http = numbers.getOrNull(1)?.takeIf { it in 1..65535 } ?: settings.httpPort
    return socks to http
}

private fun expireLabel(sub: Subscription?): String {
    val sec = sub?.expireTimestampSec ?: -1L
    if (sec <= 0L) return "EXP --"
    return "EXP " + SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(sec * 1000L))
}

private fun remainLabel(sub: Subscription?): String {
    if (sub == null || sub.totalBytes <= 0L || sub.remainingBytes < 0L) return "REMAIN --"
    return "REMAIN ${FormatUtils.formatBytes(sub.remainingBytes)} · ${FormatUtils.formatBytes(sub.totalBytes)}"
}

