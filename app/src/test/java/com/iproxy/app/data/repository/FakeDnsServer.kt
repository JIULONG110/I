package com.iproxy.app.data.repository

import org.xbill.DNS.ARecord
import org.xbill.DNS.DClass
import org.xbill.DNS.Flags
import org.xbill.DNS.Message
import org.xbill.DNS.Section
import org.xbill.DNS.TXTRecord
import org.xbill.DNS.Type
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

/**
 * 假 DNS-over-TCP 服务器（只放测试代码里，不进生产包）：
 * 监听 127.0.0.1 随机端口，每个连接按 2 字节长度前缀读查询包，
 * 用 dnsjava 解包后按问题回包：
 * - A 查询 ns3.cloudflare.com → 返回配置的 ns3Ip（默认 127.0.0.1，即本服务器自己）
 * - TXT 查询 whoami.cloudflare.com → 返回配置的 whoamiIp
 * - CHAOS TXT 查询 id.server → 返回配置的 serverId
 * 其他问题一律回 NOERROR 空答案。
 *
 * 测试 IP 均取自文档保留段（RFC 5737），不会和真实地址撞上。
 */
class FakeDnsServer(
    private val ns3Ips: List<String> = listOf("127.0.0.1"),
    var whoamiIp: String = "203.0.113.10",
    private val serverId: String = "test-pop"
) {
    private val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    val port: Int get() = server.localPort

    init {
        thread(isDaemon = true, name = "fake-dns-accept") {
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
                while (!s.isClosed) {
                    val queryBytes = readMessage(input) ?: return
                    val query = try {
                        Message(queryBytes)
                    } catch (_: IOException) {
                        return
                    }
                    val wire = buildResponse(query).toWire()
                    output.write((wire.size shr 8) and 0xFF)
                    output.write(wire.size and 0xFF)
                    output.write(wire)
                    output.flush()
                }
            }
        } catch (_: IOException) {
        }
    }

    private fun buildResponse(query: Message): Message {
        val response = Message(query.header.id)
        response.header.setFlag(Flags.QR.toInt())
        response.header.setFlag(Flags.RA.toInt())
        val question = query.question ?: return response
        val name = question.name.toString()
        when {
            question.type == Type.A && name == "ns3.cloudflare.com." -> {
                ns3Ips.forEach { ip ->
                    response.addRecord(
                        ARecord(question.name, DClass.IN, 60, InetAddress.getByName(ip)),
                        Section.ANSWER
                    )
                }
            }
            question.type == Type.A && name == "one.one.one.one." -> {
                response.addRecord(
                    ARecord(question.name, DClass.IN, 60, InetAddress.getByName("1.1.1.1")),
                    Section.ANSWER
                )
            }
            question.type == Type.TXT && question.getDClass() == DClass.IN &&
                name == "whoami.cloudflare.com." -> {
                // 按 Cloudflare 真实格式回三条 key-value 记录，IP 藏在 remote_ip 里，
                // 而不是裸 IP——之前假服务器只回裸 IP，掩盖了探测的解析 bug。
                response.addRecord(
                    TXTRecord(
                        question.name, DClass.IN, 60,
                        listOf("asn: 13335", "country_code: US", "remote_ip: $whoamiIp")
                    ),
                    Section.ANSWER
                )
            }
            question.type == Type.TXT && question.getDClass() == DClass.CH &&
                name == "id.server." -> {
                response.addRecord(
                    TXTRecord(question.name, DClass.CH, 60, listOf(serverId)),
                    Section.ANSWER
                )
            }
        }
        return response
    }

    /** 读一条长度前缀帧；流已到末尾返回 null，半截帧抛错。 */
    private fun readMessage(input: InputStream): ByteArray? {
        val lenBytes = ByteArray(2)
        var off = 0
        while (off < 2) {
            val n = input.read(lenBytes, off, 2 - off)
            if (n < 0) {
                if (off == 0) return null
                throw EOFException("DNS 查询不完整")
            }
            off += n
        }
        val len = ((lenBytes[0].toInt() and 0xFF) shl 8) or (lenBytes[1].toInt() and 0xFF)
        val buf = ByteArray(len)
        off = 0
        while (off < len) {
            val n = input.read(buf, off, len - off)
            if (n < 0) throw EOFException("DNS 查询不完整")
            off += n
        }
        return buf
    }
}

/**
 * 最小 SOCKS5 桩：只处理 CONNECT。
 * 目标是 127.0.0.1 时转发过去；域名、非本地目标一律快速拒绝
 * （测试不需要它们，拒绝即代表“走不出去”）。
 * 只放测试代码里，不进生产包。
 */
class Socks5Stub {
    // 显式绑 127.0.0.1，避免通配符绑定在某些环境下落到 IPv6-only 而接不到 IPv4 连接。
    private val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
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
                    3 -> {
                        // 域名：JDK 的 SOCKS 客户端在目标地址未解析时会按域名发
                        // （如 OkHttp 传过来的主机名），读出域名再按它连。
                        val len = input.read()
                        if (len < 0) return
                        val domainBytes = input.readNBytes(len)
                        if (domainBytes.size < len) return
                        String(domainBytes, Charsets.US_ASCII) to readPort(input)
                    }
                    else -> {
                        output.write(byteArrayOf(5, 8, 0, 1, 0, 0, 0, 0, 0, 0))
                        return
                    }
                }
                // 只允许本机目标；域名形式也只认 127.0.0.1 / localhost。
                val targetHost = when (target.first) {
                    "127.0.0.1", "localhost" -> "127.0.0.1"
                    else -> {
                        output.write(byteArrayOf(5, 5, 0, 1, 0, 0, 0, 0, 0, 0))
                        return
                    }
                }
                val targetSocket = try {
                    Socket(targetHost, target.second)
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
