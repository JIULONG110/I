package com.iproxy.app.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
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
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import com.iproxy.app.ui.components.BlueConstellationParticlesCanvas
import com.iproxy.app.ui.components.DarkNavPalette
import com.iproxy.app.ui.components.ParticleFlowAxis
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
import com.iproxy.app.ui.components.HorizontalGlassTube
import com.iproxy.app.ui.components.LiquidGlassCard
import com.iproxy.app.ui.components.ProtoTextMuted
import com.iproxy.app.ui.components.ProtoTextPrimary
import com.iproxy.app.ui.components.ProtoTextSubtle
import com.iproxy.app.ui.components.drawGlassCapsule3D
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
    val nodeListState = rememberLazyListState()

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

    LaunchedEffect(selectedNodeId, searchQuery, activeGroupFilter) {
        if (selectedNodeId != null && filteredNodes.any { it.id == selectedNodeId }) {
            nodeListState.animateScrollToItem(0)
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
            .padding(horizontal = 18.dp)
    ) {
        Spacer(modifier = Modifier.height(12.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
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

            HorizontalGlassTube(
                active = false,
                modifier = Modifier
                    .width(176.dp)
                    .height(36.dp),
                densityMultiplier = 0.95f,
                timeOffsetSec = 0.2f,
                intensity = 0.78f,
                radiusScale = 0.72f
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 2.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    DockActionIconButton(
                    icon = Icons.Rounded.Speed,
                    contentDescription = "全部测速",
                    enabled = !isTestingLatency,
                    onClick = onMeasureAll
                    )
                    DockActionIconButton(
                    icon = Icons.Rounded.Refresh,
                    contentDescription = "更新订阅",
                    enabled = !isRefreshingSubs,
                    onClick = onRefreshAllSubscriptions
                    )
                    DockActionIconButton(
                    icon = Icons.Rounded.CleaningServices,
                    contentDescription = "清理超时节点",
                    onClick = onClearUnreachable
                    )
                    Box {
                        DockActionIconButton(
                        icon = Icons.Rounded.Add,
                        contentDescription = "添加节点或订阅",
                        isPrimary = true,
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
        }

        Spacer(modifier = Modifier.height(12.dp))

        if (isRefreshingSubs) {
            GlassLoadingBar(
                height = 25.dp,
                denseParticles = true,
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

        GlassTextField(denseParticles = true,
            value = searchQuery,
            onValueChange = { searchQuery = it },
            placeholder = "搜索节点名称、地址或协议...",
            leadingIcon = Icons.Rounded.Search,
            singleLine = true,
            capsuleHeight = 29.dp,
            modifier = Modifier.fillMaxWidth()
        )

        Spacer(modifier = Modifier.height(8.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier
                    .weight(1f, fill = false)
                    .horizontalScroll(rememberScrollState())
                    .padding(vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                GlassSelectableChip(denseParticles = true,
                    label = "全部 (${nodes.size})",
                    selected = activeGroupFilter == "ALL",
                    seedOffsetSec = 0.2f,
                    onClick = { activeGroupFilter = "ALL" }
                )
                GlassSelectableChip(denseParticles = true,
                    label = "手动导入",
                    selected = activeGroupFilter == "LOCAL",
                    seedOffsetSec = 1.0f,
                    onClick = { activeGroupFilter = "LOCAL" }
                )
                subscriptions.forEachIndexed { idx, sub ->
                    GlassSelectableChip(denseParticles = true,
                        label = "${sub.name} (${sub.nodeCount})",
                        selected = activeGroupFilter == sub.id,
                        seedOffsetSec = 1.8f + idx * 0.7f,
                        onClick = { activeGroupFilter = sub.id }
                    )
                }
            }
            // 分组行右侧空白处：实体试管——管内液面 = 剩余流量占比，管内文字为到期时间 + 剩余流量，随订阅数据自动刷新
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
                SubscriptionTube(
                    text = summaryText,
                    fillFraction = subscriptionFillFraction(summarySubs)
                )
            }
        }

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
                state = nodeListState,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentPadding = PaddingValues(top = 6.dp, bottom = 126.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(filteredNodes, key = { node -> node.id }) { node ->
                    val isSelected = node.id == selectedNodeId
                    val isTestingBw = node.id == bandwidthTestingNodeId
                    NodeItemCard(
                        modifier = Modifier.animateItem(),
                        node = node,
                        isSelected = isSelected,
                        isTestingBandwidth = isTestingBw,
                        liveBandwidthMbps = if (isTestingBw) liveBandwidthMbps else null,
                        onSelect = { onSelectNode(node.id) },
                        onMeasureBandwidth = { onMeasureNodeBandwidth(node.id) },
                        onCancelBandwidth = onCancelBandwidthTest,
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

/** 节点顶栏胶囊工具栏内的轻量操作按钮；点击区域保持至少 40dp。 */
@Composable
private fun DockActionIconButton(
    icon: ImageVector,
    contentDescription: String,
    enabled: Boolean = true,
    isPrimary: Boolean = false,
    onClick: () -> Unit
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.9f else 1f,
        animationSpec = tween(durationMillis = 120),
        label = "nodeToolbarPress"
    )
    Box(
        modifier = Modifier
            .size(40.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                alpha = if (enabled) 1f else 0.48f
            }
            .clickable(
                enabled = enabled,
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick
            ),
        contentAlignment = Alignment.Center
    ) {
        if (isPrimary) {
            Box(
                modifier = Modifier
                    .size(27.dp)
                    .clip(CircleShape)
                    .background(
                        Brush.linearGradient(
                            colors = listOf(Color(0xFF8B5CFF), Color(0xFFB34BDF), Color(0xFF6C4BDB))
                        )
                    )
            )
        }
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = Color.White,
            modifier = Modifier.size(20.dp)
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
                height = 25.dp,
                denseParticles = true,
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
    Box(
        modifier = modifier
            .padding(start = 8.dp)
            .defaultMinSize(minWidth = 140.dp)
            .height(25.dp),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val radius = CornerRadius(h / 2f, h / 2f)
            // 玻璃管身（不变）
            drawRoundRect(
                color = Color(0xFF0A1226),
                cornerRadius = radius
            )
            // 管内液体（clip 到管身形状内）
            clipPath(Path().apply { addRoundRect(RoundRect(Rect(Offset.Zero, size), radius, radius, radius, radius)) }) {
                if (fraction != null) {
                    val fillW = fraction * w
                    if (fillW > 0f) {
                        // 开关开启态的玻璃色：深紫→靛蓝竖向渐变
                        drawRect(
                            brush = Brush.verticalGradient(
                                0.0f to DarkNavPalette.GlassActiveTop,
                                0.52f to DarkNavPalette.GlassActiveMid,
                                1.0f to DarkNavPalette.GlassActiveBottom
                            ),
                            size = Size(fillW, h)
                        )
                        // 顶部玻璃高光带（开关同款）
                        drawRect(
                            brush = Brush.verticalGradient(
                                colors = listOf(DarkNavPalette.GlassMeniscusTop, Color.Transparent),
                                startY = 0f,
                                endY = h * 0.38f
                            ),
                            size = Size(fillW, h * 0.38f)
                        )
                    }
                } else {
                    // 无流量数据：开关「关」态的深靛紫玻璃底色，不表示液面
                    drawRect(
                        brush = Brush.verticalGradient(
                            0.0f to DarkNavPalette.GlassIdleTop,
                            0.55f to DarkNavPalette.GlassIdleMid,
                            1.0f to DarkNavPalette.GlassIdleBottom
                        ),
                        size = size
                    )
                }
            }
            // 玻璃管壁（不变）
            drawRoundRect(
                brush = Brush.linearGradient(
                    colors = listOf(Color(0xCCFFFFFF), Color(0x554BE8FF)),
                    start = Offset(0f, 0f),
                    end = Offset(w, h)
                ),
                cornerRadius = radius,
                style = Stroke(width = 1.5.dp.toPx())
            )
        }
        // 管内蓝色粒子流（开关同款），只出现在液体区域
        if (fraction != null && fraction > 0f) {
            BlueConstellationParticlesCanvas(
                flowAxis = ParticleFlowAxis.HORIZONTAL,
                denseParticles = true,
                reduceMotion = reduceMotion,
                densityMultiplier = 0.95f,
                intensity = 1.15f,
                radiusScale = 0.72f,
                modifier = Modifier
                    .fillMaxSize()
                    .clip(liquidClipShape(fraction))
            )
        }
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.5.sp),
            color = Color.White,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 12.dp)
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
    modifier: Modifier = Modifier,
    node: ServerNode,
    isSelected: Boolean,
    isTestingBandwidth: Boolean,
    liveBandwidthMbps: Double?,
    onSelect: () -> Unit,
    onMeasureBandwidth: () -> Unit,
    onCancelBandwidth: () -> Unit
) {
    val reduceMotion = rememberReduceMotionState()
    HorizontalNodeTube(
        nodeId = node.id,
        selected = isSelected,
        modifier = modifier
            .fillMaxWidth()
            .height(53.dp),
        onClick = onSelect
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 17.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(18.dp)
                    .clip(CircleShape)
                    .drawBehind {
                        drawGlassCapsule3D(
                            cornerRadiusDp = 9.dp,
                            active = isSelected,
                            innerBevelInsetDp = 1.dp
                        )
                    },
                contentAlignment = Alignment.Center
            ) {
                BlueConstellationParticlesCanvas(
                    flowAxis = ParticleFlowAxis.HORIZONTAL,
                    denseParticles = true,
                    reduceMotion = reduceMotion,
                    densityMultiplier = 0.95f,
                    intensity = if (isSelected) 1.12f else 0.78f,
                    radiusScale = 0.62f,
                    modifier = Modifier.matchParentSize().padding(2.dp).clip(CircleShape)
                )
                if (isSelected) {
                    Icon(Icons.Rounded.Check, "已选中", tint = Color.White, modifier = Modifier.size(11.dp))
                }
            }
            Spacer(modifier = Modifier.width(6.dp))
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(1.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = node.name,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        color = ProtoTextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    Spacer(modifier = Modifier.width(5.dp))
                    Text(
                        text = node.badgeText(),
                        fontSize = 9.5.sp,
                        color = Color(0xFFD9CFFF),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(modifier = Modifier.width(5.dp))
                    LatencyBadge(latencyMs = node.latencyMs, fontSize = 9.5.sp)
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = node.displayAddressSummary(),
                        fontSize = 9.5.sp,
                        color = Color(0xFFA99FD2),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    BandwidthActionPill(
                        bandwidthMbps = node.bandwidthMbps,
                        bandwidthTestedAt = node.bandwidthTestedAt,
                        isTesting = isTestingBandwidth,
                        liveMbps = liveBandwidthMbps,
                        onStartTest = onMeasureBandwidth,
                        onCancelTest = onCancelBandwidth,
                        compact = true
                    )
                }
            }
        }
    }
}

@Composable
private fun BandwidthActionPill(
    bandwidthMbps: Double?,
    bandwidthTestedAt: Long,
    isTesting: Boolean,
    liveMbps: Double?,
    onStartTest: () -> Unit,
    onCancelTest: () -> Unit,
    compact: Boolean = false
) {
    val reduceMotion = rememberReduceMotionState()
    val shape = RoundedCornerShape(if (compact) 8.dp else 10.dp)
    val accentBorder = when {
        isTesting -> Color(0xD64BE8FF)
        bandwidthMbps != null -> Color(0x944BE8FF)
        else -> Color(0x78948CFF)
    }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Box(
            modifier = Modifier
                .clip(shape)
                .drawBehind {
                    drawGlassCapsule3D(
                        cornerRadiusDp = if (compact) 8.dp else 10.dp,
                        active = isTesting,
                        elevated = isTesting,
                        accentBorder = accentBorder,
                        innerBevelInsetDp = 1.2.dp
                    )
                }
                .semantics { role = Role.Button }
                .clickable(
                    onClickLabel = if (isTesting) "取消带宽测速" else "测试节点带宽",
                    onClick = if (isTesting) onCancelTest else onStartTest
                )
        ) {
            BlueConstellationParticlesCanvas(
                denseParticles = true,
                reduceMotion = reduceMotion,
                densityMultiplier = 0.65f,
                intensity = if (isTesting) 1.05f else 0.72f,
                radiusScale = 0.70f,
                modifier = Modifier.matchParentSize()
            )
            Row(
                modifier = Modifier.padding(horizontal = if (compact) 6.dp else 9.dp, vertical = if (compact) 1.dp else 4.dp),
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
                            .size(if (compact) 4.dp else 6.dp)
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
                        fontSize = if (compact) 8.5.sp else 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color(0xFFBFF5FF),
                        maxLines = 1
                    )
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "取消带宽测速",
                        tint = Color(0xFFBFF5FF),
                        modifier = Modifier.size(if (compact) 9.dp else 12.dp)
                    )
                } else {
                    Icon(
                        imageVector = Icons.Rounded.Download,
                        contentDescription = null,
                        tint = if (bandwidthMbps != null) Color(0xFF4BE8FF) else Color(0xFFD9CFFF),
                        modifier = Modifier.size(if (compact) 10.dp else 13.dp)
                    )
                    val labelText = if (bandwidthMbps != null && bandwidthMbps.isFinite() && bandwidthMbps >= 0.0) {
                        String.format(Locale.US, "%.1f Mbps", bandwidthMbps)
                    } else {
                        "测带宽"
                    }
                    Text(
                        text = labelText,
                        fontSize = if (compact) 8.5.sp else 11.sp,
                        fontWeight = if (bandwidthMbps != null) FontWeight.SemiBold else FontWeight.Medium,
                        color = if (bandwidthMbps != null) Color(0xFFBFF5FF) else Color(0xFFD9CFFF),
                        maxLines = 1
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
                fontSize = if (compact) 8.sp else 10.sp,
                color = ProtoTextSubtle,
                maxLines = 1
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
