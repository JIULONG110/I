package com.iproxy.app.data.repository

import android.content.Context
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.iproxy.app.core.util.CoreLogBuffer
import com.iproxy.app.core.util.HttpSecurity
import com.iproxy.app.data.local.AppStorage
import com.iproxy.app.service.IVpnService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.FileInputStream

/**
 * 规则库（geoip.dat / geosite.dat）下载与 SHA-256 强制验签更新器。
 */
internal class GeoAssetUpdater(
    private val context: Context,
    private val storage: AppStorage,
    private val httpClient: OkHttpClient
) {

    suspend fun updateGeoDatabases(): Result<GeoDbUpdateInfo> =
        updateGeoDatabasesFromSources(
            baseDownloadUrls = listOf(
                "https://github.com",
                "https://ghproxy.net/https://github.com",
                "https://gh-proxy.com/https://github.com"
            ),
            apiLatestUrl = "https://api.github.com/repos/Loyalsoldier/v2ray-rules-dat/releases/latest",
            files = listOf(
                GeoDbFile("geoip.dat", GEOIP_MIN_SIZE_BYTES),
                GeoDbFile("geosite.dat", GEOSITE_MIN_SIZE_BYTES)
            )
        )

    suspend fun updateGeoDatabasesFromSources(
        baseDownloadUrls: List<String>,
        apiLatestUrl: String = "https://api.github.com/repos/Loyalsoldier/v2ray-rules-dat/releases/latest",
        files: List<GeoDbFile> = listOf(
            GeoDbFile("geoip.dat", GEOIP_MIN_SIZE_BYTES),
            GeoDbFile("geosite.dat", GEOSITE_MIN_SIZE_BYTES)
        ),
        targetDirOverride: File? = null
    ): Result<GeoDbUpdateInfo> = withContext(Dispatchers.IO) {
        runCatching {
            require(baseDownloadUrls.isNotEmpty()) { "未配置可用的规则库下载源" }
            val dir = targetDirOverride?.apply { mkdirs() } ?: IVpnService.ensureXrayAssetsDirectory(context)
            val staged = files.map { file -> file to File(dir, "${file.name}.tmp") }
            try {
                val metadata = fetchLatestGeoDbMetadata(apiLatestUrl)
                val pinnedTag = metadata.tag.ifBlank {
                    resolveLatestTagFromRedirect(baseDownloadUrls.first())
                }
                val releasePathPrefix = if (pinnedTag.isNotBlank()) {
                    "$GEO_REPO_PATH/releases/download/$pinnedTag"
                } else {
                    "$GEO_REPO_PATH/releases/latest/download"
                }
                val observedTag = staged.map { (file, tmp) ->
                    downloadGeoDbFile(
                        file = file,
                        tmp = tmp,
                        baseDownloadUrls = baseDownloadUrls,
                        releasePathPrefix = releasePathPrefix,
                        trustedApiSha256 = metadata.sha256ByFile[file.name]
                    )
                }.firstOrNull { it.isNotBlank() } ?: pinnedTag
                staged.forEach { (file, tmp) ->
                    val target = File(dir, file.name)
                    if (!tmp.renameTo(target)) {
                        tmp.copyTo(target, overwrite = true)
                        tmp.delete()
                    }
                }
                val info = GeoDbUpdateInfo(tag = observedTag, updatedAtMs = System.currentTimeMillis())
                runCatching { storage.setGeoDbLastUpdatedAtSync(info.updatedAtMs) }
                CoreLogBuffer.i("GeoData", "GeoIP 与 GeoSite 规则库已通过 SHA-256 校验并更新 (${info.tag.ifBlank { "latest" }})")
                info
            } catch (e: Throwable) {
                staged.forEach { (_, tmp) -> tmp.delete() }
                throw e
            }
        }
    }

    private suspend fun downloadGeoDbFile(
        file: GeoDbFile,
        tmp: File,
        baseDownloadUrls: List<String>,
        releasePathPrefix: String,
        trustedApiSha256: String?
    ): String {
        val upstreamBase = baseDownloadUrls.first()
        val upstreamSha256 = trustedApiSha256 ?: fetchGeoChecksum(upstreamBase, releasePathPrefix, file.name)
        var lastFailure = ""
        var observedTag = ""
        for (baseUrl in baseDownloadUrls) {
            val fileUrl = "$baseUrl/$releasePathPrefix/${file.name}"
            repeat(GEO_DOWNLOAD_ATTEMPTS_PER_SOURCE) { attempt ->
                try {
                    val req = Request.Builder().url(fileUrl).build()
                    httpClient.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) error("下载 ${file.name} 失败: HTTP ${resp.code}")
                        if (observedTag.isBlank()) observedTag = extractGeoDbTag(resp)
                        tmp.outputStream().use { out ->
                            val buf = ByteArray(16 * 1024)
                            var total = 0L
                            val input = resp.body.byteStream()
                            while (true) {
                                val read = input.read(buf)
                                if (read < 0) break
                                total += read
                                if (total > MAX_GEO_DB_BYTES) error("${file.name} 下载体积超过上限")
                                out.write(buf, 0, read)
                            }
                        }
                    }
                    validateGeoDbFile(file, tmp)
                    val expectedSha256 = if (!upstreamSha256.isNullOrBlank()) {
                        upstreamSha256
                    } else {
                        val sourceHash = fetchGeoChecksum(baseUrl, releasePathPrefix, file.name)
                            ?: error("无法获取 ${file.name}.sha256sum 校验文件，已拒绝未经完整性校验的规则库")
                        val altMirrorHashes = baseDownloadUrls
                            .filter { it != baseUrl && it != upstreamBase }
                            .mapNotNull { alt -> fetchGeoChecksum(alt, releasePathPrefix, file.name) }
                        if (altMirrorHashes.any { !it.equals(sourceHash, ignoreCase = true) }) {
                            error("镜像源 ${file.name}.sha256sum 摘要不一致，存在篡改或版本漂移风险")
                        }
                        sourceHash
                    }
                    val actualSha256 = HttpSecurity.sha256Hex(tmp)
                    if (!actualSha256.equals(expectedSha256, ignoreCase = true)) {
                        error("${file.name} SHA-256 校验失败（预期 ${expectedSha256.take(12)}，实际 ${actualSha256.take(12)}）")
                    }
                    CoreLogBuffer.i("GeoData", "${file.name} 已下载并校验 SHA-256 (${tmp.length()} 字节，源: $fileUrl)")
                    return observedTag
                } catch (e: Throwable) {
                    lastFailure = e.message ?: e.javaClass.simpleName
                    tmp.delete()
                    if (attempt + 1 < GEO_DOWNLOAD_ATTEMPTS_PER_SOURCE) delay(GEO_DOWNLOAD_RETRY_DELAY_MS)
                }
            }
        }
        error("下载 ${file.name} 失败：$lastFailure")
    }

    private fun fetchGeoChecksum(
        baseUrl: String,
        releasePathPrefix: String,
        fileName: String
    ): String? {
        val url = "$baseUrl/$releasePathPrefix/$fileName.sha256sum"
        return runCatching {
            val req = Request.Builder().url(url).build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val text = HttpSecurity.readBoundedString(resp, 16_384L)
                parseSha256Sum(text, fileName)
            }
        }.getOrNull()
    }

    private fun validateGeoDbFile(file: GeoDbFile, tmp: File) {
        if (tmp.length() < file.minSizeBytes) error("${file.name} 下载不完整（${tmp.length()} 字节）")
        FileInputStream(tmp).use { input ->
            if (input.read() != 0x0A) error("${file.name} 内容异常：不是有效的规则库文件")
        }
    }

    private fun extractGeoDbTag(resp: Response): String {
        var current: Response? = resp
        while (current != null) {
            extractTagFromGeoUrl(current.request.url.toString())
                .takeIf { it.isNotBlank() }?.let { return it }
            current.header("Location")?.let { location ->
                extractTagFromGeoUrl(location).takeIf { it.isNotBlank() }?.let { return it }
            }
            current = current.priorResponse
        }
        return ""
    }

    private fun extractTagFromGeoUrl(url: String): String {
        for (marker in listOf("/releases/download/", "/releases/tag/")) {
            val idx = url.indexOf(marker)
            if (idx >= 0) {
                val tag = url.substring(idx + marker.length).split("/").firstOrNull().orEmpty()
                if (tag.isNotBlank() && tag != "geoip.dat" && tag != "geosite.dat") {
                    return tag
                }
            }
        }
        return ""
    }

    private fun resolveLatestTagFromRedirect(upstreamBaseUrl: String): String {
        return runCatching {
            val req = Request.Builder()
                .url("$upstreamBaseUrl/$GEO_REPO_PATH/releases/latest")
                .head()
                .build()
            httpClient.newCall(req).execute().use { resp ->
                extractGeoDbTag(resp)
            }
        }.getOrDefault("")
    }

    private fun fetchLatestGeoDbMetadata(apiLatestUrl: String): GeoReleaseMetadata {
        return runCatching {
            val req = Request.Builder()
                .url(apiLatestUrl)
                .header("Accept", "application/vnd.github+json")
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return GeoReleaseMetadata()
                val body = HttpSecurity.readBoundedString(resp, 512L * 1024L)
                val obj = JsonParser.parseString(body).asJsonObject
                val tag = obj.get("tag_name")
                    ?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
                val digests = linkedMapOf<String, String>()
                val assetsArr = obj.get("assets")?.takeIf { it.isJsonArray }?.asJsonArray
                assetsArr?.forEach { elem ->
                    if (!elem.isJsonObject) return@forEach
                    val assetObj = elem.asJsonObject
                    val name = assetObj.optStringSafe("name")
                    val digest = assetObj.optStringSafe("digest")
                    if (name.isNotBlank() && digest.startsWith("sha256:", ignoreCase = true)) {
                        val hex = digest.substringAfter(':').trim().lowercase()
                        if (SHA256_HEX_REGEX.matches(hex)) {
                            digests[name] = hex
                        }
                    }
                }
                GeoReleaseMetadata(tag = tag, sha256ByFile = digests)
            }
        }.getOrDefault(GeoReleaseMetadata())
    }

    private fun JsonObject.optStringSafe(key: String): String {
        val el = get(key) ?: return ""
        return if (el.isJsonPrimitive) el.asString else ""
    }

    companion object {
        private const val GEO_REPO_PATH = "Loyalsoldier/v2ray-rules-dat"
        private const val GEOIP_MIN_SIZE_BYTES = 1_000_000L
        private const val GEOSITE_MIN_SIZE_BYTES = 2_000_000L
        private const val MAX_GEO_DB_BYTES = 64L * 1024L * 1024L
        private const val GEO_DOWNLOAD_ATTEMPTS_PER_SOURCE = 2
        private const val GEO_DOWNLOAD_RETRY_DELAY_MS = 1_000L
        private val SHA256_HEX_REGEX = Regex("^[0-9a-fA-F]{64}$")
        private val SHA256_SUM_LINE_REGEX = Regex("^([0-9a-fA-F]{64})\\s+\\*?(.+)$")

        fun parseSha256Sum(content: String, expectedFileName: String): String? {
            val lines = content.lines().map { it.trim() }.filter { it.isNotEmpty() }
            for (line in lines) {
                val match = SHA256_SUM_LINE_REGEX.matchEntire(line) ?: continue
                val hex = match.groupValues[1].lowercase()
                val filePart = match.groupValues[2].substringAfterLast('/').trim()
                if (filePart == expectedFileName) {
                    return hex
                }
            }
            return null
        }
    }
}
