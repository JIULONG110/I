package com.iproxy.app.core.util

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class VendorAutostartHintTest {

    @Test
    fun `known vendors return their autostart path`() {
        assertEquals(
            "小米：设置 → 应用设置 → 应用管理 → I → 自启动管理 → 允许",
            VendorAutostartHint.hintFor("Xiaomi")
        )
        assertEquals(
            "华为：设置 → 应用 → 应用启动管理 → I → 手动管理 → 允许自启动/后台运行",
            VendorAutostartHint.hintFor("HUAWEI")
        )
        assertTrue(VendorAutostartHint.hintFor("oppo").startsWith("OPPO："))
        assertTrue(VendorAutostartHint.hintFor("Vivo").startsWith("vivo："))
    }

    @Test
    fun `unknown or null manufacturer falls back to generic hint`() {
        assertEquals(
            "请在系统设置中找到自启动管理，允许 I 自启动并保持后台运行",
            VendorAutostartHint.hintFor("unknown-brand")
        )
        assertEquals(
            "请在系统设置中找到自启动管理，允许 I 自启动并保持后台运行",
            VendorAutostartHint.hintFor(null)
        )
    }
}
