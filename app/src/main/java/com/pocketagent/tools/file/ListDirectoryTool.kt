package com.pocketagent.tools.file

import com.pocketagent.core.agent.RiskLevel
import com.pocketagent.tools.AgentTool
import com.pocketagent.tools.ToolResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

class ListDirectoryTool(
    private val validator: PathSecurityValidator
) : AgentTool {

    override val name = "list_directory"
    override val description = "浏览手机指定公共目录下的文件和子文件夹（默认按修改时间倒序分页返回）。常用路径：Download、Download/WeiXin、Documents、DCIM/Screenshots、Pictures/Screenshots。"
    override val riskLevel = RiskLevel.READ_ONLY
    override val parametersSchema: JsonObject = buildJsonObject {
        put("type", "object")
        put(
            "properties",
            buildJsonObject {
                put("path", buildJsonObject {
                    put("type", "string")
                    put("description", "目录绝对路径或简称（如 Download、Documents、Screenshots）")
                })
                put("sortBy", buildJsonObject {
                    put("type", "string")
                    put("enum", buildJsonArray {
                        add(kotlinx.serialization.json.JsonPrimitive("time"))
                        add(kotlinx.serialization.json.JsonPrimitive("name"))
                        add(kotlinx.serialization.json.JsonPrimitive("size"))
                    })
                    put("description", "排序字段，默认 time（修改时间倒序）")
                })
                put("limit", buildJsonObject {
                    put("type", "integer")
                    put("description", "返回条数上限，默认 30，最大 100")
                })
                put("offset", buildJsonObject {
                    put("type", "integer")
                    put("description", "分页偏移量，默认 0")
                })
            }
        )
    }

    override fun extractPaths(args: JsonObject): List<String> {
        val raw = args["path"]?.jsonPrimitive?.contentOrNull
        return listOf(validator.expandShortcut(raw ?: "Download"))
    }

    override suspend fun execute(args: JsonObject, approvedSelection: Set<String>?): ToolResult =
        withContext(Dispatchers.IO) {
            val rawPath = args["path"]?.jsonPrimitive?.contentOrNull ?: "Download"
            val sortBy = args["sortBy"]?.jsonPrimitive?.contentOrNull ?: "time"
            val limit = (args["limit"]?.jsonPrimitive?.intOrNull ?: 30).coerceIn(1, 100)
            val offset = (args["offset"]?.jsonPrimitive?.intOrNull ?: 0).coerceAtLeast(0)

            val dir = validator.validateReadPath(rawPath).getOrElse {
                return@withContext ToolResult(false, it.message ?: "路径校验失败")
            }
            if (!dir.exists()) {
                return@withContext ToolResult(false, "目录不存在：${dir.absolutePath}")
            }
            if (!dir.isDirectory) {
                return@withContext ToolResult(false, "目标不是目录：${dir.absolutePath}")
            }

            val children = dir.listFiles()
                ?: return@withContext ToolResult(
                    false,
                    "无法读取目录内容（请确认已授予「所有文件访问权限」）：${dir.absolutePath}"
                )

            val sorted = when (sortBy.lowercase()) {
                "name" -> children.sortedBy { it.name.lowercase() }
                "size" -> children.sortedByDescending { if (it.isFile) it.length() else -1L }
                else -> children.sortedByDescending { it.lastModified() }
            }
            val page = sorted.drop(offset).take(limit)
            val fmt = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
                .withZone(ZoneId.systemDefault())

            val resultJson = buildJsonObject {
                put("directory", dir.absolutePath)
                put("totalCount", sorted.size)
                put("offset", offset)
                put("hasMore", offset + page.size < sorted.size)
                put(
                    "items",
                    buildJsonArray {
                        for (file in page) {
                            add(buildJsonObject {
                                put("name", file.name)
                                put("path", file.absolutePath)
                                put("isDir", file.isDirectory)
                                put("sizeBytes", if (file.isFile) file.length() else 0L)
                                put("extension", if (file.isFile) file.extension.lowercase() else "")
                                put("lastModified", fmt.format(Instant.ofEpochMilli(file.lastModified())))
                            })
                        }
                    }
                )
            }
            ToolResult(true, resultJson.toString())
        }
}
