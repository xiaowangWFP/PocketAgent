package com.pocketagent.tools.file

import com.pocketagent.core.agent.DiffPreview
import com.pocketagent.core.agent.RiskLevel
import com.pocketagent.core.undo.UndoLogEntry
import com.pocketagent.core.undo.UndoManager
import com.pocketagent.tools.AgentTool
import com.pocketagent.tools.ToolResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File
import java.util.UUID

/**
 * Undoable local text/Markdown note editor supporting append, prepend,
 * targeted replacement, and full overwrite with automatic backup via UndoManager.
 */
class EditTextFileTool(
    private val validator: PathSecurityValidator,
    private val undoManager: UndoManager
) : AgentTool {

    override val name = "edit_text_file"
    override val description =
        "编辑已有本地文本/Markdown 笔记（支持 md/txt/csv/json/yaml/log/xml/ini/conf/toml，≤2MB）。" +
            "动作：append（末尾追加）、prepend（开头插入）、replace（精确替换 oldText -> newText）、overwrite（整篇重写）。" +
            "修改前自动备份进内置回收站，支持对话一键撤销。"

    override val riskLevel = RiskLevel.CONFIRM_REQUIRED

    override val parametersSchema: JsonObject = buildJsonObject {
        put("type", "object")
        put(
            "properties",
            buildJsonObject {
                put("action", buildJsonObject {
                    put("type", "string")
                    put("enum", buildJsonArray {
                        listOf("append", "prepend", "replace", "overwrite").forEach { add(JsonPrimitive(it)) }
                    })
                })
                put("path", buildJsonObject {
                    put("type", "string")
                    put("description", "文本文件绝对路径（支持快捷目录）")
                })
                put("content", buildJsonObject {
                    put("type", "string")
                    put("description", "append / prepend / overwrite 时写入的文本")
                })
                put("oldText", buildJsonObject {
                    put("type", "string")
                    put("description", "replace 时要被替换的原文片段")
                })
                put("newText", buildJsonObject {
                    put("type", "string")
                    put("description", "replace 时替换后的新文本")
                })
                put("replaceAll", buildJsonObject {
                    put("type", "boolean")
                    put("description", "replace 时是否替换全部匹配项，默认 false")
                })
            }
        )
        put("required", buildJsonArray {
            add(JsonPrimitive("action"))
            add(JsonPrimitive("path"))
        })
    }

    override fun extractPaths(args: JsonObject): List<String> {
        val raw = args["path"]?.jsonPrimitive?.contentOrNull?.trim() ?: return emptyList()
        return listOf(validator.expandShortcut(raw))
    }

    override fun evaluateRiskLevel(args: JsonObject): RiskLevel {
        return when (args["action"]?.jsonPrimitive?.contentOrNull?.lowercase()?.trim()) {
            "append", "prepend" -> RiskLevel.SAFE_WRITE
            else -> RiskLevel.CONFIRM_REQUIRED
        }
    }

    override fun buildApprovalPreview(args: JsonObject): List<DiffPreview> {
        val action = args["action"]?.jsonPrimitive?.contentOrNull?.uppercase()?.trim().orEmpty()
        val path = args["path"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val detail = when (action.lowercase()) {
            "replace" -> "${args["oldText"]?.jsonPrimitive?.contentOrNull.orEmpty().take(60)} -> ${args["newText"]?.jsonPrimitive?.contentOrNull.orEmpty().take(60)}"
            else -> args["content"]?.jsonPrimitive?.contentOrNull.orEmpty().take(90)
        }
        return listOf(DiffPreview("edit_1", action.ifBlank { "EDIT" }, path, detail))
    }

    override fun buildApprovalTitle(args: JsonObject, previews: List<DiffPreview>): String =
        "确认编辑文本文件"

    override suspend fun execute(args: JsonObject, approvedSelection: Set<String>?): ToolResult =
        withContext(Dispatchers.IO) {
            val action = args["action"]?.jsonPrimitive?.contentOrNull?.lowercase()?.trim().orEmpty()
            val rawPath = args["path"]?.jsonPrimitive?.contentOrNull?.trim()
                ?: return@withContext ToolResult(false, "缺少 path 参数")
            val file = validator.validateWritePath(rawPath).getOrElse {
                return@withContext ToolResult(false, it.message ?: "路径校验失败")
            }
            val ext = file.extension.lowercase()
            if (ext !in ALLOWED_EXTS) {
                return@withContext ToolResult(false, "仅支持编辑纯文本扩展名（${ALLOWED_EXTS.joinToString("/")}），当前：.$ext")
            }
            if (!file.exists() || !file.isFile) {
                return@withContext ToolResult(false, "文件不存在：${file.absolutePath}（如需新建请使用 export_document）")
            }
            if (file.length() > MAX_FILE_BYTES) {
                return@withContext ToolResult(false, "文件过大（>${MAX_FILE_BYTES / 1024 / 1024}MB），已拒绝整文件编辑。")
            }

            val originalText = runCatching { file.readText(Charsets.UTF_8) }.getOrElse {
                return@withContext ToolResult(false, "读取原文件失败：${it.message}")
            }

            val (updatedText, summary) = when (action) {
                "append" -> {
                    val content = args["content"]?.jsonPrimitive?.contentOrNull
                        ?: return@withContext ToolResult(false, "缺少 content 参数")
                    val sep = if (originalText.isEmpty() || originalText.endsWith("\n")) "" else "\n"
                    (originalText + sep + content) to "已在末尾追加 ${content.length} 字符"
                }
                "prepend" -> {
                    val content = args["content"]?.jsonPrimitive?.contentOrNull
                        ?: return@withContext ToolResult(false, "缺少 content 参数")
                    val sep = if (content.endsWith("\n") || originalText.isEmpty()) "" else "\n"
                    (content + sep + originalText) to "已在开头插入 ${content.length} 字符"
                }
                "replace" -> {
                    val oldText = args["oldText"]?.jsonPrimitive?.contentOrNull
                        ?: return@withContext ToolResult(false, "缺少 oldText 参数")
                    if (oldText.isEmpty()) return@withContext ToolResult(false, "oldText 不能为空")
                    val newText = args["newText"]?.jsonPrimitive?.contentOrNull ?: ""
                    val replaceAll = args["replaceAll"]?.jsonPrimitive?.booleanOrNull ?: false
                    if (!originalText.contains(oldText)) {
                        return@withContext ToolResult(false, "未在文件中找到匹配的 oldText，未做修改。")
                    }
                    val count = if (replaceAll) {
                        originalText.windowed(oldText.length) { if (it == oldText) 1 else 0 }.sum()
                    } else 1
                    val out = if (replaceAll) {
                        originalText.replace(oldText, newText)
                    } else {
                        originalText.replaceFirst(oldText, newText)
                    }
                    out to "已替换 $count 处内容"
                }
                "overwrite" -> {
                    val content = args["content"]?.jsonPrimitive?.contentOrNull
                        ?: return@withContext ToolResult(false, "缺少 content 参数")
                    content to "已覆盖写入 ${content.length} 字符"
                }
                else -> return@withContext ToolResult(false, "不支持的 edit_text_file action：$action")
            }

            val batchId = "edit_${UUID.randomUUID().toString().take(8)}"
            val backupFile = runCatching {
                undoManager.backupFileBeforeEdit(file, batchId, "e1")
            }.getOrElse {
                return@withContext ToolResult(false, "备份原文件失败，已取消编辑：${it.message}")
            }

            val writeOk = runCatching {
                val tmp = File(file.parentFile, ".${file.name}.pa_tmp")
                tmp.writeText(updatedText, Charsets.UTF_8)
                if (!tmp.renameTo(file)) {
                    file.writeText(updatedText, Charsets.UTF_8)
                    tmp.delete()
                }
            }
            if (writeOk.isFailure) {
                backupFile.delete()
                return@withContext ToolResult(false, "写入文件失败：${writeOk.exceptionOrNull()?.message}")
            }

            undoManager.recordBatch(batchId, listOf(UndoLogEntry("BACKUP_EDIT", file.absolutePath, backupFile.absolutePath)))
            ToolResult(
                success = true,
                content = "$summary：${file.absolutePath}（已自动备份，可一键撤销）",
                uiMetadata = mapOf(
                    "undoBatchId" to batchId,
                    "undoReverted" to "false"
                )
            )
        }

    companion object {
        private const val MAX_FILE_BYTES = 2L * 1024L * 1024L
        private val ALLOWED_EXTS = setOf(
            "md", "txt", "csv", "json", "yaml", "yml", "log", "xml", "ini", "conf", "toml"
        )
    }
}
