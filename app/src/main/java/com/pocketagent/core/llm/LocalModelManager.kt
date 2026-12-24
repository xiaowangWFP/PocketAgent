package com.pocketagent.core.llm

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.OpenableColumns
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

data class InstalledLocalModel(
    val name: String,
    val path: String,
    val sizeBytes: Long,
    val lastModified: Long,
    val sourceLabel: String
)

sealed interface LocalDownloadState {
    data object Idle : LocalDownloadState
    data class Downloading(
        val downloadId: Long,
        val fileName: String,
        val downloadedBytes: Long,
        val totalBytes: Long,
        val statusText: String
    ) : LocalDownloadState
    data class Success(val filePath: String, val fileName: String) : LocalDownloadState
    data class Error(val message: String) : LocalDownloadState
}

/**
 * Manages local `.litertlm` / `.task` model weights using:
 * 1. Android's built-in DownloadManager (system notification progress, background survival, resume support).
 * 2. Zero-copy auto-discovery across `Download/PocketAgentModels/`, `Download/`, `Download/WeiXin/`, and app `models/`.
 * 3. SAF local import fallback.
 */
class LocalModelManager(
    context: Context,
    private val runtimeManager: LocalModelRuntimeManager
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val downloadManager: DownloadManager? =
        appContext.getSystemService(Context.DOWNLOAD_SERVICE) as? DownloadManager
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    val modelsDir: File = File(
        appContext.getExternalFilesDir(null) ?: appContext.filesDir,
        "models"
    ).apply { mkdirs() }

    val publicModelsDir: File = File(
        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
        PUBLIC_SUBDIR
    )

    private val _installedModels = MutableStateFlow<List<InstalledLocalModel>>(emptyList())
    val installedModels: StateFlow<List<InstalledLocalModel>> = _installedModels.asStateFlow()

    private val _downloadState = MutableStateFlow<LocalDownloadState>(LocalDownloadState.Idle)
    val downloadState: StateFlow<LocalDownloadState> = _downloadState.asStateFlow()

    private var pollJob: Job? = null

    init {
        refreshInstalledModels()
        syncActiveSystemDownloads()
    }

    fun refreshInstalledModels() {
        val downloadRoot = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        val scanDirs = listOf(
            publicModelsDir to "系统下载",
            downloadRoot to "Download",
            File(downloadRoot, "WeiXin") to "微信文件",
            modelsDir to "App目录"
        )
        val seen = LinkedHashMap<String, InstalledLocalModel>()
        for ((dir, label) in scanDirs) {
            runCatching {
                if (!dir.exists() || !dir.isDirectory) return@runCatching
                val files = dir.listFiles() ?: return@runCatching
                for (f in files) {
                    if (!f.isFile || f.length() <= 1_024L) continue
                    val lower = f.name.lowercase()
                    if (lower.endsWith(".part") || (!lower.endsWith(".litertlm") && !lower.endsWith(".task"))) {
                        continue
                    }
                    val canonical = runCatching { f.canonicalPath }.getOrDefault(f.absolutePath)
                    if (!seen.containsKey(canonical)) {
                        seen[canonical] = InstalledLocalModel(
                            name = f.name,
                            path = canonical,
                            sizeBytes = f.length(),
                            lastModified = f.lastModified(),
                            sourceLabel = label
                        )
                    }
                }
            }
        }
        _installedModels.value = seen.values.sortedByDescending { it.lastModified }
    }

    fun startSystemDownload(url: String, fileName: String): Result<Long> {
        val cleanedUrl = url.trim()
        if (!cleanedUrl.startsWith("http://", true) && !cleanedUrl.startsWith("https://", true)) {
            val msg = "请输入有效的 http(s) 模型下载链接"
            _downloadState.value = LocalDownloadState.Error(msg)
            return Result.failure(IllegalArgumentException(msg))
        }
        val dm = downloadManager
        if (dm == null) {
            val msg = "无法获取系统下载服务（DownloadManager）"
            _downloadState.value = LocalDownloadState.Error(msg)
            return Result.failure(IllegalStateException(msg))
        }

        val rawName = fileName.trim().ifBlank {
            cleanedUrl.substringAfterLast('/').substringBefore('?').ifBlank {
                "model_${System.currentTimeMillis()}.litertlm"
            }
        }
        val sanitized = sanitizeFileName(rawName)
        val safeName = if (sanitized.endsWith(".litertlm", true) || sanitized.endsWith(".task", true)) {
            sanitized
        } else {
            "$sanitized.litertlm"
        }

        return runCatching {
            publicModelsDir.mkdirs()
            val req = DownloadManager.Request(Uri.parse(cleanedUrl))
                .setTitle("PocketAgent 模型：$safeName")
                .setDescription("端侧离线模型（LiteRT-LM）")
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                .setAllowedOverMetered(true)
                .setAllowedOverRoaming(false)
                .setDestinationInExternalPublicDir(
                    Environment.DIRECTORY_DOWNLOADS,
                    "$PUBLIC_SUBDIR/$safeName"
                )
            val id = dm.enqueue(req)
            saveActiveDownload(id, safeName)
            _downloadState.value = LocalDownloadState.Downloading(
                downloadId = id,
                fileName = safeName,
                downloadedBytes = 0L,
                totalBytes = -1L,
                statusText = "已提交系统下载服务…"
            )
            startPolling(id, safeName)
            id
        }.onFailure { err ->
            _downloadState.value = LocalDownloadState.Error(
                "提交系统下载失败：${err.message ?: err::class.simpleName}"
            )
        }
    }

    fun syncActiveSystemDownloads() {
        refreshInstalledModels()
        val trackedId = prefs.getLong(KEY_DOWNLOAD_ID, -1L)
        val trackedName = prefs.getString(KEY_DOWNLOAD_NAME, "").orEmpty()
        if (trackedId <= 0L) return
        val status = queryDownloadStatus(trackedId, trackedName)
        if (status == null) {
            clearActiveDownload()
            return
        }
        _downloadState.value = status
        when (status) {
            is LocalDownloadState.Downloading -> startPolling(trackedId, trackedName)
            is LocalDownloadState.Success -> {
                clearActiveDownload()
                refreshInstalledModels()
            }
            is LocalDownloadState.Error -> clearActiveDownload()
            LocalDownloadState.Idle -> clearActiveDownload()
        }
    }

    private fun startPolling(downloadId: Long, fileName: String) {
        pollJob?.cancel()
        pollJob = scope.launch {
            while (true) {
                val state = queryDownloadStatus(downloadId, fileName)
                if (state == null) {
                    clearActiveDownload()
                    _downloadState.value = LocalDownloadState.Idle
                    break
                }
                _downloadState.value = state
                when (state) {
                    is LocalDownloadState.Downloading -> delay(800L)
                    is LocalDownloadState.Success -> {
                        clearActiveDownload()
                        refreshInstalledModels()
                        break
                    }
                    is LocalDownloadState.Error -> {
                        clearActiveDownload()
                        break
                    }
                    LocalDownloadState.Idle -> {
                        clearActiveDownload()
                        break
                    }
                }
            }
        }
    }

    private fun queryDownloadStatus(downloadId: Long, fallbackName: String): LocalDownloadState? {
        val dm = downloadManager ?: return null
        val query = DownloadManager.Query().setFilterById(downloadId)
        return runCatching {
            dm.query(query)?.use { cursor ->
                if (!cursor.moveToFirst()) return null
                val status = cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
                val reason = cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON))
                val downloaded = cursor.getLong(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
                val total = cursor.getLong(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
                val title = cursor.getString(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_TITLE))
                    ?.removePrefix("PocketAgent 模型：")
                    ?.takeIf { it.isNotBlank() }
                    ?: fallbackName.ifBlank { "model.litertlm" }

                when (status) {
                    DownloadManager.STATUS_PENDING -> LocalDownloadState.Downloading(
                        downloadId, title, downloaded, total, "排队等待中…"
                    )
                    DownloadManager.STATUS_RUNNING -> LocalDownloadState.Downloading(
                        downloadId, title, downloaded, total, "系统后台下载中…"
                    )
                    DownloadManager.STATUS_PAUSED -> LocalDownloadState.Downloading(
                        downloadId, title, downloaded, total, mapPauseReason(reason)
                    )
                    DownloadManager.STATUS_SUCCESSFUL -> {
                        val localPath = File(publicModelsDir, title).absolutePath
                        LocalDownloadState.Success(localPath, title)
                    }
                    DownloadManager.STATUS_FAILED -> LocalDownloadState.Error(mapFailReason(reason))
                    else -> null
                }
            }
        }.getOrNull()
    }

    private fun mapPauseReason(reason: Int): String = when (reason) {
        DownloadManager.PAUSED_WAITING_FOR_NETWORK -> "等待网络恢复…"
        DownloadManager.PAUSED_QUEUED_FOR_WIFI -> "等待 Wi-Fi…"
        DownloadManager.PAUSED_WAITING_TO_RETRY -> "网络波动，等待系统自动重试…"
        else -> "已暂停（可在系统下载中恢复）"
    }

    private fun mapFailReason(reason: Int): String = when (reason) {
        401, 403 -> "HTTP $reason：该模型仓库需要登录授权，请切换「魔搭 ModelScope」源下载或手动导入"
        404 -> "HTTP 404：远端文件不存在，请刷新模型列表后重试"
        DownloadManager.ERROR_INSUFFICIENT_SPACE -> "手机存储空间不足，无法完成下载"
        DownloadManager.ERROR_HTTP_DATA_ERROR -> "HTTP 数据传输错误，请重试"
        DownloadManager.ERROR_CANNOT_RESUME -> "服务器不支持断点续传，请重新发起下载"
        DownloadManager.ERROR_FILE_ALREADY_EXISTS -> "目标文件已存在，请先刷新列表或删除旧文件"
        in 400..599 -> "下载失败（HTTP $reason）"
        else -> "系统下载失败（code=$reason），建议检查网络或切换镜像源"
    }

    fun cancelDownload() {
        pollJob?.cancel()
        pollJob = null
        val trackedId = prefs.getLong(KEY_DOWNLOAD_ID, -1L)
        if (trackedId > 0L) {
            runCatching { downloadManager?.remove(trackedId) }
        }
        clearActiveDownload()
        _downloadState.value = LocalDownloadState.Idle
    }

    fun clearDownloadStatus() {
        if (_downloadState.value !is LocalDownloadState.Downloading) {
            _downloadState.value = LocalDownloadState.Idle
        }
    }

    suspend fun importFromUri(uri: Uri): Result<InstalledLocalModel> = withContext(Dispatchers.IO) {
        runCatching {
            val rawName = queryDisplayName(uri) ?: "imported_model_${System.currentTimeMillis()}.litertlm"
            val sanitized = sanitizeFileName(rawName)
            val finalName = if (sanitized.endsWith(".litertlm", true) || sanitized.endsWith(".task", true)) {
                sanitized
            } else {
                "$sanitized.litertlm"
            }
            modelsDir.mkdirs()
            val partFile = File(modelsDir, "$finalName.part")
            val targetFile = File(modelsDir, finalName)

            val input = appContext.contentResolver.openInputStream(uri)
                ?: error("无法打开所选模型文件")
            input.use { stream ->
                FileOutputStream(partFile).use { out ->
                    stream.copyTo(out, bufferSize = 64 * 1024)
                }
            }
            if (partFile.length() <= 1_024L) {
                partFile.delete()
                error("文件为空或过小，请选择有效的 .litertlm / .task 模型文件")
            }
            if (targetFile.exists()) targetFile.delete()
            if (!partFile.renameTo(targetFile)) {
                partFile.copyTo(targetFile, overwrite = true)
                partFile.delete()
            }
            refreshInstalledModels()
            InstalledLocalModel(targetFile.name, targetFile.absolutePath, targetFile.length(), targetFile.lastModified(), "App目录")
        }
    }

    fun deleteModel(path: String): Boolean {
        val state = runtimeManager.runtimeState.value
        if (state is LocalRuntimeState.Ready && state.modelPath == path) {
            runtimeManager.release("model_deleted")
        }
        val deleted = runCatching { File(path).delete() }.getOrDefault(false)
        refreshInstalledModels()
        return deleted
    }

    private fun saveActiveDownload(id: Long, fileName: String) {
        prefs.edit()
            .putLong(KEY_DOWNLOAD_ID, id)
            .putString(KEY_DOWNLOAD_NAME, fileName)
            .apply()
    }

    private fun clearActiveDownload() {
        prefs.edit()
            .remove(KEY_DOWNLOAD_ID)
            .remove(KEY_DOWNLOAD_NAME)
            .apply()
    }

    private fun queryDisplayName(uri: Uri): String? = runCatching {
        appContext.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
    }.getOrNull()

    private fun sanitizeFileName(raw: String): String =
        raw.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim()

    companion object {
        private const val PREFS_NAME = "pocket_agent_model_dl"
        private const val KEY_DOWNLOAD_ID = "active_download_id"
        private const val KEY_DOWNLOAD_NAME = "active_download_name"
        const val PUBLIC_SUBDIR = "PocketAgentModels"
    }
}
