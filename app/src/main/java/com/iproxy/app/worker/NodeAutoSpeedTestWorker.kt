package com.iproxy.app.worker

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.iproxy.app.core.util.CoreLogBuffer
import com.iproxy.app.data.repository.AppRepository
import java.util.concurrent.TimeUnit

/**
 * 后台节点自动测速：按 Throne 标准测全部节点延迟（两次取第二次），
 * 测完按快慢自动排序。固定 1 小时一次，不做间隔选项。
 *
 * 触发：后台每小时定时、导入/更新订阅后立刻测一次、打开节点页超
 * 30 分钟补测、设置里开关。只排序，不自动切换节点。
 */
class NodeAutoSpeedTestWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val repo = AppRepository(applicationContext)
        val settings = repo.storage.getSettingsOnce()
        if (!settings.autoSpeedTest) return Result.success()

        val nodes = repo.storage.readNodesSync()
        if (nodes.isEmpty()) return Result.success()

        runCatching {
            repo.measureNodesDelay()
            repo.sortNodesByLatency()
            repo.refreshNodesPurity()
        }.onFailure { err ->
            CoreLogBuffer.e("AutoSpeedTest", "自动测速失败: ${err.message ?: err.javaClass.simpleName}")
            return Result.retry()
        }

        val fastest = repo.storage.readNodesSync()
            .mapNotNull { it.latencyMs?.takeIf { ms -> ms >= 0 } }
            .minOrNull()
        CoreLogBuffer.i(
            "AutoSpeedTest",
            "后台自动测速完成，共 ${nodes.size} 个节点" +
                (fastest?.let { "，最快 ${it} ms" } ?: "")
        )
        return Result.success()
    }

    companion object {
        private const val PERIODIC_WORK_NAME = "i_node_auto_speed_test"
        private const val ONE_TIME_WORK_NAME = "i_node_auto_speed_test_once"
        private const val INTERVAL_HOURS = 1L

        /** 固定 1 小时一次的后台定时任务。 */
        fun schedule(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val request = PeriodicWorkRequestBuilder<NodeAutoSpeedTestWorker>(
                INTERVAL_HOURS,
                TimeUnit.HOURS
            )
                .setConstraints(constraints)
                .build()

            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                PERIODIC_WORK_NAME,
                ExistingPeriodicWorkPolicy.UPDATE,
                request
            )
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(PERIODIC_WORK_NAME)
        }

        /** 立刻测一次（订阅更新后、打开节点页补测、开关打开时用）。 */
        fun enqueueOneTime(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val request = OneTimeWorkRequestBuilder<NodeAutoSpeedTestWorker>()
                .setConstraints(constraints)
                .build()

            WorkManager.getInstance(context).enqueueUniqueWork(
                ONE_TIME_WORK_NAME,
                androidx.work.ExistingWorkPolicy.REPLACE,
                request
            )
        }
    }
}
