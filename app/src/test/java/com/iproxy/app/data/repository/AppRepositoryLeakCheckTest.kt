package com.iproxy.app.data.repository

import android.content.Context
import com.iproxy.app.core.util.LeakVerdict
import com.iproxy.app.data.local.AppStorage
import com.iproxy.app.data.model.AppSettings
import com.iproxy.app.data.model.RoutingMode
import com.sun.net.httpserver.HttpServer
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors
import kotlin.concurrent.thread

/**
 * 泄漏自检的仓库级测试：不依赖外网。
 *
 * 两个本地假 ip-api 服务器（直连基线一个、出口一个）+ 一个最小 SOCKS5 桩
 * （只处理 CONNECT，转发到 127.0.0.1，其他一律快速拒绝），通过 runLeakCheck
 * 的可选参数指向它们。
 *
 * 测试 IP 均取自文档保留段（RFC 5737），不会和真实地址撞上。
 */
class AppRepositoryLeakCheckTest {

    companion object {
        const val DIRECT_IP = "198.51.100.20"
        const val EXIT_IP = "203.0.113.10"
    }

    private lateinit var directServer: HttpServer
    private lateinit var proxiedServer: HttpServer
    private lateinit var socks: Socks5Stub
    private lateinit var repository: AppRepository

    private fun directUrl(server: HttpServer) =
        "http://127.0.0.1:${server.address.port}/json"

    private fun settings(socksPort: Int, routingMode: RoutingMode = RoutingMode.RULE_BYPASS_CN) =
        AppSettings(socksPort = socksPort, remoteDns = "1.1.1.1", routingMode = routingMode)

    @BeforeEach
    fun setUp() {
        directServer = fakeIpApi(DIRECT_IP)
        proxiedServer = fakeIpApi(EXIT_IP)
        socks = Socks5Stub()
        val storage = mockk<AppStorage>()
        every { storage.readSettingsSnapshotSync() } returns settings(socks.port)
        repository = AppRepository(mockk<Context>(), storage)
    }

    @AfterEach
    fun tearDown() {
        directServer.stop(0)
        proxiedServer.stop(0)
        socks.stop()
    }

    @Test
    fun `对照组_出口不同于直连基线_报未泄漏不误报`() = runBlocking {
        val result = repository.runLeakCheck(
            ipApiUrl = directUrl(proxiedServer),
            directIpApiUrl = directUrl(directServer),
            socksPort = socks.port
        )
        assertTrue(result.isSuccess, "自检本身应成功，失败原因：${result.exceptionOrNull()}")
        val check = result.getOrThrow()
        assertEquals(LeakVerdict.NOT_LEAKED, check.verdict)
        assertEquals(EXIT_IP, check.publicIp)
        assertEquals(DIRECT_IP, check.directIp)
        assertEquals(listOf("1.1.1.1"), check.dnsServers)
        assertEquals(false, check.dnsMeasured)
    }

    @Test
    fun `隧道已死_SOCKS端口关闭_报泄漏而不是失败`() = runBlocking {
        val result = repository.runLeakCheck(
            ipApiUrl = directUrl(proxiedServer),
            directIpApiUrl = directUrl(directServer),
            socksPort = closedPort()
        )
        assertTrue(result.isSuccess, "隧道已死时也必须返回成功结果带结论，而不是失败")
        val check = result.getOrThrow()
        assertEquals(LeakVerdict.LEAK_DETECTED, check.verdict)
        assertEquals("SOCKS 隧道不可达", check.verdictReason)
        assertEquals(DIRECT_IP, check.directIp)
    }

    @Test
    fun `分流切直连_出口等于直连基线_报泄漏`() = runBlocking {
        val bypassServer = fakeIpApi(DIRECT_IP)
        try {
            val result = repository.runLeakCheck(
                ipApiUrl = directUrl(bypassServer),
                directIpApiUrl = directUrl(directServer),
                socksPort = socks.port
            )
            assertTrue(result.isSuccess)
            val check = result.getOrThrow()
            assertEquals(LeakVerdict.LEAK_DETECTED, check.verdict)
            assertEquals(DIRECT_IP, check.publicIp)
        } finally {
            bypassServer.stop(0)
        }
    }

    @Test
    fun `直连基线拿不到_报无法判断而不是未泄漏`() = runBlocking {
        val result = repository.runLeakCheck(
            ipApiUrl = directUrl(proxiedServer),
            directIpApiUrl = "http://127.0.0.1:${closedPort()}/json",
            socksPort = socks.port
        )
        assertTrue(result.isSuccess)
        assertEquals(LeakVerdict.UNKNOWN, result.getOrThrow().verdict)
    }

    @Test
    fun `直连模式_出口等于直连_报无法判断而不是泄漏`() = runBlocking {
        val storage = mockk<AppStorage>()
        every { storage.readSettingsSnapshotSync() } returns
            settings(socks.port, RoutingMode.DIRECT)
        val directRepo = AppRepository(mockk<Context>(), storage)
        val result = directRepo.runLeakCheck(
            ipApiUrl = directUrl(proxiedServer),
            directIpApiUrl = directUrl(directServer),
            socksPort = socks.port
        )
        assertTrue(result.isSuccess)
        assertEquals(LeakVerdict.UNKNOWN, result.getOrThrow().verdict)
    }

    @Test
    fun `ip-api返回业务失败_仍走失败分支而不是结论`() = runBlocking {
        val failingServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") { ex ->
                val body = """{"status":"fail","message":"invalid query"}""".toByteArray()
                ex.responseHeaders.set("Content-Type", "application/json")
                ex.sendResponseHeaders(200, body.size.toLong())
                ex.responseBody.use { it.write(body) }
            }
            executor = Executors.newCachedThreadPool { r -> Thread(r).apply { isDaemon = true } }
            start()
        }
        try {
            val result = repository.runLeakCheck(
                ipApiUrl = directUrl(failingServer),
                directIpApiUrl = directUrl(directServer),
                socksPort = socks.port
            )
            assertTrue(result.isFailure, "业务失败应走失败分支，不应给出结论")
        } finally {
            failingServer.stop(0)
        }
    }

    /** 返回写死 IP 的假 ip-api：只认 status=success，其余字段填固定值。 */
    private fun fakeIpApi(ip: String): HttpServer {
        return HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") { ex ->
                val body = (
                    """{"status":"success","country":"United States","regionName":"California",""" +
                        """"city":"Los Angeles","isp":"Test ISP","org":"Test ISP","as":"AS12345 Test","query":"$ip"}"""
                    ).toByteArray()
                ex.responseHeaders.set("Content-Type", "application/json")
                ex.sendResponseHeaders(200, body.size.toLong())
                ex.responseBody.use { it.write(body) }
            }
            executor = Executors.newCachedThreadPool { r -> Thread(r).apply { isDaemon = true } }
            start()
        }
    }

    /** 拿一个当前关闭的端口（先占后放，测试内使用）。 */
    private fun closedPort(): Int {
        ServerSocket(0).use { return it.localPort }
    }
}

/**
 * 最小 SOCKS5 桩：只处理 CONNECT。
 * 目标是 127.0.0.1 时转发过去；域名、非本地目标一律快速拒绝
 * （测试不需要它们，拒绝即代表“走不出去”，DNS 探测也会因此快速回退）。
 * 只放测试代码里，不进生产包。
 */
private class Socks5Stub {
    private val server = ServerSocket(0)
    val port: Int get() = server.localPort

    init {
        thread(isDaemon = true, name = "socks5-stub-accept") {
            while (!server.isClosed) {
                try {
                    val socket = server.accept()
                    thread(isDaemon = true) { handle(socket) }
                } catch (_: IOException) {
                    return@thread
                }
            }
        }
    }

    fun stop() {
        runCatching { server.close() }
    }

    private fun handle(socket: Socket) {
        try {
            socket.use { s ->
                s.soTimeout = 15_000
                val input = s.getInputStream()
                val output = s.getOutputStream()
                if (input.read() != 5) return
                val nMethods = input.read()
                if (nMethods < 0) return
                input.readNBytes(nMethods)
                output.write(byteArrayOf(5, 0))
                output.flush()

                val header = ByteArray(4)
                if (input.readNBytes(header, 0, 4) < 4) return
                if (header[0].toInt() != 5 || header[1].toInt() != 1) {
                    output.write(byteArrayOf(5, 7, 0, 1, 0, 0, 0, 0, 0, 0))
                    return
                }
                val target = when (header[3].toInt()) {
                    1 -> {
                        val addr = input.readNBytes(4)
                        if (addr.size < 4) return
                        InetAddress.getByAddress(addr).hostAddress to readPort(input)
                    }
                    else -> {
                        output.write(byteArrayOf(5, 8, 0, 1, 0, 0, 0, 0, 0, 0))
                        return
                    }
                }
                if (target.first != "127.0.0.1") {
                    output.write(byteArrayOf(5, 5, 0, 1, 0, 0, 0, 0, 0, 0))
                    return
                }
                val targetSocket = try {
                    Socket(target.first, target.second)
                } catch (_: IOException) {
                    output.write(byteArrayOf(5, 5, 0, 1, 0, 0, 0, 0, 0, 0))
                    return
                }
                targetSocket.use { t ->
                    output.write(byteArrayOf(5, 0, 0, 1, 127, 0, 0, 1, 0, 0))
                    output.flush()
                    val relayBack = thread(isDaemon = true) {
                        pump(t.getInputStream(), s.getOutputStream())
                    }
                    pump(s.getInputStream(), t.getOutputStream())
                    relayBack.join(2000)
                }
            }
        } catch (_: IOException) {
        }
    }

    private fun readPort(input: InputStream): Int {
        val hi = input.read()
        val lo = input.read()
        if (hi < 0 || lo < 0) return -1
        return (hi shl 8) or lo
    }

    private fun pump(input: InputStream, output: OutputStream) {
        try {
            val buf = ByteArray(8192)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                output.write(buf, 0, n)
                output.flush()
            }
        } catch (_: IOException) {
        }
    }
}
