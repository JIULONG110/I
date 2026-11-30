package com.iproxy.app.core.util

import org.xbill.DNS.ARecord
import org.xbill.DNS.DClass
import org.xbill.DNS.Message
import org.xbill.DNS.Name
import org.xbill.DNS.Record
import org.xbill.DNS.Section
import org.xbill.DNS.TXTRecord
import org.xbill.DNS.Type
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket

/**
 * 真实 DNS 检测：经本地 SOCKS5 入站（与 TUN 转发同一条路）发 DNS 查询。
 *
 * 做法：直接问 ns3.cloudflare.com 这台权威服务器要 whoami.cloudflare.com 的
 * TXT 记录（等价于 dig @ns3.cloudflare.com whoami.cloudflare.com txt +short），
 * 这条记录会把“是谁在问”的 IP 原样返回；再把这个 IP 跟出口 IP 对照。
 *
 * 传输用 DNS-over-TCP：Socket 走 JDK 内置的 SOCKS 代理（和 OkHttp 的 SOCKS
 * 客户端同一机制），包的编解码全交给 dnsjava 的 Message，不手写 DNS 协议解析。
 * ns3 本身的 A 记录先向 1.1.1.1 查（同样走隧道），不写死 IP。
 * 每次查询一个 TCP 连接，超时 5 秒；任何失败都抛 IOException，由调用方按
 * “未测出”处理，绝不编造结果。
 */
object DnsLeakCheck {

    const val WHOAMI_NAME = "whoami.cloudflare.com."
    const val NS3_NAME = "ns3.cloudflare.com."
    const val CLOUDFLARE_DNS = "1.1.1.1"
    const val DNS_PORT = 53
    const val DNS_TIMEOUT_MS = 5_000

    data class RealDnsResult(
        val whoamiIp: String?,
        val serverId: String?
    )

    /**
     * 完整流程：向解析服务器查 ns3 的 A 记录 → 向 ns3 查 whoami TXT →
     * 向解析服务器查 CHAOS TXT id.server（尽力而为，失败不影响主流程）。
     * 拿不到可用答案时返回 null 字段；传输/解析失败时抛 IOException。
     */
    fun probeRealDns(
        socksHost: String,
        socksPort: Int,
        resolverHost: String = CLOUDFLARE_DNS,
        resolverPort: Int = DNS_PORT,
        timeoutMs: Int = DNS_TIMEOUT_MS
    ): RealDnsResult {
        val resolver = InetAddress.getByName(resolverHost)
        val ns3Ips = queryAViaSocks(socksHost, socksPort, resolver, resolverPort, NS3_NAME, timeoutMs)
        if (ns3Ips.isEmpty()) return RealDnsResult(null, null)
        // ns3 有多个 A 记录，只取第一个可能撞上个别不可达的 IP；逐个试，
        // 单个失败（超时/拒绝）就换下一个，不让一次失败毁掉整个探测。
        val whoamiIp = ns3Ips.firstNotNullOfOrNull { ns3Ip ->
            runCatching {
                queryTxtViaSocks(
                    socksHost, socksPort, ns3Ip, resolverPort, WHOAMI_NAME, DClass.IN, timeoutMs
                ).firstNotNullOfOrNull { extractWhoamiIp(it) }
            }.getOrNull()
        }
        val serverId = runCatching {
            queryTxtViaSocks(
                socksHost, socksPort, resolver, resolverPort, "id.server.", DClass.CH, timeoutMs
            ).firstOrNull()
        }.getOrNull()
        return RealDnsResult(whoamiIp, serverId)
    }

    /** 经 SOCKS 向指定服务器查一条 TXT 记录，返回去引号后的文本；失败抛 IOException。 */
    fun queryTxtViaSocks(
        socksHost: String,
        socksPort: Int,
        dnsServer: InetAddress,
        dnsPort: Int,
        name: String,
        dclass: Int,
        timeoutMs: Int = DNS_TIMEOUT_MS
    ): List<String> {
        val response = queryViaSocks(socksHost, socksPort, dnsServer, dnsPort, name, Type.TXT, dclass, timeoutMs)
        val out = ArrayList<String>()
        for (record in response.getSection(Section.ANSWER)) {
            if (record is TXTRecord) out += record.strings
        }
        return out
    }

    /** 经 SOCKS 向指定服务器查 A 记录，返回地址列表；失败抛 IOException。 */
    fun queryAViaSocks(
        socksHost: String,
        socksPort: Int,
        dnsServer: InetAddress,
        dnsPort: Int,
        name: String,
        timeoutMs: Int = DNS_TIMEOUT_MS
    ): List<InetAddress> {
        val response = queryViaSocks(socksHost, socksPort, dnsServer, dnsPort, name, Type.A, DClass.IN, timeoutMs)
        val out = ArrayList<InetAddress>()
        for (record in response.getSection(Section.ANSWER)) {
            if (record is ARecord) out += record.address
        }
        return out
    }

    /**
     * 一次 DNS-over-TCP 查询：dnsjava 拼包 → SOCKS 建连 → 发 2 字节长度前缀 + 包 →
     * 读长度前缀 + 响应包 → dnsjava 解包。连接、读各用 timeoutMs 上限。
     */
    private fun queryViaSocks(
        socksHost: String,
        socksPort: Int,
        dnsServer: InetAddress,
        dnsPort: Int,
        name: String,
        type: Int,
        dclass: Int,
        timeoutMs: Int
    ): Message {
        val query = Message.newQuery(Record.newRecord(Name.fromString(name), type, dclass))
        val wire = query.toWire()
        val proxy = Proxy(Proxy.Type.SOCKS, InetSocketAddress(socksHost, socksPort))
        Socket(proxy).use { socket ->
            socket.connect(InetSocketAddress(dnsServer, dnsPort), timeoutMs)
            socket.soTimeout = timeoutMs
            val output = socket.getOutputStream()
            output.write((wire.size shr 8) and 0xFF)
            output.write(wire.size and 0xFF)
            output.write(wire)
            output.flush()
            val input = socket.getInputStream()
            val lenBytes = ByteArray(2)
            readFully(input, lenBytes)
            val len = ((lenBytes[0].toInt() and 0xFF) shl 8) or (lenBytes[1].toInt() and 0xFF)
            val responseBytes = ByteArray(len)
            readFully(input, responseBytes)
            return Message(responseBytes)
        }
    }

    private fun readFully(input: InputStream, buf: ByteArray) {
        var off = 0
        while (off < buf.size) {
            val n = input.read(buf, off, buf.size - off)
            if (n < 0) throw EOFException("DNS 响应不完整")
            off += n
        }
    }

    private fun String.isIpv4(): Boolean {
        val parts = split(".")
        if (parts.size != 4) return false
        return parts.all { part -> part.toIntOrNull()?.let { it in 0..255 } == true }
    }

    /**
     * 从 whoami TXT 里取 IP：Cloudflare 实际回的是多条 key-value 记录
     *（asn / country_code / remote_ip），IP 藏在 "remote_ip: x.x.x.x" 里，
     * 不是裸 IP。之前只认裸 IP，所以三条记录全被 isIpv4() 拒掉，
     * whoami 永远拿不到，这就是 v1.0.20–22 DNS 一直“未测出”的根因。
     * 兼容裸 IP 格式，以防 Cloudflare 改回单条。
     */
    private fun extractWhoamiIp(txt: String): String? {
        val s = txt.trim().removeSurrounding("\"")
        if (s.startsWith("remote_ip:")) {
            val ip = s.removePrefix("remote_ip:").trim()
            return if (ip.isIpv4()) ip else null
        }
        return if (s.isIpv4()) s else null
    }
}
