package com.iproxy.app.data.local

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.reflect.TypeToken
import com.iproxy.app.core.util.CoreLogBuffer
import com.iproxy.app.core.util.MmkvKeyProvider
import com.iproxy.app.data.model.AppSettings
import com.iproxy.app.data.model.ServerNode
import com.iproxy.app.data.model.Subscription
import com.tencent.mmkv.MMKV
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.io.File
import java.io.RandomAccessFile

private val Context.settingsDataStore by preferencesDataStore(name = "i_proxy_settings")

/**
 * 本地持久化存储仓库：
 * - 使用 Android Keystore AES-256-GCM 密钥保护的加密 MMKV 分区（`i_proxy_store_enc`，AES-256 + 多进程模式）
 *   存储节点列表、订阅列表与当前选中节点 ID（Service 与 UI 进程共享读写）
 * - 首次加载自动从旧明文分区 `i_proxy_store` 原子迁移至 `i_proxy_store_enc` 并清空旧分区全部敏感字段
 * - 存储序列化采用紧凑 JSON 消除缩进写放大，仅配置备份导出时使用可读排版格式
 * - 使用 DataStore 存储应用全局设置
 */
class AppStorage internal constructor(
    private val context: Context,
    private val storesProvider: (() -> StorePair)?
) {

    constructor(context: Context) : this(context, null)

    internal interface KeyValueStore {
        fun decodeString(key: String): String?
        fun decodeLong(key: String, defaultValue: Long): Long
        fun decodeBool(key: String, defaultValue: Boolean): Boolean
        fun encode(key: String, value: String): Boolean
        fun encode(key: String, value: Long): Boolean
        fun encode(key: String, value: Boolean): Boolean
        fun removeValueForKey(key: String)
        fun containsKey(key: String): Boolean
        fun clearAllAndTrim()
    }

    internal data class StorePair(
        val encrypted: KeyValueStore,
        val legacyProvider: () -> KeyValueStore
    )

    private class MmkvStoreAdapter(private val kv: MMKV) : KeyValueStore {
        override fun decodeString(key: String): String? = kv.decodeString(key)
        override fun decodeLong(key: String, defaultValue: Long): Long = kv.decodeLong(key, defaultValue)
        override fun decodeBool(key: String, defaultValue: Boolean): Boolean = kv.decodeBool(key, defaultValue)
        override fun encode(key: String, value: String): Boolean = kv.encode(key, value)
        override fun encode(key: String, value: Long): Boolean = kv.encode(key, value)
        override fun encode(key: String, value: Boolean): Boolean = kv.encode(key, value)
        override fun removeValueForKey(key: String) {
            kv.removeValueForKey(key)
        }
        override fun containsKey(key: String): Boolean = kv.containsKey(key)
        override fun clearAllAndTrim() {
            kv.clearAll()
            kv.trim()
        }
    }

    // 紧凑 JSON 用于高频 MMKV 与快照读写；导出备份 JSON 时再 PrettyPrint
    private val gson: Gson = Gson()
    private val prettyGson: Gson = GsonBuilder().setPrettyPrinting().create()

    private val mmkv: KeyValueStore by lazy {
        val pair = storesProvider?.invoke() ?: openEncryptedAndLegacyStores(context.applicationContext)
        migratePlaintextStoreIfNeeded(
            encrypted = pair.encrypted,
            legacyProvider = pair.legacyProvider,
            lockDir = if (storesProvider == null) context.applicationContext.filesDir else null
        )
        pair.encrypted
    }

    private val _nodesFlow = MutableStateFlow<List<ServerNode>>(emptyList())
    val nodesFlow: StateFlow<List<ServerNode>> = _nodesFlow.asStateFlow()

    private val _subscriptionsFlow = MutableStateFlow<List<Subscription>>(emptyList())
    val subscriptionsFlow: StateFlow<List<Subscription>> = _subscriptionsFlow.asStateFlow()

    private val _selectedNodeIdFlow = MutableStateFlow<String?>(null)
    val selectedNodeIdFlow: StateFlow<String?> = _selectedNodeIdFlow.asStateFlow()

    val settingsFlow: Flow<AppSettings> = context.settingsDataStore.data.map { prefs ->
        val raw = prefs[KEY_SETTINGS_JSON]
        if (raw.isNullOrBlank()) {
            AppSettings()
        } else {
            runCatching { gson.fromJson(raw, AppSettings::class.java)?.sanitized() }.getOrNull() ?: AppSettings()
        }
    }

    init {
        refreshFromMmkv()
    }

    fun refreshFromMmkv() {
        _nodesFlow.value = readNodesSync()
        _subscriptionsFlow.value = readSubscriptionsSync()
        _selectedNodeIdFlow.value = mmkv.decodeString(KEY_SELECTED_NODE_ID)
    }

    fun readNodesSync(): List<ServerNode> {
        val raw = mmkv.decodeString(KEY_NODES_JSON) ?: return emptyList()
        val type = object : TypeToken<List<ServerNode>>() {}.type
        return runCatching { gson.fromJson<List<ServerNode>>(raw, type) }
            .getOrNull()
            .orEmpty()
            .map { it.sanitized() }
    }

    fun saveNodesSync(nodes: List<ServerNode>) {
        mmkv.encode(KEY_NODES_JSON, gson.toJson(nodes))
        _nodesFlow.value = nodes
    }

    /** 仅更新内存节点流（用于高频测速进度展示），避免逐节点全表落盘写放大。 */
    internal fun publishNodesInMemory(nodes: List<ServerNode>) {
        _nodesFlow.value = nodes
    }

    fun readSubscriptionsSync(): List<Subscription> {
        val raw = mmkv.decodeString(KEY_SUBSCRIPTIONS_JSON) ?: return emptyList()
        val type = object : TypeToken<List<Subscription>>() {}.type
        return runCatching { gson.fromJson<List<Subscription>>(raw, type) }.getOrNull() ?: emptyList()
    }

    fun saveSubscriptionsSync(subs: List<Subscription>) {
        mmkv.encode(KEY_SUBSCRIPTIONS_JSON, gson.toJson(subs))
        _subscriptionsFlow.value = subs
    }

    fun getSelectedNodeIdSync(): String? {
        return mmkv.decodeString(KEY_SELECTED_NODE_ID)
    }

    fun setSelectedNodeIdSync(nodeId: String?) {
        if (nodeId == null) {
            mmkv.removeValueForKey(KEY_SELECTED_NODE_ID)
        } else {
            mmkv.encode(KEY_SELECTED_NODE_ID, nodeId)
        }
        _selectedNodeIdFlow.value = nodeId
    }

    fun getSelectedNodeSync(): ServerNode? {
        val nodes = readNodesSync()
        val id = getSelectedNodeIdSync()
        return nodes.firstOrNull { it.id == id } ?: nodes.firstOrNull()
    }

    fun saveSettingsSnapshotSync(settings: AppSettings) {
        mmkv.encode(KEY_SETTINGS_SNAPSHOT, gson.toJson(settings))
    }

    fun readSettingsSnapshotSync(): AppSettings {
        val raw = mmkv.decodeString(KEY_SETTINGS_SNAPSHOT) ?: return AppSettings()
        return runCatching { gson.fromJson(raw, AppSettings::class.java)?.sanitized() }.getOrNull() ?: AppSettings()
    }

    fun getGeoAssetsAppVersionSync(): Long = mmkv.decodeLong(KEY_GEO_ASSETS_APP_VERSION, 0L)

    fun setGeoAssetsAppVersionSync(versionCode: Long) {
        mmkv.encode(KEY_GEO_ASSETS_APP_VERSION, versionCode)
    }

    fun getGeoDbLastUpdatedAtSync(): Long = mmkv.decodeLong(KEY_GEO_DB_UPDATED_AT, 0L)

    fun setGeoDbLastUpdatedAtSync(timestampMs: Long) {
        mmkv.encode(KEY_GEO_DB_UPDATED_AT, timestampMs)
    }

    fun markCustomSubscriptionNoticePending() {
        if (!mmkv.decodeBool(KEY_CUSTOM_SUB_NOTICE_SEEN, false)) {
            mmkv.encode(KEY_CUSTOM_SUB_NOTICE_PENDING, true)
        }
    }

    fun isCustomSubscriptionNoticePending(): Boolean =
        mmkv.decodeBool(KEY_CUSTOM_SUB_NOTICE_PENDING, false)

    fun acknowledgeCustomSubscriptionNotice() {
        mmkv.encode(KEY_CUSTOM_SUB_NOTICE_SEEN, true)
        mmkv.removeValueForKey(KEY_CUSTOM_SUB_NOTICE_PENDING)
    }

    suspend fun getSettingsOnce(): AppSettings {
        return settingsFlow.first()
    }

    suspend fun updateSettings(transform: (AppSettings) -> AppSettings) {
        context.settingsDataStore.edit { prefs ->
            val current = prefs[KEY_SETTINGS_JSON]?.let {
                runCatching { gson.fromJson(it, AppSettings::class.java)?.sanitized() }.getOrNull()
            } ?: AppSettings()
            val updated = transform(current).sanitized()
            val json = gson.toJson(updated)
            prefs[KEY_SETTINGS_JSON] = json
            mmkv.encode(KEY_SETTINGS_SNAPSHOT, json)
        }
    }

    /**
     * 导出完整备份 JSON（含所有节点、订阅与应用设置）
     */
    suspend fun exportBackupJson(): String {
        val payload = BackupPayload(
            nodes = readNodesSync(),
            subscriptions = readSubscriptionsSync(),
            settings = getSettingsOnce()
        )
        return prettyGson.toJson(payload)
    }

    /**
     * 从备份 JSON 恢复配置
     */
    @Suppress("USELESS_ELVIS")
    suspend fun importBackupJson(json: String): Boolean {
        val payload = runCatching { gson.fromJson(json, BackupPayload::class.java) }.getOrNull()
            ?: return false
        val rawNodes = (payload.nodes as List<ServerNode>?) ?: emptyList()
        val rawSubs = (payload.subscriptions as List<Subscription>?) ?: emptyList()
        val rawSettings = (payload.settings as AppSettings?)?.sanitized() ?: AppSettings()
        val sanitizedNodes = rawNodes.map { it.sanitized() }
        val sanitizedSubs = rawSubs.mapNotNull { sub ->
            val trimmedUrl = sub.url.trim()
            if (!trimmedUrl.startsWith("https://", ignoreCase = true) &&
                !trimmedUrl.startsWith("http://", ignoreCase = true)
            ) {
                return@mapNotNull null
            }
            sub.copy(
                name = sub.name.trim().ifBlank { "订阅" },
                url = trimmedUrl
            )
        }
        saveNodesSync(sanitizedNodes)
        saveSubscriptionsSync(sanitizedSubs)
        updateSettings { rawSettings }
        if (getSelectedNodeIdSync() == null && sanitizedNodes.isNotEmpty()) {
            setSelectedNodeIdSync(sanitizedNodes.first().id)
        }
        return true
    }

    data class BackupPayload(
        val nodes: List<ServerNode> = emptyList(),
        val subscriptions: List<Subscription> = emptyList(),
        val settings: AppSettings = AppSettings()
    )

    companion object {
        internal const val LEGACY_MMKV_ID = "i_proxy_store"
        internal const val ENCRYPTED_MMKV_ID = "i_proxy_store_enc"
        internal const val KEY_MIGRATION_V1_DONE = "migration_v1_done"
        internal const val KEY_NODES_JSON = "nodes_json"
        internal const val KEY_SUBSCRIPTIONS_JSON = "subscriptions_json"
        internal const val KEY_SELECTED_NODE_ID = "selected_node_id"
        internal const val KEY_SETTINGS_SNAPSHOT = "settings_snapshot_json"
        internal const val KEY_GEO_ASSETS_APP_VERSION = "geo_assets_app_version"
        internal const val KEY_GEO_DB_UPDATED_AT = "geo_db_updated_at_ms"
        internal const val KEY_CUSTOM_SUB_NOTICE_SEEN = "custom_sub_notice_seen"
        internal const val KEY_CUSTOM_SUB_NOTICE_PENDING = "custom_sub_notice_pending"
        private val KEY_SETTINGS_JSON = stringPreferencesKey("settings_json")

        private val migrationProcessLock = Any()

        private fun openEncryptedAndLegacyStores(appContext: Context): StorePair {
            MMKV.initialize(appContext)
            val cryptKey = MmkvKeyProvider.getOrCreateCryptKey(appContext)
            val encryptedMmkv = MMKV.mmkvWithID(
                ENCRYPTED_MMKV_ID,
                MMKV.MULTI_PROCESS_MODE,
                cryptKey,
                true
            )
            return StorePair(
                encrypted = MmkvStoreAdapter(encryptedMmkv),
                legacyProvider = {
                    MmkvStoreAdapter(MMKV.mmkvWithID(LEGACY_MMKV_ID, MMKV.MULTI_PROCESS_MODE))
                }
            )
        }

        internal fun migratePlaintextStoreIfNeeded(
            encrypted: KeyValueStore,
            legacyProvider: () -> KeyValueStore,
            lockDir: File? = null
        ) {
            if (encrypted.decodeBool(KEY_MIGRATION_V1_DONE, false)) {
                return
            }

            fun performMigration() {
                if (encrypted.decodeBool(KEY_MIGRATION_V1_DONE, false)) {
                    return
                }
                val legacy = legacyProvider()
                val stringKeys = listOf(
                    KEY_NODES_JSON,
                    KEY_SUBSCRIPTIONS_JSON,
                    KEY_SELECTED_NODE_ID,
                    KEY_SETTINGS_SNAPSHOT
                )
                var copiedAny = false
                stringKeys.forEach { key ->
                    if (!encrypted.containsKey(key) && legacy.containsKey(key)) {
                        val legacyValue = legacy.decodeString(key)
                        if (legacyValue != null) {
                            check(encrypted.encode(key, legacyValue)) {
                                "迁移 MMKV 键值失败: $key"
                            }
                            copiedAny = true
                        }
                    }
                }
                val longKeys = listOf(KEY_GEO_ASSETS_APP_VERSION, KEY_GEO_DB_UPDATED_AT)
                longKeys.forEach { key ->
                    if (!encrypted.containsKey(key) && legacy.containsKey(key)) {
                        val value = legacy.decodeLong(key, 0L)
                        check(encrypted.encode(key, value)) {
                            "迁移 MMKV 长整型键值失败: $key"
                        }
                        copiedAny = true
                    }
                }
                val boolKeys = listOf(KEY_CUSTOM_SUB_NOTICE_SEEN, KEY_CUSTOM_SUB_NOTICE_PENDING)
                boolKeys.forEach { key ->
                    if (!encrypted.containsKey(key) && legacy.containsKey(key)) {
                        val value = legacy.decodeBool(key, false)
                        check(encrypted.encode(key, value)) {
                            "迁移 MMKV 布尔键值失败: $key"
                        }
                        copiedAny = true
                    }
                }

                // 仅在全部需要迁移的数据都成功写入加密分区后，再标记完成并彻底清空旧明文分区
                check(encrypted.encode(KEY_MIGRATION_V1_DONE, true)) {
                    "无法写入 MMKV 迁移完成标记"
                }

                stringKeys.forEach { legacy.removeValueForKey(it) }
                longKeys.forEach { legacy.removeValueForKey(it) }
                boolKeys.forEach { legacy.removeValueForKey(it) }
                legacy.clearAllAndTrim()

                if (copiedAny) {
                    runCatching {
                        CoreLogBuffer.i("AppStorage", "已完成旧明文分区 $LEGACY_MMKV_ID 至加密分区 $ENCRYPTED_MMKV_ID 的迁移与清理")
                    }
                }
            }

            synchronized(migrationProcessLock) {
                if (lockDir != null) {
                    if (!lockDir.exists()) lockDir.mkdirs()
                    val lockFile = File(lockDir, "mmkv_migrate_v1.lock")
                    RandomAccessFile(lockFile, "rw").use { raf ->
                        raf.channel.lock().use { performMigration() }
                    }
                } else {
                    performMigration()
                }
            }
        }
    }
}
