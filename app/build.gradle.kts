import java.net.HttpURLConnection
import java.net.URI
import java.util.Properties
import java.security.MessageDigest

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.iproxy.app"
    compileSdk {
        version = release(37) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        applicationId = "com.iproxy.app"
        minSdk = 26
        targetSdk = 35
        versionCode = 153
        versionName = "1.0.53"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables {
            useSupportLibrary = true
        }
    }

    val keystorePropsFile = rootProject.file("keystore.properties")
    val keystoreProps = Properties().apply {
        if (keystorePropsFile.isFile) {
            keystorePropsFile.inputStream().use { load(it) }
        }
    }
    val repoDefaultKeystore = project.file("signing/iproxy.p12")
    val signingStorePath = System.getenv("ANDROID_KEYSTORE_PATH")
        ?: keystoreProps.getProperty("storeFile")
    val envStoreFile = signingStorePath?.let { path ->
        val f = file(path)
        if (f.isFile) f else rootProject.file(path).takeIf { it.isFile }
    }
    val useExternalSigning = envStoreFile != null &&
        !(System.getenv("ANDROID_KEYSTORE_PASSWORD") ?: keystoreProps.getProperty("storePassword")).isNullOrBlank() &&
        !(System.getenv("ANDROID_KEY_ALIAS") ?: keystoreProps.getProperty("keyAlias")).isNullOrBlank() &&
        !(System.getenv("ANDROID_KEY_PASSWORD") ?: keystoreProps.getProperty("keyPassword")).isNullOrBlank()

    val signingStoreFile = if (useExternalSigning) envStoreFile else repoDefaultKeystore.takeIf { it.isFile }
    val signingStorePassword = if (useExternalSigning) {
        System.getenv("ANDROID_KEYSTORE_PASSWORD") ?: keystoreProps.getProperty("storePassword")
    } else {
        "iproxy2026release"
    }
    val signingKeyAlias = if (useExternalSigning) {
        System.getenv("ANDROID_KEY_ALIAS") ?: keystoreProps.getProperty("keyAlias")
    } else {
        "iproxy"
    }
    val signingKeyPassword = if (useExternalSigning) {
        System.getenv("ANDROID_KEY_PASSWORD") ?: keystoreProps.getProperty("keyPassword")
    } else {
        "iproxy2026release"
    }
    val hasPersistentSigning = signingStoreFile != null

    signingConfigs {
        if (hasPersistentSigning) {
            create("appSigning") {
                storeFile = signingStoreFile
                storePassword = signingStorePassword
                keyAlias = signingKeyAlias
                keyPassword = signingKeyPassword
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            if (hasPersistentSigning) {
                signingConfig = signingConfigs.getByName("appSigning")
            }
        }
        debug {
            isMinifyEnabled = false
            if (hasPersistentSigning) {
                signingConfig = signingConfigs.getByName("appSigning")
            }
        }
    }

    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a", "x86_64", "x86")
            isUniversalApk = true
        }
    }

    compileOptions {
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlin {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }

    buildFeatures {
        buildConfig = true
        compose = true
    }

    androidResources {
        noCompress += "mp4"
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }

    testOptions {
        unitTests.all {
            it.useJUnitPlatform()
        }
    }
}

/**
 * 下载核心运行所需二进制资产：
 * 1. Xray-core Android AAR (2dust/AndroidLibXrayLite v26.11.26)
 * 2. 从仓库分块重组官方 sing-box libbox Android AAR
 * 3. Loyalsoldier GeoIP / GeoSite 与 MetaCubeX sing-box SRS 规则数据库
 */
val downloadCoreAssets = tasks.register("downloadCoreAssets") {
    group = "setup"
    description = "下载 Xray 与规则资产，并重组 sing-box AAR"

    val libsDir = layout.projectDirectory.dir("libs").asFile
    val libBoxAar = File(libsDir, "libbox.aar")
    val libBoxParts = listOf(
        File(libsDir, "parts/libbox.aar.part-00"),
        File(libsDir, "parts/libbox.aar.part-01")
    )
    val assetsDir = layout.projectDirectory.dir("src/main/assets").asFile
    val singBoxRulesDir = File(assetsDir, "singbox")
    val singBoxRulesRevision = "7b9e1a337e03bd83af470c044c72521ff0be6076"

    val targets = listOf(
        Triple(
            "https://github.com/2dust/AndroidLibXrayLite/releases/download/v26.11.26/libv2ray.aar",
            File(libsDir, "libv2ray.aar"),
            10_000_000L
        ),
        Triple(
            "https://github.com/Loyalsoldier/v2ray-rules-dat/releases/latest/download/geoip.dat",
            File(assetsDir, "geoip.dat"),
            1_000_000L
        ),
        Triple(
            "https://github.com/Loyalsoldier/v2ray-rules-dat/releases/latest/download/geosite.dat",
            File(assetsDir, "geosite.dat"),
            1_000_000L
        ),
        Triple(
            "https://raw.githubusercontent.com/MetaCubeX/meta-rules-dat/$singBoxRulesRevision/geo/geoip/cn.srs",
            File(singBoxRulesDir, "geoip-cn.srs"),
            10_000L
        ),
        Triple(
            "https://raw.githubusercontent.com/MetaCubeX/meta-rules-dat/$singBoxRulesRevision/geo/geosite/cn.srs",
            File(singBoxRulesDir, "geosite-cn.srs"),
            100_000L
        ),
        Triple(
            "https://raw.githubusercontent.com/MetaCubeX/meta-rules-dat/$singBoxRulesRevision/geo/geosite/category-ads-all.srs",
            File(singBoxRulesDir, "geosite-category-ads-all.srs"),
            1_000L
        )
    )
    val assetHashes = mapOf(
        "libbox.aar" to "617b72d2e11aace3f8f1bea562f41b2175a4619badaf2c4a61da338a0eb46de6",
        "geoip-cn.srs" to "251cacb42ff29fa37b554760dedc2ca82fe782310e799c2304b55caaabfe389a",
        "geosite-cn.srs" to "0e8a3bf62266fedd8b4dd7c11bb0bfb16ae34e86728b747179411e0dfbdcf1cb",
        "geosite-category-ads-all.srs" to "26ae2c23782ad32245a8b9c401de69cb88a4c2f6750e3032e38aed88fb15ffaa"
    )

    inputs.files(libBoxParts)
    outputs.files(targets.map { it.second } + libBoxAar)

    doLast {
        fun sha256(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { stream ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val size = stream.read(buffer)
                    if (size < 0) break
                    digest.update(buffer, 0, size)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }

        fun downloadWithRedirect(urlStr: String, dest: File, minBytes: Long) {
            if (dest.exists() && dest.length() >= minBytes) {
                logger.lifecycle("已存在有效资产，跳过下载: ${dest.name} (${dest.length()} bytes)")
                return
            }
            dest.parentFile.mkdirs()
            val partFile = File(dest.parentFile, "${dest.name}.part")
            var currentUrl = urlStr
            var redirects = 0
            while (redirects < 8) {
                val conn = (URI(currentUrl).toURL().openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = false
                    connectTimeout = 20_000
                    readTimeout = 120_000
                    setRequestProperty("User-Agent", "I-Android-Builder/1.0")
                }
                val code = conn.responseCode
                if (code in 300..399) {
                    val location = conn.getHeaderField("Location")
                        ?: error("重定向缺少 Location: $currentUrl")
                    currentUrl = URI(currentUrl).resolve(location).toString()
                    redirects++
                    conn.disconnect()
                    continue
                }
                if (code !in 200..299) {
                    conn.disconnect()
                    error("下载失败 ($code): $currentUrl")
                }
                logger.lifecycle("正在下载 ${dest.name} ...")
                conn.inputStream.use { input ->
                    partFile.outputStream().use { output ->
                        input.copyTo(output, bufferSize = 64 * 1024)
                    }
                }
                conn.disconnect()
                if (partFile.length() < minBytes) {
                    error("下载文件体积异常 (${partFile.length()} bytes): ${dest.name}")
                }
                if (dest.exists()) dest.delete()
                if (!partFile.renameTo(dest)) {
                    partFile.copyTo(dest, overwrite = true)
                    partFile.delete()
                }
                logger.lifecycle("下载完成: ${dest.name} (${dest.length()} bytes)")
                return
            }
            error("重定向次数过多: $urlStr")
        }

        targets.forEach { (url, file, minBytes) ->
            downloadWithRedirect(url, file, minBytes)
            assetHashes[file.name]?.let { expected ->
                check(sha256(file) == expected) { "规则文件校验失败: ${file.name}" }
            }
        }
        val expectedLibBoxHash = assetHashes.getValue("libbox.aar")
        if (!libBoxAar.isFile || sha256(libBoxAar) != expectedLibBoxHash) {
            check(libBoxParts.all(File::isFile)) { "缺少 sing-box AAR 分块" }
            libBoxAar.parentFile.mkdirs()
            val partial = File(libsDir, "libbox.aar.part")
            partial.outputStream().use { output ->
                libBoxParts.forEach { part -> part.inputStream().use { it.copyTo(output) } }
            }
            check(sha256(partial) == expectedLibBoxHash) { "sing-box AAR 分块 SHA-256 校验失败" }
            if (libBoxAar.exists()) libBoxAar.delete()
            check(partial.renameTo(libBoxAar)) { "无法写入 libbox.aar" }
        }
        logger.lifecycle("已验证 libbox.aar (${libBoxAar.length()} bytes)")
    }
}

tasks.named("preBuild") {
    dependsOn(downloadCoreAssets)
}

dependencies {
    // 核心代理引擎与 TUN 隧道
    implementation(fileTree(mapOf("dir" to "libs", "include" to listOf("*.aar", "*.jar"))))
    implementation(libs.hevtunnel)

    // AndroidX 基础与 Compose UI
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.navigation.compose)
    debugImplementation(libs.androidx.compose.ui.tooling)

    // 生命周期与协程
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.coroutines.android)

    // 存储与网络
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.mmkv.static)
    implementation(libs.gson)
    implementation(libs.okhttp)
    implementation(libs.dnsjava)
    implementation(libs.androidx.work.runtime.ktx)

    // 二维码扫码与生成
    implementation(libs.zxing.core)
    implementation(libs.androidx.camera.core)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)

    // Java 8+ API 脱糖支持
    coreLibraryDesugaring(libs.desugar.jdk.libs)

    // 单元测试与 UI 测试
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
    testImplementation(libs.mockk)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}
