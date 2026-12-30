package com.pocketagent.tools.file

import android.content.Context
import android.provider.MediaStore
import com.pocketagent.core.agent.RiskLevel
import com.pocketagent.core.media.InlineMediaType
import com.pocketagent.core.media.MediaSourceClassifier
import com.pocketagent.data.db.AppDatabase
import com.pocketagent.data.db.FileIndexMetaEntity
import com.pocketagent.tools.AgentTool
import com.pocketagent.tools.ToolResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

class SearchFilesTool(
    private val context: Context,
    private val database: AppDatabase,
    private val validator: PathSecurityValidator
) : AgentTool {

    override val name = "search_files"
    override val description = "联合检索手机 MediaStore 文件库、常用公共目录与本地 FTS5 索引（同时搜索文件名和已缓存的文档/图片 OCR 文本）。"
    override val riskLevel = RiskLevel.READ_ONLY
    override val parametersSchema: JsonObject = buildJsonObject {
        put("type", "object")
        put(
            "properties",
            buildJsonObject {
                put("query", buildJsonObject {
                    put("type", "string")
                    put("description", "关键词（匹配文件名或已缓存的正文/OCR 文本），可为空")
                })
                put("extensions", buildJsonObject {
                    put("type", "array")
                    put("items", buildJsonObject { put("type", "string") })
                    put("description", "扩展名过滤列表，如 [\"pdf\", \"docx\", \"jpg\"]")
                })
                put("dateFrom", buildJsonObject {
                    put("type", "string")
                    put("description", "起始日期（yyyy-MM-dd，可选）")
                })
                put("dateTo", buildJsonObject {
                    put("type", "string")
                    put("description", "截止日期（yyyy-MM-dd，可选）")
                })
                put("searchOcr", buildJsonObject {
                    put("type", "boolean")
                    put("description", "是否同时检索 FTS5 缓存的 OCR/文档文本，默认 true")
                })
                put("limit", buildJsonObject {
                    put("type", "integer")
                    put("description", "返回数量上限，默认 20，最大 60")
                })
            }
        )
    }

    private data class MatchItem(
        val path: String,
        val name: String,
        val sizeBytes: Long,
        val lastModifiedMs: Long,
        val source: String,
        val snippet: String? = null
    )

    override suspend fun execute(args: JsonObject, approvedSelection: Set<String>?): ToolResult =
        withContext(Dispatchers.IO) {
            val query = args["query"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val extensions = (args["extensions"] as? JsonArray)
                ?.mapNotNull { it.jsonPrimitive.contentOrNull?.lowercase()?.trimStart('.') }
                ?.filter { it.isNotEmpty() }
                ?.toSet()
                .orEmpty()
            val dateFromMs = parseDateStartMs(args["dateFrom"]?.jsonPrimitive?.contentOrNull)
            val dateToMs = parseDateEndMs(args["dateTo"]?.jsonPrimitive?.contentOrNull)
            val searchOcr = args["searchOcr"]?.jsonPrimitive?.booleanOrNull ?: true
            val limit = (args["limit"]?.jsonPrimitive?.intOrNull ?: 20).coerceIn(1, 60)

            val results = linkedMapOf<String, MatchItem>()

            // 1. FTS5 + LIKE index search (instant hit on cached docs & OCR text)
            if (searchOcr && query.isNotEmpty()) {
                val rawFtsHits = database.searchIndex(query, (limit * 2).coerceAtMost(120))
                val candidateHits = rawFtsHits.filter { hit ->
                    matchesFilters(hit.path, hit.lastModified, extensions, dateFromMs, dateToMs)
                }
                val ftsHits = filterAndPruneStaleIndexHits(
                    hits = candidateHits,
                    limit = limit,
                    existsCheck = { path ->
                        val f = File(path)
                        f.exists() && f.isFile
                    },
                    onPrune = { stalePath ->
                        database.fileIndexDao().deleteByPath(stalePath)
                    }
                )
                for (hit in ftsHits) {
                    val snippet = hit.extractedText?.let { buildSnippet(it, query) }
                    results[hit.path] = MatchItem(
                        path = hit.path,
                        name = hit.fileName,
                        sizeBytes = hit.sizeBytes,
                        lastModifiedMs = hit.lastModified,
                        source = "fts_cache",
                        snippet = snippet
                    )
                }
            }

            // 2. MediaStore.Files query (millisecond indexed scan on Android)
            if (results.size < limit) {
                queryMediaStore(query, extensions, dateFromMs, dateToMs, limit - results.size).forEach { item ->
                    results.putIfAbsent(item.path, item)
                }
            }

            // 3. Bounded fallback walk on key public dirs (catches newly written or unindexed files)
            if (results.size < limit) {
                val root = validator.allowedRootCanonical
                val dirs = listOf(
                    File("$root/Download"),
                    File("$root/Download/WeiXin"),
                    File("$root/Documents"),
                    File("$root/DCIM/Screenshots"),
                    File("$root/Pictures/Screenshots")
                )
                for (dir in dirs) {
                    if (results.size >= limit) break
                    if (!dir.exists() || !dir.isDirectory) continue
                    scanDirBounded(dir, query, extensions, dateFromMs, dateToMs, limit - results.size, maxDepth = 2)
                        .forEach { item -> results.putIfAbsent(item.path, item) }
                }
            }

            val sorted = results.values
                .sortedByDescending { it.lastModifiedMs }
                .take(limit)

            val fmt = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
                .withZone(ZoneId.systemDefault())

            val hasInlineMedia = sorted.any { item ->
                val ext = item.name.substringAfterLast('.', "").lowercase()
                MediaSourceClassifier.classify(item.path) != InlineMediaType.IMAGE ||
                    ext in setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "heic")
            }

            val payload = buildJsonObject {
                put("query", query)
                put("matchCount", sorted.size)
                if (hasInlineMedia) {
                    put("inlineHint", "命中本机图片/音频/视频：若用户想看/听，请直接在回复中用 ![简短说明](path) 内联展示，勿擅自调 open_file 跳转，也无需额外附本地下载链接。")
                }
                put(
                    "matches",
                    buildJsonArray {
                        for (item in sorted) {
                            add(buildJsonObject {
                                put("name", item.name)
                                put("path", item.path)
                                put("sizeBytes", item.sizeBytes)
                                put("lastModified", fmt.format(Instant.ofEpochMilli(item.lastModifiedMs)))
                                put("source", item.source)
                                if (!item.snippet.isNullOrBlank()) {
                                    put("snippet", item.snippet)
                                }
                            })
                        }
                    }
                )
            }
            ToolResult(true, payload.toString())
        }

    private fun queryMediaStore(
        query: String,
        extensions: Set<String>,
        dateFromMs: Long?,
        dateToMs: Long?,
        maxRows: Int
    ): List<MatchItem> {
        val items = mutableListOf<MatchItem>()
        val uri = MediaStore.Files.getContentUri("external")
        val projection = arrayOf(
            MediaStore.Files.FileColumns.DATA,
            MediaStore.Files.FileColumns.DISPLAY_NAME,
            MediaStore.Files.FileColumns.SIZE,
            MediaStore.Files.FileColumns.DATE_MODIFIED
        )
        val selectionParts = mutableListOf<String>()
        val selectionArgs = mutableListOf<String>()
        if (query.isNotEmpty()) {
            selectionParts += "${MediaStore.Files.FileColumns.DISPLAY_NAME} LIKE ?"
            selectionArgs += "%$query%"
        }
        if (dateFromMs != null) {
            selectionParts += "${MediaStore.Files.FileColumns.DATE_MODIFIED} >= ?"
            selectionArgs += (dateFromMs / 1000L).toString()
        }
        if (dateToMs != null) {
            selectionParts += "${MediaStore.Files.FileColumns.DATE_MODIFIED} <= ?"
            selectionArgs += (dateToMs / 1000L).toString()
        }
        val selection = selectionParts.joinToString(" AND ").ifEmpty { null }
        val argsArray = if (selectionArgs.isEmpty()) null else selectionArgs.toTypedArray()

        runCatching {
            context.contentResolver.query(
                uri,
                projection,
                selection,
                argsArray,
                "${MediaStore.Files.FileColumns.DATE_MODIFIED} DESC"
            )?.use { cursor ->
                val dataIdx = cursor.getColumnIndex(MediaStore.Files.FileColumns.DATA)
                val nameIdx = cursor.getColumnIndex(MediaStore.Files.FileColumns.DISPLAY_NAME)
                val sizeIdx = cursor.getColumnIndex(MediaStore.Files.FileColumns.SIZE)
                val modIdx = cursor.getColumnIndex(MediaStore.Files.FileColumns.DATE_MODIFIED)

                var scanned = 0
                while (cursor.moveToNext() && items.size < maxRows && scanned < 600) {
                    scanned++
                    val path = if (dataIdx >= 0) cursor.getString(dataIdx) else null
                    if (path.isNullOrBlank()) continue
                    if (validator.validateReadPath(path).isFailure) continue
                    val modMs = if (modIdx >= 0) cursor.getLong(modIdx) * 1000L else 0L
                    if (!matchesFilters(path, modMs, extensions, dateFromMs, dateToMs)) continue
                    val f = File(path)
                    if (!f.exists() || !f.isFile) continue
                    val displayName = (if (nameIdx >= 0) cursor.getString(nameIdx) else null) ?: f.name
                    val size = if (sizeIdx >= 0) cursor.getLong(sizeIdx) else f.length()
                    items += MatchItem(path, displayName, size, modMs, "mediastore")
                }
            }
        }
        return items
    }

    private fun scanDirBounded(
        root: File,
        query: String,
        extensions: Set<String>,
        dateFromMs: Long?,
        dateToMs: Long?,
        maxRows: Int,
        maxDepth: Int
    ): List<MatchItem> {
        val out = mutableListOf<MatchItem>()
        val lowerQuery = query.lowercase()
        val stack = ArrayDeque<Pair<File, Int>>()
        stack.addLast(root to 0)
        var visited = 0

        while (stack.isNotEmpty() && out.size < maxRows && visited < 400) {
            val (dir, depth) = stack.removeFirst()
            val files = dir.listFiles() ?: continue
            for (f in files) {
                visited++
                if (f.isDirectory) {
                    if (depth < maxDepth && !f.name.startsWith('.')) {
                        stack.addLast(f to depth + 1)
                    }
                    continue
                }
                if (lowerQuery.isNotEmpty() && !f.name.lowercase().contains(lowerQuery)) continue
                val modMs = f.lastModified()
                if (!matchesFilters(f.absolutePath, modMs, extensions, dateFromMs, dateToMs)) continue
                out += MatchItem(f.absolutePath, f.name, f.length(), modMs, "filesystem")
                if (out.size >= maxRows) break
            }
        }
        return out
    }

    private fun matchesFilters(
        path: String,
        lastModifiedMs: Long,
        extensions: Set<String>,
        dateFromMs: Long?,
        dateToMs: Long?
    ): Boolean {
        if (extensions.isNotEmpty()) {
            val ext = path.substringAfterLast('.', "").lowercase()
            if (ext !in extensions) return false
        }
        if (dateFromMs != null && lastModifiedMs < dateFromMs) return false
        if (dateToMs != null && lastModifiedMs > dateToMs) return false
        return true
    }

    private fun parseDateStartMs(raw: String?): Long? {
        if (raw.isNullOrBlank()) return null
        return runCatching {
            LocalDate.parse(raw.trim()).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        }.getOrNull()
    }

    private fun parseDateEndMs(raw: String?): Long? {
        if (raw.isNullOrBlank()) return null
        return runCatching {
            LocalDate.parse(raw.trim()).plusDays(1).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli() - 1L
        }.getOrNull()
    }

    private fun buildSnippet(text: String, query: String): String {
        val idx = text.lowercase().indexOf(query.lowercase())
        if (idx < 0) return text.take(120).replace('\n', ' ')
        val start = (idx - 40).coerceAtLeast(0)
        val end = (idx + query.length + 80).coerceAtMost(text.length)
        return text.substring(start, end).replace('\n', ' ')
    }

    companion object {
        internal suspend fun filterAndPruneStaleIndexHits(
            hits: List<FileIndexMetaEntity>,
            limit: Int,
            existsCheck: (String) -> Boolean,
            onPrune: suspend (String) -> Unit
        ): List<FileIndexMetaEntity> {
            val kept = ArrayList<FileIndexMetaEntity>(minOf(hits.size, limit))
            for (hit in hits) {
                if (!existsCheck(hit.path)) {
                    runCatching { onPrune(hit.path) }
                    continue
                }
                kept += hit
                if (kept.size >= limit) break
            }
            return kept
        }
    }
}
