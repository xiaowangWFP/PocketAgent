package com.pocketagent.tools.file

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.MediaStore
import com.pocketagent.core.agent.RiskLevel
import com.pocketagent.tools.AgentTool
import com.pocketagent.tools.ToolResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Fast native MediaStore + StatFs tool for querying recent photos, screenshots, videos,
 * audio recordings, downloads, and device storage capacity without slow filesystem crawling.
 */
class MediaStoreTool(
    private val context: Context,
    private val pathValidator: PathSecurityValidator
) : AgentTool {

    override val name = "media_store"
    override val description =
        "Android 原生媒体库与存储检索工具（毫秒级）：" +
            "query_recent（按时间与类型快速查找最新照片/截图/视频/音频/下载文件）、" +
            "storage_info（读取手机总容量、可用空间与 PocketAgent 沙箱目录状态）。"

    override val riskLevel = RiskLevel.READ_ONLY

    override val parametersSchema: JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject("action") {
                put("type", "string")
                put("enum", buildJsonArray {
                    add(JsonPrimitive("query_recent"))
                    add(JsonPrimitive("storage_info"))
                })
            }
            putJsonObject("mediaType") {
                put("type", "string")
                put("description", "query_recent 类型：images（照片）/ screenshots（截图）/ videos / audio / downloads / all（默认）")
            }
            putJsonObject("query") {
                put("type", "string")
                put("description", "可选文件名关键词筛选")
            }
            putJsonObject("hours") {
                put("type", "integer")
                put("description", "回溯小时数（默认 168 即 7 天，0 表示不限时间）")
            }
            putJsonObject("limit") {
                put("type", "integer")
                put("description", "最多返回条数（默认 20，最大 60）")
            }
        }
        put("required", buildJsonArray { add(JsonPrimitive("action")) })
    }

    override suspend fun execute(args: JsonObject, approvedSelection: Set<String>?): ToolResult =
        withContext(Dispatchers.IO) {
            val action = args["action"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase() ?: "query_recent"
            when (action) {
                "storage_info" -> executeStorageInfo()
                else -> executeQueryRecent(
                    mediaType = args["mediaType"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase() ?: "all",
                    query = args["query"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty(),
                    hours = (args["hours"]?.jsonPrimitive?.intOrNull ?: 168).coerceIn(0, 8760),
                    limit = (args["limit"]?.jsonPrimitive?.intOrNull ?: 20).coerceIn(1, 60)
                )
            }
        }

    private fun executeStorageInfo(): ToolResult {
        return runCatching {
            val root = Environment.getExternalStorageDirectory()
            val stat = StatFs(root.absolutePath)
            val total = stat.totalBytes
            val avail = stat.availableBytes
            val used = (total - avail).coerceAtLeast(0L)
            val sandboxDir = File(pathValidator.sandboxRootCanonical)
            val sandboxCount = if (sandboxDir.exists() && sandboxDir.isDirectory) {
                sandboxDir.walkTopDown().maxDepth(3).count { it.isFile }
            } else 0

            val payload = buildJsonObject {
                put("rootPath", root.absolutePath)
                put("totalGB", formatGb(total))
                put("usedGB", formatGb(used))
                put("availableGB", formatGb(avail))
                put("usedPercent", if (total > 0L) ((used * 100L) / total).toInt() else 0)
                put("sandboxPath", pathValidator.sandboxRootCanonical)
                put("sandboxFileCount", sandboxCount)
            }
            ToolResult(true, payload.toString())
        }.getOrElse { ToolResult(false, "读取存储空间信息失败：${it.message}") }
    }

    private fun executeQueryRecent(
        mediaType: String,
        query: String,
        hours: Int,
        limit: Int
    ): ToolResult {
        val collection: Uri = when (mediaType) {
            "images", "screenshots" -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            "videos" -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            "audio" -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
            "downloads" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                MediaStore.Downloads.EXTERNAL_CONTENT_URI
            } else {
                MediaStore.Files.getContentUri("external")
            }
            else -> MediaStore.Files.getContentUri("external")
        }

        val selections = mutableListOf<String>()
        val selArgs = mutableListOf<String>()

        if (hours > 0) {
            val cutoffSec = (System.currentTimeMillis() / 1000L) - hours * 3600L
            selections += "${MediaStore.MediaColumns.DATE_MODIFIED} >= ?"
            selArgs += cutoffSec.toString()
        }
        if (mediaType == "screenshots") {
            @Suppress("DEPRECATION")
            selections += "${MediaStore.MediaColumns.DATA} LIKE ?"
            selArgs += "%Screenshots%"
        }
        if (query.isNotEmpty()) {
            selections += "${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ?"
            selArgs += "%$query%"
        }
        if (mediaType == "all") {
            selections += "${MediaStore.MediaColumns.SIZE} > 0"
        }

        @Suppress("DEPRECATION")
        val projection = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DATE_MODIFIED,
            MediaStore.MediaColumns.DATA,
            MediaStore.MediaColumns.MIME_TYPE
        )
        val fmt = DateTimeFormatter.ofPattern("MM-dd HH:mm", Locale.CHINA)
        val zone = ZoneId.systemDefault()
        val rows = mutableListOf<String>()

        return runCatching {
            context.contentResolver.query(
                collection,
                projection,
                if (selections.isEmpty()) null else selections.joinToString(" AND "),
                if (selArgs.isEmpty()) null else selArgs.toTypedArray(),
                "${MediaStore.MediaColumns.DATE_MODIFIED} DESC"
            )?.use { cursor ->
                while (cursor.moveToNext() && rows.size < limit) {
                    val id = cursor.getLong(0)
                    val name = cursor.getString(1).orEmpty().ifBlank { "item_$id" }
                    val size = cursor.getLong(2)
                    val modSec = cursor.getLong(3)
                    val path = cursor.getString(4).orEmpty()
                    val mime = cursor.getString(5).orEmpty()
                    val ts = Instant.ofEpochSecond(modSec).atZone(zone).format(fmt)
                    val sizeLabel = formatSize(size)
                    val uriHint = path.ifBlank { ContentUris.withAppendedId(collection, id).toString() }
                    rows += "- [$ts] $name ($sizeLabel${if (mime.isNotBlank()) ", $mime" else ""}) · $uriHint"
                }
            }
            if (rows.isEmpty()) {
                ToolResult(true, "未在媒体库中找到符合条件的记录（type=$mediaType, hours=$hours）。")
            } else {
                ToolResult(true, "共找到 ${rows.size} 条最新媒体/文件：\n${rows.joinToString("\n")}")
            }
        }.getOrElse { ToolResult(false, "查询 MediaStore 失败（请确认已授存储或媒体权限）：${it.message}") }
    }

    private fun formatGb(bytes: Long): String =
        String.format(Locale.US, "%.2f", bytes / (1024.0 * 1024.0 * 1024.0))

    private fun formatSize(bytes: Long): String = when {
        bytes >= 1024L * 1024L -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
        bytes >= 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
        else -> "$bytes B"
    }
}
