package com.pocketagent.data.worker

import android.content.Context
import android.os.Environment
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.pocketagent.PocketAgentApp
import com.pocketagent.data.db.FileIndexMetaEntity
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Incrementally indexes recent screenshots and downloaded images using bundled offline ML Kit
 * Chinese OCR so `search_files` can hit receipt/ticket text instantly at 0 API cost.
 */
class ScreenshotIndexWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? PocketAgentApp ?: return Result.failure()
        val container = app.container
        val dao = container.database.fileIndexDao()
        val root = Environment.getExternalStorageDirectory().absolutePath

        val scanDirs = listOf(
            File("$root/DCIM/Screenshots"),
            File("$root/Pictures/Screenshots"),
            File("$root/Download"),
            File("$root/Download/WeiXin")
        )
        val imageExts = setOf("jpg", "jpeg", "png", "webp")

        val candidates = scanDirs
            .filter { it.exists() && it.isDirectory }
            .flatMap { dir ->
                dir.listFiles()
                    ?.filter { it.isFile && it.extension.lowercase() in imageExts && it.length() in 1L..(20L * 1024L * 1024L) }
                    .orEmpty()
            }
            .distinctBy { it.absolutePath }
            .sortedByDescending { it.lastModified() }

        var indexedCount = 0
        var skippedCount = 0
        var failedCount = 0

        for (file in candidates) {
            if (isStopped) break
            if (indexedCount >= MAX_IMAGES_PER_RUN) break

            val existing = dao.getByPath(file.absolutePath)
            if (existing != null && existing.lastModified == file.lastModified()) {
                skippedCount++
                continue
            }

            val ocrRes = container.offlineOcrEngine.recognizeFile(file)
            if (ocrRes.isSuccess) {
                val text = ocrRes.getOrNull().orEmpty().take(4_000)
                dao.upsert(
                    FileIndexMetaEntity(
                        path = file.absolutePath,
                        fileName = file.name,
                        mimeType = "image/${file.extension.lowercase().ifBlank { "jpeg" }}",
                        sizeBytes = file.length(),
                        lastModified = file.lastModified(),
                        extractedText = text,
                        indexedAt = System.currentTimeMillis()
                    )
                )
                indexedCount++
            } else {
                failedCount++
            }
        }

        return Result.success(
            workDataOf(
                KEY_INDEXED_COUNT to indexedCount,
                KEY_SKIPPED_COUNT to skippedCount,
                KEY_FAILED_COUNT to failedCount
            )
        )
    }

    companion object {
        const val UNIQUE_PERIODIC_NAME = "pocket_agent_screenshot_index_periodic"
        const val UNIQUE_IMMEDIATE_NAME = "pocket_agent_screenshot_index_immediate"
        const val KEY_INDEXED_COUNT = "indexedCount"
        const val KEY_SKIPPED_COUNT = "skippedCount"
        const val KEY_FAILED_COUNT = "failedCount"
        private const val MAX_IMAGES_PER_RUN = 30

        fun schedulePeriodic(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiresBatteryNotLow(true)
                .build()
            val req = PeriodicWorkRequestBuilder<ScreenshotIndexWorker>(6, TimeUnit.HOURS)
                .setConstraints(constraints)
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                UNIQUE_PERIODIC_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                req
            )
        }

        fun cancelPeriodic(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(UNIQUE_PERIODIC_NAME)
        }

        fun enqueueImmediate(context: Context) {
            val req = OneTimeWorkRequestBuilder<ScreenshotIndexWorker>().build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                UNIQUE_IMMEDIATE_NAME,
                ExistingWorkPolicy.REPLACE,
                req
            )
        }
    }
}
