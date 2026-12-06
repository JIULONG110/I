package com.iproxy.app.core.util

import com.iproxy.app.data.model.AppSettings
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
import java.net.SocketTimeoutException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/**
 * 真实 DNS 检测：经本地 SOCKS5 入站发 DNS 查询。
 *
 * 1. `probeRealDns` 经专用 `socks-dns` 入站问 `ns3.cloudflare.com` 要
 *    `whoami.cloudflare.com` 的 TXT 记录，确认代理出口发出去的真实 DNS 出口 IP。
 * 2. `probeDnsModuleViaMainSocks` 经主 `socks` 入站（实际承载 TUN -> dns-out 的通路）
 *    探测系统/Xray DNS 模块（含 FakeDNS 与用户配置的 `remoteDns`）是否真正可达且未被篡改。
 */
object DnsLeakCheck {

    const val WHOAMI_NAME = "whoami.cloudflare.com."
    const val NS3_NAME = "ns3.cloudflare.com."
    const val MODULE_PROBE_DOMAIN = "one.one.one.one."
    const val CLOUDFLARE_DNS = "1.1.1.1"
    private const val GOOGLE_DNS = "8.8.8.8"
    const val DNS_PORT = 53
    const val DNS_TIMEOUT_MS = 4_000

    enum class DnsModuleStatus {
        OK,
        FAKEDNS_ACTIVE,
        FAILED
    }

    data class RealDnsResult(
        val whoamiIp: String?,
        val serverId: String?
    )

    data class DnsModuleProbeResult(
        val status: DnsModuleStatus,
        val resolvedIps: List<String> = emptyList(),
        val summary: String = "",
        val errorMessage: String? = null
    )

    /** 两种内核共用的本地探测入站端口，避开用户设置的代理端口。 */
    fun probeSocksPort(settings: AppSettings): Int {
        val candidate = settings.socksPort + 2
        var port = if (candidate in 1024..65535) candidate else 1024
        repeat(65535 - 1024 + 1) {
            if (port != settings.socksPort && port != settings.httpPort) return port
            port = if (port >= 65535) 1024 else port + 1
        }
        return 10810
    }

    private val DOMESTIC_PUBLIC_DNS_HOSTS = setOf(
        "223.5.5.5",
        "223.6.6.6",
        "114.114.114.114",
        "114.114.115.115",
        "119.29.29.29",
        "119.28.28.28",
        "180.76.76.76",
        "180.184.1.1",
        "180.184.2.2",
        "1.2.4.8",
        "210.2.4.8",
        "101.226.4.6",
        "218.30.118.6",
        "123.125.81.6",
        "140.207.198.6",
        "2400:3200::1",
        "2400:3200:baba::1",
        "2402:4e00::",
        "240c::6666",
        "dns.alidns.com",
        "doh.pub",
        "dot.pub",
        "dns.pub",
        "doh.360.cn",
        "dot.360.cn",
        "sdns.360.cn",
        "dns.tuna.tsinghua.edu.cn"
    )

    /**
     * 完整流程：向解析服务器查 ns3 的 A 记录 → 并行向 ns3 查 whoami TXT 与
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
        val resolverHosts = if (resolverHost == CLOUDFLARE_DNS && resolverPort == DNS_PORT) {
            listOf(CLOUDFLARE_DNS, GOOGLE_DNS)
        } else {
            listOf(resolverHost)
        }
        var lastLookupError: Exception? = null
        val resolved = resolverHosts.firstNotNullOfOrNull { host ->
            try {
                val resolver = InetAddress.getByName(host)
                queryAViaSocks(socksHost, socksPort, resolver, resolverPort, NS3_NAME, timeoutMs)
                    .takeIf { it.isNotEmpty() }?.let { resolver to it }
            } catch (error: Exception) {
                lastLookupError = error
                null
            }
        } ?: run {
            lastLookupError?.let { throw it }
            return RealDnsResult(null, null)
        }
        val (resolver, ns3Ips) = resolved

        val serverIdFuture = CompletableFuture.supplyAsync {
            runCatching {
                queryTxtViaSocks(
                    socksHost, socksPort, resolver, resolverPort, "id.server.", DClass.CH, timeoutMs
                ).firstOrNull()
            }.getOrNull()
        }

        // ns3 有多个 A 记录，逐个尝试直到拿到有效 IP，不因单个节点丢包而全局失败。
        val whoamiIp = ns3Ips.firstNotNullOfOrNull { ns3Ip ->
            runCatching {
                queryTxtViaSocks(
                    socksHost, socksPort, ns3Ip, resolverPort, WHOAMI_NAME, DClass.IN, timeoutMs
                ).firstNotNullOfOrNull { extractWhoamiIp(it) }
            }.getOrNull()
        }
        val serverId = runCatching {
            serverIdFuture.get(timeoutMs.toLong() + 500L, TimeUnit.MILLISECONDS)
        }.getOrNull()
        return RealDnsResult(whoamiIp, serverId)
    }

    /**
     * 探测主 SOCKS 入站 -> Xray `dns-out` -> `remoteDns` / `FakeDNS` 的实际解析链路。
     */
    fun probeDnsModuleViaMainSocks(
        socksHost: String,
        mainSocksPort: Int,
        remoteDns: String,
        expectFakeDns: Boolean,
        resolverHost: String = CLOUDFLARE_DNS,
        resolverPort: Int = DNS_PORT,
        timeoutMs: Int = DNS_TIMEOUT_MS
    ): DnsModuleProbeResult {
        return try {
            val resolver = InetAddress.getByName(resolverHost)
            val ips = queryAViaSocks(
                socksHost = socksHost,
                socksPort = mainSocksPort,
                dnsServer = resolver,
                dnsPort = resolverPort,
                name = MODULE_PROBE_DOMAIN,
                timeoutMs = timeoutMs
            ).mapNotNull { it.hostAddress }.distinct()

            if (ips.isEmpty()) {
                return DnsModuleProbeResult(
                    status = DnsModuleStatus.FAILED,
                    summary = "主 DNS 模块 ($remoteDns) 返回空答案",
                    errorMessage = "主 DNS 模块 ($remoteDns) 未返回解析结果"
                )
            }
            val fakeIp = ips.firstOrNull { isFakeDnsIp(it) }
            if (expectFakeDns && fakeIp != null) {
                DnsModuleProbeResult(
                    status = DnsModuleStatus.FAKEDNS_ACTIVE,
                    resolvedIps = ips,
                    summary = "FakeDNS 已接管主 DNS 入站 ($fakeIp)"
                )
            } else {
                DnsModuleProbeResult(
                    status = DnsModuleStatus.OK,
                    resolvedIps = ips,
                    summary = if (expectFakeDns) {
                        "主 DNS 模块已解析 (${ips.first()}，未返回 FakeIP)"
                    } else {
                        "主 DNS 模块 ($remoteDns) 解析正常 (${ips.first()})"
                    }
                )
            }
        } catch (err: Exception) {
            DnsModuleProbeResult(
                status = DnsModuleStatus.FAILED,
                summary = "主 DNS 模块 ($remoteDns) 解析失败：${err.message ?: "超时"}",
                errorMessage = "主 DNS 模块 ($remoteDns) 无法解析境外域名 (${err.message ?: "超时"})"
            )
        }
    }

    /** sing-box 的主入站不劫持任意 TCP/53；以 SOCKS 远端域名连接检查解析链。 */
    fun probeProxyDomainResolution(
        socksHost: String,
        socksPort: Int,
        timeoutMs: Int = DNS_TIMEOUT_MS
    ): DnsModuleProbeResult {
        return try {
            val proxy = Proxy(Proxy.Type.SOCKS, InetSocketAddress(socksHost, socksPort))
            Socket(proxy).use { socket ->
                socket.connect(InetSocketAddress.createUnresolved("one.one.one.one", 443), timeoutMs)
            }
            DnsModuleProbeResult(
                status = DnsModuleStatus.OK,
                summary = "代理域名连接正常（此项不验证 DNS 服务器出口）"
            )
        } catch (error: Exception) {
            DnsModuleProbeResult(
                status = DnsModuleStatus.FAILED,
                summary = "代理域名连接失败：${error.message ?: error.javaClass.simpleName}",
                errorMessage = "代理域名连接失败"
            )
        }
    }

    /**
     * 检查用户配置的「境外代理 DNS」是否存在明显泄漏/不可达风险
     * （例如误填国内公共 DNS、私有内网或回环地址）。
     */
    fun assessRemoteDnsRisk(remoteDns: String): String? {
        val raw = remoteDns.trim()
        if (raw.isEmpty()) return null
        val host = extractDnsHost(raw).lowercase()
        if (host.isEmpty()) return null
        if (host in DOMESTIC_PUBLIC_DNS_HOSTS) {
            return "境外代理 DNS 当前为国内公共 DNS「$raw」，海外域名存在泄漏与污染风险"
        }
        if (host == "localhost" || isPrivateOrLoopbackIp(host)) {
            return "境外代理 DNS 当前为本地/内网地址「$raw」，断网或切换网络后易失效"
        }
        return null
    }

    fun isFakeDnsIp(ip: String): Boolean {
        val parts = ip.trim().split(".")
        if (parts.size != 4) return false
        val b0 = parts[0].toIntOrNull() ?: return false
        val b1 = parts[1].toIntOrNull() ?: return false
        val b2 = parts[2].toIntOrNull() ?: return false
        val b3 = parts[3].toIntOrNull() ?: return false
        return b0 == 198 && (b1 == 18 || b1 == 19) && b2 in 0..255 && b3 in 0..255
    }

    private fun extractDnsHost(input: String): String {
        val noScheme = input.substringAfter("://", input)
            .substringBefore('/')
            .substringBefore('?')
            .trim()
        return if (noScheme.startsWith("[")) {
            noScheme.substringAfter("[").substringBefore("]").trim()
        } else {
            val colonCount = noScheme.count { it == ':' }
            if (colonCount == 1) noScheme.substringBefore(':').trim() else noScheme
        }
    }

    private fun isPrivateOrLoopbackIp(host: String): Boolean {
        if (host == "::1" || host == "::" || host.startsWith("fe80:") || host.startsWith("fc") || host.startsWith("fd")) {
            return true
        }
        val parts = host.split(".")
        if (parts.size != 4) return false
        val b0 = parts[0].toIntOrNull() ?: return false
        val b1 = parts[1].toIntOrNull() ?: return false
        val b2 = parts[2].toIntOrNull() ?: return false
        val b3 = parts[3].toIntOrNull() ?: return false
        if (b0 !in 0..255 || b1 !in 0..255 || b2 !in 0..255 || b3 !in 0..255) return false
        return b0 == 127 ||
            b0 == 10 ||
            b0 == 0 ||
            (b0 == 192 && b1 == 168) ||
            (b0 == 172 && b1 in 16..31) ||
            (b0 == 169 && b1 == 254)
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

    private fun extractWhoamiIp(txt: String): String? {
        val s = txt.trim().removeSurrounding("\"")
        val candidate = if (s.startsWith("remote_ip:")) {
            s.removePrefix("remote_ip:").trim()
        } else {
            s
        }
        return if (FormatUtils.isIpLiteral(candidate)) candidate else null
    }

    fun describeProbeFailure(error: Throwable?): String = when (error) {
        is SocketTimeoutException -> "DNS 的 TCP/53 探测超时，节点或网络可能阻断该端口；不能据此判断泄漏"
        is java.net.ConnectException -> "DNS 探测连接失败，请检查代理内核与节点连接；不能据此判断泄漏"
        null -> "DNS 服务没有返回查询者 IP；不能据此判断泄漏"
        else -> "DNS 探测失败（${error.message ?: error.javaClass.simpleName}）；不能据此判断泄漏"
    }
}
