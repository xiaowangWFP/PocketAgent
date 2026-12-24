package com.pocketagent.tools.file

import android.content.Context
import com.pocketagent.core.agent.DiffPreview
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
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File

class ExportDocumentTool(
    private val context: Context,
    private val validator: PathSecurityValidator
) : AgentTool {

    override val name = "export_document"
    override val description = "将总结报告、发票报销表等导出保存为 md/csv/txt 文件（默认保存在 Documents/PocketAgent/），返回文件路径供 UI 提供分享按钮。"
    override val riskLevel = RiskLevel.SAFE_WRITE
    override val parametersSchema: JsonObject = buildJsonObject {
        put("type", "object")
        put(
            "properties",
            buildJsonObject {
                put("fileName", buildJsonObject {
                    put("type", "string")
                    put("description", "文件名（不含非法路径字符）")
                })
                put("format", buildJsonObject {
                    put("type", "string")
                    put("enum", buildJsonArray {
                        add(JsonPrimitive("md"))
                        add(JsonPrimitive("csv"))
                        add(JsonPrimitive("txt"))
                    })
                })
                put("content", buildJsonObject {
                    put("type", "string")
                    put("description", "UTF-8 文本内容")
                })
                put("targetDir", buildJsonObject {
                    put("type", "string")
                    put("description", "可选目标目录，默认 Documents/PocketAgent")
                })
            }
        )
        put("required", buildJsonArray {
            add(JsonPrimitive("fileName"))
            add(JsonPrimitive("format"))
            add(JsonPrimitive("content"))
        })
    }

    override fun buildApprovalPreview(args: JsonObject): List<DiffPreview> {
        val rawName = args["fileName"]?.jsonPrimitive?.contentOrNull ?: "export"
        val format = args["format"]?.jsonPrimitive?.contentOrNull?.lowercase() ?: "md"
        val dir = args["targetDir"]?.jsonPrimitive?.contentOrNull ?: "Documents/PocketAgent"
        return listOf(
            DiffPreview(
                id = "export_1",
                actionLabel = "导出文档",
                source = "$dir/${ensureExtension(sanitizeName(rawName), format)}",
                target = null
            )
        )
    }

    override fun buildApprovalTitle(args: JsonObject, previews: List<DiffPreview>): String =
        "确认导出文档"

    override suspend fun execute(args: JsonObject, approvedSelection: Set<String>?): ToolResult =
        withContext(Dispatchers.IO) {
            val rawName = args["fileName"]?.jsonPrimitive?.contentOrNull?.trim()
                ?: return@withContext ToolResult(false, "缺少参数 fileName")
            val format = (args["format"]?.jsonPrimitive?.contentOrNull?.lowercase()?.trim() ?: "md")
                .takeIf { it in setOf("md", "csv", "txt") } ?: "txt"
            val content = args["content"]?.jsonPrimitive?.contentOrNull ?: ""
            val targetDirRaw = args["targetDir"]?.jsonPrimitive?.contentOrNull
                ?.takeIf { it.isNotBlank() } ?: "${validator.allowedRootCanonical}/Documents/PocketAgent"

            val safeFileName = ensureExtension(sanitizeName(rawName), format)
            val validatedDir = validator.validateWritePath(targetDirRaw).getOrElse {
                return@withContext ToolResult(false, it.message ?: "目标目录校验失败")
            }

            val outFile = runCatching {
                if (!validatedDir.exists() && !validatedDir.mkdirs()) {
                    error("无法创建公共目录：${validatedDir.absolutePath}")
                }
                File(validatedDir, safeFileName).also { it.writeText(content, Charsets.UTF_8) }
            }.getOrElse {
                // Graceful fallback to app-private Documents dir if public write permission isn't granted
                val fallbackDir = File(context.getExternalFilesDir("Documents"), "PocketAgent")
                if (!fallbackDir.exists()) fallbackDir.mkdirs()
                File(fallbackDir, safeFileName).also { file -> file.writeText(content, Charsets.UTF_8) }
            }

            val payload = buildJsonObject {
                put("exportedPath", outFile.absolutePath)
                put("sizeBytes", outFile.length())
                put("format", format)
            }
            ToolResult(
                success = true,
                content = payload.toString(),
                uiMetadata = mapOf("exportedPath" to outFile.absolutePath)
            )
        }

    private fun sanitizeName(raw: String): String =
        raw.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim().ifEmpty { "pocket_export" }

    private fun ensureExtension(name: String, format: String): String =
        if (name.lowercase().endsWith(".$format")) name else "$name.$format"
}
