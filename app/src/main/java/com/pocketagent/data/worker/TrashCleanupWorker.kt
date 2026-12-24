package com.pocketagent.data.worker

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.pocketagent.PocketAgentApp
import java.io.File
import java.util.concurrent.TimeUnit

class TrashCleanupWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? PocketAgentApp ?: return Result.failure()
        val deleted = app.container.undoManager.cleanupExpiredTrash()
        val sharedDeleted = cleanupSharedInputsCache()
        return Result.success(
            workDataOf(
                "deletedBatches" to deleted,
                "deletedSharedFiles" to sharedDeleted
            )
        )
    }

    private fun cleanupSharedInputsCache(maxAgeMs: Long = 24L * 60L * 60L * 1000L): Int {
        val dir = File(applicationContext.cacheDir, "shared_inputs")
        if (!dir.exists() || !dir.isDirectory) return 0
        val cutoff = System.currentTimeMillis() - maxAgeMs
        var count = 0
        dir.listFiles()?.forEach { f ->
            if (f.isFile && f.lastModified() < cutoff) {
                if (runCatching { f.delete() }.getOrDefault(false)) {
                    count++
                }
            }
        }
        return count
    }

    companion object {
        const val UNIQUE_NAME = "pocket_agent_trash_cleanup_daily"

        fun scheduleDaily(context: Context) {
            val req = PeriodicWorkRequestBuilder<TrashCleanupWorker>(1, TimeUnit.DAYS).build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                UNIQUE_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                req
            )
        }
    }
}
