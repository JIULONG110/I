package com.iproxy.app.ui.screens

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings as AndroidSettings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.iproxy.app.BuildConfig
import com.iproxy.app.core.util.AiRiskLevel
import com.iproxy.app.core.util.AiShieldPolicy
import com.iproxy.app.core.util.BackupFileCodec
import com.iproxy.app.core.util.DnsVerdict
import com.iproxy.app.core.util.IpPurity
import com.iproxy.app.core.util.LeakVerdict
import com.iproxy.app.core.util.VendorAutostartHint
import com.iproxy.app.data.model.AppSettings
import com.iproxy.app.data.model.ProxyCore
import com.iproxy.app.data.model.RoutingMode
import com.iproxy.app.data.model.ServerNode
import com.iproxy.app.data.repository.LeakCheckResult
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
import java.util.TimeZone

/**
 * 设置页：全面采用 3D 蓝色实体玻璃材质与持续流动蓝色星链粒子，开启/关闭状态均有动效且一目了然。
 */
@Composable
fun SettingsScreen(
    settings: AppSettings,
    nodes: List<ServerNode> = emptyList(),
    isCheckingUpdate: Boolean,
    batteryOptimizationIgnored: Boolean?,
    isCheckingLeak: Boolean,
    leakCheckResult: LeakCheckResult?,
    leakCheckError: String?,
    selectedNodeName: String?,
    onRunLeakCheck: () -> Unit,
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
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    var envRefreshTick by remember { mutableIntStateOf(0) }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                envRefreshTick++
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    var remoteDns by remember(settings.remoteDns) { mutableStateOf(settings.remoteDns) }
    var directDns by remember(settings.directDns) { mutableStateOf(settings.directDns) }
    var socksPortStr by remember(settings.socksPort) { mutableStateOf(settings.socksPort.toString()) }
    var httpPortStr by remember(settings.httpPort) { mutableStateOf(settings.httpPort.toString()) }
    var mtuStr by remember(settings.vpnMtu) { mutableStateOf(settings.vpnMtu.toString()) }
    var speedUrl by remember(settings.speedTestUrl) { mutableStateOf(settings.speedTestUrl) }
    var showImportBackupDialog by remember { mutableStateOf(false) }
    var showAiNodePickerDialog by remember { mutableStateOf(false) }
    var iplocateKeyInput by remember(settings.iplocateApiKey) { mutableStateOf(settings.iplocateApiKey) }
    var showIplocateKeyPlain by remember { mutableStateOf(false) }
    var pendingExportMode by remember { mutableStateOf<BackupExportMode?>(null) }
    var exportPasswordInput by remember { mutableStateOf("") }
    var showExportPasswordPlain by remember { mutableStateOf(false) }
    var pendingSafExportPassword by remember { mutableStateOf("") }
    var pendingEncryptedBackupPayload by remember { mutableStateOf<String?>(null) }
    var importPasswordInput by remember { mutableStateOf("") }
    var showImportPasswordPlain by remember { mutableStateOf(false) }
    var importPasswordError by remember { mutableStateOf<String?>(null) }
    val eligibleAiNodes = remember(nodes) {
        nodes.filter { AiShieldPolicy.isEligibleDedicatedNode(it) }
    }
    val selectedAiNode = remember(eligibleAiNodes, settings.aiDedicatedNodeId) {
        eligibleAiNodes.firstOrNull { it.id == settings.aiDedicatedNodeId }
    }
    var isExportingBackup by remember { mutableStateOf(false) }
    var isImportingBackup by remember { mutableStateOf(false) }
    val isBackupBusy = isExportingBackup || isImportingBackup
    // 设置页不加载任一原生内核；切换内核后只在连接时初始化选中的内核。
    val coreVersion = if (settings.proxyCore == ProxyCore.SING_BOX) "sing-box" else "Xray-core"

    fun handleBackupImportPayload(
        rawJson: String,
        onBeforeEncryptedPrompt: () -> Unit = {},
        onPlainValidationSuccess: () -> Unit = {},
        onPlainError: (String) -> Unit = { onShowMessage(it) }
    ) {
        val trimmed = rawJson.trim()
        if (BackupFileCodec.isEncryptedBackup(trimmed)) {
            onBeforeEncryptedPrompt()
            pendingEncryptedBackupPayload = trimmed
            importPasswordInput = ""
            showImportPasswordPlain = false
            importPasswordError = null
        } else {
            val validJson = BackupFileCodec.validateBackupJson(trimmed).getOrElse { err ->
                onPlainError(err.message ?: "备份格式无效")
                return
            }
            onPlainValidationSuccess()
            onImportBackup(validJson)
        }
    }

    val exportBackupLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(BackupFileCodec.MIME_TYPE_JSON)
    ) { uri: Uri? ->
        val exportPwd = pendingSafExportPassword
        pendingSafExportPassword = ""
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            isExportingBackup = true
            try {
                val json = withContext(Dispatchers.IO) { onExportBackup() }
                val payload = if (exportPwd.isNotEmpty()) {
                    withContext(Dispatchers.Default) {
                        BackupFileCodec.encryptBackupJson(json, exportPwd)
                    }
                } else {
                    json
                }
                withContext(Dispatchers.IO) {
                    val outputStream = context.contentResolver.openOutputStream(uri)
                        ?: error("无法写入所选文件")
                    outputStream.use { out ->
                        out.write(payload.toByteArray(Charsets.UTF_8))
                        out.flush()
                    }
                }
                onShowMessage(
                    if (exportPwd.isNotEmpty()) {
                        "已导出 AES-256-GCM 加密备份文件"
                    } else {
                        "已导出全部节点与配置备份文件（明文 JSON）"
                    }
                )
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
                val rawJson = withContext(Dispatchers.IO) {
                    val inputStream = context.contentResolver.openInputStream(uri)
                        ?: error("无法打开所选文件")
                    inputStream.use { input ->
                        BackupFileCodec.readBoundedUtf8(input)
                    }
                }
                handleBackupImportPayload(rawJson)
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
            text = "设置",
            fontSize = 24.sp,
            lineHeight = 29.sp,
            fontWeight = FontWeight.Bold,
            color = ProtoTextPrimary,
            modifier = Modifier.padding(horizontal = 2.dp)
        )
        Text(
            text = "暗黑界面 · 核心参数与备份",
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
                subtitle = "开启后用 sing-box 原生 TUN 直通内核，已完整支持 AI 防封护盾、链式代理、FakeDNS 与自定义分流",
                checked = settings.proxyCore == ProxyCore.SING_BOX,
                onCheckedChange = { enabled ->
                    onUpdateSettings { it.copy(proxyCore = if (enabled) ProxyCore.SING_BOX else ProxyCore.XRAY) }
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
                subtitle = "减少 DNS 查询延迟，提升网页首包速度",
                checked = settings.enableFakeDns,
                onCheckedChange = { enabled ->
                    onUpdateSettings { it.copy(enableFakeDns = enabled) }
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
            SettingToggleRow(
                title = "减弱玻璃粒子动效",
                subtitle = "关闭背景与按钮的持续流光粒子动画，降低 GPU 发热与电量消耗",
                checked = settings.reduceParticleMotion,
                onCheckedChange = { v -> onUpdateSettings { it.copy(reduceParticleMotion = v) } }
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

        // 2.5 AI 防封护盾（Claude / ChatGPT / Gemini）
        val aiNodeSubtitle = when {
            selectedAiNode != null ->
                "已固定：${selectedAiNode.name}（${selectedAiNode.badgeText()}）"
            settings.aiDedicatedNodeId.isNotBlank() ->
                "已选专属节点暂不可用，请重新选择或跟随主节点"
            else ->
                "当前：跟随主节点（点击可固定静态节点或链式代理落地）"
        }
        val effectiveLeakPortBlock = settings.shouldBlockLeakPorts()

        Text(
            "AI 防封护盾（Claude / ChatGPT / Gemini）",
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold,
            color = ProtoTextPrimary,
            modifier = Modifier.padding(start = 4.dp, top = 4.dp)
        )

        LiquidGlassCard(nodeTubeStyle = true, modifier = Modifier.fillMaxWidth(), cornerRadius = 24.dp, particleCount = 24, seedOffsetSec = 1.1f) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (settings.aiCircuitTripped) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(Color(0x28F87171))
                            .border(1.dp, Color(0x99F87171), RoundedCornerShape(16.dp))
                            .padding(12.dp)
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = Icons.Rounded.WarningAmber,
                                    contentDescription = null,
                                    tint = Color(0xFFF87171),
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "AI 硬熔断已触发 · 已阻断 AI 访问",
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color(0xFFFCA5A5)
                                )
                            }
                            Text(
                                text = settings.aiCircuitTrippedReason.ifBlank {
                                    "检测到禁用地区或 AI 出口 IP 漂移，已强制阻断以保护账号。"
                                },
                                fontSize = 12.sp,
                                lineHeight = 17.sp,
                                color = ProtoTextPrimary
                            )
                            GlassSecondaryButton(
                                onClick = {
                                    onUpdateSettings {
                                        it.copy(
                                            aiCircuitTripped = false,
                                            aiCircuitTrippedReason = "",
                                            aiPinnedExitIp = ""
                                        )
                                    }
                                    onShowMessage("已解除 AI 硬熔断并清除旧出口基线")
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("确认当前出口安全并解除熔断", fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }

                SettingToggleRow(
                    title = "开启 AI 防封护盾",
                    subtitle = "自动联动漫游网络锁、协议防泄漏与防 IP 漂移，并将三大 AI 域名及 DNS 绑定到同出口",
                    checked = settings.aiShieldEnabled,
                    onCheckedChange = { enabled ->
                        onUpdateSettings { it.copy(aiShieldEnabled = enabled) }
                    }
                )

                UtilityActionRow(
                    title = "AI 专属固定出口",
                    subtitle = aiNodeSubtitle,
                    onClick = { showAiNodePickerDialog = true }
                )

                SettingToggleRow(
                    title = "高危自动硬熔断（Fail-Closed）",
                    subtitle = "命中受限地区或出口 IP 漂移时自动拦截所有 AI 流量，宁断网不裸露",
                    checked = settings.aiHardFailClosed,
                    onCheckedChange = { enabled ->
                        onUpdateSettings { it.copy(aiHardFailClosed = enabled) }
                    }
                )

                SettingToggleRow(
                    title = "Gemini 联动 Google 登录域",
                    subtitle = "将 accounts.google.com 与 oauth2.googleapis.com 一并绑定到 AI 专属出口",
                    checked = settings.aiIncludeGoogleAuthDomains,
                    onCheckedChange = { enabled ->
                        onUpdateSettings { it.copy(aiIncludeGoogleAuthDomains = enabled) }
                    }
                )

                SettingToggleRow(
                    title = "协议防泄漏加固（QUIC / DoT / STUN）",
                    subtitle = if (settings.aiShieldEnabled) {
                        "AI 防封护盾已开启，协议防泄漏加固自动强制生效（拦截 UDP 443/3478/5349/19302 与 TCP 853）"
                    } else {
                        "屏蔽 HTTP/3 QUIC、WebRTC STUN 与系统 Private DNS DoT，防止绕过代理规则"
                    },
                    checked = effectiveLeakPortBlock,
                    onCheckedChange = { enabled ->
                        if (!enabled && settings.aiShieldEnabled) {
                            onShowMessage("AI 防封护盾开启期间，协议防泄漏加固自动强制生效")
                        } else {
                            onUpdateSettings { it.copy(blockQuicAndLeakPorts = enabled) }
                        }
                    }
                )

                GlassDivider()

                Text(
                    text = "IP 纯净度 HTTPS 增强（可选）",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = ProtoTextPrimary
                )
                Text(
                    text = "全链路已彻底禁用明文 HTTP，默认使用 100% HTTPS 定位源（ipwho.is / ip.sb）。填入个人免费 iplocate.io API Key（1000 次/天）即可启用加密 HTTPS 住宅/机房/代理识别；留空则仅显示归属地。",
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                    color = ProtoTextSubtle
                )
                GlassTextField(
                    value = iplocateKeyInput,
                    onValueChange = { iplocateKeyInput = it },
                    label = "iplocate.io API Key（留空即跳过托管检测）",
                    placeholder = "可选，粘贴你的个人 Key",
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    visualTransformation = if (showIplocateKeyPlain) {
                        VisualTransformation.None
                    } else {
                        PasswordVisualTransformation()
                    },
                    trailingIcon = {
                        Box(modifier = Modifier.padding(end = 6.dp)) {
                            GlassGhostButton(
                                onClick = { showIplocateKeyPlain = !showIplocateKeyPlain },
                                cornerRadius = 8.dp
                            ) {
                                Text(
                                    text = if (showIplocateKeyPlain) "隐藏" else "显示",
                                    fontSize = 10.sp
                                )
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    GlassSecondaryButton(
                        onClick = {
                            val trimmed = iplocateKeyInput.trim()
                            iplocateKeyInput = trimmed
                            onUpdateSettings { it.copy(iplocateApiKey = trimmed) }
                            onShowMessage(
                                if (trimmed.isNotEmpty()) {
                                    "已保存个人 iplocate.io API Key，下次检测将走 HTTPS 校验纯净度"
                                } else {
                                    "已清空 iplocate.io Key，将仅使用基础 HTTPS 定位源"
                                }
                            )
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("保存 Key", fontWeight = FontWeight.SemiBold)
                    }
                    if (settings.iplocateApiKey.isNotBlank() || iplocateKeyInput.isNotBlank()) {
                        GlassGhostButton(
                            onClick = {
                                iplocateKeyInput = ""
                                onUpdateSettings { it.copy(iplocateApiKey = "") }
                                onShowMessage("已移除 iplocate.io API Key")
                            }
                        ) {
                            Text("清空")
                        }
                    }
                }

                GlassDivider()

                GlassSecondaryButton(
                    onClick = {
                        runCatching {
                            context.startActivity(
                                Intent(AndroidSettings.ACTION_VPN_SETTINGS).apply {
                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                }
                            )
                        }.onFailure {
                            onShowMessage("无法打开系统 VPN 设置，请手动在系统网络设置中开启")
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("打开系统 VPN 锁网设置", fontWeight = FontWeight.SemiBold)
                }
                Text(
                    text = "建议在系统 VPN 设置中为「I」开启「始终开启的 VPN」和「阻止未使用 VPN 的连接」，补齐重启或系统杀后台瞬间的最后一层防护。",
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                    color = ProtoTextSubtle
                )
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
                    if (leakCheckResult.exitTimezone.isNotBlank()) {
                        GlassDivider()
                        LeakCheckRow(label = "出口时区", value = leakCheckResult.exitTimezone)
                    }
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
                    if (leakCheckResult.aiExitMeasured) {
                        val aiNodeLabel = leakCheckResult.aiExitNodeName
                            .ifBlank { selectedAiNode?.name ?: "AI 专属出口" }
                        val aiLocation = listOf(
                            leakCheckResult.aiCountry,
                            leakCheckResult.aiRegion,
                            leakCheckResult.aiCity
                        ).filter { it.isNotBlank() }.distinct().joinToString(" ")
                        val (aiPurityText, aiPurityColor) = when (leakCheckResult.aiIpPurity) {
                            IpPurity.RESIDENTIAL -> "住宅 IP" to Color(0xFF4ADE80)
                            IpPurity.DATACENTER -> "机房 IP" to Color(0xFFFBBF24)
                            IpPurity.UNKNOWN -> "未测出" to Color(0xFFFBBF24)
                        }
                        val aiTrustScore = leakCheckResult.aiIpTrustScore

                        GlassDivider()
                        Text(
                            text = "AI 专属出口实测",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFF79D1FF)
                        )
                        LeakCheckRow(label = "AI 专属节点", value = aiNodeLabel)
                        GlassDivider()
                        LeakCheckRow(label = "AI 出口 IP", value = leakCheckResult.aiPublicIp)
                        GlassDivider()
                        LeakCheckRow(label = "AI 出口地区", value = aiLocation)
                        GlassDivider()
                        LeakCheckRow(label = "AI 运营商", value = leakCheckResult.aiIsp)
                        if (leakCheckResult.aiAsn.isNotBlank()) {
                            GlassDivider()
                            LeakCheckRow(label = "AI ASN", value = leakCheckResult.aiAsn)
                        }
                        GlassDivider()
                        LeakCheckRow(label = "AI 出口时区", value = leakCheckResult.aiTimezone)
                        GlassDivider()
                        LeakCheckRow(
                            label = "AI DNS 出口",
                            value = when (leakCheckResult.aiDnsVerdict) {
                                DnsVerdict.NOT_LEAKED -> if (leakCheckResult.aiDnsResolverIp.isNotBlank()) {
                                    "${leakCheckResult.aiDnsResolverIp}（未泄漏）"
                                } else {
                                    "未泄漏"
                                }
                                DnsVerdict.LEAK_DETECTED -> "${leakCheckResult.aiDnsResolverIp.ifBlank { "检测到异常" }}（可能泄漏）"
                                DnsVerdict.NOT_MEASURED -> leakCheckResult.aiDnsResolverIp.ifBlank { "未测出" }
                            }
                        )
                        GlassDivider()
                        Text(
                            text = if (aiTrustScore != null) "$aiPurityText $aiTrustScore" else aiPurityText,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            color = aiPurityColor
                        )
                        if (leakCheckResult.aiIpPurityReason.isNotBlank()) {
                            Text(
                                text = leakCheckResult.aiIpPurityReason,
                                fontSize = 12.sp,
                                lineHeight = 18.sp,
                                color = ProtoTextSubtle
                            )
                        }
                    }
                    val useAiExit = leakCheckResult.aiExitMeasured
                    val aiTargetCountry = if (useAiExit) {
                        leakCheckResult.aiCountry.ifBlank { leakCheckResult.aiCountryCode }
                    } else {
                        leakCheckResult.country.ifBlank { leakCheckResult.countryCode }
                    }
                    val aiTargetTimezone = if (useAiExit) {
                        leakCheckResult.aiTimezone
                    } else {
                        leakCheckResult.exitTimezone
                    }
                    val aiTargetNodeLabel = if (useAiExit) {
                        leakCheckResult.aiExitNodeName.ifBlank { selectedAiNode?.name ?: "AI 专属节点" }
                    } else {
                        targetName
                    }
                    val effectiveAiLeakVerdict = if (useAiExit &&
                        leakCheckResult.directIp.isNotBlank() &&
                        leakCheckResult.aiPublicIp == leakCheckResult.directIp
                    ) {
                        LeakVerdict.LEAK_DETECTED
                    } else {
                        leakCheckResult.verdict
                    }
                    val aiRisk = remember(leakCheckResult) {
                        AiShieldPolicy.evaluateExitRisk(
                            country = aiTargetCountry,
                            ipPurity = if (useAiExit) leakCheckResult.aiIpPurity else leakCheckResult.ipPurity,
                            ipTrustScore = if (useAiExit) leakCheckResult.aiIpTrustScore else leakCheckResult.ipTrustScore,
                            dnsVerdict = if (useAiExit) leakCheckResult.aiDnsVerdict else leakCheckResult.dnsVerdict,
                            leakVerdict = effectiveAiLeakVerdict
                        )
                    }
                    val aiRiskColor = when (aiRisk.level) {
                        AiRiskLevel.SAFE -> Color(0xFF4ADE80)
                        AiRiskLevel.CAUTION -> Color(0xFFFBBF24)
                        AiRiskLevel.HIGH_RISK -> Color(0xFFF87171)
                        AiRiskLevel.UNKNOWN -> Color(0xFFFBBF24)
                    }
                    val alignmentPlan = remember(leakCheckResult, envRefreshTick) {
                        AiShieldPolicy.buildAlignmentPlan(
                            country = aiTargetCountry,
                            exitTimezone = aiTargetTimezone,
                            currentLocale = Locale.getDefault(),
                            currentTimeZone = TimeZone.getDefault()
                        )
                    }
                    val envWarning = remember(envRefreshTick) {
                        AiShieldPolicy.inspectDeviceEnvironment()
                    }
                    GlassDivider()
                    Text(
                        text = "AI 风控评估 · ${aiRisk.title}",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        color = aiRiskColor
                    )
                    Text(
                        text = if (useAiExit) {
                            "评估对象：AI 专属出口「$aiTargetNodeLabel」"
                        } else {
                            "评估对象：当前主出口「$aiTargetNodeLabel」"
                        },
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color(0xFFBFF5FF)
                    )
                    Text(
                        text = aiRisk.reason,
                        fontSize = 12.sp,
                        lineHeight = 18.sp,
                        color = ProtoTextSubtle
                    )
                    Text(
                        text = aiRisk.advice,
                        fontSize = 11.sp,
                        lineHeight = 16.sp,
                        color = ProtoTextMuted
                    )
                    if (alignmentPlan != null && (alignmentPlan.needsTimeZoneFix || alignmentPlan.needsLocaleFix)) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                .background(Color(0x1E4BE8FF))
                                .border(1.dp, Color(0x664BE8FF), RoundedCornerShape(16.dp))
                                .padding(12.dp)
                        ) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(
                                    text = "AI 出口时区与地区一键对齐",
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color(0xFF79D1FF)
                                )
                                Text(
                                    text = "当前本机时区：${alignmentPlan.currentTimeZoneId} (${alignmentPlan.currentUtcOffset})",
                                    fontSize = 12.sp,
                                    lineHeight = 17.sp,
                                    color = ProtoTextPrimary
                                )
                                Text(
                                    text = "目标节点时区：${alignmentPlan.targetCityLabel} · ${alignmentPlan.targetTimeZoneId} (${alignmentPlan.targetUtcOffset})（相差 ${alignmentPlan.offsetDiffHours} 小时）",
                                    fontSize = 12.sp,
                                    lineHeight = 17.sp,
                                    color = Color(0xFF4ADE80)
                                )
                                Text(
                                    text = "建议系统语言/地区：${alignmentPlan.recommendedLocaleLabel}",
                                    fontSize = 12.sp,
                                    lineHeight = 17.sp,
                                    color = ProtoTextSubtle
                                )
                                GlassSecondaryButton(
                                    onClick = {
                                        onCopyText(
                                            alignmentPlan.targetCityLabel,
                                            "已复制「${alignmentPlan.targetCityLabel}」，请关闭自动时区后直接搜索选择 (${alignmentPlan.targetUtcOffset})"
                                        )
                                        runCatching {
                                            context.startActivity(
                                                Intent(AndroidSettings.ACTION_DATE_SETTINGS).apply {
                                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                                }
                                            )
                                        }.onFailure {
                                            onShowMessage("无法打开系统日期与时区设置，请手动搜索选择「${alignmentPlan.targetCityLabel}」")
                                        }
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(
                                        text = "复制「${alignmentPlan.targetCityLabel}」并去改时区",
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                                GlassGhostButton(
                                    onClick = {
                                        onShowMessage("建议切换为：${alignmentPlan.recommendedLocaleLabel}")
                                        runCatching {
                                            context.startActivity(
                                                Intent(AndroidSettings.ACTION_LOCALE_SETTINGS).apply {
                                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                                }
                                            )
                                        }.onFailure {
                                            onShowMessage("无法打开系统语言设置，请手动前往切换（建议：${alignmentPlan.recommendedLocaleLabel}）")
                                        }
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(
                                        text = "一键去改系统语言/地区",
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                                Text(
                                    text = "Android 非 Root 禁止应用静默改系统时区，已为你自动复制目标城市并直达设置页，直接搜索点选即可。",
                                    fontSize = 11.sp,
                                    lineHeight = 16.sp,
                                    color = ProtoTextMuted
                                )
                            }
                        }
                    }
                    if (!useAiExit && selectedAiNode != null && selectedAiNode.id != leakCheckResult.testedNodeId) {
                        Text(
                            text = "提示：上方测得的是当前主出口；AI 域名当前固定通过专属节点「${selectedAiNode.name}」分流，可重新检测验证专属出口。",
                            fontSize = 11.sp,
                            lineHeight = 16.sp,
                            color = Color(0xFF79D1FF)
                        )
                    }
                    if (!envWarning.isNullOrBlank() &&
                        (alignmentPlan == null || (!alignmentPlan.needsTimeZoneFix && !alignmentPlan.needsLocaleFix))
                    ) {
                        Text(
                            text = envWarning,
                            fontSize = 11.sp,
                            lineHeight = 17.sp,
                            color = Color(0xFFFBBF24)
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
                                exportPasswordInput = ""
                                showExportPasswordPlain = false
                                pendingExportMode = BackupExportMode.SAF_FILE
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
                    subtitle = "复制明文或口令加密的备份 JSON 到剪贴板",
                    enabled = !isBackupBusy,
                    onClick = {
                        exportPasswordInput = ""
                        showExportPasswordPlain = false
                        pendingExportMode = BackupExportMode.CLIPBOARD
                    }
                )
                GlassDivider()
                UtilityActionRow(
                    title = "从备份 JSON 恢复配置",
                    subtitle = "粘贴文本或从剪贴板导入（自动识别加密信封）",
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
                        text = if (settings.proxyCore == ProxyCore.SING_BOX) {
                            "核心引擎: $coreVersion（原生 TUN 直通）"
                        } else {
                            "核心引擎: $coreVersion + hev-socks5-tunnel"
                        },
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
                    label = "粘贴之前导出的备份 JSON（支持加密信封）",
                    singleLine = false,
                    minLines = 5,
                    maxLines = 10,
                    isError = pasteError != null,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(modifier = Modifier.height(6.dp))
                GlassSecondaryButton(
                    onClick = {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        val clipText = cm?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                        if (clipText.isBlank()) {
                            pasteError = "剪贴板为空，请先复制备份 JSON"
                        } else {
                            jsonInput = clipText
                            pasteError = null
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("从剪贴板填入", fontWeight = FontWeight.Medium)
                }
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
                        handleBackupImportPayload(
                            rawJson = jsonInput,
                            onBeforeEncryptedPrompt = { showImportBackupDialog = false },
                            onPlainValidationSuccess = { showImportBackupDialog = false },
                            onPlainError = { msg -> pasteError = msg }
                        )
                    }
                ) {
                    Text("确认恢复", fontWeight = FontWeight.SemiBold)
                }
            }
        )
    }

    val activeExportMode = pendingExportMode
    if (activeExportMode != null) {
        GlassDialog(
            onDismissRequest = {
                exportPasswordInput = ""
                pendingExportMode = null
            },
            title = if (activeExportMode == BackupExportMode.SAF_FILE) {
                "导出备份文件（可选加密）"
            } else {
                "复制备份 JSON（可选加密）"
            },
            content = {
                Text(
                    text = "留空则直接导出明文 JSON（兼容旧版）；填写口令后将使用 PBKDF2 + AES-256-GCM 加密封装。",
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    color = ProtoTextMuted
                )
                Spacer(modifier = Modifier.height(8.dp))
                GlassTextField(
                    value = exportPasswordInput,
                    onValueChange = { exportPasswordInput = it },
                    label = "加密口令（留空 = 不加密）",
                    placeholder = "可选，建议至少 6 位口令",
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    visualTransformation = if (showExportPasswordPlain) {
                        VisualTransformation.None
                    } else {
                        PasswordVisualTransformation()
                    },
                    trailingIcon = {
                        Box(modifier = Modifier.padding(end = 6.dp)) {
                            GlassGhostButton(
                                onClick = { showExportPasswordPlain = !showExportPasswordPlain },
                                cornerRadius = 8.dp
                            ) {
                                Text(
                                    text = if (showExportPasswordPlain) "隐藏" else "显示",
                                    fontSize = 10.sp
                                )
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )
            },
            buttons = {
                GlassGhostButton(
                    onClick = {
                        exportPasswordInput = ""
                        pendingExportMode = null
                    }
                ) {
                    Text("取消")
                }
                GlassActionButton(
                    enabled = !isBackupBusy,
                    onClick = {
                        val pwd = exportPasswordInput
                        exportPasswordInput = ""
                        pendingExportMode = null
                        if (activeExportMode == BackupExportMode.SAF_FILE) {
                            pendingSafExportPassword = pwd
                            exportBackupLauncher.launch(BackupFileCodec.defaultBackupFileName())
                        } else {
                            scope.launch {
                                isExportingBackup = true
                                try {
                                    val json = withContext(Dispatchers.IO) { onExportBackup() }
                                    val payload = if (pwd.isNotEmpty()) {
                                        withContext(Dispatchers.Default) {
                                            BackupFileCodec.encryptBackupJson(json, pwd)
                                        }
                                    } else {
                                        json
                                    }
                                    onCopyText(
                                        payload,
                                        if (pwd.isNotEmpty()) {
                                            "已复制 AES-256-GCM 加密备份到剪贴板"
                                        } else {
                                            "已导出全部节点与设置备份 JSON 到剪贴板"
                                        }
                                    )
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (t: Throwable) {
                                    onShowMessage("导出备份失败：${t.message?.takeIf { it.isNotBlank() } ?: "未知错误"}")
                                } finally {
                                    isExportingBackup = false
                                }
                            }
                        }
                    }
                ) {
                    Text(
                        text = if (exportPasswordInput.isNotEmpty()) "加密导出" else "明文导出",
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        )
    }

    val encryptedPayload = pendingEncryptedBackupPayload
    if (encryptedPayload != null) {
        GlassDialog(
            onDismissRequest = {
                pendingEncryptedBackupPayload = null
                importPasswordInput = ""
                importPasswordError = null
            },
            title = "输入备份解密口令",
            content = {
                Text(
                    text = "检测到 AES-256-GCM 加密备份信封，请输入导出时设置的口令进行解密恢复。",
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    color = ProtoTextMuted
                )
                Spacer(modifier = Modifier.height(8.dp))
                GlassTextField(
                    value = importPasswordInput,
                    onValueChange = {
                        importPasswordInput = it
                        importPasswordError = null
                    },
                    label = "备份解密口令",
                    singleLine = true,
                    isError = importPasswordError != null,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    visualTransformation = if (showImportPasswordPlain) {
                        VisualTransformation.None
                    } else {
                        PasswordVisualTransformation()
                    },
                    trailingIcon = {
                        Box(modifier = Modifier.padding(end = 6.dp)) {
                            GlassGhostButton(
                                onClick = { showImportPasswordPlain = !showImportPasswordPlain },
                                cornerRadius = 8.dp
                            ) {
                                Text(
                                    text = if (showImportPasswordPlain) "隐藏" else "显示",
                                    fontSize = 10.sp
                                )
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )
                if (!importPasswordError.isNullOrBlank()) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = importPasswordError.orEmpty(),
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        color = Color(0xFFFCA5A5)
                    )
                }
            },
            buttons = {
                GlassGhostButton(
                    onClick = {
                        pendingEncryptedBackupPayload = null
                        importPasswordInput = ""
                        importPasswordError = null
                    }
                ) {
                    Text("取消")
                }
                GlassActionButton(
                    enabled = !isImportingBackup,
                    onClick = {
                        val pwd = importPasswordInput
                        if (pwd.isEmpty()) {
                            importPasswordError = "请输入解密密码"
                            return@GlassActionButton
                        }
                        scope.launch {
                            isImportingBackup = true
                            try {
                                val plainResult = withContext(Dispatchers.Default) {
                                    BackupFileCodec.decryptBackupJson(encryptedPayload, pwd)
                                }
                                plainResult.onSuccess { plainJson ->
                                    val validJson = BackupFileCodec.validateBackupJson(plainJson).getOrElse { err ->
                                        importPasswordError = err.message ?: "解密后的备份结构无效"
                                        return@onSuccess
                                    }
                                    pendingEncryptedBackupPayload = null
                                    importPasswordInput = ""
                                    importPasswordError = null
                                    onImportBackup(validJson)
                                }.onFailure { err ->
                                    val msg = err.message.orEmpty()
                                    importPasswordError = when {
                                        msg.contains("密码") -> msg
                                        else -> "密码错误或文件已被篡改：$msg"
                                    }
                                }
                            } finally {
                                isImportingBackup = false
                            }
                        }
                    }
                ) {
                    Text(if (isImportingBackup) "解密中…" else "解密并恢复", fontWeight = FontWeight.SemiBold)
                }
            }
        )
    }

    if (showAiNodePickerDialog) {
        GlassDialog(
            onDismissRequest = { showAiNodePickerDialog = false },
            title = "选择 AI 专属固定出口",
            content = {
                Text(
                    text = "支持静态节点与链式代理（PROXY_CHAIN）等独立出口；切换出口后会自动清空旧的基线 IP。",
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    color = ProtoTextMuted
                )
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 320.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    GlassTubeRow(
                        minHeight = 58.dp,
                        active = settings.aiDedicatedNodeId.isBlank(),
                        onClick = {
                            onUpdateSettings {
                                it.copy(
                                    aiDedicatedNodeId = "",
                                    aiPinnedExitIp = "",
                                    aiCircuitTripped = false,
                                    aiCircuitTrippedReason = ""
                                )
                            }
                            showAiNodePickerDialog = false
                        }
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 24.dp, vertical = 10.dp)
                        ) {
                            Text(
                                text = "跟随主节点（不单独分流）",
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = ProtoTextPrimary
                            )
                            Text(
                                text = "AI 流量随主代理出口一起转发",
                                fontSize = 11.sp,
                                color = ProtoTextMuted
                            )
                        }
                    }
                    if (eligibleAiNodes.isEmpty()) {
                        Text(
                            text = "暂无可选的静态节点或链式落地节点，请先在「节点」页添加。",
                            fontSize = 12.sp,
                            color = ProtoTextMuted,
                            modifier = Modifier.padding(vertical = 8.dp)
                        )
                    } else {
                        eligibleAiNodes.forEach { candidate ->
                            val selected = settings.aiDedicatedNodeId == candidate.id
                            GlassTubeRow(
                                minHeight = 62.dp,
                                active = selected,
                                onClick = {
                                    onUpdateSettings {
                                        it.copy(
                                            aiDedicatedNodeId = candidate.id,
                                            aiPinnedExitIp = "",
                                            aiCircuitTripped = false,
                                            aiCircuitTrippedReason = ""
                                        )
                                    }
                                    showAiNodePickerDialog = false
                                }
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 24.dp, vertical = 10.dp)
                                ) {
                                    Text(
                                        text = candidate.name,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = ProtoTextPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "${candidate.badgeText()} · ${candidate.displayAddressSummary()}",
                                        fontSize = 11.sp,
                                        color = if (selected) Color(0xFF4BE8FF) else ProtoTextMuted,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }
            },
            buttons = {
                GlassGhostButton(onClick = { showAiNodePickerDialog = false }) {
                    Text("关闭")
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

private enum class BackupExportMode {
    SAF_FILE,
    CLIPBOARD
}
