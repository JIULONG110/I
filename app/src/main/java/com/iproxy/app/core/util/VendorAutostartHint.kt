package com.iproxy.app.core.util

import android.os.Build

/**
 * 厂商自启动管理路径提示：各厂商 ROM 的自启动开关没有统一 API，无法自动跳转，
 * 只能按 Build.MANUFACTURER 给出文字路径，让用户手动去系统设置里允许。
 */
object VendorAutostartHint {

    fun hintFor(manufacturer: String?): String = when (manufacturer?.lowercase()) {
        "xiaomi" -> "小米：设置 → 应用设置 → 应用管理 → I → 自启动管理 → 允许"
        "huawei" -> "华为：设置 → 应用 → 应用启动管理 → I → 手动管理 → 允许自启动/后台运行"
        "oppo" -> "OPPO：设置 → 应用管理 → 自启动管理 → 允许 I 自启动"
        "vivo" -> "vivo：设置 → 应用与权限 → 应用管理 → I → 权限 → 自启动"
        "oneplus" -> "一加：设置 → 应用管理 → I → 自启动管理 → 允许"
        "samsung" -> "三星：设置 → 电池和设备维护 → 电池 → 后台使用限制 → 永不休眠的应用 → 添加 I"
        else -> "请在系统设置中找到自启动管理，允许 I 自启动并保持后台运行"
    }

    fun currentHint(): String = hintFor(Build.MANUFACTURER)
}
