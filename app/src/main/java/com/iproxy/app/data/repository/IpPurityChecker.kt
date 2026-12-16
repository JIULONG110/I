package com.iproxy.app.data.repository

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.iproxy.app.core.util.HttpSecurity
import com.iproxy.app.core.util.HttpSecurity.hardenHttpsRedirects
import com.iproxy.app.core.util.IpPurity
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.util.concurrent.TimeUnit

/**
 * 纯 HTTPS 出口地理定位、IP 纯净度及信任分探测器。
 *
 * 彻底移除 `http://ip-api.com/json` 明文 HTTP 依赖：
 * - 若用户填写了个人免费 `iplocate.io` Key，优先经由 HTTPS `https://iplocate.io/api/lookup`（请求头 `X-API-Key`）
 *   提取住宅/机房/代理风控标记；
 * - 默认或 Key 回退场景使用 100% HTTPS 免费定位源（`https://ipwho.is/` -> `https://api.ip.sb/geoip`
 *   -> `https://4.ipw.cn` / `https://api.ipify.org`），纯净度忠实降级为 `IpPurity.UNKNOWN`，避免盲信未加密响应。
 * - 若调用方显式传入自定义覆写 URL（例如单测中的本地 Mock 服务），仍按该地址执行兼容解析。
 */
internal class IpPurityChecker(
    private val directHttpClient: OkHttpClient
) {

    fun buildSocksHttpClient(
        socksHost: String,
        socksPort: Int,
        timeoutSeconds: Long
    ): OkHttpClient = directHttpClient.newBuilder()
        .proxy(Proxy(Proxy.Type.SOCKS, InetSocketAddress(socksHost, socksPort)))
        .connectTimeout(timeoutSeconds, TimeUnit.SECONDS)
        .readTimeout(timeoutSeconds, TimeUnit.SECONDS)
        .hardenHttpsRedirects()
        .build()

    fun isCustomGeoOverride(url: String): Boolean {
        val normalizedUrl = url.trim()
        return normalizedUrl.isNotEmpty() &&
            normalizedUrl != DEFAULT_HTTPS_GEO_URL &&
            normalizedUrl != LEGACY_IP_API_URL
    }

    fun fetchExitGeoInfo(
        client: OkHttpClient,
        ipApiUrl: String,
        iplocateApiKey: String = ""
    ): ExitGeoInfo {
        val normalizedUrl = ipApiUrl.trim()
        if (isCustomGeoOverride(normalizedUrl)) {
            return parseIpApiGeoInfo(fetchJsonObjectStrict(client, normalizedUrl))
        }

        val trimmedKey = iplocateApiKey.trim()
        var fallbackNote = ""
        if (trimmedKey.isNotEmpty()) {
            try {
                val req = Request.Builder()
                    .url(IPLOCATE_API_URL)
                    .header("X-API-Key", trimmedKey)
                    .header("Accept", "application/json")
                    .build()
                client.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val body = HttpSecurity.readBoundedString(resp, 512L * 1024L)
                        parseIpLocateGeoInfo(body)?.let { return it }
                        fallbackNote = "iplocate.io 响应字段缺失，已回退纯 HTTPS 基础定位"
                    } else {
                        fallbackNote = when (resp.code) {
                            401, 403 -> "iplocate.io Key 无效或未授权，已回退纯 HTTPS 基础定位"
                            429 -> "iplocate.io 今日免费额度已用完，已回退纯 HTTPS 基础定位"
                            else -> "iplocate.io 服务暂时异常 (HTTP ${resp.code})，已回退纯 HTTPS 基础定位"
                        }
                    }
                }
            } catch (err: Exception) {
                fallbackNote = "iplocate.io 请求异常（${err.message ?: err.javaClass.simpleName}），已回退纯 HTTPS 基础定位"
            }
        }

        val candidates = listOf(
            "https://ipwho.is/" to ::parseIpWhoIsGeoInfo,
            "https://api.ip.sb/geoip" to ::parseIpSbGeoInfo,
            "https://4.ipw.cn" to ::parsePlainIpGeoInfo,
            "https://api.ipify.org" to ::parsePlainIpGeoInfo
        )
        var lastError: Throwable? = null
        for ((url, parser) in candidates) {
            val res = runCatching {
                val body = executeGetBodyStrict(client, url)
                parser(body) ?: throw IOException("接口返回数据格式不完整 ($url)")
            }
            val parsed = res.getOrNull()
            if (parsed != null) {
                return if (fallbackNote.isNotEmpty()) parsed.copy(note = fallbackNote) else parsed
            }
            lastError = res.exceptionOrNull()
        }
        throw (lastError ?: IOException("HTTPS 出口探测全部失败"))
    }

    fun fetchTrustScore(ip: String, client: OkHttpClient): Int? {
        if (ip.isBlank()) return null
        return runCatching {
            client.newCall(
                Request.Builder().url("https://ip.net.coffee/api/ip/lookup/$ip").build()
            ).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val body = HttpSecurity.readBoundedString(resp, 256L * 1024L)
                val obj = JsonParser.parseString(body).asJsonObject
                val score = obj.get("trust_score")
                    ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }
                    ?.asInt
                    ?: return null
                if (score in 0..100) score else null
            }
        }.getOrNull()
    }

    fun queryDirectBaselineIp(overrideUrl: String): String {
        val trimmed = overrideUrl.trim()
        if (isCustomGeoOverride(trimmed)) {
            return queryIpApiOnly(directHttpClient, trimmed).orEmpty()
        }
        val candidates = listOf(
            "https://4.ipw.cn" to ::parsePlainIpGeoInfo,
            "https://api.ipify.org" to ::parsePlainIpGeoInfo,
            "https://ipwho.is/" to ::parseIpWhoIsGeoInfo,
            "https://api.ip.sb/geoip" to ::parseIpSbGeoInfo
        )
        for ((url, parser) in candidates) {
            val ip = runCatching {
                executeGetBody(directHttpClient, url)?.let { body -> parser(body)?.publicIp }
            }.getOrNull()
            if (!ip.isNullOrBlank()) return ip
        }
        return ""
    }

    fun evaluatePurity(geo: ExitGeoInfo, hasPersonalKey: Boolean): EvaluatedIpPurity {
        val asn = geo.asn
        val baseDecision = IpPurity.decide(hosting = geo.hosting, proxy = geo.proxy)
        val suffix = buildString {
            if (asn.isNotBlank()) append("（$asn）")
            if (geo.note.isNotBlank()) append(" · ${geo.note}")
        }
        val reason = when (baseDecision.purity) {
            IpPurity.RESIDENTIAL ->
                "住宅 / ISP 线路（非托管机房、非已知代理$suffix）"
            IpPurity.DATACENTER -> {
                val flags = buildList {
                    if (geo.hosting == true) add("托管/机房 (hosting=true)")
                    if (geo.proxy == true) add("已知代理/VPN (proxy=true)")
                }.joinToString(" · ")
                "${flags.ifBlank { "托管/机房线路" }}$suffix"
            }
            IpPurity.UNKNOWN -> {
                if (geo.note.isNotBlank()) {
                    "${geo.note}$suffix"
                } else if (!hasPersonalKey) {
                    "已使用全 HTTPS 基础定位（未校验住宅/机房风险；可在 AI 防封护盾填入个人 iplocate.io API Key 解锁）"
                } else {
                    "未能获取托管与代理风险标记$suffix"
                }
            }
        }
        return EvaluatedIpPurity(purity = baseDecision.purity, reason = reason, asn = asn)
    }

    fun probeSocksReachable(host: String, port: Int): Boolean {
        return try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(host, port), 1500)
                true
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun fetchJsonObjectStrict(client: OkHttpClient, url: String): JsonObject {
        val body = executeGetBodyStrict(client, url)
        val obj = JsonParser.parseString(body).asJsonObject
        if (obj.optString("status") == "fail") {
            val reason = obj.optString("message").ifBlank { "查询失败" }
            throw IOException("出口定位返回失败: $reason")
        }
        return obj
    }

    private fun executeGetBodyStrict(client: OkHttpClient, url: String): String {
        val req = Request.Builder().url(url).header("Accept", "application/json").build()
        return client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("HTTPS 探测失败: HTTP ${resp.code}")
            HttpSecurity.readBoundedString(resp, 512L * 1024L)
        }
    }

    private fun executeGetBody(client: OkHttpClient, url: String): String? {
        return try {
            val req = Request.Builder().url(url).build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) null
                else HttpSecurity.readBoundedString(resp, 256L * 1024L)
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun queryIpApiOnly(client: OkHttpClient, url: String): String? {
        return try {
            val body = executeGetBody(client, url) ?: return null
            val trimmed = body.trim()
            if (trimmed.startsWith("{")) {
                val obj = JsonParser.parseString(trimmed).asJsonObject
                if (obj.optString("status") == "fail") return null
                obj.optString("query").ifBlank { obj.optString("ip") }.takeIf { it.isNotBlank() }
            } else {
                parsePlainIpGeoInfo(trimmed)?.publicIp?.takeIf { it.isNotBlank() }
            }
        } catch (_: Exception) {
            null
        }
    }

    companion object {
        const val DEFAULT_HTTPS_GEO_URL = "https://ipwho.is/"
        const val IPLOCATE_API_URL = "https://iplocate.io/api/lookup"
        private const val LEGACY_IP_API_URL = "http://ip-api.com/json"

        fun JsonObject.optString(key: String, default: String = ""): String {
            val el = get(key) ?: return default
            return if (el.isJsonPrimitive) el.asString else default
        }

        fun JsonObject.optBoolean(key: String): Boolean? {
            val el = get(key) ?: return null
            return if (el.isJsonPrimitive) runCatching { el.asBoolean }.getOrNull() else null
        }

        fun JsonObject.optInt(key: String): Int? {
            val el = get(key) ?: return null
            return if (el.isJsonPrimitive && el.asJsonPrimitive.isNumber) runCatching { el.asInt }.getOrNull() else null
        }

        fun parseIpApiGeoInfo(obj: JsonObject): ExitGeoInfo {
            val publicIp = obj.optString("query").ifBlank { obj.optString("ip") }
            return ExitGeoInfo(
                publicIp = publicIp,
                country = obj.optString("country"),
                countryCode = obj.optString("countryCode").ifBlank { obj.optString("country_code") },
                region = obj.optString("regionName").ifBlank { obj.optString("region") },
                city = obj.optString("city"),
                timezone = obj.optString("timezone"),
                isp = obj.optString("isp"),
                asn = obj.optString("as"),
                hosting = obj.optBoolean("hosting"),
                proxy = obj.optBoolean("proxy")
            )
        }

        fun parseIpLocateGeoInfo(body: String): ExitGeoInfo? {
            val obj = runCatching { JsonParser.parseString(body).asJsonObject }.getOrNull() ?: return null
            val ip = obj.optString("ip").trim()
            if (ip.isEmpty()) return null
            val asnObj = obj.get("asn")?.takeIf { it.isJsonObject }?.asJsonObject
            val asnCode = asnObj?.optString("asn").orEmpty().let { raw ->
                when {
                    raw.isBlank() -> ""
                    raw.startsWith("AS", ignoreCase = true) -> raw.uppercase()
                    else -> "AS$raw"
                }
            }
            val asnName = asnObj?.optString("name").orEmpty().ifBlank { asnObj?.optString("domain").orEmpty() }
            val asnDisplay = listOf(asnCode, asnName).filter { it.isNotBlank() }.joinToString(" ")
            val companyObj = obj.get("company")?.takeIf { it.isJsonObject }?.asJsonObject
            val isp = companyObj?.optString("name").orEmpty().ifBlank { asnName }
            val privacyObj = obj.get("privacy")?.takeIf { it.isJsonObject }?.asJsonObject
            val isHosting = privacyObj?.optBoolean("is_hosting")
            val isDatacenter = privacyObj?.optBoolean("is_datacenter")
            val isProxy = privacyObj?.optBoolean("is_proxy")
            val isVpn = privacyObj?.optBoolean("is_vpn")
            val isTor = privacyObj?.optBoolean("is_tor")
            val hosting = when {
                isHosting == true || isDatacenter == true -> true
                isHosting == false || isDatacenter == false -> false
                else -> null
            }
            val proxy = when {
                isProxy == true || isVpn == true || isTor == true -> true
                isProxy == false && (isVpn != true) && (isTor != true) -> false
                else -> null
            }
            return ExitGeoInfo(
                publicIp = ip,
                country = obj.optString("country"),
                countryCode = obj.optString("country_code"),
                region = obj.optString("subdivision").ifBlank { obj.optString("region") },
                city = obj.optString("city"),
                timezone = obj.optString("time_zone").ifBlank { obj.optString("timezone") },
                isp = isp,
                asn = asnDisplay,
                hosting = hosting,
                proxy = proxy
            )
        }

        fun parseIpWhoIsGeoInfo(body: String): ExitGeoInfo? {
            val obj = runCatching { JsonParser.parseString(body).asJsonObject }.getOrNull() ?: return null
            if (obj.optBoolean("success") == false) return null
            val ip = obj.optString("ip").trim()
            if (ip.isEmpty()) return null
            val conn = obj.get("connection")?.takeIf { it.isJsonObject }?.asJsonObject
            val asnNum = conn?.optInt("asn")
            val asn = if (asnNum != null && asnNum > 0) "AS$asnNum" else ""
            val isp = conn?.optString("isp").orEmpty().ifBlank { conn?.optString("org").orEmpty() }
            val tzElem = obj.get("timezone")
            val timezone = when {
                tzElem != null && tzElem.isJsonObject -> tzElem.asJsonObject.optString("id")
                tzElem != null && tzElem.isJsonPrimitive -> tzElem.asString
                else -> ""
            }
            return ExitGeoInfo(
                publicIp = ip,
                country = obj.optString("country"),
                countryCode = obj.optString("country_code"),
                region = obj.optString("region"),
                city = obj.optString("city"),
                timezone = timezone,
                isp = isp,
                asn = asn,
                hosting = null,
                proxy = null
            )
        }

        fun parseIpSbGeoInfo(body: String): ExitGeoInfo? {
            val obj = runCatching { JsonParser.parseString(body).asJsonObject }.getOrNull() ?: return null
            val ip = obj.optString("ip").trim()
            if (ip.isEmpty()) return null
            val asnNum = obj.optInt("asn")
            val asn = if (asnNum != null && asnNum > 0) "AS$asnNum" else ""
            val isp = obj.optString("isp").ifBlank { obj.optString("organization") }
            return ExitGeoInfo(
                publicIp = ip,
                country = obj.optString("country"),
                countryCode = obj.optString("country_code"),
                region = obj.optString("region"),
                city = obj.optString("city"),
                timezone = obj.optString("timezone"),
                isp = isp,
                asn = asn,
                hosting = null,
                proxy = null
            )
        }

        fun parsePlainIpGeoInfo(body: String): ExitGeoInfo? {
            val ip = body.trim()
            if (ip.isEmpty() || ip.length > 64 || ip.any { it.isWhitespace() }) return null
            val isIpv4 = ip.matches(Regex("^\\d{1,3}(\\.\\d{1,3}){3}$"))
            val isIpv6 = ip.contains(':') && ip.all { it in "0123456789abcdefABCDEF:" }
            if (!isIpv4 && !isIpv6) return null
            return ExitGeoInfo(publicIp = ip)
        }
    }
}
