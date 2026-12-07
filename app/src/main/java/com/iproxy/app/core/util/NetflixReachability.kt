package com.iproxy.app.core.util

import com.iproxy.app.core.util.HttpSecurity.hardenHttpsRedirects
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.TimeUnit

/** A website response is useful for diagnosis, but does not prove catalog or playback access. */
data class NetflixReachability(
    val httpStatus: Int,
    val elapsedMs: Long,
    val nodeId: String
) {
    val summary: String get() = when (httpStatus) {
        in 200..399 -> "Netflix 网站已响应（${elapsedMs} ms）；影片播放仍需实际验证"
        in 400..499 -> "Netflix 网站返回 HTTP $httpStatus；可能限制当前出口，影片播放未验证"
        else -> "Netflix 网站返回 HTTP $httpStatus；请检查节点后重试，影片播放未验证"
    }
}

object NetflixSiteProbe {
    fun check(socksPort: Int, nodeId: String): NetflixReachability {
        val client = OkHttpClient.Builder()
            .proxy(Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", socksPort)))
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .followRedirects(false)
            .hardenHttpsRedirects()
            .build()
        val started = System.currentTimeMillis()
        return client.newCall(Request.Builder().url("https://www.netflix.com/").build()).execute().use { response ->
            NetflixReachability(response.code, System.currentTimeMillis() - started, nodeId)
        }
    }
}
