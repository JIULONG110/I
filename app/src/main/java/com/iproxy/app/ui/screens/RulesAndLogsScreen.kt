package com.iproxy.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Route
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.iproxy.app.core.xray.RouteAction
import com.iproxy.app.core.xray.RouteMatchResult
import com.iproxy.app.core.xray.RoutingRuleMatcher
import com.iproxy.app.data.model.AppSettings
import com.iproxy.app.data.model.LogEntry
import com.iproxy.app.data.model.PerAppMode
import com.iproxy.app.data.model.ProxyCore
import com.iproxy.app.data.model.RoutingMode
import com.iproxy.app.data.repository.InstalledAppInfo
import com.iproxy.app.ui.components.BlueConstellationParticlesCanvas
import com.iproxy.app.ui.components.GlassActionButton
import com.iproxy.app.ui.components.GlassCheckbox
import com.iproxy.app.ui.components.GlassDivider
import com.iproxy.app.ui.components.GlassEmptyStateCard
import com.iproxy.app.ui.components.GlassLoadingBar
import com.iproxy.app.ui.components.GlassLoadingIndicator
import com.iproxy.app.ui.components.GlassSecondaryButton
import com.iproxy.app.ui.components.GlassSelectableChip
import com.iproxy.app.ui.components.GlassSmallIconButton
import com.iproxy.app.ui.components.GlassTextField
import com.iproxy.app.ui.components.GlassTubeRow
import com.iproxy.app.ui.components.LiquidGlassCard
import com.iproxy.app.ui.components.ProtoTextMuted
import com.iproxy.app.ui.components.ProtoTextPrimary
import com.iproxy.app.ui.components.ProtoTextSecondary
import com.iproxy.app.ui.components.PrototypeRoutingModeCard
import com.iproxy.app.ui.components.PrototypeSwitch
import com.iproxy.app.ui.components.drawGlassCapsule3D
import com.iproxy.app.ui.components.rememberReduceMotionState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

/**
 * 分流规则、分应用代理与实时核心日志页面：所有选项、开关、按钮、输入与日志容器均具 3D 蓝色实体玻璃与星链流光粒子。
 */
@Composable
fun RulesAndLogsScreen(
    settings: AppSettings,
    logs: List<LogEntry>,
    isUpdatingGeo: Boolean,
    onUpdateSettings: ((AppSettings) -> AppSettings) -> Unit,
    onSetRoutingMode: (RoutingMode) -> Unit,
    onSetBlockAds: (Boolean) -> Unit,
    onUpdateGeoDatabases: () -> Unit,
    onOpenPerAppSelector: () -> Unit,
    onCopyLogs: () -> Unit,
    onClearLogs: () -> Unit
) {
    var selectedTab by remember { mutableIntStateOf(0) }
    var directRules by remember(settings.customDirectRules) { mutableStateOf(settings.customDirectRules) }
    var proxyRules by remember(settings.customProxyRules) { mutableStateOf(settings.customProxyRules) }
    var blockRules by remember(settings.customBlockRules) { mutableStateOf(settings.customBlockRules) }
    val reduceMotion = rememberReduceMotionState()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .padding(horizontal = 18.dp)
    ) {
        Spacer(modifier = Modifier.height(12.dp))

        Text(
            text = "ROUTING  /  PAGE 03 / 04",
            fontSize = 17.sp,
            lineHeight = 29.sp,
            fontWeight = FontWeight.Bold,
            color = ProtoTextPrimary
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = "选择网络流量的转发方式与过滤规则",
            fontSize = 13.sp,
            color = ProtoTextMuted
        )

        Spacer(modifier = Modifier.height(12.dp))

        // 3D 玻璃分栏切换（选中与未选中均保持流动蓝色星链粒子）
        GlassTubeRow(minHeight = 45.dp) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 5.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                listOf("分流规则", "运行日志 (${logs.size})").forEachIndexed { index, title ->
                    val active = selectedTab == index
                    val pillShape = RoundedCornerShape(13.dp)
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(pillShape)
                            .drawBehind {
                                drawGlassCapsule3D(
                                    cornerRadiusDp = 13.dp,
                                    active = active,
                                    innerBevelInsetDp = 2.dp
                                )
                            }
                            .clickable { selectedTab = index },
                        contentAlignment = Alignment.Center
                    ) {
                        BlueConstellationParticlesCanvas(
                            reduceMotion = reduceMotion,
                            densityMultiplier = 0.68f,
                            timeOffsetSec = index * 1.4f,
                            intensity = if (active) 1.08f else 0.72f,
                            modifier = Modifier.matchParentSize()
                        )
                        Text(
                            text = title,
                            fontSize = 13.sp,
                            fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                            color = if (active) Color.White else Color(0xFFD2C7FA),
                            maxLines = 1,
                            modifier = Modifier.padding(vertical = 9.dp)
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        if (selectedTab == 0) {
            RulesConfigTab(
                settings = settings,
                directRules = directRules,
                onDirectRulesChange = { directRules = it },
                proxyRules = proxyRules,
                onProxyRulesChange = { proxyRules = it },
                blockRules = blockRules,
                onBlockRulesChange = { blockRules = it },
                isUpdatingGeo = isUpdatingGeo,
                onUpdateSettings = onUpdateSettings,
                onSetRoutingMode = onSetRoutingMode,
                onSetBlockAds = onSetBlockAds,
                onUpdateGeoDatabases = onUpdateGeoDatabases,
                onOpenPerAppSelector = onOpenPerAppSelector,
                modifier = Modifier.weight(1f)
            )
        } else {
            LogsConsoleTab(
                logs = logs,
                onCopyLogs = onCopyLogs,
                onClearLogs = onClearLogs,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun RulesConfigTab(
    settings: AppSettings,
    directRules: String,
    onDirectRulesChange: (String) -> Unit,
    proxyRules: String,
    onProxyRulesChange: (String) -> Unit,
    blockRules: String,
    onBlockRulesChange: (String) -> Unit,
    isUpdatingGeo: Boolean,
    onUpdateSettings: ((AppSettings) -> AppSettings) -> Unit,
    onSetRoutingMode: (RoutingMode) -> Unit,
    onSetBlockAds: (Boolean) -> Unit,
    onUpdateGeoDatabases: () -> Unit,
    onOpenPerAppSelector: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val ruleMatcher = remember(context) { RoutingRuleMatcher(context) }
    val effectiveSettings = remember(settings, directRules, proxyRules, blockRules) {
        if (settings.proxyCore == ProxyCore.SING_BOX) settings.copy(
            customDirectRules = "",
            customProxyRules = "",
            customBlockRules = ""
        ) else settings.copy(
            customDirectRules = directRules,
            customProxyRules = proxyRules,
            customBlockRules = blockRules
        )
    }
    val hasUnsavedDrafts = directRules != settings.customDirectRules ||
        proxyRules != settings.customProxyRules ||
        blockRules != settings.customBlockRules
    val unsupportedSingBoxRules = settings.proxyCore == ProxyCore.SING_BOX &&
        (directRules.isNotBlank() || proxyRules.isNotBlank() || blockRules.isNotBlank())

    var testInput by remember { mutableStateOf("") }
    var lastTestedInput by remember { mutableStateOf("") }
    var isTestingRule by remember { mutableStateOf(false) }
    var testResult by remember { mutableStateOf<RouteMatchResult?>(null) }
    var testError by remember { mutableStateOf<String?>(null) }
    val testRunSeq = remember { AtomicInteger(0) }

    fun triggerRuleTest(rawTarget: String) {
        val trimmed = rawTarget.trim()
        if (trimmed.isEmpty()) {
            testError = "请输入要测试的域名、URL 或 IP 地址"
            testResult = null
            return
        }
        lastTestedInput = trimmed
        val seq = testRunSeq.incrementAndGet()
        isTestingRule = true
        testError = null
        scope.launch {
            try {
                val result = withContext(Dispatchers.Default) {
                    ruleMatcher.evaluate(trimmed, effectiveSettings)
                }
                if (seq == testRunSeq.get()) {
                    testResult = result
                    isTestingRule = false
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (err: Throwable) {
                if (seq == testRunSeq.get()) {
                    testError = err.message ?: "规则匹配失败"
                    testResult = null
                    isTestingRule = false
                }
            }
        }
    }

    LaunchedEffect(effectiveSettings) {
        if (lastTestedInput.isNotEmpty()) {
            val seq = testRunSeq.incrementAndGet()
            isTestingRule = true
            try {
                val updated = withContext(Dispatchers.Default) {
                    ruleMatcher.evaluate(lastTestedInput, effectiveSettings)
                }
                if (seq == testRunSeq.get()) {
                    testResult = updated
                    testError = null
                    isTestingRule = false
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                if (seq == testRunSeq.get()) {
                    testResult = null
                    testError = error.message ?: "规则匹配失败"
                    isTestingRule = false
                }
            }
        }
    }

    val routePreview = when (settings.routingMode) {
        RoutingMode.RULE_BYPASS_CN -> "中国大陆域名与 IP 将直连，海外与未命中流量通过当前节点代理。"
        RoutingMode.GLOBAL_PROXY -> "除局域网外的流量将通过当前节点转发。"
        RoutingMode.DIRECT -> "所有流量均直连访问，不经过代理节点。"
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (isUpdatingGeo) {
            GlassLoadingBar(modifier = Modifier.fillMaxWidth())
        }

        // 与首页一致的粒子分流卡（三枚按钮均流光）
        PrototypeRoutingModeCard(
            routingMode = settings.routingMode,
            onSelectMode = onSetRoutingMode,
            horizontalTubeStyle = true
        )

        // 当前规则预览卡
        LiquidGlassCard(
            nodeTubeStyle = true,
            modifier = Modifier.fillMaxWidth(),
            cornerRadius = 24.dp,
            particleCount = 20,
            seedOffsetSec = 0.7f
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text(
                    text = "当前规则预览",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    color = ProtoTextPrimary
                )
                Spacer(modifier = Modifier.height(7.dp))
                Text(
                    text = routePreview,
                    fontSize = 12.sp,
                    lineHeight = 19.sp,
                    color = ProtoTextSecondary
                )
            }
        }

        // 广告拦截 & Geo 数据库更新
        LiquidGlassCard(
            nodeTubeStyle = true,
            modifier = Modifier.fillMaxWidth(),
            cornerRadius = 24.dp,
            particleCount = 22,
            seedOffsetSec = 1.4f
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                GlassTubeRow(minHeight = 68.dp, active = settings.blockAds,
                    onClick = { onSetBlockAds(!settings.blockAds) }) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 30.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Rounded.Block, null, tint = Color(0xFF4BE8FF))
                        Spacer(modifier = Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text("拦截常见广告域名", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = ProtoTextPrimary)
                            Text("基于 GeoSite 过滤广告请求", fontSize = 11.sp, color = ProtoTextMuted)
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        PrototypeSwitch(
                            checked = settings.blockAds,
                            onCheckedChange = { enabled -> onSetBlockAds(enabled) }
                        )
                    }
                }

                GlassSecondaryButton(
                    onClick = onUpdateGeoDatabases,
                    enabled = !isUpdatingGeo,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Rounded.CloudDownload, null, tint = Color(0xFFD7C8FF), modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (isUpdatingGeo) "正在下载最新规则库..." else "在线更新 GeoIP / GeoSite 规则库",
                        fontWeight = FontWeight.SemiBold,
                        color = ProtoTextPrimary
                    )
                }

                Text(
                    text = "规则库版本：${settings.geoDbVersion.ifBlank { "内置规则库" }} / 上次更新：${formatGeoDbUpdatedAt(settings.geoDbUpdatedAtMs)}",
                    fontSize = 11.sp,
                    color = ProtoTextMuted
                )
            }
        }

        // 分应用代理卡片（分应用模式按钮均具流动粒子）
        LiquidGlassCard(
            nodeTubeStyle = true,
            modifier = Modifier.fillMaxWidth(),
            cornerRadius = 24.dp,
            isActive = settings.perAppMode != PerAppMode.DISABLED,
            seedOffsetSec = 2.1f
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Apps, null, tint = Color(0xFF4BE8FF))
                    Spacer(modifier = Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text("分应用代理", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = ProtoTextPrimary)
                        Text(
                            "当前: ${settings.perAppMode.title}（已选 ${settings.selectedAppPackages.size} 个应用）",
                            fontSize = 11.sp,
                            color = ProtoTextMuted
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    PerAppMode.entries.forEachIndexed { idx, mode ->
                        val active = settings.perAppMode == mode
                        val label = when (mode) {
                            PerAppMode.DISABLED -> "关闭"
                            PerAppMode.BYPASS_SELECTED -> "绕过所选"
                            PerAppMode.ONLY_PROXY_SELECTED -> "仅代理所选"
                        }
                        GlassSelectableChip(
                            denseParticles = true,
                            label = label,
                            selected = active,
                            seedOffsetSec = idx * 0.9f,
                            horizontalPadding = 6.dp,
                            verticalPadding = 9.dp,
                            onClick = { onUpdateSettings { it.copy(perAppMode = mode) } },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
                if (settings.perAppMode != PerAppMode.DISABLED) {
                    GlassActionButton(
                        onClick = onOpenPerAppSelector,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("选择应用 (${settings.selectedAppPackages.size})", fontWeight = FontWeight.SemiBold)
                    }
                    if (settings.perAppMode == PerAppMode.ONLY_PROXY_SELECTED && settings.selectedAppPackages.isEmpty()) {
                        Text(
                            text = "请至少选择 1 个应用，否则将阻止启动以防误放行全部流量",
                            fontSize = 11.sp,
                            color = Color(0xFFFFD180)
                        )
                    }
                }
            }
        }

        // 自定义域名/IP 规则
        LiquidGlassCard(
            nodeTubeStyle = true,
            modifier = Modifier.fillMaxWidth(),
            cornerRadius = 24.dp,
            particleCount = 26,
            seedOffsetSec = 2.7f
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("自定义规则（每行一个域名或 IP/CIDR）", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = ProtoTextPrimary)
                if (settings.proxyCore == ProxyCore.SING_BOX) {
                    Text("sing-box 暂不支持自定义规则；切换到 Xray 后才能保存。",
                        fontSize = 11.sp, color = Color(0xFFFFD180))
                }
                GlassTextField(
                    denseParticles = true,
                    value = proxyRules,
                    onValueChange = onProxyRulesChange,
                    label = "强制走代理规则 (例如 openai.com, google.com)",
                    singleLine = false,
                    minLines = 2,
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth()
                )
                GlassTextField(
                    denseParticles = true,
                    value = directRules,
                    onValueChange = onDirectRulesChange,
                    label = "强制直连规则 (例如 baidu.com, 192.168.0.0/16)",
                    singleLine = false,
                    minLines = 2,
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth()
                )
                GlassTextField(
                    denseParticles = true,
                    value = blockRules,
                    onValueChange = onBlockRulesChange,
                    label = "屏蔽拦截规则",
                    singleLine = false,
                    minLines = 2,
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    GlassActionButton(
                        enabled = !unsupportedSingBoxRules,
                        onClick = {
                            onUpdateSettings {
                                it.copy(
                                    customProxyRules = proxyRules,
                                    customDirectRules = directRules,
                                    customBlockRules = blockRules
                                )
                            }
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("保存自定义规则", fontWeight = FontWeight.SemiBold)
                    }
                    if (hasUnsavedDrafts) {
                        GlassSecondaryButton(
                            onClick = {
                                onProxyRulesChange(settings.customProxyRules)
                                onDirectRulesChange(settings.customDirectRules)
                                onBlockRulesChange(settings.customBlockRules)
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("撤销草稿", fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }

        // 域名/IP 分流规则测试卡
        DomainRouteTesterCard(
            testInput = testInput,
            onInputChange = {
                testInput = it
                if (testError != null) testError = null
            },
            onClearInput = {
                testInput = ""
                testError = null
            },
            onRunTest = { target ->
                testInput = target
                triggerRuleTest(target)
            },
            isTesting = isTestingRule,
            hasUnsavedDrafts = hasUnsavedDrafts,
            draftsAppliedToTest = settings.proxyCore == ProxyCore.XRAY,
            result = testResult,
            error = testError
        )

        Spacer(modifier = Modifier.navigationBarsPadding())
        Spacer(modifier = Modifier.height(112.dp))
    }
}

@Composable
private fun DomainRouteTesterCard(
    testInput: String,
    onInputChange: (String) -> Unit,
    onClearInput: () -> Unit,
    onRunTest: (String) -> Unit,
    isTesting: Boolean,
    hasUnsavedDrafts: Boolean,
    draftsAppliedToTest: Boolean,
    result: RouteMatchResult?,
    error: String?
) {
    val exampleDomains = remember { listOf("google.com", "baidu.com", "doubleclick.net") }

    LiquidGlassCard(
        nodeTubeStyle = true,
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = 24.dp,
        particleCount = 24,
        seedOffsetSec = 3.2f
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                text = "域名分流测试",
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
                color = ProtoTextPrimary
            )
            Text(
                text = "输入域名、URL 或 IP/IPv6 地址，模拟当前规则与 GeoSite 匹配走向",
                fontSize = 11.sp,
                color = ProtoTextMuted
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                GlassTextField(
                    denseParticles = true,
                    value = testInput,
                    onValueChange = onInputChange,
                    placeholder = "例如 google.com / 223.5.5.5 / ::1",
                    leadingIcon = Icons.Rounded.Search,
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                if (testInput.isNotEmpty()) {
                    GlassSmallIconButton(
                        icon = Icons.Rounded.Close,
                        contentDescription = "清空测试输入",
                        sizeDp = 36.dp,
                        cornerRadius = 11.dp,
                        onClick = onClearInput
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                exampleDomains.forEachIndexed { idx, domain ->
                    GlassSelectableChip(
                        denseParticles = true,
                        label = domain,
                        selected = result?.normalizedTarget == domain,
                        cornerRadius = 10.dp,
                        seedOffsetSec = 0.5f + idx * 0.6f,
                        horizontalPadding = 10.dp,
                        verticalPadding = 6.dp,
                        onClick = { onRunTest(domain) }
                    )
                }
            }

            if (hasUnsavedDrafts) {
                Text(
                    text = if (draftsAppliedToTest) {
                        "当前测试已纳入上方未保存的规则草稿，正式生效请点击「保存自定义规则」。"
                    } else {
                        "sing-box 不支持自定义规则，本次测试未纳入上方草稿。"
                    },
                    fontSize = 11.sp,
                    color = Color(0xFFFFD180)
                )
            }

            GlassActionButton(
                onClick = { onRunTest(testInput) },
                enabled = !isTesting && testInput.isNotBlank(),
                seedOffsetSec = 1.8f,
                modifier = Modifier.fillMaxWidth()
            ) {
                if (isTesting) {
                    GlassLoadingIndicator(compact = true)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("正在解析规则库...", fontWeight = FontWeight.SemiBold)
                } else {
                    Icon(Icons.Rounded.Route, null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("测试分流走向", fontWeight = FontWeight.SemiBold)
                }
            }

            if (error != null) {
                Text(
                    text = error,
                    fontSize = 12.sp,
                    color = Color(0xFFFCA5A5)
                )
            }

            if (result != null) {
                val (badgeLabel, badgeTextColor, badgeBgColor, badgeBorderColor) = when (result.action) {
                    RouteAction.PROXY -> RouteBadgeStyle(
                        label = "走代理 PROXY",
                        textColor = Color(0xFF4BE8FF),
                        bgColor = Color(0x47123552),
                        borderColor = Color(0xAA4BE8FF)
                    )
                    RouteAction.DIRECT -> RouteBadgeStyle(
                        label = "直连 DIRECT",
                        textColor = Color(0xFF4ADE80),
                        bgColor = Color(0x40123A28),
                        borderColor = Color(0xAA4ADE80)
                    )
                    RouteAction.BLOCK -> RouteBadgeStyle(
                        label = "已屏蔽 BLOCK",
                        textColor = Color(0xFFF87171),
                        bgColor = Color(0x453D1520),
                        borderColor = Color(0xAAF87171)
                    )
                }

                GlassDivider()

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    val badgeShape = RoundedCornerShape(10.dp)
                    Box(
                        modifier = Modifier
                            .clip(badgeShape)
                            .background(badgeBgColor, badgeShape)
                            .border(1.dp, badgeBorderColor, badgeShape)
                            .padding(horizontal = 10.dp, vertical = 5.dp)
                    ) {
                        Text(
                            text = badgeLabel,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = badgeTextColor
                        )
                    }
                    Text(
                        text = result.normalizedTarget,
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.SemiBold,
                        color = ProtoTextPrimary,
                        modifier = Modifier.weight(1f)
                    )
                }

                Text(
                    text = "命中来源：${result.ruleSource}",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = ProtoTextPrimary
                )
                Text(
                    text = "匹配规则：${result.matchedRule}",
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    color = Color(0xFFD7C8FF)
                )
                Text(
                    text = result.explanation,
                    fontSize = 11.sp,
                    lineHeight = 17.sp,
                    color = if (result.mayHitGeoIpAtRuntime) Color(0xFFFFD180) else ProtoTextSecondary
                )
            }
        }
    }
}

private data class RouteBadgeStyle(
    val label: String,
    val textColor: Color,
    val bgColor: Color,
    val borderColor: Color
)

@Composable
private fun LogsConsoleTab(
    logs: List<LogEntry>,
    onCopyLogs: () -> Unit,
    onClearLogs: () -> Unit,
    modifier: Modifier = Modifier
) {
    var levelFilter by remember { mutableStateOf("ALL") }
    var searchQuery by remember { mutableStateOf("") }
    val timeFormatter = remember { SimpleDateFormat("HH:mm:ss", Locale.ROOT) }
    val trimmedQuery = searchQuery.trim()
    val filteredLogs = remember(logs, levelFilter, trimmedQuery) {
        logs.filter { entry ->
            val matchesLevel = levelFilter == "ALL" || entry.level.equals(levelFilter, ignoreCase = true)
            val matchesQuery = trimmedQuery.isEmpty() ||
                entry.tag.contains(trimmedQuery, ignoreCase = true) ||
                entry.message.contains(trimmedQuery, ignoreCase = true) ||
                entry.level.contains(trimmedQuery, ignoreCase = true)
            matchesLevel && matchesQuery
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(bottom = 104.dp)
    ) {
        GlassTubeRow(minHeight = 53.dp) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 7.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    listOf("ALL", "INFO", "WARN", "ERROR").forEachIndexed { idx, lvl ->
                        GlassSelectableChip(
                            denseParticles = true,
                            label = lvl,
                            selected = levelFilter == lvl,
                            cornerRadius = 10.dp,
                            seedOffsetSec = idx * 0.7f,
                            horizontalPadding = 7.dp,
                            verticalPadding = 6.dp,
                            onClick = { levelFilter = lvl }
                        )
                    }
                }
                Spacer(modifier = Modifier.width(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    GlassSmallIconButton(
                        icon = Icons.Rounded.ContentCopy,
                        contentDescription = "复制日志",
                        onClick = onCopyLogs
                    )
                    GlassSmallIconButton(
                        icon = Icons.Rounded.DeleteSweep,
                        contentDescription = "清空日志",
                        onClick = onClearLogs
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(6.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            GlassTextField(
                denseParticles = true,
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = "搜索日志标签、内容或级别...",
                leadingIcon = Icons.Rounded.Search,
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
            if (searchQuery.isNotEmpty()) {
                GlassSmallIconButton(
                    icon = Icons.Rounded.Close,
                    contentDescription = "清空日志搜索",
                    sizeDp = 36.dp,
                    cornerRadius = 11.dp,
                    onClick = { searchQuery = "" }
                )
            }
        }

        Spacer(modifier = Modifier.height(6.dp))

        val isFiltering = levelFilter != "ALL" || trimmedQuery.isNotEmpty()
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = if (isFiltering) {
                    "匹配 ${filteredLogs.size} / ${logs.size} 条日志"
                } else {
                    "共 ${logs.size} 条日志"
                },
                fontSize = 11.sp,
                fontWeight = if (isFiltering) FontWeight.SemiBold else FontWeight.Normal,
                color = if (isFiltering) Color(0xFF4BE8FF) else ProtoTextMuted
            )
            if (isFiltering) {
                Text(
                    text = "重置筛选",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    color = Color(0xFFD7C8FF),
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable {
                            levelFilter = "ALL"
                            searchQuery = ""
                        }
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }
        }

        Spacer(modifier = Modifier.height(6.dp))

        if (filteredLogs.isEmpty()) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                GlassEmptyStateCard(
                    title = if (logs.isEmpty()) "暂无运行日志" else "未找到匹配日志",
                    subtitle = if (logs.isEmpty()) {
                        "连接节点后将在此实时输出代理内核与 TUN 隧道诊断信息。"
                    } else {
                        "请调整日志级别筛选或搜索关键词。"
                    }
                )
            }
        } else {
            LiquidGlassCard(
                nodeTubeStyle = true,
                modifier = Modifier.fillMaxSize(),
                cornerRadius = 20.dp,
                particleCount = 26
            ) {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    items(filteredLogs.reversed()) { entry ->
                        val color = when (entry.level) {
                            "ERROR" -> Color(0xFFF87171)
                            "WARN" -> Color(0xFFFBBF24)
                            else -> Color(0xFF93C5FD)
                        }
                        Text(
                            text = "${timeFormatter.format(Date(entry.timestampMs))} [${entry.level}/${entry.tag}] ${entry.message}",
                            color = color,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            lineHeight = 15.sp
                        )
                    }
                }
            }
        }
    }
}

/**
 * 分应用代理选择页：完全剔除灰色 Material 控件，全量接入 3D 玻璃顶栏、搜索栏、系统应用开关芯片、玻璃复选框与玻璃加载动画
 */
@Composable
fun PerAppSelectorScreen(
    apps: List<InstalledAppInfo>,
    isLoading: Boolean,
    selectedPackages: Set<String>,
    onLoadApps: () -> Unit,
    onTogglePackage: (String) -> Unit,
    onBack: () -> Unit
) {
    var query by remember { mutableStateOf("") }
    var showSystemApps by remember { mutableStateOf(false) }
    val reduceMotion = rememberReduceMotionState()

    LaunchedEffect(Unit) {
        onLoadApps()
    }

    val filtered = remember(apps, query, showSystemApps) {
        apps.filter { app ->
            (showSystemApps || !app.isSystemApp) &&
                (query.isBlank() ||
                    app.label.contains(query, ignoreCase = true) ||
                    app.packageName.contains(query, ignoreCase = true))
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp)
                .clip(RoundedCornerShape(18.dp))
                .drawBehind {
                    drawGlassCapsule3D(cornerRadiusDp = 18.dp, active = false, elevated = true)
                }
        ) {
            BlueConstellationParticlesCanvas(
                particleCount = 20,
                reduceMotion = reduceMotion,
                referenceWidthDp = 360f,
                linkMaxDistDp = 40f,
                intensity = 0.72f,
                modifier = Modifier.matchParentSize()
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                GlassSmallIconButton(
                    icon = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = "返回",
                    sizeDp = 36.dp,
                    cornerRadius = 12.dp,
                    onClick = onBack
                )
                Text(
                    text = "选择分应用代理 (${selectedPackages.size})",
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    color = ProtoTextPrimary
                )
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            GlassTextField(
                denseParticles = true,
                value = query,
                onValueChange = { query = it },
                placeholder = "搜索应用名称或包名...",
                leadingIcon = Icons.Rounded.Search,
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
            GlassSelectableChip(
                denseParticles = true,
                label = "系统应用",
                selected = showSystemApps,
                onClick = { showSystemApps = !showSystemApps }
            )
        }

        if (isLoading) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 24.dp),
                contentAlignment = Alignment.Center
            ) {
                GlassLoadingIndicator(label = "正在读取已安装应用列表...")
            }
        } else if (filtered.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 24.dp),
                contentAlignment = Alignment.Center
            ) {
                GlassEmptyStateCard(
                    title = "未找到匹配应用",
                    subtitle = "可修改搜索词或切换上方「系统应用」显示开关。"
                )
            }
        } else {
            LazyColumn(
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                itemsIndexed(filtered, key = { _, app -> app.packageName }) { idx, app ->
                    val checked = app.packageName in selectedPackages
                    LiquidGlassCard(
                        nodeTubeStyle = true,
                        modifier = Modifier.fillMaxWidth(),
                        cornerRadius = 16.dp,
                        isActive = checked,
                        accentBorder = if (checked) Color(0xCC9F5EFF) else null,
                        seedOffsetSec = (idx % 12) * 0.4f,
                        onClick = { onTogglePackage(app.packageName) }
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 10.dp, horizontal = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            GlassCheckbox(
                                checked = checked,
                                onCheckedChange = { onTogglePackage(app.packageName) }
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(app.label, fontWeight = FontWeight.Medium, color = ProtoTextPrimary)
                                Text(
                                    app.packageName,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = ProtoTextMuted
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun formatGeoDbUpdatedAt(updatedAtMs: Long): String {
    if (updatedAtMs <= 0L) return "未更新"
    return SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(updatedAtMs))
}
