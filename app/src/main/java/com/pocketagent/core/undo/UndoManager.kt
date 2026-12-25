package com.pocketagent.core.undo

import com.pocketagent.data.db.FileOperationLogDao
import com.pocketagent.data.db.FileOperationLogEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

data class UndoLogEntry(
    val action: String, // RENAME | MOVE | TRASH | MKDIR
    val sourcePath: String,
    val targetPath: String
)

data class UndoRevertResult(
    val batchId: String,
    val restoredCount: Int,
    val failures: List<String>
) {
    val allSucceeded: Boolean get() = failures.isEmpty()
}

interface UndoLogStore {
    suspend fun saveBatch(batchId: String, entries: List<UndoLogEntry>, createdAt: Long)
    suspend fun getBatch(batchId: String): List<UndoLogEntry>
    suspend fun isBatchReverted(batchId: String): Boolean
    suspend fun markBatchReverted(batchId: String)
}

class RoomUndoLogStore(private val dao: FileOperationLogDao) : UndoLogStore {
    override suspend fun saveBatch(batchId: String, entries: List<UndoLogEntry>, createdAt: Long) {
        dao.insertAll(
            entries.map {
                FileOperationLogEntity(
                    batchId = batchId,
                    action = it.action,
                    sourcePath = it.sourcePath,
                    targetPath = it.targetPath,
                    reverted = false,
                    createdAt = createdAt
                )
            }
        )
    }

    override suspend fun getBatch(batchId: String): List<UndoLogEntry> =
        dao.getByBatch(batchId).map {
            UndoLogEntry(action = it.action, sourcePath = it.sourcePath, targetPath = it.targetPath)
        }

    override suspend fun isBatchReverted(batchId: String): Boolean {
        val rows = dao.getByBatch(batchId)
        return rows.isNotEmpty() && rows.all { it.reverted }
    }

    override suspend fun markBatchReverted(batchId: String) {
        dao.markBatchReverted(batchId)
    }
}

/**
 * Manages the app-private trash directory and transactional batch rollback.
 * Files deleted via Agent are moved into `.trash/<batchId>/` rather than permanently erased.
 */
class UndoManager(
    private val trashRoot: File,
    private val store: UndoLogStore
) {
    suspend fun recordBatch(batchId: String, entries: List<UndoLogEntry>) {
        if (entries.isEmpty()) return
        store.saveBatch(batchId, entries, System.currentTimeMillis())
    }

    suspend fun moveToTrash(source: File, batchId: String, itemId: String): File =
        withContext(Dispatchers.IO) {
            if (!source.exists()) throw IOException("源文件不存在：${source.absolutePath}")
            val batchDir = File(trashRoot, batchId)
            if (!batchDir.exists() && !batchDir.mkdirs()) {
                throw IOException("无法创建回收站目录：${batchDir.absolutePath}")
            }
            val safeId = itemId.replace(Regex("[^a-zA-Z0-9_-]"), "_")
            val dest = File(batchDir, "${safeId}_${source.name}")
            moveFileSafely(source, dest)
            dest
        }

    suspend fun backupFileBeforeEdit(source: File, batchId: String, itemId: String): File =
        withContext(Dispatchers.IO) {
            if (!source.exists()) throw IOException("源文件不存在：${source.absolutePath}")
            val batchDir = File(trashRoot, batchId)
            if (!batchDir.exists() && !batchDir.mkdirs()) {
                throw IOException("无法创建备份目录：${batchDir.absolutePath}")
            }
            val safeId = itemId.replace(Regex("[^a-zA-Z0-9_-]"), "_")
            val dest = File(batchDir, "${safeId}_${source.name}")
            source.copyTo(dest, overwrite = true)
            dest
        }

    fun moveFileSafely(source: File, target: File) {
        if (!source.exists()) throw IOException("源文件不存在：${source.absolutePath}")
        target.parentFile?.let { parent ->
            if (!parent.exists() && !parent.mkdirs()) {
                throw IOException("无法创建目标目录：${parent.absolutePath}")
            }
        }
        if (source.canonicalPath == target.canonicalPath) return
        if (source.renameTo(target)) return

        // Cross-mount fallback: copy recursively then remove original
        if (source.isDirectory) {
            if (!source.copyRecursively(target, overwrite = false)) {
                throw IOException("跨目录移动文件夹失败：${source.absolutePath} -> ${target.absolutePath}")
            }
            if (!source.deleteRecursively()) {
                throw IOException("已复制到目标，但清理源目录失败：${source.absolutePath}")
            }
        } else {
            source.copyTo(target, overwrite = false)
            if (!source.delete()) {
                throw IOException("已复制到目标，但清理源文件失败：${source.absolutePath}")
            }
        }
    }

    suspend fun revertBatch(batchId: String): UndoRevertResult = withContext(Dispatchers.IO) {
        if (store.isBatchReverted(batchId)) {
            return@withContext UndoRevertResult(batchId, 0, listOf("该批次已撤销过"))
        }
        val entries = store.getBatch(batchId)
        if (entries.isEmpty()) {
            return@withContext UndoRevertResult(batchId, 0, listOf("未找到可撤销的操作记录"))
        }
        var restored = 0
        val failures = mutableListOf<String>()

        for (entry in entries.asReversed()) {
            runCatching {
                when (entry.action.uppercase()) {
                    "MKDIR" -> {
                        val dir = File(entry.targetPath)
                        if (dir.exists() && dir.isDirectory && dir.listFiles().isNullOrEmpty()) {
                            dir.delete()
                            restored++
                        }
                    }
                    "BACKUP_EDIT" -> {
                        val backup = File(entry.targetPath)
                        if (!backup.exists()) {
                            throw IOException("备份文件已不存在，无法还原：${entry.targetPath}")
                        }
                        val original = File(entry.sourcePath)
                        original.parentFile?.mkdirs()
                        backup.copyTo(original, overwrite = true)
                        backup.delete()
                        restored++
                    }
                    "RENAME", "MOVE", "TRASH" -> {
                        val current = File(entry.targetPath)
                        if (!current.exists()) {
                            throw IOException("文件已不存在，无法还原：${entry.targetPath}")
                        }
                        val desiredOriginal = File(entry.sourcePath)
                        val restoreTarget = resolveNonConflictingTarget(desiredOriginal)
                        moveFileSafely(current, restoreTarget)
                        restored++
                    }
                    else -> throw IllegalArgumentException("未知操作类型：${entry.action}")
                }
            }.onFailure { err ->
                failures += "${entry.action} ${entry.sourcePath}: ${err.message}"
            }
        }

        if (failures.isEmpty() || restored > 0) {
            store.markBatchReverted(batchId)
        }
        // Clean up empty batch trash folder if everything moved back
        val batchDir = File(trashRoot, batchId)
        if (batchDir.exists() && batchDir.listFiles().isNullOrEmpty()) {
            batchDir.delete()
        }
        UndoRevertResult(batchId, restored, failures)
    }

    internal fun resolveNonConflictingTarget(desired: File): File {
        if (!desired.exists()) return desired
        val parent = desired.parentFile ?: return desired
        val name = desired.name
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0 && !desired.isDirectory) name.substring(0, dot) else name
        val ext = if (dot > 0 && !desired.isDirectory) name.substring(dot) else ""

        var candidate = File(parent, "${base}_restored$ext")
        var counter = 2
        while (candidate.exists()) {
            candidate = File(parent, "${base}_restored_$counter$ext")
            counter++
        }
        return candidate
    }

    suspend fun cleanupExpiredTrash(
        maxAgeMs: Long = SEVEN_DAYS_MS,
        nowMs: Long = System.currentTimeMillis()
    ): Int = withContext(Dispatchers.IO) {
        if (!trashRoot.exists() || !trashRoot.isDirectory) return@withContext 0
        val cutoff = nowMs - maxAgeMs
        var removedBatches = 0
        trashRoot.listFiles()?.forEach { child ->
            if (child.isDirectory && child.lastModified() < cutoff) {
                if (child.deleteRecursively()) {
                    removedBatches++
                }
            } else if (child.isFile && child.lastModified() < cutoff) {
                if (child.delete()) {
                    removedBatches++
                }
            }
        }
        removedBatches
    }

    companion object {
        const val SEVEN_DAYS_MS: Long = 7L * 24L * 60L * 60L * 1000L
    }
}
