package com.iproxy.app.core.util

import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.Locale

/**
 * 通用格式化与编解码工具
 */
object FormatUtils {

    /**
     * 格式化字节数为人类可读字符串（B / KB / MB / GB / TB）
     */
    fun formatBytes(bytes: Long): String {
        if (bytes <= 0L) return "0 B"
        val units = arrayOf("B", "KB", "MB", "GB", "TB")
        var value = bytes.toDouble()
        var index = 0
        while (value >= 1024.0 && index < units.lastIndex) {
            value /= 1024.0
            index++
        }
        return if (index == 0) {
            "${bytes} B"
        } else {
            String.format(Locale.US, "%.2f %s", value, units[index])
        }
    }

    /**
     * 格式化实时网速（B/s / KB/s / MB/s）
     */
    fun formatSpeed(bytesPerSec: Long): String = "${formatBytes(bytesPerSec.coerceAtLeast(0L))}/s"

    /**
     * 格式化连接时长（HH:MM:SS）
     */
    fun formatDuration(durationMs: Long): String {
        val totalSec = (durationMs / 1000L).coerceAtLeast(0L)
        val hours = totalSec / 3600L
        val minutes = (totalSec % 3600L) / 60L
        val seconds = totalSec % 60L
        return String.format(Locale.US, "%02d:%02d:%02d", hours, minutes, seconds)
    }

    /**
     * 安全 Base64 解码：自动兼容标准、URL-Safe、缺失填充 '=' 与空白字符
     */
    fun decodeBase64Safe(raw: String): String? {
        val cleaned = raw.trim()
            .replace("\r", "")
            .replace("\n", "")
            .replace(" ", "")
        if (cleaned.isEmpty()) return null
        val normalized = cleaned
            .replace('-', '+')
            .replace('_', '/')
            .let { str ->
                val rem = str.length % 4
                if (rem == 0) str else str + "=".repeat(4 - rem)
            }
        return runCatching {
            String(Base64.getDecoder().decode(normalized), StandardCharsets.UTF_8)
        }.getOrNull()
    }

    /**
     * 标准 Base64 编码（无换行）
     */
    fun encodeBase64(raw: String): String {
        return Base64.getEncoder().encodeToString(raw.toByteArray(StandardCharsets.UTF_8))
    }

    /**
     * URL-Safe Base64 编码（无填充）
     */
    fun encodeBase64UrlNoPad(raw: String): String {
        return Base64.getUrlEncoder().withoutPadding()
            .encodeToString(raw.toByteArray(StandardCharsets.UTF_8))
    }

    fun urlDecode(raw: String): String {
        return runCatching {
            URLDecoder.decode(raw, StandardCharsets.UTF_8.name())
        }.getOrDefault(raw)
    }

    fun urlEncode(raw: String): String {
        return runCatching {
            URLEncoder.encode(raw, StandardCharsets.UTF_8.name()).replace("+", "%20")
        }.getOrDefault(raw)
    }

    /**
     * 判断是否为纯 IPv4 或 IPv6 字面量
     */
    fun isIpLiteral(host: String): Boolean {
        val trimmed = host.trim().removePrefix("[").removeSuffix("]")
        val ipv4 = Regex("""^(\d{1,3}\.){3}\d{1,3}$""")
        if (ipv4.matches(trimmed)) {
            return trimmed.split('.').all { it.toIntOrNull()?.let { n -> n in 0..255 } == true }
        }
        return trimmed.contains(':') && trimmed.all {
            it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' || it == ':' || it == '.'
        }
    }

    /**
     * 安全格式化主机与端口（IPv6 自动加上方括号）
     */
    fun formatHostPort(host: String, port: Int): String {
        val clean = host.trim().removePrefix("[").removeSuffix("]")
        return if (clean.contains(':')) "[$clean]:$port" else "$clean:$port"
    }

    /**
     * 脱敏节点域名或 IP 供日志输出，避免导出日志时泄漏真实节点服务器地址。
     */
    fun maskHostForLog(host: String): String {
        val clean = host.trim().removePrefix("[").removeSuffix("]")
        if (clean.isEmpty()) return ""
        if (isIpLiteral(clean)) {
            return if (clean.contains(':')) {
                val prefix = clean.split(':').filter { it.isNotEmpty() }.take(2).joinToString(":")
                if (prefix.isEmpty()) "***" else "$prefix:***"
            } else {
                val parts = clean.split('.')
                if (parts.size == 4) "${parts[0]}.${parts[1]}.*.*" else "***"
            }
        }
        val labels = clean.split('.').filter { it.isNotEmpty() }
        return if (labels.size >= 2) {
            "${labels.first().take(2)}***.${labels.last()}"
        } else {
            "${clean.take(2)}***"
        }
    }

    /**
     * 脱敏 URL 中的路径与查询参数，保留协议与主域名便于排错。
     */
    fun maskUrlForLog(rawUrl: String): String {
        return runCatching {
            val uri = URI(rawUrl.trim())
            val scheme = uri.scheme?.takeIf { it.isNotBlank() } ?: return@runCatching "***"
            val host = uri.host?.takeIf { it.isNotBlank() } ?: return@runCatching "$scheme://***"
            val portPart = if (uri.port > 0) ":${uri.port}" else ""
            "$scheme://$host$portPart/***"
        }.getOrDefault("***")
    }

    private val SHARE_URI_REGEX =
        Regex("""\b(vless|vmess|trojan|ss|hysteria2|hy2|wireguard|wg|masque)://\S+""", RegexOption.IGNORE_CASE)
    private val URL_USERINFO_REGEX = Regex("""(https?://)[^\s/@]+@""", RegexOption.IGNORE_CASE)
    private val URL_QUERY_REGEX = Regex("""(\?[^\s#]+)""")
    private val UUID_REGEX =
        Regex("""\b([0-9a-fA-F]{8})-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}\b""")

    /**
     * 自动清理日志消息中的节点分享链接、URL 账密、查询令牌与 UUID 凭据。
     */
    fun redactSensitiveText(text: String): String {
        if (text.isEmpty()) return text
        return text
            .replace(SHARE_URI_REGEX) { "${it.groupValues[1].lowercase()}://[redacted]" }
            .replace(URL_USERINFO_REGEX) { "${it.groupValues[1]}***@" }
            .replace(URL_QUERY_REGEX, "?***")
            .replace(UUID_REGEX) { "${it.groupValues[1]}-****" }
    }
}
