package com.iproxy.app.data.repository

import android.content.Context
import com.google.gson.JsonObject
import com.iproxy.app.core.util.DnsLeakCheck
import com.iproxy.app.data.local.AppStorage
import com.iproxy.app.data.model.AppSettings
import com.iproxy.app.data.model.ServerNode
import com.iproxy.app.data.model.Subscription
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * 应用统一数据仓库外观类（Facade）：
 * 对外保持完整公共与测试 API 不变，内部按职责委托给
 * [NodeRepository]、[SubscriptionRepository]、[SpeedTestRepository]、
 * [IpPurityChecker]、[LeakCheckRepository] 与 [GeoAssetUpdater]。
 */
class AppRepository(
    private val context: Context,
    val storage: AppStorage = AppStorage(context)
) {

    private val nodeWriteLock = Any()
    private val subWriteLock = Any()

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .build()

    private val directLeakClient = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .build()

    private val subscriptionRepository = SubscriptionRepository(
        context = context,
        storage = storage,
        httpClient = httpClient,
        nodeWriteLock = nodeWriteLock,
        subWriteLock = subWriteLock
    )

    private val nodeRepository = NodeRepository(
        context = context,
        storage = storage,
        nodeWriteLock = nodeWriteLock,
        onAddAndRefreshSubscription = { subscriptionRepository.addAndRefreshSubscription(it) }
    )

    private val speedTestRepository = SpeedTestRepository(
        context = context,
        storage = storage,
        nodeWriteLock = nodeWriteLock
    )

    private val purityChecker = IpPurityChecker(directHttpClient = directLeakClient)

    private val leakCheckRepository = LeakCheckRepository(
        context = context,
        storage = storage,
        purityChecker = purityChecker
    )

    private val geoAssetUpdater = GeoAssetUpdater(
        context = context,
        storage = storage,
        httpClient = httpClient
    )

    val nodesFlow: StateFlow<List<ServerNode>> = storage.nodesFlow
    val subscriptionsFlow: StateFlow<List<Subscription>> = storage.subscriptionsFlow
    val selectedNodeIdFlow: StateFlow<String?> = storage.selectedNodeIdFlow
    val settingsFlow: Flow<AppSettings> = storage.settingsFlow

    fun selectNode(nodeId: String) = nodeRepository.selectNode(nodeId)

    suspend fun setAiDedicatedNode(nodeId: String) = nodeRepository.setAiDedicatedNode(nodeId)

    fun upsertNode(node: ServerNode) = nodeRepository.upsertNode(node)

    fun deleteNode(nodeId: String) = nodeRepository.deleteNode(nodeId)

    fun clearUnreachableNodes() = nodeRepository.clearUnreachableNodes()

    fun sortNodesByLatency() = nodeRepository.sortNodesByLatency()

    suspend fun importFromText(rawText: String): Result<ImportOutcome> =
        nodeRepository.importFromText(rawText)

    suspend fun addAndRefreshSubscription(sub: Subscription): Result<Int> =
        subscriptionRepository.addAndRefreshSubscription(sub)

    suspend fun updateSubscription(
        subId: String,
        name: String,
        url: String,
        autoUpdateEnabled: Boolean,
        refreshIfUrlChanged: Boolean = true
    ): Result<Int?> = subscriptionRepository.updateSubscription(
        subId = subId,
        name = name,
        url = url,
        autoUpdateEnabled = autoUpdateEnabled,
        refreshIfUrlChanged = refreshIfUrlChanged
    )

    fun deleteSubscription(subId: String, removeNodes: Boolean = true) =
        subscriptionRepository.deleteSubscription(subId, removeNodes)

    fun clearAllIfAnySubscriptionExhaustedOrExpired(): Boolean =
        subscriptionRepository.clearAllIfAnySubscriptionExhaustedOrExpired()

    suspend fun refreshSubscription(subId: String): Result<Int> =
        subscriptionRepository.refreshSubscription(subId)

    suspend fun refreshAllSubscriptions(): Int =
        subscriptionRepository.refreshAllSubscriptions()

    suspend fun measureNodesDelay(
        nodeIds: List<String>? = null,
        onProgress: (LatencyTestProgress) -> Unit = {}
    ) = speedTestRepository.measureNodesDelay(nodeIds, onProgress)

    internal suspend fun measureNodesDelayWithEnv(
        nodeIds: List<String>? = null,
        onProgress: (LatencyTestProgress) -> Unit = {},
        prepareCoreEnv: () -> Boolean = { speedTestRepository.ensureLibv2rayEnv() },
        probeAttempt: suspend (node: ServerNode, configJson: String, testUrl: String) -> Long = { _, cfg, url ->
            speedTestRepository.measureDelayFromConfig(cfg, url)
        }
    ) = speedTestRepository.measureNodesDelayWithEnv(
        nodeIds = nodeIds,
        onProgress = onProgress,
        prepareCoreEnv = prepareCoreEnv,
        probeAttempt = probeAttempt
    )

    internal interface StandaloneCoreHandle {
        val isStopped: Boolean
        fun stop()
    }

    suspend fun measureNodeBandwidth(
        nodeId: String,
        testUrl: String = DEFAULT_BANDWIDTH_TEST_URL,
        maxDurationMs: Long = SpeedTestRepository.DEFAULT_BANDWIDTH_TEST_MAX_DURATION_MS,
        onSpeedUpdate: (Double) -> Unit = {}
    ): Result<Double> = speedTestRepository.measureNodeBandwidth(
        nodeId = nodeId,
        testUrl = testUrl,
        maxDurationMs = maxDurationMs,
        onSpeedUpdate = onSpeedUpdate
    )

    internal suspend fun measureNodeBandwidthInternal(
        nodeId: String,
        testUrl: String = DEFAULT_BANDWIDTH_TEST_URL,
        maxDurationMs: Long = SpeedTestRepository.DEFAULT_BANDWIDTH_TEST_MAX_DURATION_MS,
        onSpeedUpdate: (Double) -> Unit = {},
        prepareCoreEnv: () -> Boolean = { speedTestRepository.ensureLibv2rayEnv() },
        allocateLoopbackPort: () -> Int = { speedTestRepository.allocateEphemeralLoopbackPort() },
        probeSocksReady: (port: Int) -> Boolean = { port -> speedTestRepository.defaultProbeSocksReady(port) },
        startStandaloneCore: (configJson: String) -> StandaloneCoreHandle = { cfg ->
            speedTestRepository.launchStandaloneLibv2rayCore(cfg)
        },
        clientConfigurator: (OkHttpClient.Builder) -> Unit = {}
    ): Result<Double> = speedTestRepository.measureNodeBandwidthInternal(
        nodeId = nodeId,
        testUrl = testUrl,
        maxDurationMs = maxDurationMs,
        onSpeedUpdate = onSpeedUpdate,
        prepareCoreEnv = prepareCoreEnv,
        allocateLoopbackPort = allocateLoopbackPort,
        probeSocksReady = probeSocksReady,
        startStandaloneCore = startStandaloneCore,
        clientConfigurator = clientConfigurator
    )

    suspend fun measureAndPromoteNodes(targetNodeIds: List<String>? = null) =
        speedTestRepository.measureAndPromoteNodes(targetNodeIds)

    suspend fun runLeakCheck(
        ipApiUrl: String = IpPurityChecker.DEFAULT_HTTPS_GEO_URL,
        directIpApiUrl: String = ipApiUrl,
        socksHost: String = "127.0.0.1",
        socksPort: Int? = null,
        dnsSocksPort: Int? = null,
        dnsResolverHost: String = DnsLeakCheck.CLOUDFLARE_DNS,
        dnsResolverPort: Int = DnsLeakCheck.DNS_PORT,
        aiSocksPort: Int? = null,
        aiIpApiUrl: String = ipApiUrl
    ): Result<LeakCheckResult> = leakCheckRepository.runLeakCheck(
        ipApiUrl = ipApiUrl,
        directIpApiUrl = directIpApiUrl,
        socksHost = socksHost,
        socksPort = socksPort,
        dnsSocksPort = dnsSocksPort,
        dnsResolverHost = dnsResolverHost,
        dnsResolverPort = dnsResolverPort,
        aiSocksPort = aiSocksPort,
        aiIpApiUrl = aiIpApiUrl
    )

    suspend fun updateGeoDatabases(): Result<GeoDbUpdateInfo> =
        geoAssetUpdater.updateGeoDatabases()

    internal suspend fun updateGeoDatabasesFromSources(
        baseDownloadUrls: List<String>,
        apiLatestUrl: String = "https://api.github.com/repos/Loyalsoldier/v2ray-rules-dat/releases/latest",
        files: List<GeoDbFile> = listOf(
            GeoDbFile("geoip.dat", 1_000_000L),
            GeoDbFile("geosite.dat", 2_000_000L)
        ),
        targetDirOverride: File? = null
    ): Result<GeoDbUpdateInfo> = geoAssetUpdater.updateGeoDatabasesFromSources(
        baseDownloadUrls = baseDownloadUrls,
        apiLatestUrl = apiLatestUrl,
        files = files,
        targetDirOverride = targetDirOverride
    )

    suspend fun loadInstalledApps(): List<InstalledAppInfo> =
        nodeRepository.loadInstalledApps()

    fun exportNodeShareLink(node: ServerNode): String =
        nodeRepository.exportNodeShareLink(node)

    companion object {
        const val DEFAULT_BANDWIDTH_TEST_URL = SpeedTestRepository.DEFAULT_BANDWIDTH_TEST_URL

        internal fun computeBandwidthMbps(bytes: Long, elapsedNs: Long): Double =
            SpeedTestRepository.computeBandwidthMbps(bytes, elapsedNs)

        internal fun parseSha256Sum(content: String, expectedFileName: String): String? =
            GeoAssetUpdater.parseSha256Sum(content, expectedFileName)

        internal fun parseIpApiGeoInfo(obj: JsonObject): ExitGeoInfo =
            IpPurityChecker.parseIpApiGeoInfo(obj)

        internal fun parseIpLocateGeoInfo(body: String): ExitGeoInfo? =
            IpPurityChecker.parseIpLocateGeoInfo(body)

        internal fun parseIpWhoIsGeoInfo(body: String): ExitGeoInfo? =
            IpPurityChecker.parseIpWhoIsGeoInfo(body)

        internal fun parseIpSbGeoInfo(body: String): ExitGeoInfo? =
            IpPurityChecker.parseIpSbGeoInfo(body)

        internal fun parsePlainIpGeoInfo(body: String): ExitGeoInfo? =
            IpPurityChecker.parsePlainIpGeoInfo(body)

        internal val NODE_LATENCY_COMPARATOR: Comparator<ServerNode>
            get() = NodeRepository.NODE_LATENCY_COMPARATOR

        internal fun sortByPureLatency(nodes: List<ServerNode>): List<ServerNode> =
            NodeRepository.sortByPureLatency(nodes)

        internal fun nodeConnectionSignature(node: ServerNode): String =
            NodeRepository.nodeConnectionSignature(node)

        internal fun deduplicateNodes(nodes: List<ServerNode>): List<ServerNode> =
            NodeRepository.deduplicateNodes(nodes)

        internal fun mergeSubscriptionNodesLosslessly(
            existingNodes: List<ServerNode>,
            freshNodes: List<ServerNode>,
            subscriptionId: String
        ): SubscriptionMergeOutcome =
            NodeRepository.mergeSubscriptionNodesLosslessly(existingNodes, freshNodes, subscriptionId)

        internal fun isActiveNodeAffectedBySub(
            activeNodeId: String,
            subscriptionId: String,
            oldNodes: List<ServerNode>,
            newNodes: List<ServerNode>,
            changedIds: Set<String>
        ): Boolean =
            NodeRepository.isActiveNodeAffectedBySub(activeNodeId, subscriptionId, oldNodes, newNodes, changedIds)
    }
}
