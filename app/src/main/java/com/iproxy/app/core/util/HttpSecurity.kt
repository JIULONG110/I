package com.iproxy.app.core.util

import okhttp3.OkHttpClient
import okhttp3.Response
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.security.MessageDigest

/**
 * HTTP 与文件完整性安全辅助工具：
 * 1. 禁止 HTTPS 请求在跳转链中降级到明文 HTTP；
 * 2. 有界读取响应体避免超大畸形响应导致 OOM；
 * 3. 流式计算文件 SHA-256 摘要，避免大文件一次性读入堆内存。
 */
object HttpSecurity {

    private val HEX_CHARS = "0123456789abcdef".toCharArray()
    private val REDIRECT_CODES = setOf(300, 301, 302, 303, 307, 308)

    /**
     * 强化 OkHttp 重定向策略：允许 HTTPS -> HTTPS 跳转，
     * 坚决拦截任何 HTTPS -> HTTP 跨协议降级跳转。
     */
    fun OkHttpClient.Builder.hardenHttpsRedirects(): OkHttpClient.Builder {
        followSslRedirects(false)
        addInterceptor { chain ->
            val request = chain.request()
            val response = chain.proceed(request)
            if (response.request.isHttps && response.code in REDIRECT_CODES) {
                val location = response.header("Location")
                val target = location?.let { response.request.url.resolve(it) }
                if (target != null && !target.isHttps) {
                    response.close()
                    throw IOException("出于安全策略已阻止 HTTPS 降级跳转至明文 HTTP")
                }
            }
            response
        }
        return this
    }

    /**
     * 读取有大小上限的 UTF-8 文本响应体，避免恶意超大响应拖垮内存。
     */
    fun readBoundedString(response: Response, maxBytes: Long): String {
        val declared = response.body.contentLength()
        if (declared > maxBytes) {
            error("响应内容过大（${declared / (1024 * 1024)} MB），超过安全上限")
        }
        val buffer = ByteArray(16 * 1024)
        val out = ByteArrayOutputStream()
        var total = 0L
        response.body.byteStream().use { input ->
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                total += read
                if (total > maxBytes) {
                    error("响应内容超过安全上限（${maxBytes / (1024 * 1024)} MB），已中止读取")
                }
                out.write(buffer, 0, read)
            }
        }
        return out.toString(Charsets.UTF_8.name())
    }

    /**
     * 计算文件 SHA-256 小写十六进制摘要（流式 64KB 缓冲）。
     */
    fun sha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        FileInputStream(file).use { input ->
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        val bytes = digest.digest()
        val chars = CharArray(bytes.size * 2)
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and 0xFF
            chars[i * 2] = HEX_CHARS[v ushr 4]
            chars[i * 2 + 1] = HEX_CHARS[v and 0x0F]
        }
        return String(chars)
    }
}
