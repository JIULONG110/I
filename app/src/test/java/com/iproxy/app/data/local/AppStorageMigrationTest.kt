package com.iproxy.app.data.local

import android.content.Context
import com.google.gson.Gson
import com.iproxy.app.data.model.AppSettings
import com.iproxy.app.data.model.ProtocolType
import com.iproxy.app.data.model.RoutingMode
import com.iproxy.app.data.model.ServerNode
import com.iproxy.app.data.model.Subscription
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AppStorageMigrationTest {

    private class FakeKeyValueStore : AppStorage.KeyValueStore {
        private val map = linkedMapOf<String, Any>()
        var clearAndTrimCount: Int = 0

        override fun decodeString(key: String): String? = map[key] as? String
        override fun decodeLong(key: String, defaultValue: Long): Long = (map[key] as? Long) ?: defaultValue
        override fun decodeBool(key: String, defaultValue: Boolean): Boolean = (map[key] as? Boolean) ?: defaultValue
        override fun encode(key: String, value: String): Boolean {
            map[key] = value
            return true
        }
        override fun encode(key: String, value: Long): Boolean {
            map[key] = value
            return true
        }
        override fun encode(key: String, value: Boolean): Boolean {
            map[key] = value
            return true
        }
        override fun removeValueForKey(key: String) {
            map.remove(key)
        }
        override fun containsKey(key: String): Boolean = map.containsKey(key)
        override fun clearAllAndTrim() {
            map.clear()
            clearAndTrimCount++
        }
        fun keys(): Set<String> = map.keys.toSet()
    }

    @Test
    fun `migrates all legacy plaintext keys to encrypted store, wipes legacy store, and stays idempotent`() {
        val gson = Gson()
        val legacyNodes = listOf(
            ServerNode(
                id = "node-secret-1",
                name = "韩国独享静态家宽",
                protocol = ProtocolType.VLESS,
                server = "203.0.113.45",
                port = 443,
                passwordOrUuid = "super-secret-uuid-9999",
                subscriptionId = "sub-1"
            )
        )
        val legacySubs = listOf(
            Subscription(
                id = "sub-1",
                name = "敏感机场订阅",
                url = "https://sub.example.com/api/v1/client/subscribe?token=secret_token_abc",
                nodeCount = 1
            )
        )
        val legacySettings = AppSettings(
            routingMode = RoutingMode.GLOBAL_PROXY,
            aiShieldEnabled = true,
            aiDedicatedNodeId = "node-secret-1",
            iplocateApiKey = "iplocate_secret_key"
        )

        val legacyStore = FakeKeyValueStore().apply {
            encode(AppStorage.KEY_NODES_JSON, gson.toJson(legacyNodes))
            encode(AppStorage.KEY_SUBSCRIPTIONS_JSON, gson.toJson(legacySubs))
            encode(AppStorage.KEY_SELECTED_NODE_ID, "node-secret-1")
            encode(AppStorage.KEY_SETTINGS_SNAPSHOT, gson.toJson(legacySettings))
            encode(AppStorage.KEY_GEO_DB_UPDATED_AT, 1734230400000L)
            encode(AppStorage.KEY_CUSTOM_SUB_NOTICE_PENDING, true)
        }
        val encryptedStore = FakeKeyValueStore()

        val storage = AppStorage(
            context = mockk<Context>(relaxed = true),
            storesProvider = {
                AppStorage.StorePair(encrypted = encryptedStore, legacyProvider = { legacyStore })
            }
        )

        val migratedNodes = storage.readNodesSync()
        val migratedSubs = storage.readSubscriptionsSync()
        val migratedSelectedId = storage.getSelectedNodeIdSync()
        val migratedSnapshot = storage.readSettingsSnapshotSync()

        assertEquals(legacyNodes, migratedNodes)
        assertEquals(legacySubs, migratedSubs)
        assertEquals("node-secret-1", migratedSelectedId)
        assertEquals(legacySettings, migratedSnapshot)
        assertEquals(1734230400000L, storage.getGeoDbLastUpdatedAtSync())
        assertTrue(encryptedStore.decodeBool(AppStorage.KEY_MIGRATION_V1_DONE, false))
        assertTrue(encryptedStore.decodeBool(AppStorage.KEY_CUSTOM_SUB_NOTICE_PENDING, false))

        // 验证旧明文分区已被彻底清空并缩容
        assertTrue(legacyStore.keys().isEmpty(), "旧明文分区中不得残留任何敏感键值")
        assertEquals(1, legacyStore.clearAndTrimCount)
        assertNull(legacyStore.decodeString(AppStorage.KEY_NODES_JSON))
        assertNull(legacyStore.decodeString(AppStorage.KEY_SUBSCRIPTIONS_JSON))

        // 幂等性验证：写入新节点后即使 legacyStore 又出现旧数据，也不得覆写新加密分区
        val updatedNode = legacyNodes.first().copy(name = "更新后的节点")
        storage.saveNodesSync(listOf(updatedNode))
        legacyStore.encode(AppStorage.KEY_NODES_JSON, gson.toJson(legacyNodes))

        val storageReopened = AppStorage(
            context = mockk<Context>(relaxed = true),
            storesProvider = {
                AppStorage.StorePair(encrypted = encryptedStore, legacyProvider = { legacyStore })
            }
        )
        assertEquals("更新后的节点", storageReopened.readNodesSync().single().name)
        assertFalse(encryptedStore.decodeString(AppStorage.KEY_NODES_JSON).isNullOrBlank())
    }
}
