package com.iproxy.app.ui.edex

/**
 * 解析 /proc/stat。只产出两次快照之间的真实占用，不补造核心负载。
 */
internal object ProcStatParser {
    data class Core(val idle: Long, val total: Long)
    data class Snapshot(val cores: List<Core>)

    fun parse(text: String): Snapshot {
        val cores = ArrayList<Core>()
        text.lineSequence().forEach { raw ->
            val parts = raw.trim().split(Regex("\\s+"))
            if (parts.size < 5) return@forEach
            val name = parts[0]
            if (!name.startsWith("cpu") || name == "cpu") return@forEach
            if (!name.drop(3).all { it.isDigit() }) return@forEach
            val nums = parts.drop(1).mapNotNull { it.toLongOrNull() }
            if (nums.size < 4) return@forEach
            val idle = nums[3] + (nums.getOrNull(4) ?: 0L)
            cores.add(Core(idle = idle, total = nums.sum()))
        }
        return Snapshot(cores)
    }

    /** 每个逻辑核心 0–100 的占用。两次快照核心数不一致时返回 null。 */
    fun percents(previous: Snapshot, next: Snapshot): List<Float>? {
        if (previous.cores.isEmpty() || previous.cores.size != next.cores.size) return null
        return next.cores.indices.map { index ->
            val total = next.cores[index].total - previous.cores[index].total
            val idle = next.cores[index].idle - previous.cores[index].idle
            if (total <= 0L) {
                0f
            } else {
                ((total - idle).coerceAtLeast(0L) * 100f / total.toFloat()).coerceIn(0f, 100f)
            }
        }
    }
}
