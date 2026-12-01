package com.iproxy.app.worker

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.iproxy.app.core.util.CoreLogBuffer
import com.iproxy.app.data.model.VpnStatus
import com.iproxy.app.data.repository.AppRepository
import com.iproxy.app.service.IVpnService
import java.util.concurrent.TimeUnit

/**
 * WorkManager 后台定时保鲜任务：
 * 1. 自动同步订阅节点（无损保持 ID/策略组与运行中热重载）
 * 2. 定期自动检查并静默更新 GeoIP/GeoSite 分流规则库
 */
class SubscriptionSyncWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val repo = AppRepository(applicationContext)
        val subs = repo.storage.readSubscriptionsSync().filter { it.autoUpdateEnabled }
        if (subs.isNotEmpty()) {
            var successCount = 0
            for (sub in subs) {
                repo.refreshSubscription(sub.id).onSuccess { successCount++ }
            }
            if (successCount > 0) {
                repo.sortNodesByLatency()
            }
            CoreLogBuffer.i("SyncWorker", "后台定时订阅同步完成，成功更新 $successCount 个订阅节点")
        }

        // 规则库自动保鲜：超过 7 天未更新时后台静默更新 GeoIP/GeoSite（无需用户手动操作）
        val now = System.currentTimeMillis()
        val lastGeoUpdateMs = repo.storage.getGeoDbLastUpdatedAtSync()
        val apkInstalledAtMs = runCatching {
            applicationContext.packageManager.getPackageInfo(applicationContext.packageName, 0).lastUpdateTime
        }.getOrDefault(0L)
        val baselineMs = maxOf(lastGeoUpdateMs, apkInstalledAtMs)
        if (baselineMs == 0L || now - baselineMs >= GEO_AUTO_UPDATE_INTERVAL_MS) {
            repo.updateGeoDatabases().onSuccess { info ->
                repo.storage.updateSettings {
                    it.copy(geoDbVersion = info.tag, geoDbUpdatedAtMs = info.updatedAtMs)
                }
                if (IVpnService.runtimeState.value.status == VpnStatus.CONNECTED) {
                    IVpnService.reapply(applicationContext)
                }
            }
        }

        return Result.success()
    }

    companion object {
        private const val WORK_NAME = "i_subscription_periodic_sync"
        private const val GEO_AUTO_UPDATE_INTERVAL_MS = 7L * 24L * 60L * 60L * 1000L

        fun schedule(context: Context, intervalHours: Long = 12L) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val request = PeriodicWorkRequestBuilder<SubscriptionSyncWorker>(
                intervalHours.coerceAtLeast(1L),
                TimeUnit.HOURS
            )
                .setConstraints(constraints)
                .build()

            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.UPDATE,
                request
            )
        }
    }
}
