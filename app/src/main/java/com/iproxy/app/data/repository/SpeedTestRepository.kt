package com.iproxy.app.data.repository

import android.content.Context
import com.iproxy.app.core.util.CoreLogBuffer
import com.iproxy.app.core.util.CoreNodeEligibility
import com.iproxy.app.core.util.HttpSecurity.hardenHttpsRedirects
import com.iproxy.app.core.xray.XrayConfigGenerator
import com.iproxy.app.data.local.AppStorage
import com.iproxy.app.data.model.AppSettings
import com.iproxy.app.data.model.ProtocolType
import com.iproxy.app.data.model.ServerNode
import com.iproxy.app.data.model.VpnStatus
import com.iproxy.app.service.IQuickTileService
import com.iproxy.app.service.IVpnService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import libv2ray.CoreCallbackHandler
import libv2ray.CoreController
import libv2ray.Libv2ray
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * 节点真连接延迟与 HTTPS 下载带宽测速仓储。
 *
 * 优化点：
 * - 延迟测速与带宽测速共用协调互斥锁 `speedTestMutex`，避免同进程双任务争抢 Libv2ray / 带宽配额；
 * - 预先构建 `nodeMap` 消除 O(N^2) 查找；
 * - 对大规模节点列表节流批次刷写 MMKV（`finally` 保证取消/收尾零丢失），同时小批量实时落盘。
 */
internal class SpeedTestRepository(
    private val context: Context,
    private val storage: AppStorage,
    private val nodeWriteLock: Any
) {

    private val speedTestMutex = Mutex()

    suspend fun measureNodesDelay(
        nodeIds: List<String>? = null,
        onProgress: (LatencyTestProgress) -> Unit = {}
    ) = measureNodesDelayWithEnv(
        nodeIds = nodeIds,
        onProgress = onProgress
    )

    suspend fun measureNodesDelayWithEnv(
        nodeIds: List<String>? = null,
        onProgress: (LatencyTestProgress) -> Unit = {},
        prepareCoreEnv: () -> Boolean = ::ensureLibv2rayEnv,
        probeAttempt: suspend (node: ServerNode, configJson: String, testUrl: String) -> Long = { _, cfg, url ->
            measureDelayFromConfig(cfg, url)
        }
    ) = speedTestMutex.withLock {
        withContext(Dispatchers.IO) {
            currentCoroutineContext().ensureActive()
            val settings = storage.readSettingsSnapshotSync()
            currentCoroutineContext().ensureActive()

            val allNodes = synchronized(nodeWriteLock) { storage.readNodesSync() }
            val targetIdSet = nodeIds?.toHashSet()
            val targets = allNodes.filter { node ->
                (targetIdSet == null || node.id in targetIdSet) &&
                    node.protocol != ProtocolType.POLICY_GROUP
            }
            val total = targets.size
            if (total == 0) return@withContext

            check(prepareCoreEnv()) { "初始化测速核心环境失败" }
            currentCoroutineContext().ensureActive()

            val probeUrl = settings.speedTestUrl.ifBlank { "https://www.gstatic.com/generate_204" }
            val completed = AtomicInteger(0)
            val flushEvery = if (total <= 16) 1 else (total / 12).coerceIn(2, 12)
            val resultLock = Any()
            val pendingPersist = linkedMapOf<String, Pair<Long, Long>>()

            fun flushPendingToStorageLocked() {
                if (pendingPersist.isEmpty()) return
                val snapshot = HashMap(pendingPersist)
                pendingPersist.clear()
                synchronized(nodeWriteLock) {
                    val current = storage.readNodesSync()
                    var changed = false
                    val updated = current.map { existing ->
                        val res = snapshot[existing.id]
                        if (res != null) {
                            changed = true
                            existing.copy(latencyMs = res.first, lastTestedAt = res.second)
                        } else {
                            existing
                        }
                    }
                    if (changed) {
                        storage.saveNodesSync(updated)
                    }
                }
            }

            try {
                val semaphore = Semaphore(MAX_CONCURRENT_DELAY_PROBES)
                coroutineScope {
                    targets.map { node ->
                        async {
                            currentCoroutineContext().ensureActive()
                            semaphore.withPermit {
                                currentCoroutineContext().ensureActive()
                                val finalLatency = try {
                                    val cfg = XrayConfigGenerator.generateSpeedTestConfig(
                                        node = node,
                                        settings = settings,
                                        allNodes = allNodes
                                    )
                                    currentCoroutineContext().ensureActive()
                                    // 热身探测与二次实测；取消信号按协程语义直接上抛，不写入 -1L
                                    val warmup = try {
                                        probeAttempt(node, cfg, probeUrl)
                                    } catch (ce: CancellationException) {
                                        throw ce
                                    } catch (_: Throwable) {
                                        -1L
                                    }
                                    currentCoroutineContext().ensureActive()
                                    if (warmup > 0L) {
                                        try {
                                            probeAttempt(node, cfg, probeUrl)
                                        } catch (ce: CancellationException) {
                                            throw ce
                                        } catch (_: Throwable) {
                                            -1L
                                        }
                                    } else {
                                        -1L
                                    }
                                } catch (ce: CancellationException) {
                                    throw ce
                                } catch (_: Throwable) {
                                    -1L
                                }

                                val callerContext = currentCoroutineContext()
                                callerContext.ensureActive()
                                val testedAt = System.currentTimeMillis()
                                val doneCount = completed.incrementAndGet()
                                synchronized(resultLock) {
                                    callerContext.ensureActive()
                                    pendingPersist[node.id] = finalLatency to testedAt
                                    if (doneCount == 1 || doneCount % flushEvery == 0 || doneCount == total) {
                                        flushPendingToStorageLocked()
                                    }
                                }
                                callerContext.ensureActive()
                                onProgress(
                                    LatencyTestProgress(
                                        completed = doneCount,
                                        total = total,
                                        latestNodeId = node.id,
                                        latestLatencyMs = finalLatency
                                    )
                                )
                            }
                        }
                    }.awaitAll()
                }
            } finally {
                synchronized(resultLock) {
                    flushPendingToStorageLocked()
                }
            }
        }
    }

    suspend fun measureAndPromoteNodes(targetNodeIds: List<String>? = null) = withContext(Dispatchers.IO) {
        measureNodesDelay(targetNodeIds)
        synchronized(nodeWriteLock) {
            val settings = storage.readSettingsSnapshotSync()
            val rawNodes = storage.readNodesSync()
            val sorted = rawNodes.sortedWith(
                compareBy<ServerNode> { !CoreNodeEligibility.supports(it, settings.proxyCore, rawNodes) }
                    .then(NodeRepository.NODE_LATENCY_COMPARATOR)
            )
            storage.saveNodesSync(sorted)
            if (sorted.isEmpty()) return@synchronized
            val selectedId = storage.getSelectedNodeIdSync()
            val selectedNode = sorted.firstOrNull { it.id == selectedId }
            val isDisconnected = IVpnService.runtimeState.value.status == VpnStatus.DISCONNECTED ||
                IVpnService.runtimeState.value.status == VpnStatus.ERROR
            if (isDisconnected && (selectedNode == null || (selectedNode.latencyMs != null && selectedNode.latencyMs <= 0L))) {
                val fastestReachable = sorted.firstOrNull {
                    CoreNodeEligibility.supports(it, settings.proxyCore, rawNodes) &&
                        it.latencyMs != null && it.latencyMs > 0L
                }
                if (fastestReachable != null && fastestReachable.id != selectedId) {
                    storage.setSelectedNodeIdSync(fastestReachable.id)
                    runCatching { IQuickTileService.requestTileSync(context.applicationContext) }
                }
            }
        }
    }

    suspend fun measureNodeBandwidth(
        nodeId: String,
        testUrl: String = DEFAULT_BANDWIDTH_TEST_URL,
        maxDurationMs: Long = DEFAULT_BANDWIDTH_TEST_MAX_DURATION_MS,
        onSpeedUpdate: (Double) -> Unit = {}
    ): Result<Double> = measureNodeBandwidthInternal(
        nodeId = nodeId,
        testUrl = testUrl,
        maxDurationMs = maxDurationMs,
        onSpeedUpdate = onSpeedUpdate
    )

    suspend fun measureNodeBandwidthInternal(
        nodeId: String,
        testUrl: String = DEFAULT_BANDWIDTH_TEST_URL,
        maxDurationMs: Long = DEFAULT_BANDWIDTH_TEST_MAX_DURATION_MS,
        onSpeedUpdate: (Double) -> Unit = {},
        prepareCoreEnv: () -> Boolean = ::ensureLibv2rayEnv,
        allocateLoopbackPort: () -> Int = ::allocateEphemeralLoopbackPort,
        probeSocksReady: (port: Int) -> Boolean = ::defaultProbeSocksReady,
        startStandaloneCore: (configJson: String) -> AppRepository.StandaloneCoreHandle = ::launchStandaloneLibv2rayCore,
        clientConfigurator: (OkHttpClient.Builder) -> Unit = {}
    ): Result<Double> = speedTestMutex.withLock {
        withContext(Dispatchers.IO) {
            try {
                val cleanUrl = testUrl.trim()
                require(cleanUrl.startsWith("https://", ignoreCase = true)) {
                    "带宽测速仅支持 HTTPS 下载地址"
                }
                require(maxDurationMs > 0L) {
                    "测速时长必须大于 0 毫秒"
                }

                val allNodes = storage.readNodesSync()
                val node = allNodes.firstOrNull { it.id == nodeId }
                    ?: error("目标节点不存在")
                val settings = storage.readSettingsSnapshotSync()

                if (!prepareCoreEnv()) {
                    error("测速内核初始化失败，请稍后重试")
                }

                val socksPort = allocateLoopbackPort()
                val configJson = XrayConfigGenerator.generateStandaloneSocksConfig(
                    node = node,
                    settings = settings,
                    allNodes = allNodes,
                    socksPort = socksPort
                )

                var handle: AppRepository.StandaloneCoreHandle? = null
                try {
                    val startedHandle = startStandaloneCore(configJson)
                    handle = startedHandle
                    if (!waitForStandaloneSocksReady(
                            socksPort = socksPort,
                            isStopped = { startedHandle.isStopped },
                            probeSocksReady = probeSocksReady
                        )
                    ) {
                        error("本地测速 SOCKS 入站未就绪")
                    }

                    val urlsToTry = if (cleanUrl == DEFAULT_BANDWIDTH_TEST_URL) {
                        listOf(cleanUrl) + FALLBACK_BANDWIDTH_TEST_URLS
                    } else {
                        listOf(cleanUrl)
                    }

                    val clientBuilder = OkHttpClient.Builder()
                        .proxy(Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", socksPort)))
                        .connectTimeout(6, TimeUnit.SECONDS)
                        .readTimeout(8, TimeUnit.SECONDS)
                        .hardenHttpsRedirects()
                    clientConfigurator(clientBuilder)
                    val client = clientBuilder.build()

                    var measuredMbps: Double? = null
                    var lastFailure: Throwable? = null

                    for (candidateUrl in urlsToTry) {
                        currentCoroutineContext().ensureActive()
                        val req = Request.Builder()
                            .url(candidateUrl)
                            .header("User-Agent", "I-Android/BandwidthProbe")
                            .build()
                        val call = client.newCall(req)
                        try {
                            measuredMbps = coroutineScope {
                                val callFinished = AtomicBoolean(false)
                                // UNDISPATCHED + Dispatchers.Unconfined：协程一进入取消状态立即触发 call.cancel() 中断阻塞读取
                                val cancelWatcher = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
                                    try {
                                        awaitCancellation()
                                    } finally {
                                        if (!callFinished.get()) {
                                            call.cancel()
                                        }
                                    }
                                }
                                try {
                                    call.execute().use { resp ->
                                        if (!resp.isSuccessful) {
                                            throw IOException("测速源返回 HTTP ${resp.code}")
                                        }
                                        val stream = resp.body.byteStream()
                                        val buf = ByteArray(16 * 1024)
                                        val startNs = System.nanoTime()
                                        val deadlineNs = startNs + maxDurationMs * 1_000_000L
                                        var totalBytes = 0L
                                        var lastNotifyNs = startNs

                                        while (System.nanoTime() < deadlineNs) {
                                            currentCoroutineContext().ensureActive()
                                            val read = stream.read(buf)
                                            if (read < 0) break
                                            if (read == 0) continue
                                            totalBytes += read
                                            val nowNs = System.nanoTime()
                                            if (nowNs - lastNotifyNs >= 250_000_000L && totalBytes > 0L) {
                                                lastNotifyNs = nowNs
                                                val liveMbps = computeBandwidthMbps(totalBytes, nowNs - startNs)
                                                if (liveMbps.isFinite() && liveMbps > 0.0) {
                                                    onSpeedUpdate(liveMbps)
                                                }
                                            }
                                        }
                                        if (totalBytes <= 0L) {
                                            throw IOException("测速响应体为空 (0 bytes)")
                                        }
                                        val totalElapsedNs = System.nanoTime() - startNs
                                        computeBandwidthMbps(totalBytes, totalElapsedNs)
                                    }
                                } finally {
                                    callFinished.set(true)
                                    cancelWatcher.cancel()
                                }
                            }
                            if (measuredMbps > 0.0 && measuredMbps.isFinite()) {
                                onSpeedUpdate(measuredMbps)
                                break
                            }
                        } catch (ce: CancellationException) {
                            call.cancel()
                            throw ce
                        } catch (t: Throwable) {
                            currentCoroutineContext().ensureActive()
                            lastFailure = t
                        }
                    }

                    val finalMbps = measuredMbps
                        ?.takeIf { it.isFinite() && it > 0.0 }
                        ?: throw (lastFailure ?: IOException("带宽测速失败"))

                    val testedAt = System.currentTimeMillis()
                    synchronized(nodeWriteLock) {
                        val current = storage.readNodesSync()
                        val updated = current.map { existing ->
                            if (existing.id == nodeId) {
                                existing.copy(bandwidthMbps = finalMbps, bandwidthTestedAt = testedAt)
                            } else {
                                existing
                            }
                        }
                        storage.saveNodesSync(updated)
                    }
                    Result.success(finalMbps)
                } finally {
                    runCatching { handle?.stop() }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Result.failure(t)
            }
        }
    }

    internal fun ensureLibv2rayEnv(): Boolean = runCatching {
        val assetDir = IVpnService.ensureXrayAssetsDirectory(context)
        Libv2ray.initCoreEnv(assetDir.absolutePath, "")
        true
    }.getOrDefault(false)

    internal fun measureDelayFromConfig(configJson: String, speedTestUrl: String): Long =
        Libv2ray.measureOutboundDelay(configJson, speedTestUrl)

    internal fun allocateEphemeralLoopbackPort(): Int =
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }

    internal fun defaultProbeSocksReady(port: Int): Boolean =
        probeSocksNoAuth("127.0.0.1", port, 200)

    internal fun launchStandaloneLibv2rayCore(configJson: String): AppRepository.StandaloneCoreHandle {
        val controller: CoreController = Libv2ray.newCoreController(object : CoreCallbackHandler {
            override fun startup(): Long = 0L
            override fun shutdown(): Long = 0L
            override fun onEmitStatus(l: Long, s: String?): Long = 0L
        })
        controller.startLoop(configJson, 0)
        return object : AppRepository.StandaloneCoreHandle {
            override val isStopped: Boolean get() = !controller.isRunning
            override fun stop() {
                runCatching {
                    if (controller.isRunning) controller.stopLoop()
                }
            }
        }
    }

    private suspend fun waitForStandaloneSocksReady(
        socksPort: Int,
        isStopped: () -> Boolean,
        probeSocksReady: (Int) -> Boolean,
        timeoutMs: Long = 3_000L
    ): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            currentCoroutineContext().ensureActive()
            if (isStopped()) return false
            if (probeSocksReady(socksPort)) return true
            delay(40L)
        }
        return false
    }

    private fun probeSocksNoAuth(host: String, port: Int, timeoutMs: Int = 200): Boolean {
        return try {
            Socket().use { socket ->
                socket.soTimeout = timeoutMs.coerceAtLeast(100)
                socket.connect(InetSocketAddress(host, port), timeoutMs)
                val out = socket.getOutputStream()
                out.write(byteArrayOf(0x05, 0x01, 0x00))
                out.flush()
                val inp = socket.getInputStream()
                val reply = ByteArray(2)
                var readTotal = 0
                while (readTotal < 2) {
                    val n = inp.read(reply, readTotal, 2 - readTotal)
                    if (n <= 0) break
                    readTotal += n
                }
                readTotal == 2 && reply[0] == 0x05.toByte() && reply[1] == 0x00.toByte()
            }
        } catch (_: Exception) {
            false
        }
    }

    companion object {
        private const val MAX_CONCURRENT_DELAY_PROBES = 6
        const val DEFAULT_BANDWIDTH_TEST_URL = "https://speed.cloudflare.com/__down?bytes=25000000"
        const val DEFAULT_BANDWIDTH_TEST_MAX_DURATION_MS = 6_000L
        private val FALLBACK_BANDWIDTH_TEST_URLS = listOf(
            "https://speed.hetzner.de/10MB.bin",
            "https://proof.ovh.net/files/10Mb.dat"
        )

        fun computeBandwidthMbps(bytes: Long, elapsedNs: Long): Double {
            if (bytes <= 0L) return 0.0
            val elapsedSec = elapsedNs.coerceAtLeast(1_000_000L) / 1_000_000_000.0
            return (bytes * 8.0) / elapsedSec / 1_000_000.0
        }
    }
}
