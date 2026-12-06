package com.iproxy.app.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AddLink
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ContentPasteGo
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Route
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import com.iproxy.app.ui.components.BlueConstellationParticlesCanvas
import com.iproxy.app.ui.components.DarkNavPalette
import com.iproxy.app.ui.components.rememberReduceMotionState
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.iproxy.app.core.util.FormatUtils
import com.iproxy.app.data.model.ProtocolType
import com.iproxy.app.data.model.ServerNode
import com.iproxy.app.data.model.Subscription
import com.iproxy.app.data.repository.LatencyTestProgress
import com.iproxy.app.ui.QrCodeHelper
import com.iproxy.app.ui.components.BlueConstellationParticlesCanvas
import com.iproxy.app.ui.components.GlassActionButton
import com.iproxy.app.ui.components.GlassCheckbox
import com.iproxy.app.ui.components.GlassDialog
import com.iproxy.app.ui.components.GlassDivider
import com.iproxy.app.ui.components.GlassDropdownItem
import com.iproxy.app.ui.components.GlassDropdownMenu
import com.iproxy.app.ui.components.GlassEmptyStateCard
import com.iproxy.app.ui.components.GlassGhostButton
import com.iproxy.app.ui.components.GlassLoadingBar
import com.iproxy.app.ui.components.GlassSecondaryButton
import com.iproxy.app.ui.components.GlassSelectableChip
import com.iproxy.app.ui.components.GlassSmallIconButton
import com.iproxy.app.ui.components.GlassTextField
import com.iproxy.app.ui.components.HorizontalNodeTube
import com.iproxy.app.ui.components.LiquidGlassCard
import com.iproxy.app.ui.components.ParticleFlowAxis
import com.iproxy.app.ui.components.ProtoTextMuted
import com.iproxy.app.ui.components.ProtoTextPrimary
import com.iproxy.app.ui.components.ProtoTextSubtle
import com.iproxy.app.ui.components.drawGlassCapsule3D
import com.iproxy.app.ui.components.drawGlassCapsuleBorder
import com.iproxy.app.ui.components.drawGlassCapsuleFill
import com.iproxy.app.ui.components.insetCapsuleShape
import com.iproxy.app.ui.components.outerCapsuleShape
import com.iproxy.app.ui.components.rememberReduceMotionState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private sealed interface ActiveNodeEditor {
    data class CustomJson(val isOutbound: Boolean, val node: ServerNode? = null) : ActiveNodeEditor
    data class PolicyGroup(val node: ServerNode? = null) : ActiveNodeEditor
    data class ProxyChain(val node: ServerNode? = null) : ActiveNodeEditor
    data class StandardProtocol(val protocol: ProtocolType, val node: ServerNode? = null) : ActiveNodeEditor
}

/**
 * 节点与订阅管理页面：全面采用图 1 同款 3D 蓝色实体玻璃材质与高速蓝色星链粒子，保持全部功能、尺寸与交互一致。
 */
@Composable
fun NodesScreen(
    nodes: List<ServerNode>,
    subscriptions: List<Subscription>,
    selectedNodeId: String?,
    isTestingLatency: Boolean,
    latencyTestProgress: LatencyTestProgress?,
    bandwidthTestingNodeId: String?,
    liveBandwidthMbps: Double?,
    isRefreshingSubs: Boolean,
    showAddSubDialogInitial: Boolean,
    onDismissAddSubInitial: () -> Unit,
    onSelectNode: (String) -> Unit,
    onSaveNode: (ServerNode) -> Unit,
    onDeleteNode: (String) -> Unit,
    onMeasureSingle: (String) -> Unit,
    onMeasureAll: () -> Unit,
    onMeasureNodeBandwidth: (String) -> Unit,
    onCancelBandwidthTest: () -> Unit,
    onSortByLatency: () -> Unit,
    onClearUnreachable: () -> Unit,
    onImportClipboard: () -> Unit,
    onImportRawText: (String) -> Unit,
    onShowMessage: (String) -> Unit,
    onOpenQrScan: () -> Unit,
    onAddSubscription: (String, String, Boolean) -> Unit,
    onUpdateSubscription: (String, String, String, Boolean) -> Unit,
    onRefreshSubscription: (String) -> Unit,
    onRefreshAllSubscriptions: () -> Unit,
    onDeleteSubscription: (String) -> Unit,
    onExportShareLink: (ServerNode) -> String,
    onCopyText: (String, String) -> Unit
) {
    val context = LocalContext.current
    var searchQuery by remember { mutableStateOf("") }
    var activeGroupFilter by remember { mutableStateOf<String?>("ALL") }
    var showAddMenu by remember { mutableStateOf(false) }
    var showSubDialog by remember(showAddSubDialogInitial) { mutableStateOf(showAddSubDialogInitial) }
    var editingSubscription by remember { mutableStateOf<Subscription?>(null) }
    var activeEditor by remember { mutableStateOf<ActiveNodeEditor?>(null) }
    var qrPreviewNode by remember { mutableStateOf<ServerNode?>(null) }

    val qrImagePickerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        QrCodeHelper.decodeFromUri(context, uri)
            .onSuccess { onImportRawText(it) }
            .onFailure { onShowMessage(it.message ?: "读取图片失败") }
    }

    val filteredNodes = remember(nodes, searchQuery, activeGroupFilter) {
        nodes.filter { node ->
            val matchGroup = when (activeGroupFilter) {
                "ALL", null -> true
                "LOCAL" -> node.subscriptionId == null
                else -> node.subscriptionId == activeGroupFilter
            }
            val matchSearch = searchQuery.isBlank() ||
                node.name.contains(searchQuery, ignoreCase = true) ||
                node.server.contains(searchQuery, ignoreCase = true) ||
                node.protocol.displayName.contains(searchQuery, ignoreCase = true)
            matchGroup && matchSearch
        }
    }

    val menuProtocolEntries = remember {
        listOf(
            ProtocolType.VMESS,
            ProtocolType.VLESS,
            ProtocolType.SHADOWSOCKS,
            ProtocolType.TROJAN,
            ProtocolType.HYSTERIA2,
            ProtocolType.WIREGUARD,
            ProtocolType.MASQUE,
            ProtocolType.SOCKS,
            ProtocolType.HTTP
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .padding(horizontal = 20.dp)
    ) {
        Spacer(modifier = Modifier.height(12.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Top
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "节点",
                    fontSize = 24.sp,
                    lineHeight = 29.sp,
                    fontWeight = FontWeight.Bold,
                    color = ProtoTextPrimary
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "共 ${nodes.size} 个线路 · 点击即可切换当前节点",
                    fontSize = 13.sp,
                    color = ProtoTextMuted
                )
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                DockActionIconButton(
                    icon = Icons.Rounded.Speed,
                    contentDescription = "全部测速",
                    enabled = !isTestingLatency,
                    seedOffsetSec = 0.2f,
                    onClick = onMeasureAll
                )
                DockActionIconButton(
                    icon = Icons.Rounded.Refresh,
                    contentDescription = "更新订阅",
                    enabled = !isRefreshingSubs,
                    seedOffsetSec = 0.9f,
                    onClick = onRefreshAllSubscriptions
                )
                DockActionIconButton(
                    icon = Icons.AutoMirrored.Rounded.Sort,
                    contentDescription = "按延迟排序",
                    seedOffsetSec = 1.6f,
                    onClick = onSortByLatency
                )
                DockActionIconButton(
                    icon = Icons.Rounded.CleaningServices,
                    contentDescription = "清理超时节点",
                    seedOffsetSec = 2.3f,
                    onClick = onClearUnreachable
                )
                Box {
                    DockActionIconButton(
                        icon = Icons.Rounded.Add,
                        contentDescription = "添加节点或订阅",
                        seedOffsetSec = 3.0f,
                        onClick = { showAddMenu = true }
                    )
                    GlassDropdownMenu(
                        expanded = showAddMenu,
                        onDismissRequest = { showAddMenu = false }
                    ) {
                        GlassDropdownItem(
                            text = "从剪贴板导入分享链接",
                            leadingIcon = Icons.Rounded.ContentPasteGo,
                            onClick = {
                                showAddMenu = false
                                onImportClipboard()
                            }
                        )
                        GlassDropdownItem(
                            text = "扫描相机二维码",
                            leadingIcon = Icons.Rounded.QrCodeScanner,
                            onClick = {
                                showAddMenu = false
                                onOpenQrScan()
                            }
                        )
                        GlassDropdownItem(
                            text = "扫描图片中的二维码",
                            leadingIcon = Icons.Rounded.PhotoLibrary,
                            onClick = {
                                showAddMenu = false
                                qrImagePickerLauncher.launch(
                                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                )
                            }
                        )
                        GlassDropdownItem(
                            text = "添加订阅链接",
                            leadingIcon = Icons.Rounded.AddLink,
                            onClick = {
                                showAddMenu = false
                                editingSubscription = null
                                showSubDialog = true
                            }
                        )

                        GlassDivider(modifier = Modifier.padding(vertical = 4.dp))

                        GlassDropdownItem(
                            text = "添加自定义配置",
                            leadingIcon = Icons.Rounded.Code,
                            accentTint = Color(0xFFD0A8FF),
                            onClick = {
                                showAddMenu = false
                                activeEditor = ActiveNodeEditor.CustomJson(isOutbound = false)
                            }
                        )
                        GlassDropdownItem(
                            text = "添加策略组",
                            leadingIcon = Icons.Rounded.Tune,
                            accentTint = Color(0xFFD0A8FF),
                            onClick = {
                                showAddMenu = false
                                activeEditor = ActiveNodeEditor.PolicyGroup()
                            }
                        )
                        GlassDropdownItem(
                            text = "添加链式代理",
                            leadingIcon = Icons.Rounded.Route,
                            accentTint = Color(0xFFD0A8FF),
                            onClick = {
                                showAddMenu = false
                                activeEditor = ActiveNodeEditor.ProxyChain()
                            }
                        )
                        GlassDropdownItem(
                            text = "添加自定义出站",
                            leadingIcon = Icons.Rounded.Dns,
                            accentTint = Color(0xFFD0A8FF),
                            onClick = {
                                showAddMenu = false
                                activeEditor = ActiveNodeEditor.CustomJson(isOutbound = true)
                            }
                        )

                        GlassDivider(modifier = Modifier.padding(vertical = 4.dp))

                        menuProtocolEntries.forEach { proto ->
                            GlassDropdownItem(
                                text = "添加 [${proto.displayName}]",
                                badge = proto.scheme.uppercase(),
                                onClick = {
                                    showAddMenu = false
                                    activeEditor = ActiveNodeEditor.StandardProtocol(protocol = proto)
                                }
                            )
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        if (isRefreshingSubs) {
            GlassLoadingBar(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp)
            )
        }

        if (isTestingLatency) {
            LatencyProgressBanner(
                progress = latencyTestProgress,
                nodes = nodes
            )
        }

        GlassTextField(
            denseParticles = true,
            value = searchQuery,
            onValueChange = { searchQuery = it },
            placeholder = "搜索节点名称、地址或协议...",
            leadingIcon = Icons.Rounded.Search,
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )

        Spacer(modifier = Modifier.height(10.dp))

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            GlassSelectableChip(
                denseParticles = true,
                label = "全部 (${nodes.size})",
                selected = activeGroupFilter == "ALL",
                seedOffsetSec = 0.2f,
                onClick = { activeGroupFilter = "ALL" }
            )
            GlassSelectableChip(
                denseParticles = true,
                label = "手动导入",
                selected = activeGroupFilter == "LOCAL",
                seedOffsetSec = 1.0f,
                onClick = { activeGroupFilter = "LOCAL" }
            )
            subscriptions.forEachIndexed { idx, sub ->
                GlassSelectableChip(
                    denseParticles = true,
                    label = "${sub.name} (${sub.nodeCount})",
                    selected = activeGroupFilter == sub.id,
                    seedOffsetSec = 1.8f + idx * 0.7f,
                    onClick = { activeGroupFilter = sub.id }
                )
            }
        }

        // 分组栏下方独立实体流量进度条：底槽与液面统一胶囊裁剪、不挤压筛选芯片
        val summarySubs = when (activeGroupFilter) {
            "LOCAL" -> emptyList()
            "ALL" -> subscriptions
            else -> subscriptions.filter { it.id == activeGroupFilter }
        }
        val summaryText = subscriptionSummaryText(
            subs = summarySubs,
            includeName = activeGroupFilter == "ALL" && subscriptions.size > 1
        )
        if (summaryText != null) {
            Spacer(modifier = Modifier.height(6.dp))
            SubscriptionTube(
                text = summaryText,
                fillFraction = subscriptionFillFraction(summarySubs),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp)
            )
        }
        Spacer(modifier = Modifier.height(6.dp))

        val currentSub = subscriptions.firstOrNull { it.id == activeGroupFilter }
        if (currentSub != null) {
            SubscriptionInfoBanner(
                sub = currentSub,
                onEdit = {
                    showSubDialog = false
                    onDismissAddSubInitial()
                    editingSubscription = currentSub
                },
                onRefresh = { onRefreshSubscription(currentSub.id) },
                onDelete = {
                    onDeleteSubscription(currentSub.id)
                    activeGroupFilter = "ALL"
                }
            )
        }

        if (filteredNodes.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .navigationBarsPadding()
                    .padding(bottom = 112.dp),
                contentAlignment = Alignment.Center
            ) {
                GlassEmptyStateCard(
                    title = if (nodes.isEmpty()) "暂无节点配置" else "未找到匹配节点",
                    subtitle = if (nodes.isEmpty()) {
                        "可从剪贴板导入节点分享链接、扫描二维码，或添加订阅链接。"
                    } else {
                        "请调整搜索关键词或分组筛选条件。"
                    }
                ) {
                    if (nodes.isEmpty()) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            GlassSecondaryButton(onClick = onImportClipboard) {
                                Icon(Icons.Rounded.ContentPasteGo, null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("剪贴板导入", fontSize = 12.sp)
                            }
                            GlassActionButton(
                                onClick = {
                                    editingSubscription = null
                                    showSubDialog = true
                                }
                            ) {
                                Icon(Icons.Rounded.AddLink, null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("添加订阅", fontSize = 12.sp)
                            }
                        }
                    }
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentPadding = PaddingValues(top = 4.dp, bottom = 108.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(filteredNodes, key = { node -> node.id }) { node ->
                    val isSelected = node.id == selectedNodeId
                    val isTestingBw = node.id == bandwidthTestingNodeId
                    NodeItemCard(
                        node = node,
                        isSelected = isSelected,
                        isTestingBandwidth = isTestingBw,
                        liveBandwidthMbps = if (isTestingBw) liveBandwidthMbps else null,
                        onSelect = { onSelectNode(node.id) },
                        onMeasure = { onMeasureSingle(node.id) },
                        onMeasureBandwidth = { onMeasureNodeBandwidth(node.id) },
                        onCancelBandwidth = onCancelBandwidthTest,
                        onEdit = {
                            activeEditor = when (node.protocol) {
                                ProtocolType.CUSTOM_JSON -> ActiveNodeEditor.CustomJson(isOutbound = false, node = node)
                                ProtocolType.CUSTOM_OUTBOUND -> ActiveNodeEditor.CustomJson(isOutbound = true, node = node)
                                ProtocolType.POLICY_GROUP -> ActiveNodeEditor.PolicyGroup(node = node)
                                ProtocolType.PROXY_CHAIN -> ActiveNodeEditor.ProxyChain(node = node)
                                else -> ActiveNodeEditor.StandardProtocol(protocol = node.protocol, node = node)
                            }
                        },
                        onShareQr = { qrPreviewNode = node },
                        onDelete = { onDeleteNode(node.id) }
                    )
                }
            }
        }
    }

    val activeSubForDialog = editingSubscription
    if (showSubDialog || activeSubForDialog != null) {
        AddSubscriptionDialog(
            initial = activeSubForDialog,
            onDismiss = {
                showSubDialog = false
                editingSubscription = null
                onDismissAddSubInitial()
            },
            onConfirm = { name, url, autoUpdate ->
                showSubDialog = false
                editingSubscription = null
                onDismissAddSubInitial()
                if (activeSubForDialog != null) {
                    onUpdateSubscription(activeSubForDialog.id, name, url, autoUpdate)
                } else {
                    onAddSubscription(name, url, autoUpdate)
                }
            }
        )
    }

    when (val editor = activeEditor) {
        is ActiveNodeEditor.CustomJson -> {
            CustomJsonEditorDialog(
                isOutbound = editor.isOutbound,
                initial = editor.node,
                onDismiss = { activeEditor = null },
                onSave = { node ->
                    activeEditor = null
                    onSaveNode(node)
                }
            )
        }
        is ActiveNodeEditor.PolicyGroup -> {
            PolicyGroupEditorDialog(
                initial = editor.node,
                allNodes = nodes,
                subscriptions = subscriptions,
                onDismiss = { activeEditor = null },
                onSave = { node ->
                    activeEditor = null
                    onSaveNode(node)
                }
            )
        }
        is ActiveNodeEditor.ProxyChain -> {
            ProxyChainEditorDialog(
                initial = editor.node,
                allNodes = nodes,
                onDismiss = { activeEditor = null },
                onSave = { node ->
                    activeEditor = null
                    onSaveNode(node)
                }
            )
        }
        is ActiveNodeEditor.StandardProtocol -> {
            ProtocolNodeEditorDialog(
                initialProtocol = editor.protocol,
                initialNode = editor.node,
                onDismiss = { activeEditor = null },
                onSave = { node ->
                    activeEditor = null
                    onSaveNode(node)
                }
            )
        }
        null -> Unit
    }

    qrPreviewNode?.let { node ->
        val shareLink = remember(node) { onExportShareLink(node) }
        val qrBitmap = remember(shareLink) { QrCodeHelper.generateQrBitmap(shareLink) }
        GlassDialog(
            onDismissRequest = { qrPreviewNode = null },
            title = node.name,
            content = {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (qrBitmap != null) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(16.dp))
                                .border(1.2.dp, Color(0xC89E8EFF), RoundedCornerShape(16.dp))
                                .padding(6.dp)
                        ) {
                            Image(
                                bitmap = qrBitmap.asImageBitmap(),
                                contentDescription = "节点二维码",
                                modifier = Modifier
                                    .size(216.dp)
                                    .clip(RoundedCornerShape(12.dp))
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    LiquidGlassCard(
                        modifier = Modifier.fillMaxWidth(),
                        cornerRadius = 14.dp,
                        particleCount = 14
                    ) {
                        Text(
                            text = shareLink,
                            style = MaterialTheme.typography.bodySmall,
                            color = ProtoTextMuted,
                            maxLines = 4,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                }
            },
            buttons = {
                GlassGhostButton(onClick = { qrPreviewNode = null }) {
                    Text("关闭")
                }
                GlassActionButton(
                    onClick = {
                        onCopyText(shareLink, "已复制节点分享内容")
                        qrPreviewNode = null
                    }
                ) {
                    Icon(Icons.Rounded.ContentCopy, null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("复制内容", fontWeight = FontWeight.SemiBold)
                }
            }
        )
    }
}

/**
 * 节点顶栏 5 枚实体玻璃功能按钮：保持原尺寸 (36dp)、圆角 (12dp)、间距 (6dp) 与统一高饱和紫洋红电蓝立体发光样式及等比例上冲粒子。
 */
@Composable
private fun DockActionIconButton(
    icon: ImageVector,
    contentDescription: String,
    enabled: Boolean = true,
    seedOffsetSec: Float = 0f,
    onClick: () -> Unit
) {
    val reduceMotion = rememberReduceMotionState()
    val shape = RoundedCornerShape(12.dp)
    Box(
        modifier = Modifier
            .size(36.dp)
            .clip(shape)
            .drawBehind {
                drawGlassCapsule3D(
                    cornerRadiusDp = 12.dp,
                    active = true,
                    elevated = true,
                    accentBorder = Color(0xDB9E8CFF),
                    innerBevelInsetDp = 2.dp
                )
            }
            .alpha(if (enabled) 1f else 0.72f)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        BlueConstellationParticlesCanvas(
                denseParticles = true,
            reduceMotion = reduceMotion,
            densityMultiplier = 0.90f,
            timeOffsetSec = seedOffsetSec,
            intensity = 1.05f,
            radiusScale = 0.72f,
            modifier = Modifier.matchParentSize()
        )
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = Color.White,
            modifier = Modifier.size(18.dp)
        )
    }
}

@Composable
private fun LatencyProgressBanner(
    progress: LatencyTestProgress?,
    nodes: List<ServerNode>
) {
    val completed = progress?.completed ?: 0
    val total = progress?.total ?: 0
    val progressFraction = if (total > 0) {
        (completed.toFloat() / total.toFloat()).coerceIn(0f, 1f)
    } else {
        null
    }
    val latestNodeName = remember(progress?.latestNodeId, nodes) {
        progress?.latestNodeId?.let { id -> nodes.firstOrNull { it.id == id }?.name }
    }

    LiquidGlassCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 8.dp),
        cornerRadius = 16.dp,
        isActive = true,
        particleCount = 16,
        seedOffsetSec = 0.6f
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = if (total > 0) "测速中 $completed / $total" else "正在准备测速...",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = ProtoTextPrimary
                )
                if (!latestNodeName.isNullOrBlank()) {
                    val latestLat = progress?.latestLatencyMs
                    val latLabel = when {
                        latestLat == null -> ""
                        latestLat <= 0L -> " · 超时"
                        else -> " · ${latestLat} ms"
                    }
                    Text(
                        text = "最新: $latestNodeName$latLabel",
                        fontSize = 11.sp,
                        color = ProtoTextMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            GlassLoadingBar(
                progress = progressFraction,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

/**
 * 节点页分组行右侧的订阅摘要：到期时间 + 剩余流量，随订阅数据自动刷新。
 * 未知（-1）的项不显示；没有任何已知信息时返回 null（不占位）。
 */
internal fun subscriptionSummaryText(subs: List<Subscription>, includeName: Boolean): String? {
    val parts = subs.mapNotNull { sub ->
        val expirePart = if (sub.expireTimestampSec > 0) {
            val df = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT)
            "到期 ${df.format(Date(sub.expireTimestampSec * 1000L))}"
        } else null
        val remainingPart = if (sub.remainingBytes >= 0) {
            "剩余 ${FormatUtils.formatBytes(sub.remainingBytes)}"
        } else null
        val info = listOfNotNull(expirePart, remainingPart).joinToString(" · ")
        if (info.isBlank()) null
        else if (includeName) "${sub.name}：$info" else info
    }
    return parts.joinToString(" | ").takeIf { it.isNotBlank() }
}

/**
 * 订阅剩余流量占比（0..1）：取首个有流量数据的订阅；都没有则返回 null（试管不显示液面）。
 */
internal fun subscriptionFillFraction(subs: List<Subscription>): Float? {
    val sub = subs.firstOrNull { it.totalBytes > 0 && it.remainingBytes >= 0 } ?: return null
    return (sub.remainingBytes.toFloat() / sub.totalBytes.toFloat()).coerceIn(0f, 1f)
}

/**
 * 实体试管（横置）：玻璃管身不变；管内液体改用开关开启态的玻璃色
 * （深紫→靛蓝竖向渐变），并加入开关同款蓝色粒子流；液面宽度 = 剩余流量占比。
 */
@Composable
private fun SubscriptionTube(
    text: String,
    fillFraction: Float?,
    modifier: Modifier = Modifier
) {
    val reduceMotion = rememberReduceMotionState()
    val fraction = fillFraction?.coerceIn(0f, 1f)
    val borderWidth = 1.4.dp
    val outerShape = outerCapsuleShape(999.dp)
    val innerShape = insetCapsuleShape(cornerRadius = 999.dp, inset = borderWidth)

    Box(
        modifier = modifier
            .defaultMinSize(minWidth = 140.dp)
            .height(34.dp)
            .clip(outerShape)
            .drawBehind {
                drawGlassCapsuleFill(
                    cornerRadiusDp = 999.dp,
                    active = false,
                    elevated = false,
                    borderWidthDp = borderWidth
                )
            },
        contentAlignment = Alignment.Center
    ) {
        // 管内底槽与液面粒子均缩进一个边框宽度后完整铺满至边框内侧
        Box(
            modifier = Modifier
                .matchParentSize()
                .clip(innerShape)
        ) {
            if (fraction != null && fraction > 0f) {
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .clip(liquidClipShape(fraction))
                ) {
                    Canvas(modifier = Modifier.matchParentSize()) {
                        drawRect(
                            brush = Brush.verticalGradient(
                                0.0f to DarkNavPalette.GlassActiveTop,
                                0.52f to DarkNavPalette.GlassActiveMid,
                                1.0f to DarkNavPalette.GlassActiveBottom
                            ),
                            size = size
                        )
                    }
                    BlueConstellationParticlesCanvas(
                        denseParticles = true,
                        fullEdgeFill = true,
                        flowAxis = ParticleFlowAxis.HORIZONTAL,
                        reduceMotion = reduceMotion,
                        densityMultiplier = 0.95f,
                        intensity = 1.15f,
                        radiusScale = 0.72f,
                        modifier = Modifier.matchParentSize()
                    )
                }
            }
        }
        Canvas(modifier = Modifier.matchParentSize()) {
            drawGlassCapsuleBorder(
                cornerRadiusDp = 999.dp,
                active = fraction != null && fraction > 0f,
                accentBorder = Color(0x99907EFF),
                borderWidthDp = borderWidth
            )
        }
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = Color.White,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 14.dp)
        )
    }
}

/** 液体区域裁剪：左端圆（管口），右端直（液面）。 */
private fun liquidClipShape(fraction: Float) = object : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val w = (size.width * fraction).coerceIn(0f, size.width)
        val r = size.height / 2f
        val path = Path().apply {
            addRoundRect(
                RoundRect(
                    rect = Rect(Offset(0f, 0f), Size(w, size.height)),
                    topLeft = CornerRadius(r),
                    topRight = CornerRadius(0f),
                    bottomRight = CornerRadius(0f),
                    bottomLeft = CornerRadius(r)
                )
            )
        }
        return Outline.Generic(path)
    }
}

@Composable
private fun SubscriptionInfoBanner(
    sub: Subscription,
    onEdit: () -> Unit,
    onRefresh: () -> Unit,
    onDelete: () -> Unit
) {
    LiquidGlassCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        cornerRadius = 18.dp,
        elevated = true,
        particleCount = 20,
        seedOffsetSec = 1.5f
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = sub.name,
                    fontWeight = FontWeight.SemiBold,
                    color = ProtoTextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val trafficText = if (sub.totalBytes > 0) {
                    "已用 ${FormatUtils.formatBytes(sub.usedBytes.coerceAtLeast(0))} / 总计 ${FormatUtils.formatBytes(sub.totalBytes)}"
                } else {
                    "共 ${sub.nodeCount} 个节点"
                }
                val expireText = if (sub.expireTimestampSec > 0) {
                    val df = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT)
                    " · 到期 ${df.format(Date(sub.expireTimestampSec * 1000L))}"
                } else ""
                Text(
                    text = "$trafficText$expireText",
                    style = MaterialTheme.typography.labelSmall,
                    color = ProtoTextMuted
                )
                if (!sub.lastError.isNullOrBlank()) {
                    Text(
                        text = "上次错误: ${sub.lastError}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
            Spacer(modifier = Modifier.width(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                GlassSmallIconButton(denseParticles = true,
                    icon = Icons.Rounded.Edit,
                    contentDescription = "编辑订阅",
                    onClick = onEdit
                )
                GlassSmallIconButton(denseParticles = true,
                    icon = Icons.Rounded.Refresh,
                    contentDescription = "刷新订阅",
                    onClick = onRefresh
                )
                GlassSmallIconButton(denseParticles = true,
                    icon = Icons.Rounded.Delete,
                    contentDescription = "删除订阅",
                    onClick = onDelete
                )
            }
        }
    }
}

@Composable
private fun NodeItemCard(
    node: ServerNode,
    isSelected: Boolean,
    isTestingBandwidth: Boolean,
    liveBandwidthMbps: Double?,
    onSelect: () -> Unit,
    onMeasure: () -> Unit,
    onMeasureBandwidth: () -> Unit,
    onCancelBandwidth: () -> Unit,
    onEdit: () -> Unit,
    onShareQr: () -> Unit,
    onDelete: () -> Unit
) {
    val reduceMotion = rememberReduceMotionState()
    HorizontalNodeTube(
        nodeId = node.id,
        selected = isSelected,
        modifier = Modifier.fillMaxWidth(),
        onClick = onSelect
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val compact = maxWidth < 305.dp
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 28.dp, vertical = 11.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            val checkBorder = 1.15.dp
                            Box(
                                modifier = Modifier
                                    .size(19.dp)
                                    .clip(CircleShape)
                                    .drawBehind {
                                        drawGlassCapsuleFill(
                                            cornerRadiusDp = 9.5.dp,
                                            active = isSelected,
                                            borderWidthDp = checkBorder
                                        )
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                Box(
                                    modifier = Modifier
                                        .matchParentSize()
                                        .clip(insetCapsuleShape(9.5.dp, checkBorder))
                                ) {
                                    BlueConstellationParticlesCanvas(
                                        denseParticles = true,
                                        fullEdgeFill = true,
                                        flowAxis = ParticleFlowAxis.HORIZONTAL,
                                        reduceMotion = reduceMotion,
                                        densityMultiplier = 0.95f,
                                        intensity = if (isSelected) 1.12f else 0.78f,
                                        radiusScale = 0.62f,
                                        modifier = Modifier.matchParentSize()
                                    )
                                }
                                Canvas(modifier = Modifier.matchParentSize()) {
                                    drawGlassCapsuleBorder(
                                        cornerRadiusDp = 9.5.dp,
                                        active = isSelected,
                                        borderWidthDp = checkBorder
                                    )
                                }
                                if (isSelected) {
                                    Icon(
                                        imageVector = Icons.Rounded.Check,
                                        contentDescription = "已选中",
                                        tint = Color.White,
                                        modifier = Modifier.size(12.dp)
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = node.name,
                                fontSize = 14.sp,
                                lineHeight = 18.sp,
                                fontWeight = FontWeight.Bold,
                                color = ProtoTextPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            LatencyBadge(latencyMs = node.latencyMs)
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                        Row(
                            modifier = Modifier.padding(start = 27.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(7.dp))
                                    .drawBehind {
                                        drawGlassCapsule3D(
                                            cornerRadiusDp = 7.dp,
                                            active = false,
                                            innerBevelInsetDp = 1.dp
                                        )
                                    }
                                    .padding(horizontal = 6.dp, vertical = 1.5.dp)
                            ) {
                                Text(
                                    text = node.badgeText(),
                                    fontSize = 10.sp,
                                    color = Color(0xFFD9CFFF),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Text(
                                text = node.displayAddressSummary(),
                                fontSize = 10.5.sp,
                                color = Color(0xFFA99FD2),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false)
                            )
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                        if (compact) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 27.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                BandwidthActionPill(
                                    bandwidthMbps = node.bandwidthMbps,
                                    bandwidthTestedAt = node.bandwidthTestedAt,
                                    isTesting = isTestingBandwidth,
                                    liveMbps = liveBandwidthMbps,
                                    onStartTest = onMeasureBandwidth,
                                    onCancelTest = onCancelBandwidth
                                )
                                NodeCardActions(onMeasure, onShareQr, onEdit, onDelete)
                            }
                        } else {
                            Box(modifier = Modifier.padding(start = 27.dp)) {
                                BandwidthActionPill(
                                    bandwidthMbps = node.bandwidthMbps,
                                    bandwidthTestedAt = node.bandwidthTestedAt,
                                    isTesting = isTestingBandwidth,
                                    liveMbps = liveBandwidthMbps,
                                    onStartTest = onMeasureBandwidth,
                                    onCancelTest = onCancelBandwidth
                                )
                            }
                        }
                    }
                    if (!compact) {
                        Spacer(modifier = Modifier.width(8.dp))
                        NodeCardActions(onMeasure, onShareQr, onEdit, onDelete)
                    }
                }
            }
        }
    }
}

@Composable
private fun NodeCardActions(
    onMeasure: () -> Unit,
    onShareQr: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        GlassSmallIconButton(Icons.Rounded.Speed, "测速", sizeDp = 26.dp, cornerRadius = 13.dp, onClick = onMeasure, denseParticles = true)
        GlassSmallIconButton(Icons.Rounded.QrCode2, "分享 / 二维码", sizeDp = 26.dp, cornerRadius = 13.dp, onClick = onShareQr, denseParticles = true)
        GlassSmallIconButton(Icons.Rounded.Edit, "编辑", sizeDp = 26.dp, cornerRadius = 13.dp, onClick = onEdit, denseParticles = true)
        GlassSmallIconButton(Icons.Rounded.Delete, "删除", sizeDp = 26.dp, cornerRadius = 13.dp, onClick = onDelete, denseParticles = true)
    }
}

@Composable
private fun BandwidthActionPill(
    bandwidthMbps: Double?,
    bandwidthTestedAt: Long,
    isTesting: Boolean,
    liveMbps: Double?,
    onStartTest: () -> Unit,
    onCancelTest: () -> Unit
) {
    val reduceMotion = rememberReduceMotionState()
    val accentBorder = when {
        isTesting -> Color(0xD64BE8FF)
        bandwidthMbps != null -> Color(0x944BE8FF)
        else -> Color(0x78948CFF)
    }

    val borderWidth = 1.15.dp
    val outerShape = outerCapsuleShape(10.dp)
    val innerShape = insetCapsuleShape(cornerRadius = 10.dp, inset = borderWidth)

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Box(
            modifier = Modifier
                .clip(outerShape)
                .drawBehind {
                    drawGlassCapsuleFill(
                        cornerRadiusDp = 10.dp,
                        active = isTesting,
                        elevated = isTesting,
                        borderWidthDp = borderWidth
                    )
                }
                .semantics { role = Role.Button }
                .clickable(
                    onClickLabel = if (isTesting) "取消带宽测速" else "测试节点带宽",
                    onClick = if (isTesting) onCancelTest else onStartTest
                )
        ) {
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .clip(innerShape)
            ) {
                BlueConstellationParticlesCanvas(
                    denseParticles = true,
                    fullEdgeFill = true,
                    flowAxis = ParticleFlowAxis.HORIZONTAL,
                    reduceMotion = reduceMotion,
                    densityMultiplier = 0.65f,
                    intensity = if (isTesting) 1.05f else 0.72f,
                    radiusScale = 0.70f,
                    modifier = Modifier.matchParentSize()
                )
            }
            Canvas(modifier = Modifier.matchParentSize()) {
                drawGlassCapsuleBorder(
                    cornerRadiusDp = 10.dp,
                    active = isTesting,
                    accentBorder = accentBorder,
                    borderWidthDp = borderWidth
                )
            }
            Row(
                modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                if (isTesting) {
                    val dotAlpha = if (reduceMotion) {
                        1f
                    } else {
                        val transition = rememberInfiniteTransition(label = "bwPulse")
                        val animated by transition.animateFloat(
                            initialValue = 1f,
                            targetValue = 0.35f,
                            animationSpec = infiniteRepeatable(
                                animation = tween(750, easing = FastOutSlowInEasing),
                                repeatMode = RepeatMode.Reverse
                            ),
                            label = "bwDotAlpha"
                        )
                        animated
                    }
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .graphicsLayer { alpha = dotAlpha }
                            .clip(CircleShape)
                            .background(Color(0xFF4BE8FF))
                    )
                    val speedText = if (liveMbps != null && liveMbps.isFinite() && liveMbps >= 0.0) {
                        String.format(Locale.US, "测速中 %.1f Mbps", liveMbps)
                    } else {
                        "测速中 ..."
                    }
                    Text(
                        text = speedText,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color(0xFFBFF5FF),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "取消带宽测速",
                        tint = Color(0xFFBFF5FF),
                        modifier = Modifier.size(12.dp)
                    )
                } else {
                    Icon(
                        imageVector = Icons.Rounded.Download,
                        contentDescription = null,
                        tint = if (bandwidthMbps != null) Color(0xFF4BE8FF) else Color(0xFFD9CFFF),
                        modifier = Modifier.size(13.dp)
                    )
                    val labelText = if (bandwidthMbps != null && bandwidthMbps.isFinite() && bandwidthMbps >= 0.0) {
                        String.format(Locale.US, "%.1f Mbps", bandwidthMbps)
                    } else {
                        "测带宽"
                    }
                    Text(
                        text = labelText,
                        fontSize = 11.sp,
                        fontWeight = if (bandwidthMbps != null) FontWeight.SemiBold else FontWeight.Medium,
                        color = if (bandwidthMbps != null) Color(0xFFBFF5FF) else Color(0xFFD9CFFF),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        if (!isTesting && bandwidthMbps != null && bandwidthTestedAt > 0L) {
            val testedTimeText = remember(bandwidthTestedAt) {
                SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(bandwidthTestedAt))
            }
            Text(
                text = "测于 $testedTimeText",
                fontSize = 10.sp,
                color = ProtoTextSubtle,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun AddSubscriptionDialog(
    initial: Subscription? = null,
    onDismiss: () -> Unit,
    onConfirm: (String, String, Boolean) -> Unit
) {
    var name by remember(initial?.id) { mutableStateOf(initial?.name.orEmpty()) }
    var url by remember(initial?.id) { mutableStateOf(initial?.url.orEmpty()) }
    var autoUpdate by remember(initial?.id) { mutableStateOf(initial?.autoUpdateEnabled ?: true) }
    val isEdit = initial != null
    val trimmedUrl = url.trim()
    val isUrlValid = (trimmedUrl.startsWith("https://", ignoreCase = true) ||
        trimmedUrl.startsWith("http://", ignoreCase = true)) &&
        trimmedUrl.substringAfter("://", "")
            .substringBefore('/')
            .substringBefore('?')
            .substringBefore('#')
            .isNotBlank()
    val urlChanged = isEdit && initial != null && trimmedUrl != initial.url.trim()

    GlassDialog(
        onDismissRequest = onDismiss,
        title = if (isEdit) "编辑订阅" else "添加订阅链接",
        content = {
            GlassTextField(denseParticles = true,
                value = name,
                onValueChange = { name = it },
                label = "订阅备注（可选）",
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            GlassTextField(denseParticles = true,
                value = url,
                onValueChange = { url = it },
                label = "订阅 URL (http/https)",
                placeholder = "https://example.com/sub?token=...",
                singleLine = false,
                minLines = 2,
                maxLines = 4,
                isError = url.isNotBlank() && !isUrlValid,
                modifier = Modifier.fillMaxWidth()
            )
            if (urlChanged) {
                Text(
                    text = "订阅地址已变更，保存后将自动重新拉取节点",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color(0xFF4BE8FF)
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { autoUpdate = !autoUpdate }
                    .padding(vertical = 4.dp)
            ) {
                GlassCheckbox(checked = autoUpdate, onCheckedChange = { autoUpdate = it })
                Spacer(modifier = Modifier.width(10.dp))
                Text("开启后台定时自动更新订阅", color = ProtoTextPrimary, fontSize = 13.sp)
            }
        },
        buttons = {
            GlassGhostButton(onClick = onDismiss) {
                Text("取消")
            }
            GlassActionButton(
                enabled = isUrlValid,
                onClick = { onConfirm(name, url, autoUpdate) }
            ) {
                val confirmLabel = when {
                    !isEdit -> "拉取并保存"
                    urlChanged -> "保存并更新"
                    else -> "保存"
                }
                Text(confirmLabel, fontWeight = FontWeight.SemiBold)
            }
        }
    )
}
