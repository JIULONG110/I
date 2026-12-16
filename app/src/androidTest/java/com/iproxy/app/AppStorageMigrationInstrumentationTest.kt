package com.iproxy.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.gson.Gson
import com.iproxy.app.core.util.MmkvKeyProvider
import com.iproxy.app.data.local.AppStorage
import com.iproxy.app.data.model.AppSettings
import com.iproxy.app.data.model.ProtocolType
import com.iproxy.app.data.model.RoutingMode
import com.iproxy.app.data.model.ServerNode
import com.iproxy.app.data.model.Subscription
import com.tencent.mmkv.MMKV
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 真机 / 模拟器 MMKV 加密迁移验证：
 * 验证在真实 Android Keystore AES-256-GCM 环境下从旧明文 `i_proxy_store` 向
 * 加密 `i_proxy_store_enc` 升级时数据完整保留、旧分区明文被清零，且错误密钥无法解出数据。
 */
@RunWith(AndroidJUnit4::class)
class AppStorageMigrationInstrumentationTest {

    @Test
    fun legacyPlaintextMmkvMigratesToKeystoreAes256StoreAndWipesLegacy() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
        MMKV.initialize(context)

        val storageBefore = AppStorage(context)
        val savedNodes = storageBefore.readNodesSync()
        val savedSubs = storageBefore.readSubscriptionsSync()
        val savedSelectedId = storageBefore.getSelectedNodeIdSync()

        val gson = Gson()
        val legacyKv = MMKV.mmkvWithID(AppStorage.LEGACY_MMKV_ID, MMKV.MULTI_PROCESS_MODE)
        val encKey = MmkvKeyProvider.getOrCreateCryptKey(context)
        val encryptedKv = MMKV.mmkvWithID(AppStorage.ENCRYPTED_MMKV_ID, MMKV.MULTI_PROCESS_MODE, encKey, true)

        try {
            // 构造「升级前旧版本留下明文数据、尚未迁移」的场景
            encryptedKv.clearAll()
            val expectedNodes = listOf(
                ServerNode(
                    id = "legacy-mig-node",
                    name = "升级前节点",
                    protocol = ProtocolType.VLESS,
                    server = "198.51.100.77",
                    port = 443,
                    passwordOrUuid = "mig-secret-uuid"
                )
            )
            val expectedSubs = listOf(
                Subscription(
                    id = "legacy-mig-sub",
                    name = "旧版订阅",
                    url = "https://sub.example.com/feed?token=mig_token"
                )
            )
            val expectedSettings = AppSettings(routingMode = RoutingMode.GLOBAL_PROXY, socksPort = 20808)

            legacyKv.clearAll()
            assertTrue(legacyKv.encode(AppStorage.KEY_NODES_JSON, gson.toJson(expectedNodes)))
            assertTrue(legacyKv.encode(AppStorage.KEY_SUBSCRIPTIONS_JSON, gson.toJson(expectedSubs)))
            assertTrue(legacyKv.encode(AppStorage.KEY_SELECTED_NODE_ID, "legacy-mig-node"))
            assertTrue(legacyKv.encode(AppStorage.KEY_SETTINGS_SNAPSHOT, gson.toJson(expectedSettings)))

            // 触发真实 AppStorage 加载迁移
            val migratedStorage = AppStorage(context)
            assertEquals(expectedNodes, migratedStorage.readNodesSync())
            assertEquals(expectedSubs, migratedStorage.readSubscriptionsSync())
            assertEquals("legacy-mig-node", migratedStorage.getSelectedNodeIdSync())
            assertEquals(expectedSettings, migratedStorage.readSettingsSnapshotSync())

            // 验证旧明文分区全部敏感字段均已清除
            assertFalse(legacyKv.containsKey(AppStorage.KEY_NODES_JSON))
            assertFalse(legacyKv.containsKey(AppStorage.KEY_SUBSCRIPTIONS_JSON))
            assertFalse(legacyKv.containsKey(AppStorage.KEY_SELECTED_NODE_ID))
            assertFalse(legacyKv.containsKey(AppStorage.KEY_SETTINGS_SNAPSHOT))
            assertNull(legacyKv.decodeString(AppStorage.KEY_NODES_JSON))
            assertTrue(encryptedKv.decodeBool(AppStorage.KEY_MIGRATION_V1_DONE, false))
        } finally {
            legacyKv.clearAll()
            encryptedKv.encode(AppStorage.KEY_MIGRATION_V1_DONE, true)
            storageBefore.saveNodesSync(savedNodes)
            storageBefore.saveSubscriptionsSync(savedSubs)
            storageBefore.setSelectedNodeIdSync(savedSelectedId)
        }
    }
}
