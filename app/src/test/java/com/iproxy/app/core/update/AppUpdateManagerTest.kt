package com.iproxy.app.core.update

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AppUpdateManagerTest {

    @Test
    fun `release trust anchor rejects missing or unexpected signer`() {
        val cert = "A".repeat(64)
        assertFalse(AppUpdateManager.signerMatchesTrustAnchor(emptySet(), cert))
        assertFalse(AppUpdateManager.signerMatchesTrustAnchor(setOf("B".repeat(64)), cert))
        assertTrue(AppUpdateManager.signerMatchesTrustAnchor(setOf(cert), cert))
    }

    @Test
    fun `isRemoteVersionNewer handles semver comparisons accurately`() {
        assertTrue(AppUpdateManager.isRemoteVersionNewer("v1.0.1", "1.0.0"))
        assertTrue(AppUpdateManager.isRemoteVersionNewer("1.1.0", "1.0.9"))
        assertTrue(AppUpdateManager.isRemoteVersionNewer("V2.0.0", "1.9.9"))
        assertTrue(AppUpdateManager.isRemoteVersionNewer("v1.0.1", "1.0.1-rc1"))

        assertFalse(AppUpdateManager.isRemoteVersionNewer("v1.0.0", "1.0.0"))
        assertFalse(AppUpdateManager.isRemoteVersionNewer("v0.9.9", "1.0.0"))
        assertFalse(AppUpdateManager.isRemoteVersionNewer("v1.0.0-beta", "1.0.0"))
    }

    @Test
    fun `selectBestApkAsset prefers signed release and avoids x86 matching x86_64`() {
        val assets = listOf(
            ReleaseAsset("app-arm64-v8a-release-unsigned.apk", "https://example.com/unsigned.apk", 100),
            ReleaseAsset("app-arm64-v8a-debug.apk", "https://example.com/v8-debug.apk", 300),
            ReleaseAsset("app-arm64-v8a-release.apk", "https://example.com/v8-release.apk", 200),
            ReleaseAsset("app-x86_64-release.apk", "https://example.com/x64-release.apk", 210),
            ReleaseAsset("app-universal-release.apk", "https://example.com/uni-release.apk", 400)
        )

        val pickedArm64 = AppUpdateManager.selectBestApkAsset(assets, arrayOf("arm64-v8a", "armeabi-v7a"))
        assertEquals("app-arm64-v8a-release.apk", pickedArm64?.name)

        // 32-bit x86 device must NOT match app-x86_64-release.apk
        val pickedX86 = AppUpdateManager.selectBestApkAsset(assets, arrayOf("x86"))
        assertEquals("app-universal-release.apk", pickedX86?.name)

        // Debug APKs use a separate key and must never be offered as an in-app update.
        val debugOnlyAssets = listOf(
            ReleaseAsset("app-arm64-v8a-release-unsigned.apk", "https://example.com/unsigned.apk", 100),
            ReleaseAsset("app-arm64-v8a-debug.apk", "https://example.com/v8-debug.apk", 300)
        )
        assertNull(AppUpdateManager.selectBestApkAsset(debugOnlyAssets, arrayOf("arm64-v8a")))

        val onlyUnsigned = listOf(
            ReleaseAsset("app-arm64-v8a-release-unsigned.apk", "https://example.com/u.apk", 100)
        )
        assertNull(AppUpdateManager.selectBestApkAsset(onlyUnsigned, arrayOf("arm64-v8a")))
    }

    @Test
    fun `evaluateInstallCompatibility detects signature mismatch downgrade and package conflict`() {
        val certA = "AA11223344556677889900AABBCCDDEEFF"
        val certB = "FF00112233445566778899AABBCCDDEE11"

        val compatible = AppUpdateManager.evaluateInstallCompatibility(
            ApkCompatibilityInput(
                targetPackageName = "com.iproxy.app",
                currentPackageName = "com.iproxy.app",
                targetVersionCode = 104,
                currentVersionCode = 103,
                targetSignersSha256 = setOf(certA),
                currentSignersSha256 = setOf(certA)
            )
        )
        assertEquals(ApkCompatibilityResult.Compatible, compatible)

        val mismatch = AppUpdateManager.evaluateInstallCompatibility(
            ApkCompatibilityInput(
                targetPackageName = "com.iproxy.app",
                currentPackageName = "com.iproxy.app",
                targetVersionCode = 103,
                currentVersionCode = 101,
                targetSignersSha256 = setOf(certB),
                currentSignersSha256 = setOf(certA)
            )
        )
        assertTrue(mismatch is ApkCompatibilityResult.SignatureMismatch)

        val downgrade = AppUpdateManager.evaluateInstallCompatibility(
            ApkCompatibilityInput(
                targetPackageName = "com.iproxy.app",
                currentPackageName = "com.iproxy.app",
                targetVersionCode = 101,
                currentVersionCode = 103,
                targetSignersSha256 = setOf(certA),
                currentSignersSha256 = setOf(certA)
            )
        )
        assertTrue(downgrade is ApkCompatibilityResult.Invalid)

        val wrongPkg = AppUpdateManager.evaluateInstallCompatibility(
            ApkCompatibilityInput(
                targetPackageName = "com.other.app",
                currentPackageName = "com.iproxy.app",
                targetVersionCode = 104,
                currentVersionCode = 103,
                targetSignersSha256 = setOf(certA),
                currentSignersSha256 = setOf(certA)
            )
        )
        assertTrue(wrongPkg is ApkCompatibilityResult.Invalid)

        val unsigned = AppUpdateManager.evaluateInstallCompatibility(
            ApkCompatibilityInput(
                targetPackageName = "com.iproxy.app",
                currentPackageName = "com.iproxy.app",
                targetVersionCode = 104,
                currentVersionCode = 103,
                targetSignersSha256 = emptySet(),
                currentSignersSha256 = setOf(certA)
            )
        )
        assertTrue(unsigned is ApkCompatibilityResult.Invalid)
    }

    @Test
    fun `buildFallbackUpdateInfo 用 tag 拼出可下载的更新信息`() {
        val info = AppUpdateManager.buildFallbackUpdateInfo("v1.0.36", "1.0.35", arrayOf("arm64-v8a"))
        assertEquals("v1.0.36", info?.tagName)
        assertEquals("1.0.36", info?.versionName)
        assertEquals("app-arm64-v8a-release.apk", info?.apkAsset?.name)
        assertEquals(
            "https://github.com/JIULONG110/I/releases/download/v1.0.36/app-arm64-v8a-release.apk",
            info?.apkAsset?.downloadUrl
        )

        // 不是新版就不返回更新
        assertNull(AppUpdateManager.buildFallbackUpdateInfo("v1.0.36", "1.0.36", arrayOf("arm64-v8a")))
        assertNull(AppUpdateManager.buildFallbackUpdateInfo("v1.0.35", "1.0.36", arrayOf("arm64-v8a")))

        // x86 设备拿到真的 x86 包，而不是 x86_64 的包
        val x86 = AppUpdateManager.buildFallbackUpdateInfo("v1.0.36", "1.0.35", arrayOf("x86"))
        assertEquals("app-x86-release.apk", x86?.apkAsset?.name)
    }

    @Test
    fun `extractTagFromRedirectUrl strips query and fragment and buildDownloadSources appends mirrors`() {
        assertEquals(
            "v1.0.38",
            AppUpdateManager.extractTagFromRedirectUrl("https://github.com/JIULONG110/I/releases/tag/v1.0.38?utm=1#top")
        )
        assertEquals(
            "v1.0.37",
            AppUpdateManager.extractTagFromRedirectUrl("https://github.com/JIULONG110/I/releases/tag/v1.0.37/")
        )
        assertNull(AppUpdateManager.extractTagFromRedirectUrl("https://github.com/JIULONG110/I/releases"))

        val sources = AppUpdateManager.buildDownloadSources(
            "https://github.com/JIULONG110/I/releases/download/v1.0.38/app-arm64-v8a-release.apk"
        )
        assertEquals(3, sources.size)
        assertTrue(sources[1].startsWith("https://ghproxy.net/"))
        assertTrue(sources[2].startsWith("https://gh-proxy.com/"))

        assertThrows(IllegalStateException::class.java) {
            AppUpdateManager.buildDownloadSources("http://github.com/JIULONG110/I/releases/download/v1.0.38/app.apk")
        }

        val evilRelease = com.google.gson.JsonParser.parseString(
            """
            {
              "tag_name": "v9.9.9",
              "html_url": "http://evil.example.com/phish",
              "assets": []
            }
            """.trimIndent()
        ).asJsonObject
        val parsed = AppUpdateManager.parseUpdateIfNewer(evilRelease, "1.0.38", arrayOf("arm64-v8a"))
        assertNotNull(parsed)
        assertEquals(AppUpdateManager.RELEASES_PAGE_URL, parsed!!.releasePageUrl)
    }
}
