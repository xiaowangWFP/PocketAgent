package com.pocketagent.tools.system

import com.pocketagent.core.agent.DiffPreview
import com.pocketagent.core.agent.MemoryRetriever
import com.pocketagent.core.agent.RiskLevel
import com.pocketagent.data.db.UserMemoryDao
import com.pocketagent.data.db.UserMemoryEntity
import com.pocketagent.tools.AgentTool
import com.pocketagent.tools.ToolResult
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.util.UUID

interface MemoryStore {
    suspend fun getAll(): List<UserMemoryEntity>
    suspend fun upsert(entity: UserMemoryEntity)
    suspend fun deleteById(id: String)
}

class RoomMemoryStore(private val dao: UserMemoryDao) : MemoryStore {
    override suspend fun getAll(): List<UserMemoryEntity> = dao.getAllSync()
    override suspend fun upsert(entity: UserMemoryEntity) = dao.upsert(entity)
    override suspend fun deleteById(id: String) = dao.deleteById(id)
}

class SaveMemoryTool(
    private val store: MemoryStore
) : AgentTool {

    constructor(dao: UserMemoryDao) : this(RoomMemoryStore(dao))

    override val name = "save_memory"
    override val description = "保存、按相关性检索或删除用户的长期习惯与归档规则记忆（如“电子发票统一放到 Documents/发票/”）。"
    override val riskLevel = RiskLevel.SAFE_WRITE
    override val parametersSchema: JsonObject = buildJsonObject {
        put("type", "object")
        put(
            "properties",
            buildJsonObject {
                put("action", buildJsonObject {
                    put("type", "string")
                    put("enum", buildJsonArray {
                        add(JsonPrimitive("SAVE"))
                        add(JsonPrimitive("SEARCH"))
                        add(JsonPrimitive("DELETE"))
                    })
                    put("description", "操作类型：SAVE（默认）保存或更新、SEARCH 按关键词召回全部历史记忆、DELETE 删除")
                })
                put("category", buildJsonObject {
                    put("type", "string")
                    put("enum", buildJsonArray {
                        add(JsonPrimitive("preference"))
                        add(JsonPrimitive("folder_rule"))
                        add(JsonPrimitive("fact"))
                    })
                    put("description", "记忆类别，默认 preference")
                })
                put("content", buildJsonObject {
                    put("type", "string")
                    put("description", "记忆文本内容（DELETE 时也可传入记忆 ID 或关键词）")
                })
            }
        )
        put("required", buildJsonArray { add(JsonPrimitive("content")) })
    }

    override fun evaluateRiskLevel(args: JsonObject): RiskLevel {
        return when (args["action"]?.jsonPrimitive?.contentOrNull?.uppercase()?.trim()) {
            "SEARCH" -> RiskLevel.READ_ONLY
            else -> RiskLevel.SAFE_WRITE
        }
    }

    override fun buildApprovalPreview(args: JsonObject): List<DiffPreview> {
        val action = args["action"]?.jsonPrimitive?.contentOrNull?.uppercase()?.trim() ?: "SAVE"
        val category = args["category"]?.jsonPrimitive?.contentOrNull?.trim() ?: "preference"
        val content = args["content"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        return listOf(
            DiffPreview(
                id = "mem_1",
                actionLabel = if (action == "DELETE") "删除记忆" else "记住习惯",
                source = "[$category] $content",
                target = null
            )
        )
    }

    override fun buildApprovalTitle(args: JsonObject, previews: List<DiffPreview>): String =
        if (args["action"]?.jsonPrimitive?.contentOrNull?.uppercase() == "DELETE") "确认删除个人记忆" else "确认保存个人记忆"

    override suspend fun execute(args: JsonObject, approvedSelection: Set<String>?): ToolResult {
        val action = args["action"]?.jsonPrimitive?.contentOrNull?.uppercase()?.trim() ?: "SAVE"
        val category = (args["category"]?.jsonPrimitive?.contentOrNull?.lowercase()?.trim() ?: "preference")
            .takeIf { it in setOf("preference", "folder_rule", "fact") } ?: "preference"
        val content = args["content"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (content.isEmpty()) {
            return ToolResult(false, "参数 content 不能为空")
        }

        val now = System.currentTimeMillis()
        val existing = store.getAll()

        return when (action) {
            "SEARCH" -> {
                val queryTokens = MemoryRetriever.extractTokens(content)
                val ranked = existing
                    .map { it to MemoryRetriever.score(it, queryTokens) }
                    .filter { it.second > 0.0 || it.first.content.contains(content, ignoreCase = true) }
                    .sortedWith(compareByDescending<Pair<UserMemoryEntity, Double>> { it.second }.thenByDescending { it.first.updatedAt })
                    .take(15)
                if (ranked.isEmpty()) {
                    ToolResult(true, "未检索到与「$content」相关的记忆（当前共 ${existing.size} 条记忆）。")
                } else {
                    val lines = ranked.joinToString("\n") { (m, _) -> "- [${m.id}][${m.category}] ${m.content}" }
                    ToolResult(true, "检索到 ${ranked.size} 条相关记忆：\n$lines")
                }
            }
            "DELETE" -> {
                val matched = existing.filter {
                    it.id == content || it.content.contains(content, ignoreCase = true)
                }
                if (matched.isEmpty()) {
                    return ToolResult(false, "未找到匹配的记忆：$content")
                }
                for (item in matched) {
                    store.deleteById(item.id)
                }
                ToolResult(true, "已删除 ${matched.size} 条匹配记忆。")
            }
            else -> {
                val exact = existing.firstOrNull {
                    it.category.equals(category, ignoreCase = true) &&
                        it.content.trim().equals(content, ignoreCase = true)
                }
                if (exact != null) {
                    store.upsert(exact.copy(updatedAt = now))
                    ToolResult(true, "该记忆已存在，已刷新更新时间：[${exact.category}] ${exact.content}")
                } else {
                    val duplicate = existing.firstOrNull {
                        it.category.equals(category, ignoreCase = true) &&
                            MemoryRetriever.isNearDuplicate(it.content, content)
                    }
                    if (duplicate != null) {
                        store.upsert(duplicate.copy(content = content, updatedAt = now))
                        ToolResult(true, "检测到相近记忆，已合并更新：[${duplicate.category}] $content")
                    } else {
                        val entity = UserMemoryEntity(
                            id = "mem_${UUID.randomUUID().toString().take(8)}",
                            category = category,
                            content = content,
                            updatedAt = now
                        )
                        store.upsert(entity)
                        ToolResult(true, "已保存长期记忆：[${entity.category}] ${entity.content}")
                    }
                }
            }
        }
    }
}
