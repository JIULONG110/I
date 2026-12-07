package com.iproxy.app.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.iproxy.app.BuildConfig
import com.iproxy.app.core.util.BackupFileCodec
import com.iproxy.app.core.util.ConnectionDiagnosticReport
import com.iproxy.app.core.util.DnsVerdict
import com.iproxy.app.core.util.IpPurity
import com.iproxy.app.core.util.LeakVerdict
import com.iproxy.app.core.util.NetflixReachability
import com.iproxy.app.core.util.PlaybackReport
import com.iproxy.app.core.util.VendorAutostartHint
import com.iproxy.app.data.model.AppSettings
import com.iproxy.app.data.model.ProxyCore
import com.iproxy.app.data.model.RoutingMode
import com.iproxy.app.data.model.VpnRuntimeState
import com.iproxy.app.data.repository.LeakCheckResult
import com.iproxy.app.ui.MainViewModel
import com.iproxy.app.ui.components.GlassActionButton
import com.iproxy.app.ui.components.GlassDialog
import com.iproxy.app.ui.components.GlassDivider
import com.iproxy.app.ui.components.GlassGhostButton
import com.iproxy.app.ui.components.GlassLoadingIndicator
import com.iproxy.app.ui.components.GlassSecondaryButton
import com.iproxy.app.ui.components.GlassTextField
import com.iproxy.app.ui.components.GlassTubeRow
import com.iproxy.app.ui.components.LiquidGlassCard
import com.iproxy.app.ui.components.ProtoTextMuted
import com.iproxy.app.ui.components.ProtoTextPrimary
import com.iproxy.app.ui.components.ProtoTextSubtle
import com.iproxy.app.ui.components.PrototypeSwitch
import com.iproxy.app.ui.components.drawGlassCapsule3D
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 设置页：全面采用 3D 蓝色实体玻璃材质与持续流动蓝色星链粒子，开启/关闭状态均有动效且一目了然。
 */
@Composable
fun SettingsScreen(
    settings: AppSettings,
    isCheckingUpdate: Boolean,
    batteryOptimizationIgnored: Boolean?,
    isCheckingLeak: Boolean,
    leakCheckResult: LeakCheckResult?,
    leakCheckError: String?,
    isCheckingNetflix: Boolean,
    netflixReachability: NetflixReachability?,
    netflixCheckError: String?,
    selectedNodeName: String?,
    runtimeState: VpnRuntimeState,
    vpnConnected: Boolean,
    playbackCapture: MainViewModel.PlaybackCaptureState?,
    playbackReports: List<PlaybackReport>,
    onStartPlaybackCapture: () -> Unit,
    onMarkFirstFrame: () -> Unit,
    onTogglePlaybackBuffer: () -> Unit,
    onFinishPlaybackCapture: () -> Unit,
    onPreferBestPlaybackNode: () -> Unit,
    onRunLeakCheck: () -> Unit,
    onCheckNetflixWebsite: () -> Unit,
    onRequestBatteryOptimization: () -> Unit,
    onUpdateSettings: ((AppSettings) -> AppSettings) -> Unit,
    onSetMuxEnabled: (Boolean) -> Unit,
    onSetMuxConcurrency: (Int) -> Unit,
    onSetTcpFastOpen: (Boolean) -> Unit,
    onCheckUpdate: () -> Unit,
    onExportBackup: suspend () -> String,
    onImportBackup: (String) -> Unit,
    onCopyText: (String, String) -> Unit,
    onShowMessage: (String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var remoteDns by remember(settings.remoteDns) { mutableStateOf(settings.remoteDns) }
    var directDns by remember(settings.directDns) { mutableStateOf(settings.directDns) }
    var socksPortStr by remember(settings.socksPort) { mutableStateOf(settings.socksPort.toString()) }
    var httpPortStr by remember(settings.httpPort) { mutableStateOf(settings.httpPort.toString()) }
    var mtuStr by remember(settings.vpnMtu) { mutableStateOf(settings.vpnMtu.toString()) }
    var speedUrl by remember(settings.speedTestUrl) { mutableStateOf(settings.speedTestUrl) }
    var showImportBackupDialog by remember { mutableStateOf(false) }
    var isExportingBackup by remember { mutableStateOf(false) }
    var isImportingBackup by remember { mutableStateOf(false) }
    val isBackupBusy = isExportingBackup || isImportingBackup
    // 设置页不加载任一原生内核；切换内核后只在连接时初始化选中的内核。
    val coreVersion = if (settings.proxyCore == ProxyCore.SING_BOX) "sing-box" else "Xray-core"

    val exportBackupLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(BackupFileCodec.MIME_TYPE_JSON)
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            isExportingBackup = true
            try {
                withContext(Dispatchers.IO) {
                    val json = onExportBackup()
                    val outputStream = context.contentResolver.openOutputStream(uri)
                        ?: error("无法写入所选文件")
                    outputStream.use { out ->
                        out.write(json.toByteArray(Charsets.UTF_8))
                        out.flush()
                    }
                }
                onShowMessage("已导出全部节点与配置备份文件")
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                onShowMessage("导出备份文件失败：${t.message?.takeIf { it.isNotBlank() } ?: "未知错误"}")
            } finally {
                isExportingBackup = false
            }
        }
    }

    val importBackupLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            isImportingBackup = true
            try {
                val validJson = withContext(Dispatchers.IO) {
                    val inputStream = context.contentResolver.openInputStream(uri)
                        ?: error("无法打开所选文件")
                    inputStream.use { input ->
                        BackupFileCodec.readAndValidateBackup(input).getOrThrow()
                    }
                }
                onImportBackup(validJson)
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                onShowMessage(t.message?.takeIf { it.isNotBlank() } ?: "读取备份文件失败")
            } finally {
                isImportingBackup = false
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Spacer(modifier = Modifier.height(12.dp))

        Text(
            text = "SETTINGS  /  PAGE 04 / 04",
            fontSize = 17.sp,
            lineHeight = 29.sp,
            fontWeight = FontWeight.Bold,
            color = ProtoTextPrimary,
            modifier = Modifier.padding(horizontal = 2.dp)
        )
        Text(
            text = "终端界面 · 核心参数与备份",
            fontSize = 13.sp,
            color = ProtoTextMuted,
            modifier = Modifier.padding(start = 2.dp, bottom = 6.dp)
        )
        Text("连接与内核", fontSize = 15.sp, fontWeight = FontWeight.Bold,
            color = ProtoTextPrimary, modifier = Modifier.padding(start = 4.dp))

        // 1. 核心连接与协议开关（每行开关在 ON/OFF 态均有实体玻璃与粒子流）
        Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SettingToggleRow(
                title = "sing-box 内核",
                subtitle = "开启后用 sing-box；当前不支持 FakeDNS 与自定义分流规则，关闭时用 Xray",
                checked = settings.proxyCore == ProxyCore.SING_BOX,
                onCheckedChange = { enabled ->
                    if (enabled && (settings.enableFakeDns || settings.customDirectRules.isNotBlank() ||
                            settings.customProxyRules.isNotBlank() || settings.customBlockRules.isNotBlank())) {
                        onShowMessage("请先关闭 FakeDNS 并清空自定义规则，再切换 sing-box")
                    } else {
                        onUpdateSettings { it.copy(proxyCore = if (enabled) ProxyCore.SING_BOX else ProxyCore.XRAY) }
                    }
                }
            )
            SettingToggleRow(
                title = "断线后自动重连",
                subtitle = "网络波动恢复时自动重新建立加密通道",
                checked = settings.autoReconnect,
                onCheckedChange = { v -> onUpdateSettings { it.copy(autoReconnect = v) } }
            )
            SettingToggleRow(
                title = "网络锁",
                subtitle = "意外断开时尽量保持 TUN 拦截；完整断网保护请在系统 VPN 设置中开启始终开启与阻止无 VPN 连接",
                checked = settings.killSwitch,
                onCheckedChange = { v -> onUpdateSettings { it.copy(killSwitch = v) } }
            )
            SettingToggleRow(
                title = "开机自动连接",
                subtitle = "开机后自动用上次的节点建立加密通道",
                checked = settings.autoBootConnect,
                onCheckedChange = { v -> onUpdateSettings { it.copy(autoBootConnect = v) } }
            )
            SettingToggleRow(
                title = "局域网共享代理",
                subtitle = "监听 0.0.0.0:${settings.socksPort}/${settings.httpPort}，允许同 Wi-Fi 设备共享连接",
                checked = settings.allowLanShare,
                onCheckedChange = { v -> onUpdateSettings { it.copy(allowLanShare = v) } }
            )
            SettingToggleRow(
                title = "仅本地代理模式（不开 VPN）",
                subtitle = "仅开启本地 SOCKS5/HTTP 端口，适合配合其他系统代理使用",
                checked = settings.proxyOnlyMode,
                onCheckedChange = { v -> onUpdateSettings { it.copy(proxyOnlyMode = v) } }
            )
            SettingToggleRow(
                title = "启用 IPv6 路由",
                subtitle = "若当地网络和节点均支持 IPv6 可开启",
                checked = settings.enableIpv6,
                onCheckedChange = { v -> onUpdateSettings { it.copy(enableIpv6 = v) } }
            )
            SettingToggleRow(
                title = "FakeDNS 加速",
                subtitle = if (settings.proxyCore == ProxyCore.SING_BOX) "当前 sing-box 内核不支持；请切换 Xray" else "减少 DNS 查询延迟，提升网页首包速度",
                checked = settings.enableFakeDns,
                onCheckedChange = { enabled ->
                    if (enabled && settings.proxyCore == ProxyCore.SING_BOX) {
                        onShowMessage("FakeDNS 暂需 Xray 内核")
                    } else {
                        onUpdateSettings { it.copy(enableFakeDns = enabled) }
                    }
                }
            )
            SettingToggleRow(
                title = "Mux 多路复用",
                subtitle = "多条流复用一条连接，减少握手开销；不适用于 XTLS Vision 与 XHTTP",
                checked = settings.enableMux,
                onCheckedChange = { v -> onSetMuxEnabled(v) }
            )
            if (settings.enableMux) {
                MuxConcurrencyRow(
                    value = settings.muxConcurrency,
                    enabled = true,
                    onValueChange = { v -> onSetMuxConcurrency(v) }
                )
            }
            SettingToggleRow(
                title = "TCP Fast Open",
                subtitle = "握手时携带数据，减少一次往返延迟；部分网络/运营商支持不好，开启后连接异常请关闭",
                checked = settings.tcpFastOpen,
                onCheckedChange = { v -> onSetTcpFastOpen(v) }
            )
            SettingToggleRow(
                title = "TLS Fragment 分片防阻断",
                subtitle = "将 TLS 握手分片发送以降低特定网络干扰",
                checked = settings.enableFragment,
                onCheckedChange = { v -> onUpdateSettings { it.copy(enableFragment = v) } }
            )
        }

        // 2. 电池优化与自启动
        LiquidGlassCard(nodeTubeStyle = true, modifier = Modifier.fillMaxWidth(), cornerRadius = 24.dp, particleCount = 22, seedOffsetSec = 0.6f) {
            Column(modifier = Modifier.fillMaxWidth()) {
                StatusValueRow(
                    title = "忽略电池优化",
                    value = when (batteryOptimizationIgnored) {
                        true -> "已加入白名单"
                        false -> "未加入白名单"
                        null -> "读取中…"
                    },
                    positive = batteryOptimizationIgnored == true
                )
                GlassDivider()
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    GlassSecondaryButton(
                        onClick = onRequestBatteryOptimization,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("去系统设置申请忽略电池优化", fontWeight = FontWeight.SemiBold)
                    }
                    Text(
                        text = VendorAutostartHint.currentHint(),
                        fontSize = 11.sp,
                        lineHeight = 17.sp,
                        color = ProtoTextSubtle
                    )
                    Text(
                        text = "提示：开机自启与后台保活还受厂商自启动管理影响，若开机后未自动连接，请按上方路径手动允许。",
                        fontSize = 11.sp,
                        lineHeight = 17.sp,
                        color = ProtoTextSubtle
                    )
                }
            }
        }

        // 3. 连接自检（检测请求经本地 SOCKS5 入站，与 TUN 转发同一条路）
        LiquidGlassCard(nodeTubeStyle = true, modifier = Modifier.fillMaxWidth(), cornerRadius = 24.dp, particleCount = 22, seedOffsetSec = 1.5f) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("连接自检", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = ProtoTextPrimary)
                GlassActionButton(
                    onClick = onRunLeakCheck,
                    enabled = !isCheckingLeak,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(if (isCheckingLeak) "正在并发检测…" else "检测连接状态", fontWeight = FontWeight.SemiBold)
                }
                GlassSecondaryButton(
                    onClick = {
                        onCopyText(
                            ConnectionDiagnosticReport.create(runtimeState, settings, leakCheckResult, leakCheckError),
                            "已复制脱敏连接诊断报告"
                        )
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("复制脱敏诊断报告", fontWeight = FontWeight.SemiBold)
                }
                if (isCheckingLeak) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        GlassLoadingIndicator(compact = true)
                        Text(
                            text = "正在并发校验直连基线、代理出口与 DNS 通路…",
                            fontSize = 11.sp,
                            color = ProtoTextMuted
                        )
                    }
                }
                if (leakCheckError != null) {
                    Text(leakCheckError, fontSize = 12.sp, lineHeight = 18.sp, color = Color(0xFFFCA5A5))
                }
                if (leakCheckResult != null) {
                    val targetName = leakCheckResult.testedNodeName.ifBlank { selectedNodeName ?: "当前节点" }
                    val timeStr = remember(leakCheckResult.checkedAtMs) {
                        SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(leakCheckResult.checkedAtMs))
                    }
                    Text(
                        text = "实测：$targetName · ${leakCheckResult.routingMode.title} · $timeStr",
                        fontSize = 11.sp,
                        color = Color(0xFFBFF5FF)
                    )
                    GlassDivider()
                    val (verdictText, verdictColor) = when (leakCheckResult.verdict) {
                        LeakVerdict.NOT_LEAKED -> "隧道 · 未泄漏" to Color(0xFF4ADE80)
                        LeakVerdict.LEAK_DETECTED -> "隧道 · 检测到泄漏" to Color(0xFFF87171)
                        LeakVerdict.UNKNOWN -> "隧道 · 无法判断" to Color(0xFFFBBF24)
                    }
                    Text(
                        verdictText,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        color = verdictColor
                    )
                    Text(
                        leakCheckResult.verdictReason,
                        fontSize = 12.sp,
                        lineHeight = 18.sp,
                        color = ProtoTextSubtle
                    )
                    GlassDivider()
                    val (dnsVerdictText, dnsVerdictColor) = when (leakCheckResult.dnsVerdict) {
                        DnsVerdict.NOT_LEAKED -> "DNS · 未泄漏" to Color(0xFF4ADE80)
                        DnsVerdict.LEAK_DETECTED -> "DNS · 检测到DNS泄漏" to Color(0xFFF87171)
                        DnsVerdict.NOT_MEASURED -> if (leakCheckResult.dnsModuleResolved) {
                            "DNS · 解析正常，出口未验证" to Color(0xFFFBBF24)
                        } else {
                            "DNS · 无法验证" to Color(0xFFFBBF24)
                        }
                    }
                    Text(
                        dnsVerdictText,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        color = dnsVerdictColor
                    )
                    Text(
                        leakCheckResult.dnsVerdictReason,
                        fontSize = 12.sp,
                        lineHeight = 18.sp,
                        color = ProtoTextSubtle
                    )
                    Text(
                        "主 DNS 模块解析：${if (leakCheckResult.dnsModuleResolved) "已验证" else "未证实"} · " +
                            "DNS 出口 IP：${if (leakCheckResult.dnsMeasured) "已实测" else "未测出"}",
                        fontSize = 11.sp,
                        lineHeight = 16.sp,
                        color = ProtoTextMuted
                    )
                    if (leakCheckResult.dnsModuleResolved && !leakCheckResult.dnsMeasured) {
                        Text(
                            "需要验证 DNS 出口 IP 时，请换支持 TCP/53 的节点重测。",
                            fontSize = 11.sp,
                            lineHeight = 16.sp,
                            color = ProtoTextMuted
                        )
                    }
                    GlassDivider()
                    LeakCheckRow(label = "出口 IP", value = leakCheckResult.publicIp)
                    GlassDivider()
                    LeakCheckRow(
                        label = "所在地",
                        value = listOf(leakCheckResult.country, leakCheckResult.region, leakCheckResult.city)
                            .filter { it.isNotBlank() }.joinToString(" ")
                    )
                    GlassDivider()
                    LeakCheckRow(label = "运营商", value = leakCheckResult.isp)
                    GlassDivider()
                    val (purityText, purityColor) = when (leakCheckResult.ipPurity) {
                        IpPurity.RESIDENTIAL -> "住宅 IP" to Color(0xFF4ADE80)
                        IpPurity.DATACENTER -> "机房 IP" to Color(0xFFFBBF24)
                        IpPurity.UNKNOWN -> "未测出" to Color(0xFFFBBF24)
                    }
                    val trustScore = leakCheckResult.ipTrustScore
                    Text(
                        if (trustScore != null) "$purityText $trustScore" else purityText,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        color = purityColor
                    )
                    if (leakCheckResult.ipPurityReason.isNotBlank()) {
                        Text(
                            leakCheckResult.ipPurityReason,
                            fontSize = 12.sp,
                            lineHeight = 18.sp,
                            color = ProtoTextSubtle
                        )
                    }
                    if (leakCheckResult.ipAsn.isNotBlank()) {
                        GlassDivider()
                        LeakCheckRow(label = "ASN", value = leakCheckResult.ipAsn)
                    }
                    if (leakCheckResult.directIp.isNotBlank()) {
                        GlassDivider()
                        LeakCheckRow(label = "直连 IP", value = leakCheckResult.directIp)
                    }
                    GlassDivider()
                    LeakCheckRow(
                        label = "DNS 查到的 IP",
                        value = if (leakCheckResult.dnsMeasured) {
                            leakCheckResult.dnsResolverIp + "（实测）"
                        } else if (leakCheckResult.dnsModuleResolved &&
                            leakCheckResult.dnsVerdict == DnsVerdict.NOT_MEASURED) {
                            "出口未验证（主 DNS 正常）"
                        } else {
                            "未测出"
                        }
                    )
                    val dnsDiag = leakCheckResult.dnsModuleSummary.ifBlank {
                        leakCheckResult.dnsServerId.takeIf { it.isNotBlank() }?.let { "解析服务器：$it" }.orEmpty()
                    }
                    if (dnsDiag.isNotBlank()) {
                        Text(
                            text = "DNS 通路：$dnsDiag",
                            fontSize = 11.sp,
                            lineHeight = 17.sp,
                            color = ProtoTextSubtle
                        )
                    }
                }
                Text(
                    text = "请对照：你当前选的节点是「${selectedNodeName ?: "未选择"}」，如果上面显示的地区 / ISP 与节点所在地明显不符，说明流量可能没有走代理。",
                    fontSize = 11.sp,
                    lineHeight = 17.sp,
                    color = ProtoTextSubtle
                )
                if (settings.routingMode == RoutingMode.DIRECT) {
                    Text(
                        text = "当前为直连模式：检测请求经本地 SOCKS 走直连出口，显示的 IP 就是真实 IP，这是预期行为，不是泄漏。",
                        fontSize = 11.sp,
                        lineHeight = 17.sp,
                        color = ProtoTextSubtle
                    )
                }
                if (settings.proxyOnlyMode) {
                    Text(
                        text = "仅本地代理模式下也可检测：检测走本地 SOCKS5 入站，不依赖 VPN 通道。",
                        fontSize = 11.sp,
                        lineHeight = 17.sp,
                        color = ProtoTextSubtle
                    )
                }
            }
        }

        // 4. DNS 与本地端口
        LiquidGlassCard(nodeTubeStyle = true, modifier = Modifier.fillMaxWidth(), cornerRadius = 24.dp, particleCount = 26, seedOffsetSec = 1.1f) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("DNS 与本地端口", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = ProtoTextPrimary)

                GlassTextField(
                    denseParticles = true,
                    value = remoteDns,
                    onValueChange = { remoteDns = it },
                    label = "境外代理 DNS (支持 IP 如 1.1.1.1 或 DoH/DoT URL)",
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    text = "提示：支持纯 IP、https:// 或 tls:// DNS 地址；代理内核会处理 TUN DNS 查询。",
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                    color = ProtoTextSubtle
                )
                GlassTextField(
                    denseParticles = true,
                    value = directDns,
                    onValueChange = { directDns = it },
                    label = "国内直连 DNS (例如 223.5.5.5)",
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    GlassTextField(
                        denseParticles = true,
                        value = socksPortStr,
                        onValueChange = { socksPortStr = it.filter { c -> c.isDigit() } },
                        label = "SOCKS5",
                        modifier = Modifier.weight(1f)
                    )
                    GlassTextField(
                        denseParticles = true,
                        value = httpPortStr,
                        onValueChange = { httpPortStr = it.filter { c -> c.isDigit() } },
                        label = "HTTP",
                        modifier = Modifier.weight(1f)
                    )
                    GlassTextField(
                        denseParticles = true,
                        value = mtuStr,
                        onValueChange = { mtuStr = it.filter { c -> c.isDigit() } },
                        label = "MTU",
                        modifier = Modifier.weight(1f)
                    )
                }
                GlassTextField(
                    denseParticles = true,
                    value = speedUrl,
                    onValueChange = { speedUrl = it },
                    label = "真连接测速目标 URL",
                    modifier = Modifier.fillMaxWidth()
                )
                GlassActionButton(
                    onClick = {
                        val parsedSocks = socksPortStr.toIntOrNull()?.takeIn(1024, 65535)
                        val parsedHttp = httpPortStr.toIntOrNull()?.takeIn(1024, 65535)
                        val parsedMtu = mtuStr.toIntOrNull()?.takeIn(1200, 9000)
                        val validatedSpeedUrl = speedUrl.trim().ifBlank { "https://www.gstatic.com/generate_204" }
                        val speedUri = Uri.parse(validatedSpeedUrl)
                        when {
                            parsedSocks == null || parsedHttp == null -> {
                                onShowMessage("端口号需在 1024 - 65535 之间")
                            }
                            parsedSocks == parsedHttp -> {
                                onShowMessage("SOCKS5 与 HTTP 端口不能相同")
                            }
                            parsedMtu == null -> {
                                onShowMessage("MTU 需在 1200 - 9000 之间")
                            }
                            speedUri.scheme?.lowercase() !in setOf("http", "https") || speedUri.host.isNullOrBlank() -> {
                                onShowMessage("测速目标需填写有效的 HTTP 或 HTTPS 链接")
                            }
                            else -> {
                                onUpdateSettings {
                                    it.copy(
                                        remoteDns = remoteDns.trim().ifBlank { "1.1.1.1" },
                                        directDns = directDns.trim().ifBlank { "223.5.5.5" },
                                        socksPort = parsedSocks,
                                        httpPort = parsedHttp,
                                        vpnMtu = parsedMtu,
                                        speedTestUrl = validatedSpeedUrl
                                    )
                                }
                                onShowMessage("已保存网络参数")
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("保存网络参数", fontWeight = FontWeight.SemiBold)
                }
            }
        }

        // 播放体验记录只使用用户标记和 VPN 汇总数据，不读取流媒体应用内容。
        LiquidGlassCard(nodeTubeStyle = true, modifier = Modifier.fillMaxWidth(), cornerRadius = 24.dp, particleCount = 20, seedOffsetSec = 2.4f) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Text(
                    "播放体验与节点优选",
                    modifier = Modifier.padding(start = 15.dp, end = 15.dp, top = 15.dp),
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    color = ProtoTextPrimary
                )
                Text(
                    "开始记录后切到播放器；回到此处标记首帧、缓冲开始与结束（标记时间含切换应用耗时）。中断和 VPN 下行估算自动记录，不等同于 Netflix 自身统计；sing-box 估算还包含本应用其他流量。",
                    modifier = Modifier.padding(horizontal = 15.dp, vertical = 8.dp),
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                    color = ProtoTextMuted
                )
                GlassDivider()
                if (playbackCapture == null) {
                    UtilityActionRow(
                        title = "开始播放体验记录",
                        subtitle = "连接后开始；不会自动切换正在使用的节点",
                        enabled = vpnConnected,
                        onClick = onStartPlaybackCapture
                    )
                } else {
                    Text(
                        "记录中：${playbackCapture.nodeName} · ${playbackCapture.elapsedMs / 1000} 秒",
                        modifier = Modifier.padding(horizontal = 15.dp, vertical = 8.dp),
                        fontSize = 12.sp,
                        color = ProtoTextPrimary
                    )
                    UtilityActionRow(
                        title = if (playbackCapture.firstFrameMarked) "已标记首帧" else "标记出现首帧",
                        enabled = !playbackCapture.firstFrameMarked,
                        onClick = onMarkFirstFrame
                    )
                    UtilityActionRow(
                        title = if (playbackCapture.buffering) "标记缓冲结束" else "标记缓冲开始",
                        onClick = onTogglePlaybackBuffer
                    )
                    UtilityActionRow(title = "结束并保存记录", onClick = onFinishPlaybackCapture)
                }
                GlassDivider()
                SettingToggleRow(
                    title = "连接前优选播放节点",
                    subtitle = "仅在手动发起连接时，从已测速节点中优选；默认关闭",
                    checked = settings.autoPreferPlaybackNode,
                    onCheckedChange = { enabled -> onUpdateSettings { it.copy(autoPreferPlaybackNode = enabled) } }
                )
                SettingToggleRow(
                    title = "重连失败时尝试备用节点",
                    subtitle = "需开启自动重连；失败后选择近期测通的备用节点，播放中可能中断",
                    checked = settings.autoFallbackNode,
                    onCheckedChange = { enabled ->
                        if (enabled && !settings.autoReconnect) {
                            onShowMessage("请先开启断线后自动重连")
                        } else {
                            onUpdateSettings { it.copy(autoFallbackNode = enabled) }
                        }
                    }
                )
                GlassDivider()
                UtilityActionRow(
                    title = if (isCheckingNetflix) "正在检查 Netflix 网站…" else "检查 Netflix 网站连通性",
                    subtitle = "只测网站是否响应，不代表片库或影片播放权限",
                    enabled = vpnConnected && !isCheckingNetflix,
                    onClick = onCheckNetflixWebsite
                )
                if (netflixReachability != null && netflixReachability.nodeId == runtimeState.activeNodeId) {
                    Text(
                        netflixReachability.summary,
                        modifier = Modifier.padding(horizontal = 15.dp, vertical = 6.dp),
                        fontSize = 11.sp,
                        lineHeight = 16.sp,
                        color = ProtoTextSubtle
                    )
                }
                if (netflixCheckError != null) {
                    Text(
                        "网站检查失败：$netflixCheckError",
                        modifier = Modifier.padding(horizontal = 15.dp, vertical = 6.dp),
                        fontSize = 11.sp,
                        lineHeight = 16.sp,
                        color = Color(0xFFFCA5A5)
                    )
                }
                GlassDivider()
                UtilityActionRow(
                    title = "按播放稳定性优选节点",
                    subtitle = "综合近期带宽、延迟和已记录的缓冲；连接中只排序",
                    onClick = onPreferBestPlaybackNode
                )
                playbackReports.take(3).forEachIndexed { index, report ->
                    val averageMbps = if (report.durationMs > 0) {
                        report.downlinkBytes * 8.0 / (report.durationMs / 1000.0) / 1_000_000.0
                    } else 0.0
                    Text(
                        "${if (index == 0) "最近一次" else "历史 ${index + 1}"}：${report.nodeName} · " +
                            "${report.durationMs / 60_000} 分钟 · 首帧 ${report.firstFrameMs?.let { "${it / 1000.0} 秒" } ?: "未标记"} · " +
                            "缓冲 ${report.bufferCount} 次 / ${report.bufferDurationMs / 1000} 秒 · " +
                            "连接中断 ${report.interruptions} 次 / ${report.interruptionDurationMs / 1000} 秒 · " +
                            "平均 VPN 下行估算 ${String.format(Locale.US, "%.1f", averageMbps)} Mbps",
                        modifier = Modifier.padding(start = 15.dp, end = 15.dp, bottom = 15.dp),
                        fontSize = 11.sp,
                        lineHeight = 16.sp,
                        color = ProtoTextMuted
                    )
                }
            }
        }

        // 5. 备份与工具操作行
        LiquidGlassCard(nodeTubeStyle = true, modifier = Modifier.fillMaxWidth(), cornerRadius = 24.dp, particleCount = 20, seedOffsetSec = 2.0f) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "配置备份与恢复",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        color = ProtoTextPrimary
                    )
                    Text(
                        text = "导出或恢复包含全部节点、订阅与设置的 .json 备份文件；也可通过下方剪贴板或粘贴方式操作。",
                        fontSize = 11.sp,
                        lineHeight = 16.sp,
                        color = ProtoTextMuted
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        GlassActionButton(
                            onClick = {
                                exportBackupLauncher.launch(BackupFileCodec.defaultBackupFileName())
                            },
                            enabled = !isBackupBusy,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 11.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            if (isExportingBackup) {
                                GlassLoadingIndicator(compact = true)
                            } else {
                                Icon(
                                    imageVector = Icons.Rounded.Download,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = if (isExportingBackup) "导出中…" else "导出 .json",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        GlassSecondaryButton(
                            onClick = {
                                importBackupLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
                            },
                            enabled = !isBackupBusy,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 11.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            if (isImportingBackup) {
                                GlassLoadingIndicator(compact = true)
                            } else {
                                Icon(
                                    imageVector = Icons.Rounded.UploadFile,
                                    contentDescription = null,
                                    tint = Color(0xFF4BE8FF),
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = if (isImportingBackup) "读取中…" else "导入 .json",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
                GlassDivider()
                UtilityActionRow(
                    title = "导出全部节点与配置备份",
                    subtitle = "复制备份 JSON 到剪贴板",
                    enabled = !isBackupBusy,
                    onClick = {
                        scope.launch {
                            isExportingBackup = true
                            try {
                                val json = withContext(Dispatchers.IO) { onExportBackup() }
                                onCopyText(json, "已导出全部节点与设置备份 JSON 到剪贴板")
                            } catch (e: CancellationException) {
                                throw e
                            } catch (t: Throwable) {
                                onShowMessage("导出备份失败：${t.message?.takeIf { it.isNotBlank() } ?: "未知错误"}")
                            } finally {
                                isExportingBackup = false
                            }
                        }
                    }
                )
                GlassDivider()
                UtilityActionRow(
                    title = "从备份 JSON 恢复配置",
                    subtitle = "手动粘贴已导出的 JSON 文本",
                    enabled = !isBackupBusy,
                    onClick = { showImportBackupDialog = true }
                )
            }
        }

        // 6. 关于与检查更新
        LiquidGlassCard(nodeTubeStyle = true, modifier = Modifier.fillMaxWidth(), cornerRadius = 24.dp, particleCount = 24, seedOffsetSec = 2.8f) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Text("关于软件 I", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = ProtoTextPrimary)
                    Text(
                        text = "版本: v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
                        style = MaterialTheme.typography.bodySmall,
                        color = ProtoTextPrimary
                    )
                    Text(
                        text = "核心引擎: $coreVersion + hev-socks5-tunnel",
                        style = MaterialTheme.typography.bodySmall,
                        color = ProtoTextMuted
                    )
                }

                GlassSecondaryButton(
                    onClick = onCheckUpdate,
                    enabled = !isCheckingUpdate,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (isCheckingUpdate) {
                        GlassLoadingIndicator(compact = true)
                    } else {
                        Icon(
                            Icons.Rounded.SystemUpdate,
                            contentDescription = null,
                            tint = Color(0xFFD9CFFF),
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (isCheckingUpdate) "正在检查版本更新..." else "检查软件更新",
                        fontWeight = FontWeight.SemiBold,
                        color = ProtoTextPrimary
                    )
                }

                Text(
                    text = "提示：可在手机顶部系统下拉快捷开关栏编辑按钮，将「I」磁贴拖到常用位置，一键开关代理。",
                    fontSize = 11.sp,
                    lineHeight = 17.sp,
                    color = ProtoTextSubtle
                )
            }
        }

        Spacer(modifier = Modifier.navigationBarsPadding())
        Spacer(modifier = Modifier.height(112.dp))
    }

    if (showImportBackupDialog) {
        var jsonInput by remember { mutableStateOf("") }
        var pasteError by remember { mutableStateOf<String?>(null) }
        GlassDialog(
            onDismissRequest = { showImportBackupDialog = false },
            title = "恢复备份 JSON",
            content = {
                GlassTextField(
                    denseParticles = true,
                    value = jsonInput,
                    onValueChange = {
                        jsonInput = it
                        pasteError = null
                    },
                    label = "粘贴之前导出的备份 JSON",
                    singleLine = false,
                    minLines = 5,
                    maxLines = 10,
                    isError = pasteError != null,
                    modifier = Modifier.fillMaxWidth()
                )
                if (!pasteError.isNullOrBlank()) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = pasteError.orEmpty(),
                        fontSize = 12.sp,
                        color = Color(0xFFFCA5A5)
                    )
                }
            },
            buttons = {
                GlassGhostButton(onClick = { showImportBackupDialog = false }) {
                    Text("取消")
                }
                GlassActionButton(
                    enabled = jsonInput.trim().startsWith("{"),
                    onClick = {
                        BackupFileCodec.validateBackupJson(jsonInput)
                            .onSuccess { validJson ->
                                onImportBackup(validJson)
                                showImportBackupDialog = false
                            }
                            .onFailure { err ->
                                pasteError = err.message ?: "备份格式无效，请检查内容"
                            }
                    }
                ) {
                    Text("确认恢复", fontWeight = FontWeight.SemiBold)
                }
            }
        )
    }
}

@Composable
private fun SettingToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    GlassTubeRow(minHeight = 65.dp, active = checked, onClick = { onCheckedChange(!checked) }) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(title, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = ProtoTextPrimary)
                Spacer(modifier = Modifier.height(3.dp))
                Text(subtitle, fontSize = 11.sp, color = ProtoTextMuted, lineHeight = 15.sp)
            }
            Spacer(modifier = Modifier.width(10.dp))
            PrototypeSwitch(checked = checked, onCheckedChange = onCheckedChange)
        }
    }
}

/**
 * Mux 并发流数步进器：− / + 按钮 + 当前数字，仅 Mux 开启时显示。
 */
@Composable
private fun MuxConcurrencyRow(
    value: Int,
    enabled: Boolean,
    onValueChange: (Int) -> Unit
) {
    GlassTubeRow(minHeight = 72.dp, active = enabled) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("并发流数", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = if (enabled) ProtoTextPrimary else ProtoTextMuted)
                Spacer(modifier = Modifier.height(3.dp))
                Text("范围 1–128，默认 8", fontSize = 11.sp, color = ProtoTextMuted)
            }
            Spacer(modifier = Modifier.width(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                GlassSecondaryButton(
                    onClick = { onValueChange(value - 1) },
                    enabled = enabled && value > 1,
                    modifier = Modifier.width(34.dp),
                    contentPadding = PaddingValues(horizontal = 0.dp, vertical = 6.dp)
                ) { Text("−", fontSize = 17.sp, fontWeight = FontWeight.Bold) }
                Text(
                    text = value.toString(),
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (enabled) ProtoTextPrimary else ProtoTextMuted,
                    modifier = Modifier.widthIn(min = 26.dp),
                    textAlign = TextAlign.Center
                )
                GlassSecondaryButton(
                    onClick = { onValueChange(value + 1) },
                    enabled = enabled && value < 128,
                    modifier = Modifier.width(34.dp),
                    contentPadding = PaddingValues(horizontal = 0.dp, vertical = 6.dp)
                ) { Text("+", fontSize = 17.sp, fontWeight = FontWeight.Bold) }
            }
        }
    }
}

@Composable
private fun StatusValueRow(
    title: String,
    value: String,
    positive: Boolean
) {
    GlassTubeRow(modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
        minHeight = 52.dp, active = positive) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 30.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(title, fontSize = 14.sp, color = ProtoTextPrimary, fontWeight = FontWeight.Medium)
            Text(value, fontSize = 13.sp, color = if (positive) Color(0xFF4BE8FF) else ProtoTextMuted,
                fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun LeakCheckRow(label: String, value: String) {
    GlassTubeRow(minHeight = 58.dp) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 30.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(label, fontSize = 11.sp, color = ProtoTextMuted)
            Text(value.ifBlank { "未知" }, fontSize = 13.sp,
                fontWeight = FontWeight.Medium, color = ProtoTextPrimary)
        }
    }
}

@Composable
private fun UtilityActionRow(
    title: String,
    subtitle: String? = null,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    GlassTubeRow(modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
        minHeight = if (subtitle != null) 64.dp else 52.dp,
        onClick = if (enabled) onClick else null) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 30.dp, vertical = 9.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(text = title, fontSize = 14.sp,
                    color = if (enabled) ProtoTextPrimary else ProtoTextMuted,
                    fontWeight = FontWeight.Medium)
                if (!subtitle.isNullOrBlank()) {
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(text = subtitle, fontSize = 11.sp, color = ProtoTextMuted)
                }
            }
            Spacer(modifier = Modifier.width(10.dp))
            Box(
                modifier = Modifier.size(25.dp).clip(RoundedCornerShape(9.dp)).drawBehind {
                    drawGlassCapsule3D(cornerRadiusDp = 9.dp, active = false, innerBevelInsetDp = 1.5.dp)
                },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.ChevronRight,
                    contentDescription = null,
                    tint = if (enabled) Color(0xFF4BE8FF) else ProtoTextMuted,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}

private fun Int.takeIn(min: Int, max: Int): Int? = if (this in min..max) this else null
