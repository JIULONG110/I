package com.iproxy.app.data.repository

import android.content.Context
import com.google.gson.Gson
import com.google.gson.JsonParser
import com.google.gson.reflect.TypeToken
import com.iproxy.app.core.parser.ShareLinkParser
import com.iproxy.app.core.util.CoreLogBuffer
import com.iproxy.app.core.xray.XrayConfigGenerator
import com.iproxy.app.data.local.AppStorage
import com.iproxy.app.data.model.AppSettings
import com.iproxy.app.data.model.PolicyStrategy
import com.iproxy.app.data.model.ProtocolType
import com.iproxy.app.data.model.SecurityMode
import com.iproxy.app.data.model.ServerNode
import com.iproxy.app.data.model.Subscription
import com.iproxy.app.data.model.TransportNetwork
import com.sun.net.httpserver.HttpServer
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Interceptor
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.IOException
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class AppRepositoryFeaturesTest {

    @Test
    fun `custom JSON node from subscription requests a notice`() = runBlocking {
        val payload = """{"remarks":"Custom","outbounds":[{"protocol":"freedom","tag":"direct"}]}"""
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/custom") { exchange ->
                val bytes = payload.toByteArray()
                exchange.sendResponseHeaders(200, bytes.size.toLong())
                exchange.responseBody.use { it.write(bytes) }
            }
            start()
        }
        try {
            val sub = Subscription(id = "custom-sub", name = "Custom",
                url = "http://127.0.0.1:${server.address.port}/custom")
            val harness = FakeStorageHarness(initialSubs = listOf(sub))
            val repo = AppRepository(mockk<Context>(relaxed = true), harness.storage)

            assertEquals(1, repo.refreshSubscription(sub.id).getOrThrow())
            assertEquals(ProtocolType.CUSTOM_JSON, harness.readNodes().single().protocol)
            verify(exactly = 1) { harness.storage.markCustomSubscriptionNoticePending() }
        } finally {
            server.stop(0)
        }
    }

    @BeforeEach
    fun setUp() {
        CoreLogBuffer.clear()
    }

    @AfterEach
    fun tearDown() {
        CoreLogBuffer.clear()
    }

    @Test
    fun `updateSubscription validates URL, rejects duplicates, preserves stats on metadata edit, and refreshes when URL changes`() = runBlocking {
        val vlessPayload = "vless://11111111-2222-3333-4444-555555555555@203.0.113.10:443?encryption=none&type=tcp#SubNodeA\n" +
            "vless://22222222-2222-3333-4444-555555555555@203.0.113.11:443?encryption=none&type=tcp#SubNodeB"
        val hits = AtomicInteger(0)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/sub-new") { ex ->
                hits.incrementAndGet()
                val bytes = vlessPayload.toByteArray()
                ex.responseHeaders.set(
                    "Subscription-Userinfo",
                    "upload=100; download=200; total=10000; expire=1900000000"
                )
                ex.sendResponseHeaders(200, bytes.size.toLong())
                ex.responseBody.use { it.write(bytes) }
            }
            executor = Executors.newCachedThreadPool { r -> Thread(r).apply { isDaemon = true } }
            start()
        }

        try {
            val newSubUrl = "http://127.0.0.1:${server.address.port}/sub-new"
            val initialSubA = Subscription(
                id = "sub-a",
                name = "订阅 A",
                url = "https://a.example.com/sub",
                autoUpdateEnabled = true,
                nodeCount = 1,
                uploadBytes = 123L,
                downloadBytes = 456L,
                totalBytes = 9999L,
                expireTimestampSec = 1800000000L,
                lastError = "旧网络错误"
            )
            val initialSubB = Subscription(
                id = "sub-b",
                name = "订阅 B",
                url = "https://b.example.com/sub"
            )
            val existingNode = ServerNode(
                id = "node-a-1",
                name = "Existing A",
                protocol = ProtocolType.VLESS,
                server = "198.51.100.1",
                port = 443,
                subscriptionId = "sub-a"
            )
            val harness = FakeStorageHarness(
                initialNodes = listOf(existingNode),
                initialSubs = listOf(initialSubA, initialSubB)
            )
            val repo = AppRepository(mockk<Context>(relaxed = true), harness.storage)

            // 1. 空白 / 非 http(s) URL / 不存在 ID / 跨订阅重复 URL 均被拒绝
            assertTrue(repo.updateSubscription("sub-a", "A", "   ", true).isFailure)
            assertTrue(repo.updateSubscription("sub-a", "A", "ftp://a.example.com/sub", true).isFailure)
            assertTrue(repo.updateSubscription("sub-a", "A", "https://", true).isFailure)
            assertTrue(repo.updateSubscription("missing-sub", "X", "https://x.example.com/sub", true).isFailure)
            assertTrue(
                repo.updateSubscription("sub-a", "A", "  https://b.example.com/sub  ", true).isFailure,
                "其他订阅已占用的 URL 必须被拒绝"
            )
            assertEquals(initialSubA, harness.readSubs().first { it.id == "sub-a" })

            // 2. 仅修改名称与自动更新开关（URL 仅带空白符不算变化）：不拉取网络，保留流量统计、nodeCount 与现有节点
            val metaOnly = repo.updateSubscription(
                subId = "sub-a",
                name = "  订阅 A（已改名） ",
                url = "  https://a.example.com/sub  ",
                autoUpdateEnabled = false,
                refreshIfUrlChanged = true
            )
            assertTrue(metaOnly.isSuccess)
            assertNull(metaOnly.getOrNull())
            assertEquals(0, hits.get())
            val afterMetaOnly = harness.readSubs().first { it.id == "sub-a" }
            assertEquals("订阅 A（已改名）", afterMetaOnly.name)
            assertEquals("https://a.example.com/sub", afterMetaOnly.url)
            assertFalse(afterMetaOnly.autoUpdateEnabled)
            assertEquals(123L, afterMetaOnly.uploadBytes)
            assertEquals(456L, afterMetaOnly.downloadBytes)
            assertEquals(9999L, afterMetaOnly.totalBytes)
            assertEquals(1800000000L, afterMetaOnly.expireTimestampSec)
            assertEquals(1, afterMetaOnly.nodeCount)
            assertEquals(listOf("node-a-1"), harness.readNodes().map { it.id })

            // 3. 修改 URL 但 refreshIfUrlChanged = false：保存新 URL 与名称，清掉旧错误，返回 null 且不拉取
            val skipRefresh = repo.updateSubscription(
                subId = "sub-a",
                name = "订阅 A2",
                url = "https://a2.example.com/sub",
                autoUpdateEnabled = true,
                refreshIfUrlChanged = false
            )
            assertTrue(skipRefresh.isSuccess)
            assertNull(skipRefresh.getOrNull())
            assertEquals(0, hits.get())
            val afterSkip = harness.readSubs().first { it.id == "sub-a" }
            assertEquals("https://a2.example.com/sub", afterSkip.url)
            assertNull(afterSkip.lastError)
            assertEquals(1, afterSkip.nodeCount)

            // 4. 修改 URL 且 refreshIfUrlChanged = true：原地更新后触发 refreshSubscription 并返回新节点数
            val refreshed = repo.updateSubscription(
                subId = "sub-a",
                name = "新机场订阅",
                url = "  $newSubUrl  ",
                autoUpdateEnabled = true,
                refreshIfUrlChanged = true
            )
            assertTrue(refreshed.isSuccess, "刷新失败: ${refreshed.exceptionOrNull()}")
            assertEquals(2, refreshed.getOrNull())
            assertEquals(1, hits.get())
            val afterRefresh = harness.readSubs().first { it.id == "sub-a" }
            assertEquals("sub-a", afterRefresh.id)
            assertEquals("新机场订阅", afterRefresh.name)
            assertEquals(newSubUrl, afterRefresh.url)
            assertEquals(2, afterRefresh.nodeCount)
            assertEquals(100L, afterRefresh.uploadBytes)
            assertEquals(200L, afterRefresh.downloadBytes)
            assertEquals(2, harness.readNodes().count { it.subscriptionId == "sub-a" })
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `measureNodesDelay streams per-node updates monotonically, skips second probe on failure, and preserves node order`() = runBlocking {
        val n1 = testNode("n1", "Slow Node")
        val n2 = testNode("n2", "Fast Node")
        val n3 = testNode("n3", "Dead Node")
        val harness = FakeStorageHarness(initialNodes = listOf(n1, n2, n3))
        val repo = AppRepository(mockk<Context>(relaxed = true), harness.storage)

        val probeCounts = ConcurrentHashMap<String, AtomicInteger>()
        val progressEvents = mutableListOf<LatencyTestProgress>()
        val persistedSnapshotsOnProgress = mutableListOf<List<Pair<String, Long?>>>()
        val n2Persisted = CompletableDeferred<Unit>()
        val n3Persisted = CompletableDeferred<Unit>()

        repo.measureNodesDelayWithEnv(
            onProgress = { progress ->
                progressEvents.add(progress)
                persistedSnapshotsOnProgress.add(harness.readNodes().map { it.id to it.latencyMs })
                when (progress.latestNodeId) {
                    "n2" -> n2Persisted.complete(Unit)
                    "n3" -> n3Persisted.complete(Unit)
                }
            },
            prepareCoreEnv = { true },
            probeAttempt = { node, _, _ ->
                val count = probeCounts.computeIfAbsent(node.id) { AtomicInteger(0) }.incrementAndGet()
                when (node.id) {
                    "n2" -> 35L
                    "n3" -> {
                        n2Persisted.await()
                        -1L
                    }
                    else -> {
                        n3Persisted.await()
                        if (count == 1) 140L else 120L
                    }
                }
            }
        )

        // 严格单调进度 1 -> 2 -> 3
        assertEquals(listOf(1, 2, 3), progressEvents.map { it.completed })
        assertEquals(listOf(3, 3, 3), progressEvents.map { it.total })
        assertEquals("n2", progressEvents[0].latestNodeId)
        assertEquals(35L, progressEvents[0].latestLatencyMs)
        // 第 1 个完成时，n2 已立即落盘，其余节点尚未被覆写
        assertEquals(listOf("n1" to null, "n2" to 35L, "n3" to null), persistedSnapshotsOnProgress[0])

        // 不可达节点在热身阶段失败后不再发第二次探测；可达节点热身 + 实测共 2 次
        assertEquals(1, probeCounts["n3"]?.get())
        assertEquals(2, probeCounts["n2"]?.get())
        assertEquals(2, probeCounts["n1"]?.get())

        // 最终保持原有顺序，且均已写入测试时间戳
        val finalNodes = harness.readNodes()
        assertEquals(listOf("n1", "n2", "n3"), finalNodes.map { it.id })
        assertEquals(listOf(120L, 35L, -1L), finalNodes.map { it.latencyMs })
        assertTrue(finalNodes.all { it.lastTestedAt > 0L })

        // 验证 nodeIds 子集筛选只更新指定节点
        val subsetEvents = mutableListOf<LatencyTestProgress>()
        repo.measureNodesDelayWithEnv(
            nodeIds = listOf("n2"),
            onProgress = { subsetEvents.add(it) },
            prepareCoreEnv = { true },
            probeAttempt = { _, _, _ -> 18L }
        )
        assertEquals(1, subsetEvents.size)
        assertEquals(1, subsetEvents[0].completed)
        assertEquals(1, subsetEvents[0].total)
        assertEquals("n2", subsetEvents[0].latestNodeId)
        assertEquals(18L, subsetEvents[0].latestLatencyMs)
        assertEquals(listOf(120L, 18L, -1L), harness.readNodes().map { it.latencyMs })
    }

    @Test
    fun `measureNodesDelay reports core initialization failure instead of claiming completion`() = runBlocking {
        val harness = FakeStorageHarness(initialNodes = listOf(testNode("n1", "Node 1")))
        val repo = AppRepository(mockk<Context>(relaxed = true), harness.storage)
        val failure = runCatching {
            repo.measureNodesDelayWithEnv(prepareCoreEnv = { false })
        }.exceptionOrNull()
        assertTrue(failure is IllegalStateException)
        assertNull(harness.readNodes().single().latencyMs)
    }

    @Test
    fun `measureNodesDelay cooperatively cancels without converting cancellation to -1 and keeps completed nodes`() = runBlocking {
        val fast = testNode("fast", "Fast")
        val slow1 = testNode("slow1", "Slow 1")
        val slow2 = testNode("slow2", "Slow 2")
        val harness = FakeStorageHarness(initialNodes = listOf(fast, slow1, slow2))
        val repo = AppRepository(mockk<Context>(relaxed = true), harness.storage)

        val firstDone = CompletableDeferred<Unit>()
        val rethrownCancellation = AtomicBoolean(false)

        val job = launch {
            try {
                repo.measureNodesDelayWithEnv(
                    onProgress = { progress ->
                        if (progress.completed >= 1) {
                            firstDone.complete(Unit)
                        }
                    },
                    prepareCoreEnv = { true },
                    probeAttempt = { node, _, _ ->
                        if (node.id == "fast") {
                            42L
                        } else {
                            awaitCancellation()
                        }
                    }
                )
            } catch (ce: CancellationException) {
                rethrownCancellation.set(true)
                throw ce
            }
        }

        firstDone.await()
        job.cancel()
        job.join()

        assertTrue(job.isCancelled)
        assertTrue(rethrownCancellation.get(), "取消测速时必须重新抛出 CancellationException")

        val stored = harness.readNodes().associateBy { it.id }
        assertEquals(42L, stored["fast"]?.latencyMs, "已测完的节点延迟必须保留")
        assertTrue((stored["fast"]?.lastTestedAt ?: 0L) > 0L)
        assertNull(stored["slow1"]?.latencyMs, "被取消的节点不得写入 -1L")
        assertNull(stored["slow2"]?.latencyMs, "被取消的节点不得写入 -1L")
    }

    @Test
    fun `ServerNode sanitized clamps invalid bandwidth fields and preserves Gson, ShareLinkParser, and lossless merge compatibility`() {
        val valid = testNode("v1", "Valid").copy(bandwidthMbps = 123.45, bandwidthTestedAt = 5000L).sanitized()
        assertEquals(123.45, valid.bandwidthMbps)
        assertEquals(5000L, valid.bandwidthTestedAt)

        val zeroNeg = testNode("v2", "NegZero").copy(bandwidthMbps = -0.0, bandwidthTestedAt = 0L).sanitized()
        assertEquals(0.0, zeroNeg.bandwidthMbps)

        val nanNode = testNode("v3", "NaN").copy(bandwidthMbps = Double.NaN, bandwidthTestedAt = -100L).sanitized()
        assertNull(nanNode.bandwidthMbps)
        assertEquals(0L, nanNode.bandwidthTestedAt)

        val infNode = testNode("v4", "Inf").copy(bandwidthMbps = Double.POSITIVE_INFINITY).sanitized()
        assertNull(infNode.bandwidthMbps)

        val negInfNode = testNode("v5", "NegInf").copy(bandwidthMbps = Double.NEGATIVE_INFINITY).sanitized()
        assertNull(negInfNode.bandwidthMbps)

        val negativeSpeed = testNode("v6", "Neg").copy(bandwidthMbps = -12.3).sanitized()
        assertNull(negativeSpeed.bandwidthMbps)

        // 旧版 Gson JSON 缺少带宽字段时应平稳反序列化为 null / 0L
        val legacyJson = """[{"id":"legacy-1","name":"Old","protocol":"VLESS","server":"1.1.1.1","port":443}]"""
        val listType = object : TypeToken<List<ServerNode>>() {}.type
        val restored = Gson().fromJson<List<ServerNode>>(legacyJson, listType).map { it.sanitized() }.first()
        assertNull(restored.bandwidthMbps)
        assertEquals(0L, restored.bandwidthTestedAt)

        // ShareLinkParser 解析结果与去重逻辑兼容新字段
        val parsed = ShareLinkParser.parse("vless://11111111-2222-3333-4444-555555555555@203.0.113.5:443?encryption=none#Demo")
        assertNotNull(parsed)
        assertNull(parsed!!.bandwidthMbps)
        assertEquals(0L, parsed.bandwidthTestedAt)

        val withBandwidth = parsed.copy(id = "old-sub-id", subscriptionId = "sub-1", bandwidthMbps = 88.8, bandwidthTestedAt = 1234L)
        val freshSame = parsed.copy(id = "fresh-1", subscriptionId = "sub-1")
        val deduped = AppRepository.deduplicateNodes(listOf(withBandwidth, freshSame))
        assertEquals(1, deduped.size, "不同带宽测速结果不应破坏节点去重")

        val mergedSame = AppRepository.mergeSubscriptionNodesLosslessly(
            existingNodes = listOf(withBandwidth),
            freshNodes = listOf(freshSame),
            subscriptionId = "sub-1"
        )
        assertEquals(88.8, mergedSame.syncedSubNodes.first().bandwidthMbps)
        assertEquals(1234L, mergedSame.syncedSubNodes.first().bandwidthTestedAt)

        val migratedServer = freshSame.copy(server = "203.0.113.99")
        val mergedMigrated = AppRepository.mergeSubscriptionNodesLosslessly(
            existingNodes = listOf(withBandwidth),
            freshNodes = listOf(migratedServer),
            subscriptionId = "sub-1"
        )
        assertNull(mergedMigrated.syncedSubNodes.first().bandwidthMbps)
        assertEquals(0L, mergedMigrated.syncedSubNodes.first().bandwidthTestedAt)
    }

    @Test
    fun `generateStandaloneSocksConfig builds isolated 127_0_0_1 noauth SOCKS5 config without TUN`() {
        val node = ServerNode(
            id = "node-1",
            name = "Reality Node",
            protocol = ProtocolType.VLESS,
            server = "203.0.113.20",
            port = 443,
            passwordOrUuid = "uuid-123",
            security = SecurityMode.REALITY,
            sni = "www.apple.com",
            realityPublicKey = "pbk123"
        )
        val settings = AppSettings(
            allowLanShare = true,
            enableFakeDns = true,
            socksPort = 10808,
            httpPort = 10809
        )

        val cfg = XrayConfigGenerator.generateStandaloneSocksConfig(
            node = node,
            settings = settings,
            socksPort = 34567
        )
        val root = JsonParser.parseString(cfg).asJsonObject

        assertEquals("none", root.getAsJsonObject("log").get("loglevel").asString)
        assertFalse(root.has("fakedns"))
        assertFalse(root.has("stats"))
        assertFalse(root.has("dns"))
        assertFalse(cfg.contains("\"tun\""), "独立测速配置不得包含 TUN")

        val inbounds = root.getAsJsonArray("inbounds")
        assertEquals(1, inbounds.size())
        val inbound = inbounds[0].asJsonObject
        assertEquals("127.0.0.1", inbound.get("listen").asString, "即使开启局域网共享也必须隔离绑定 127.0.0.1")
        assertEquals(34567, inbound.get("port").asInt)
        assertEquals("socks", inbound.get("protocol").asString)
        assertEquals("noauth", inbound.getAsJsonObject("settings").get("auth").asString)

        val outTags = root.getAsJsonArray("outbounds").map { it.asJsonObject.get("tag").asString }
        assertTrue("proxy" in outTags)
        assertTrue("direct" in outTags)
        assertTrue("block" in outTags)
        assertFalse("dns-out" in outTags)

        val rules = root.getAsJsonObject("routing").getAsJsonArray("rules")
        assertTrue(rules.any { it.asJsonObject.get("outboundTag")?.asString == "proxy" })

        // 策略组节点应携带 observatory 与 proxy-balancer 路由
        val n2 = node.copy(id = "node-2", server = "203.0.113.21")
        val group = ServerNode(
            id = "grp-1",
            name = "Auto Group",
            protocol = ProtocolType.POLICY_GROUP,
            server = "group",
            port = 443,
            policyStrategy = PolicyStrategy.LEAST_PING,
            childNodeIds = listOf("node-1", "node-2")
        )
        val groupRoot = JsonParser.parseString(
            XrayConfigGenerator.generateStandaloneSocksConfig(
                node = group,
                settings = settings,
                allNodes = listOf(node, n2, group),
                socksPort = 34568
            )
        ).asJsonObject
        assertTrue(groupRoot.has("observatory"))
        val groupRules = groupRoot.getAsJsonObject("routing").getAsJsonArray("rules")
        assertTrue(groupRules.any { it.asJsonObject.get("balancerTag")?.asString == "proxy-balancer" })
    }

    @Test
    fun `measureNodeBandwidth validates HTTPS, handles fallback, saves Mbps, stops core in finally, and propagates cancellation`() = runBlocking {
        val node = testNode("bw-node", "Bandwidth Node")
        val harness = FakeStorageHarness(initialNodes = listOf(node))
        val repo = AppRepository(mockk<Context>(relaxed = true), harness.storage)

        // 1. 拒绝非 HTTPS URL、不存在的节点与非法时长
        assertTrue(repo.measureNodeBandwidth("bw-node", testUrl = "http://speed.cloudflare.com/__down?bytes=100").isFailure)
        assertTrue(repo.measureNodeBandwidth("bw-node", testUrl = "   ").isFailure)
        assertTrue(repo.measureNodeBandwidth("bw-node", maxDurationMs = 0L).isFailure)
        assertTrue(repo.measureNodeBandwidth("missing-node").isFailure)

        // 2. 通过真实 Socks5Stub 握手 + OkHttp 下载拦截器验证：主源 0 字节失败时自动回退备用 HTTPS 源，计算 Mbps 并落盘，finally 必停核心
        val socksStub = Socks5Stub()
        val coreStopped = AtomicBoolean(false)
        val capturedConfig = AtomicBoolean(false)
        val attempts = AtomicInteger(0)
        val speedUpdates = mutableListOf<Double>()

        try {
            val res = repo.measureNodeBandwidthInternal(
                nodeId = "bw-node",
                testUrl = AppRepository.DEFAULT_BANDWIDTH_TEST_URL,
                maxDurationMs = 5_000L,
                onSpeedUpdate = { speedUpdates.add(it) },
                prepareCoreEnv = { true },
                allocateLoopbackPort = { socksStub.port },
                startStandaloneCore = { cfgJson ->
                    val parsed = JsonParser.parseString(cfgJson).asJsonObject
                    val inbound = parsed.getAsJsonArray("inbounds")[0].asJsonObject
                    capturedConfig.set(
                        inbound.get("listen").asString == "127.0.0.1" &&
                            inbound.get("port").asInt == socksStub.port
                    )
                    object : AppRepository.StandaloneCoreHandle {
                        override val isStopped: Boolean get() = coreStopped.get()
                        override fun stop() {
                            coreStopped.set(true)
                        }
                    }
                },
                clientConfigurator = { builder ->
                    builder.addInterceptor(Interceptor { chain ->
                        val req = chain.request()
                        assertTrue(req.isHttps, "测速请求必须为 HTTPS")
                        if (attempts.incrementAndGet() == 1) {
                            Response.Builder()
                                .request(req)
                                .protocol(Protocol.HTTP_1_1)
                                .code(502)
                                .message("Bad Gateway")
                                .body(ByteArray(0).toResponseBody())
                                .build()
                        } else {
                            Response.Builder()
                                .request(req)
                                .protocol(Protocol.HTTP_1_1)
                                .code(200)
                                .message("OK")
                                .body(ByteArray(256 * 1024) { 0x5A }.toResponseBody())
                                .build()
                        }
                    })
                }
            )

            assertTrue(res.isSuccess, "回退测速应成功: ${res.exceptionOrNull()}")
            val mbps = res.getOrThrow()
            assertTrue(mbps.isFinite() && mbps > 0.0)
            assertEquals(2, attempts.get(), "主源 0 字节失败后应尝试一次备用 HTTPS 源")
            assertTrue(capturedConfig.get())
            assertTrue(coreStopped.get(), "测速结束必须在 finally 中调用 stop()")
            assertTrue(speedUpdates.isNotEmpty())

            val savedNode = harness.readNodes().first { it.id == "bw-node" }
            assertEquals(mbps, savedNode.bandwidthMbps)
            assertTrue(savedNode.bandwidthTestedAt > 0L)
        } finally {
            socksStub.stop()
        }

        // 3. 协程取消时：立即中止请求、重抛 CancellationException、不覆盖已保存带宽、finally 停止核心
        val priorMbps = harness.readNodes().first { it.id == "bw-node" }.bandwidthMbps
        val cancelCoreStopped = AtomicBoolean(false)
        val requestStarted = CompletableDeferred<Unit>()
        val callCanceledSeen = AtomicBoolean(false)
        val rethrownCancel = AtomicBoolean(false)

        val cancelJob = launch {
            try {
                repo.measureNodeBandwidthInternal(
                    nodeId = "bw-node",
                    testUrl = "https://example.com/slow-file",
                    maxDurationMs = 10_000L,
                    prepareCoreEnv = { true },
                    allocateLoopbackPort = { 45678 },
                    probeSocksReady = { true },
                    startStandaloneCore = {
                        object : AppRepository.StandaloneCoreHandle {
                            override val isStopped: Boolean get() = cancelCoreStopped.get()
                            override fun stop() {
                                cancelCoreStopped.set(true)
                            }
                        }
                    },
                    clientConfigurator = { builder ->
                        builder.addInterceptor(Interceptor { chain ->
                            requestStarted.complete(Unit)
                            val deadline = System.currentTimeMillis() + 5_000L
                            while (!chain.call().isCanceled() && System.currentTimeMillis() < deadline) {
                                try {
                                    Thread.sleep(15L)
                                } catch (_: InterruptedException) {
                                    throw IOException("Interrupted")
                                }
                            }
                            callCanceledSeen.set(chain.call().isCanceled())
                            throw IOException("Canceled")
                        })
                    }
                )
            } catch (ce: CancellationException) {
                rethrownCancel.set(true)
                throw ce
            }
        }

        withTimeout(3_000L) { requestStarted.await() }
        cancelJob.cancel()
        withTimeout(3_000L) { cancelJob.join() }

        assertTrue(cancelJob.isCancelled)
        assertTrue(callCanceledSeen.get(), "协程取消后必须立即中止底层 OkHttp Call")
        assertTrue(rethrownCancel.get(), "取消带宽测速时必须重抛 CancellationException")
        assertTrue(cancelCoreStopped.get(), "取消带宽测速时必须在 finally 中调用 stop()")
        assertEquals(priorMbps, harness.readNodes().first { it.id == "bw-node" }.bandwidthMbps)
    }

    @Test
    fun `订阅到期时清除全部节点与订阅 URL`() = runBlocking {
        val past = System.currentTimeMillis() / 1000 - 60
        val sub = Subscription(
            name = "机场A", url = "https://example.com/sub",
            totalBytes = 10000, uploadBytes = 100, downloadBytes = 200,
            expireTimestampSec = past
        )
        val harness = FakeStorageHarness(
            initialNodes = listOf(testNode("n1", "节点1"), testNode("n2", "节点2")),
            initialSubs = listOf(sub)
        )
        val repo = AppRepository(mockk<Context>(relaxed = true), harness.storage)
        assertTrue(repo.clearAllIfAnySubscriptionExhaustedOrExpired())
        assertTrue(harness.readNodes().isEmpty())
        assertTrue(harness.readSubs().isEmpty())
    }

    @Test
    fun `订阅流量用完时清除全部节点与订阅 URL`() = runBlocking {
        val future = System.currentTimeMillis() / 1000 + 86400
        val sub = Subscription(
            name = "机场A", url = "https://example.com/sub",
            totalBytes = 1000, uploadBytes = 600, downloadBytes = 400,
            expireTimestampSec = future
        )
        val harness = FakeStorageHarness(
            initialNodes = listOf(testNode("n1", "节点1")),
            initialSubs = listOf(sub)
        )
        val repo = AppRepository(mockk<Context>(relaxed = true), harness.storage)
        assertTrue(repo.clearAllIfAnySubscriptionExhaustedOrExpired())
        assertTrue(harness.readNodes().isEmpty())
        assertTrue(harness.readSubs().isEmpty())
    }

    @Test
    fun `订阅未到期且流量未用完时不清理`() = runBlocking {
        val future = System.currentTimeMillis() / 1000 + 86400
        val sub = Subscription(
            name = "机场A", url = "https://example.com/sub",
            totalBytes = 10000, uploadBytes = 100, downloadBytes = 200,
            expireTimestampSec = future
        )
        val harness = FakeStorageHarness(
            initialNodes = listOf(testNode("n1", "节点1")),
            initialSubs = listOf(sub)
        )
        val repo = AppRepository(mockk<Context>(relaxed = true), harness.storage)
        assertFalse(repo.clearAllIfAnySubscriptionExhaustedOrExpired())
        assertEquals(1, harness.readNodes().size)
        assertEquals(1, harness.readSubs().size)
    }

    @Test
    fun `订阅无到期与流量信息时不清理`() = runBlocking {
        val sub = Subscription(name = "机场A", url = "https://example.com/sub")
        val harness = FakeStorageHarness(
            initialNodes = listOf(testNode("n1", "节点1")),
            initialSubs = listOf(sub)
        )
        val repo = AppRepository(mockk<Context>(relaxed = true), harness.storage)
        assertFalse(repo.clearAllIfAnySubscriptionExhaustedOrExpired())
        assertEquals(1, harness.readNodes().size)
        assertEquals(1, harness.readSubs().size)
    }

    private fun testNode(id: String, name: String): ServerNode = ServerNode(
        id = id,
        name = name,
        protocol = ProtocolType.VLESS,
        server = "203.0.113.10",
        port = 443,
        passwordOrUuid = "11111111-2222-3333-4444-555555555555",
        network = TransportNetwork.TCP,
        security = SecurityMode.NONE
    )

    private class FakeStorageHarness(
        initialNodes: List<ServerNode> = emptyList(),
        initialSubs: List<Subscription> = emptyList(),
        initialSelectedId: String? = initialNodes.firstOrNull()?.id,
        initialSettings: AppSettings = AppSettings()
    ) {
        private val lock = Any()
        private var nodes: List<ServerNode> = initialNodes
        private var subs: List<Subscription> = initialSubs
        private var selectedId: String? = initialSelectedId

        private val nodesFlow = MutableStateFlow(initialNodes)
        private val subsFlow = MutableStateFlow(initialSubs)
        private val selectedFlow = MutableStateFlow(initialSelectedId)
        private val settingsFlow = MutableStateFlow(initialSettings)

        val storage: AppStorage = mockk<AppStorage>(relaxed = true).apply {
            every { this@apply.nodesFlow } returns this@FakeStorageHarness.nodesFlow
            every { this@apply.subscriptionsFlow } returns this@FakeStorageHarness.subsFlow
            every { this@apply.selectedNodeIdFlow } returns this@FakeStorageHarness.selectedFlow
            every { this@apply.settingsFlow } returns this@FakeStorageHarness.settingsFlow
            every { readNodesSync() } answers { synchronized(lock) { nodes.toList() } }
            every { saveNodesSync(any()) } answers {
                val next = firstArg<List<ServerNode>>().toList()
                synchronized(lock) {
                    nodes = next
                    this@FakeStorageHarness.nodesFlow.value = next
                }
            }
            every { readSubscriptionsSync() } answers { synchronized(lock) { subs.toList() } }
            every { saveSubscriptionsSync(any()) } answers {
                val next = firstArg<List<Subscription>>().toList()
                synchronized(lock) {
                    subs = next
                    this@FakeStorageHarness.subsFlow.value = next
                }
            }
            every { getSelectedNodeIdSync() } answers { synchronized(lock) { selectedId } }
            every { setSelectedNodeIdSync(any()) } answers {
                val next = firstArg<String?>()
                synchronized(lock) {
                    selectedId = next
                    this@FakeStorageHarness.selectedFlow.value = next
                }
            }
            every { readSettingsSnapshotSync() } returns initialSettings
            coEvery { getSettingsOnce() } answers { this@FakeStorageHarness.settingsFlow.value }
        }

        fun readNodes(): List<ServerNode> = synchronized(lock) { nodes.toList() }

        fun readSubs(): List<Subscription> = synchronized(lock) { subs.toList() }
    }
}
