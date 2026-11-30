package com.iproxy.app.data.repository

import android.content.Context
import com.iproxy.app.data.local.AppStorage
import com.iproxy.app.data.model.AppSettings
import com.iproxy.app.data.model.RoutingMode
import com.sun.net.httpserver.HttpServer
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress
import java.util.concurrent.Executors

/**
 * 下载测速的仓库级测试：不依赖外网。
 *
 * 本地假文件服务器（固定字节数）+ 最小 SOCKS5 桩，通过 measureDownloadSpeed
 * 的可选参数指向它们，验证经 SOCKS 代理下载并正确计量字节与速度。
 */
class AppRepositoryDownloadSpeedTest {

    companion object {
        const val BYTES = 256 * 1024
    }

    private lateinit var fileServer: HttpServer
    private lateinit var socks: Socks5Stub
    private lateinit var repository: AppRepository

    private fun fileUrl(server: HttpServer) =
        "http://127.0.0.1:${server.address.port}/file.bin"

    private fun settings(socksPort: Int) =
        AppSettings(socksPort = socksPort, remoteDns = "1.1.1.1", routingMode = RoutingMode.RULE_BYPASS_CN)

    @BeforeEach
    fun setUp() {
        fileServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/file.bin") { ex ->
                val body = ByteArray(BYTES)
                ex.responseHeaders.set("Content-Type", "application/octet-stream")
                ex.sendResponseHeaders(200, body.size.toLong())
                ex.responseBody.use { it.write(body) }
            }
            executor = Executors.newCachedThreadPool { r -> Thread(r).apply { isDaemon = true } }
            start()
        }
        socks = Socks5Stub()
        val storage = mockk<AppStorage>()
        every { storage.readSettingsSnapshotSync() } returns settings(socks.port)
        // AppRepository 构造时就会读这四个 Flow（nodesFlow 等），不桩会抛 MockKException。
        every { storage.nodesFlow } returns MutableStateFlow(emptyList())
        every { storage.subscriptionsFlow } returns MutableStateFlow(emptyList())
        every { storage.selectedNodeIdFlow } returns MutableStateFlow(null)
        every { storage.settingsFlow } returns MutableStateFlow(settings(socks.port))
        repository = AppRepository(mockk<Context>(), storage)
    }

    @AfterEach
    fun tearDown() {
        fileServer.stop(0)
        socks.stop()
    }

    @Test
    fun `经 SOCKS 下载固定字节文件_字节数准确_速度大于零`() = runBlocking {
        val result = repository.measureDownloadSpeed(
            downloadUrl = fileUrl(fileServer),
            socksPort = socks.port
        )
        assertTrue(result.isSuccess, "下载测速应成功：${result.exceptionOrNull()}")
        val speed = result.getOrThrow()
        assertEquals(BYTES.toLong(), speed.bytesDownloaded)
        assertTrue(speed.speedMBps > 0.0, "速度应大于 0，实际 ${speed.speedMBps}")
        assertTrue(speed.elapsedMs >= 0L)
    }

    @Test
    fun `SOCKS 不可达_返回失败不抛异常`() = runBlocking {
        val result = repository.measureDownloadSpeed(
            downloadUrl = fileUrl(fileServer),
            socksPort = 1
        )
        assertTrue(result.isFailure, "SOCKS 不可达时应返回失败结果")
    }
}
