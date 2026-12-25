package com.pocketagent.tools.file

import com.pocketagent.core.agent.DiffPreview
import com.pocketagent.core.agent.RiskLevel
import com.pocketagent.core.undo.UndoLogEntry
import com.pocketagent.core.undo.UndoManager
import com.pocketagent.tools.AgentTool
import com.pocketagent.tools.ToolResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File
import java.util.UUID

class FileOrganizeTool(
    private val validator: PathSecurityValidator,
    private val undoManager: UndoManager
) : AgentTool {

    override val name = "file_organize"
    override val description = "批量执行文件整理操作（RENAME 重命名 / MOVE 移动 / TRASH 移入内置回收站 / MKDIR 新建目录 / UNZIP 安全解压 ZIP）。必须经由用户可视化勾选确认卡片批准；TRASH 不会物理删除，全批次支持一键撤销。"
    override val riskLevel = RiskLevel.CONFIRM_REQUIRED
    override val parametersSchema: JsonObject = buildJsonObject {
        put("type", "object")
        put(
            "properties",
            buildJsonObject {
                put("operations", buildJsonObject {
                    put("type", "array")
                    put("description", "操作列表（建议合并同类操作减少确认次数）")
                    put("items", buildJsonObject {
                        put("type", "object")
                        put("properties", buildJsonObject {
                            put("id", buildJsonObject { put("type", "string") })
                            put("action", buildJsonObject {
                                put("type", "string")
                                put("enum", buildJsonArray {
                                    add(JsonPrimitive("RENAME"))
                                    add(JsonPrimitive("MOVE"))
                                    add(JsonPrimitive("TRASH"))
                                    add(JsonPrimitive("MKDIR"))
                                    add(JsonPrimitive("UNZIP"))
                                })
                            })
                            put("sourcePath", buildJsonObject { put("type", "string") })
                            put("targetPath", buildJsonObject { put("type", "string") })
                        })
                        put("required", buildJsonArray {
                            add(JsonPrimitive("id"))
                            add(JsonPrimitive("action"))
                        })
                    })
                })
            }
        )
        put("required", buildJsonArray { add(JsonPrimitive("operations")) })
    }

    private data class ParsedOp(
        val id: String,
        val action: String,
        val sourcePath: String,
        val targetPath: String
    )

    private fun parseOps(args: JsonObject): List<ParsedOp> {
        val arr = args["operations"] as? JsonArray ?: return emptyList()
        return arr.mapIndexedNotNull { idx, element ->
            val obj = element as? JsonObject ?: return@mapIndexedNotNull null
            val action = obj["action"]?.jsonPrimitive?.contentOrNull?.uppercase()?.trim()
                ?: return@mapIndexedNotNull null
            val id = obj["id"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: "op_${idx + 1}"
            val src = obj["sourcePath"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val dst = obj["targetPath"]?.jsonPrimitive?.contentOrNull.orEmpty()
            ParsedOp(id, action, src, dst)
        }
    }

    override fun extractPaths(args: JsonObject): List<String> {
        val ops = parseOps(args)
        return buildList {
            for (op in ops) {
                if (op.sourcePath.isNotBlank()) add(validator.expandShortcut(op.sourcePath))
                if (op.targetPath.isNotBlank()) add(validator.expandShortcut(op.targetPath))
            }
        }
    }

    override fun buildApprovalPreview(args: JsonObject): List<DiffPreview> {
        return parseOps(args).map { op ->
            when (op.action) {
                "TRASH" -> DiffPreview(
                    id = op.id,
                    actionLabel = "回收站",
                    source = op.sourcePath,
                    target = "内置回收站（7天内可撤销）"
                )
                "MKDIR" -> DiffPreview(
                    id = op.id,
                    actionLabel = "新建目录",
                    source = op.targetPath.ifBlank { op.sourcePath },
                    target = null
                )
                "UNZIP" -> DiffPreview(
                    id = op.id,
                    actionLabel = "解压 ZIP",
                    source = op.sourcePath,
                    target = op.targetPath.ifBlank { op.sourcePath.removeSuffix(".zip") }
                )
                "RENAME" -> DiffPreview(
                    id = op.id,
                    actionLabel = "重命名",
                    source = op.sourcePath,
                    target = op.targetPath
                )
                else -> DiffPreview(
                    id = op.id,
                    actionLabel = "移动",
                    source = op.sourcePath,
                    target = op.targetPath
                )
            }
        }
    }

    override fun buildApprovalTitle(args: JsonObject, previews: List<DiffPreview>): String =
        "批量整理 ${previews.size} 项文件操作"

    override suspend fun execute(args: JsonObject, approvedSelection: Set<String>?): ToolResult =
        withContext(Dispatchers.IO) {
            val allOps = parseOps(args)
            if (allOps.isEmpty()) {
                return@withContext ToolResult(false, "operations 列表为空")
            }
            val selectedOps = if (approvedSelection == null) {
                allOps
            } else {
                allOps.filter { it.id in approvedSelection }
            }
            if (selectedOps.isEmpty()) {
                return@withContext ToolResult(false, "用户未勾选任何操作项，未执行变更。")
            }

            val batchId = "batch_${UUID.randomUUID().toString().take(8)}"
            val undoEntries = mutableListOf<UndoLogEntry>()
            val resultsJson = buildJsonArray {
                for (op in selectedOps) {
                    val outcome = runCatching {
                        when (op.action) {
                            "MKDIR" -> {
                                val raw = op.targetPath.ifBlank { op.sourcePath }
                                val dir = validator.validateWritePath(raw).getOrThrow()
                                if (dir.exists()) {
                                    "已存在"
                                } else {
                                    if (!dir.mkdirs()) error("无法创建目录：${dir.absolutePath}")
                                    undoEntries += UndoLogEntry("MKDIR", dir.absolutePath, dir.absolutePath)
                                    "已创建目录"
                                }
                            }
                            "TRASH" -> {
                                val src = validator.validateWritePath(op.sourcePath).getOrThrow()
                                val trashed = undoManager.moveToTrash(src, batchId, op.id)
                                undoEntries += UndoLogEntry("TRASH", src.absolutePath, trashed.absolutePath)
                                "已移入回收站"
                            }
                            "UNZIP" -> {
                                val src = validator.validateReadPath(op.sourcePath).getOrThrow()
                                if (!src.exists() || !src.isFile || !src.extension.equals("zip", ignoreCase = true)) {
                                    error("源文件不是有效的 .zip 文件：${src.absolutePath}")
                                }
                                val rawDst = op.targetPath.ifBlank {
                                    File(src.parentFile, src.nameWithoutExtension).absolutePath
                                }
                                val dstDir = validator.validateWritePath(rawDst).getOrThrow()
                                if (!dstDir.exists() && !dstDir.mkdirs()) error("无法创建解压目录：${dstDir.absolutePath}")
                                val canonicalRoot = dstDir.canonicalPath
                                var fileCount = 0
                                var totalBytes = 0L
                                val maxFiles = 200
                                val maxTotalBytes = 50L * 1024L * 1024L
                                java.util.zip.ZipInputStream(src.inputStream()).use { zip ->
                                    var entry = zip.nextEntry
                                    while (entry != null) {
                                        val entryFile = File(dstDir, entry.name)
                                        val canonicalEntry = entryFile.canonicalPath
                                        if (!canonicalEntry.startsWith("$canonicalRoot${File.separator}") && canonicalEntry != canonicalRoot) {
                                            error("检测到不安全的 Zip-Slip 路径：${entry.name}")
                                        }
                                        if (entry.isDirectory) {
                                            entryFile.mkdirs()
                                        } else {
                                            fileCount++
                                            if (fileCount > maxFiles) error("ZIP 文件数超过安全上限（>$maxFiles）")
                                            entryFile.parentFile?.mkdirs()
                                            entryFile.outputStream().use { out ->
                                                val buf = ByteArray(8192)
                                                while (true) {
                                                    val n = zip.read(buf)
                                                    if (n <= 0) break
                                                    totalBytes += n
                                                    if (totalBytes > maxTotalBytes) error("ZIP 解压体积超过 50MB 安全上限")
                                                    out.write(buf, 0, n)
                                                }
                                            }
                                            undoEntries += UndoLogEntry("TRASH", src.absolutePath, entryFile.absolutePath)
                                        }
                                        entry = zip.nextEntry
                                    }
                                }
                                "已安全解压 $fileCount 个文件至 ${dstDir.absolutePath}"
                            }
                            "RENAME", "MOVE" -> {
                                val src = validator.validateWritePath(op.sourcePath).getOrThrow()
                                val rawDst = if (op.action == "RENAME" && !op.targetPath.contains('/')) {
                                    File(src.parentFile, op.targetPath).absolutePath
                                } else {
                                    op.targetPath
                                }
                                val dst = validator.validateWritePath(rawDst).getOrThrow()
                                if (dst.exists()) error("目标路径已存在，已拒绝覆盖：${dst.absolutePath}")
                                undoManager.moveFileSafely(src, dst)
                                undoEntries += UndoLogEntry(op.action, src.absolutePath, dst.absolutePath)
                                "已完成 ${op.action}"
                            }
                            else -> error("不支持的操作类型：${op.action}")
                        }
                    }

                    add(buildJsonObject {
                        put("id", op.id)
                        put("action", op.action)
                        put("success", outcome.isSuccess)
                        put("message", outcome.getOrElse { it.message ?: "执行失败" })
                    })
                }
            }

            if (undoEntries.isNotEmpty()) {
                undoManager.recordBatch(batchId, undoEntries)
            }

            val successCount = undoEntries.size
            val meta = if (undoEntries.isNotEmpty()) {
                mapOf(
                    "undoBatchId" to batchId,
                    "undoSummary" to "已完成 $successCount 项文件整理"
                )
            } else {
                emptyMap()
            }

            val output = buildJsonObject {
                put("batchId", batchId)
                put("executedCount", selectedOps.size)
                put("succeededCount", successCount)
                put("results", resultsJson)
            }
            ToolResult(success = successCount > 0, content = output.toString(), uiMetadata = meta)
        }
}
