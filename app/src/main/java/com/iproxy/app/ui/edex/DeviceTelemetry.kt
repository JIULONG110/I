package com.iproxy.app.ui.edex

import android.os.Build
import java.io.File

internal data class DeviceSample(
    val corePercents: List<Float>?,
    val tempC: Float?,
    val speedGhz: Float?,
    val maxGhz: Float?,
    val tasks: Int?,
    val cpuLabel: String,
    val tunName: String?
)

/**
 * 读取本机已经暴露的 CPU / 温度 / 频率 / tun。读不到的字段保持 null，界面显示 --。
 */
internal object DeviceTelemetry {
    private var previousStat: ProcStatParser.Snapshot? = null
    private var cachedLabel: String? = null
    private var cachedMaxGhz: Float? = null
    private var lookedForMax = false

    fun sample(wantTun: Boolean): DeviceSample {
        val statText = readText("/proc/stat")
        val percents = if (statText == null) {
            null
        } else {
            val snap = ProcStatParser.parse(statText)
            val prev = previousStat
            previousStat = snap
            if (prev == null) null else ProcStatParser.percents(prev, snap)
        }
        return DeviceSample(
            corePercents = percents,
            tempC = readCpuTempC(),
            speedGhz = readCurrentGhz(),
            maxGhz = readMaxGhz(),
            tasks = countVisibleTasks(),
            cpuLabel = cpuLabel(),
            tunName = if (wantTun) findTunName() else null
        )
    }

    fun cpuLabel(): String {
        cachedLabel?.let { return it }
        val cores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
        val cpuinfo = readText("/proc/cpuinfo").orEmpty()
        val hardware = Regex("(?m)^Hardware\\s*:\\s*(.+)$").find(cpuinfo)?.groupValues?.getOrNull(1)?.trim()
        val model = Regex("(?m)^model name\\s*:\\s*(.+)$").find(cpuinfo)?.groupValues?.getOrNull(1)?.trim()
        val socApi = if (Build.VERSION.SDK_INT >= 31) {
            Build.SOC_MODEL?.takeIf { it.isNotBlank() && !it.equals("unknown", true) }
        } else {
            null
        }
        val soc = (hardware ?: model ?: socApi)
            ?.replace(Regex("\\s+"), " ")
            ?.take(48)
        val label = if (soc.isNullOrBlank()) "$cores-core" else "$soc $cores-core"
        cachedLabel = label
        return label
    }

    private fun readMaxGhz(): Float? {
        if (lookedForMax) return cachedMaxGhz
        lookedForMax = true
        val root = File("/sys/devices/system/cpu")
        val cpus = root.listFiles().orEmpty()
        var maxKhz = 0L
        for (cpu in cpus) {
            if (!cpu.name.startsWith("cpu") || !cpu.name.drop(3).all { it.isDigit() }) continue
            val khz = readText(File(cpu, "cpufreq/cpuinfo_max_freq").path)?.trim()?.toLongOrNull() ?: continue
            if (khz > maxKhz) maxKhz = khz
        }
        cachedMaxGhz = khzToGhz(maxKhz)
        return cachedMaxGhz
    }

    private fun readCurrentGhz(): Float? {
        val root = File("/sys/devices/system/cpu")
        val cpus = root.listFiles().orEmpty()
        var maxKhz = 0L
        for (cpu in cpus) {
            if (!cpu.name.startsWith("cpu") || !cpu.name.drop(3).all { it.isDigit() }) continue
            val khz = readText(File(cpu, "cpufreq/scaling_cur_freq").path)?.trim()?.toLongOrNull()
                ?: readText(File(cpu, "cpufreq/cpuinfo_cur_freq").path)?.trim()?.toLongOrNull()
                ?: continue
            if (khz > maxKhz) maxKhz = khz
        }
        if (maxKhz == 0L) {
            val policy = readText("/sys/devices/system/cpu/cpufreq/policy0/scaling_cur_freq")
                ?.trim()?.toLongOrNull()
            if (policy != null && policy > maxKhz) maxKhz = policy
        }
        return khzToGhz(maxKhz)
    }

    private fun khzToGhz(khz: Long): Float? {
        if (khz <= 0L) return null
        return khz / 1_000_000f
    }

    private fun readCpuTempC(): Float? {
        val root = File("/sys/class/thermal")
        val zones = root.listFiles().orEmpty().filter { it.name.startsWith("thermal_zone") }
        var hottest: Float? = null
        for (zone in zones) {
            val type = readText(File(zone, "type").path)?.lowercase().orEmpty()
            if (!isCpuZone(type)) continue
            val raw = readText(File(zone, "temp").path) ?: continue
            val celsius = parseTemp(raw) ?: continue
            if (hottest == null || celsius > hottest) hottest = celsius
        }
        return hottest
    }

    internal fun isCpuZone(type: String): Boolean {
        return type.contains("cpu") ||
            type.contains("soc") ||
            type.contains("tsens") ||
            type.contains("ap_ntc") ||
            type.contains("gold") ||
            type.contains("silver")
    }

    internal fun parseTemp(raw: String): Float? {
        val number = raw.trim().toFloatOrNull() ?: return null
        val celsius = if (kotlin.math.abs(number) > 200f) number / 1000f else number
        if (celsius < -20f || celsius > 125f) return null
        return celsius
    }

    private fun countVisibleTasks(): Int? {
        val entries = File("/proc").list()?.count { name -> name.isNotEmpty() && name.all { it.isDigit() } }
        return entries?.takeIf { it > 0 }
    }

    private fun findTunName(): String? {
        return runCatching {
            val interfaces = java.net.NetworkInterface.getNetworkInterfaces() ?: return null
            for (nif in interfaces) {
                val addresses = nif.inetAddresses
                while (addresses.hasMoreElements()) {
                    val host = addresses.nextElement().hostAddress?.substringBefore('%')
                    if (host == EdexHomeLogic.TUN_IPV4) return nif.name
                }
            }
            null
        }.getOrNull()
    }

    private fun readText(path: String): String? {
        return runCatching { File(path).readText() }.getOrNull()
    }
}
