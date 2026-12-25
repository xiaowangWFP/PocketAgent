package com.pocketagent.tools.system

import com.pocketagent.core.agent.RiskLevel
import com.pocketagent.tools.AgentTool
import com.pocketagent.tools.ToolResult
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

@Serializable
data class TaskPlanStep(
    val id: String,
    val title: String,
    val status: String = "pending" // pending | in_progress | done | failed
)

@Serializable
data class TaskPlanPayload(
    val goal: String,
    val steps: List<TaskPlanStep>
)

/**
 * Explicit multi-step planning/checklist tool that lets the Agent publish live
 * progress cards directly in the chat stream during long-running tasks.
 */
class PlanTool : AgentTool {

    private val json = Json { ignoreUnknownKeys = true }

    override val name = "manage_plan"
    override val description =
        "在多步复杂任务（如 4 步以上）中创建或更新可视化执行计划与进度清单，对话流会实时展示「已完成 X/Y 步」。"
    override val riskLevel = RiskLevel.READ_ONLY
    override val parametersSchema: JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject("goal") {
                put("type", "string")
                put("description", "当前总任务目标")
            }
            putJsonObject("steps") {
                put("type", "array")
                put("description", "有序步骤清单")
                putJsonObject("items") {
                    put("type", "object")
                    putJsonObject("properties") {
                        putJsonObject("id") { put("type", "string") }
                        putJsonObject("title") { put("type", "string") }
                        putJsonObject("status") {
                            put("type", "string")
                            put("enum", buildJsonArray {
                                listOf("pending", "in_progress", "done", "failed").forEach { add(JsonPrimitive(it)) }
                            })
                        }
                    }
                    put("required", buildJsonArray {
                        add(JsonPrimitive("title"))
                        add(JsonPrimitive("status"))
                    })
                }
            }
        }
        put("required", buildJsonArray {
            add(JsonPrimitive("goal"))
            add(JsonPrimitive("steps"))
        })
    }

    override suspend fun execute(args: JsonObject, approvedSelection: Set<String>?): ToolResult {
        val goal = args["goal"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty().ifBlank { "执行任务" }
        val stepsArr = args["steps"] as? JsonArray ?: return ToolResult(false, "缺少 steps 数组")
        val parsedSteps = stepsArr.mapIndexedNotNull { idx, elem ->
            val obj = elem as? JsonObject ?: return@mapIndexedNotNull null
            val title = obj["title"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (title.isEmpty()) return@mapIndexedNotNull null
            val id = obj["id"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: "${idx + 1}"
            val rawStatus = obj["status"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase().orEmpty()
            val status = if (rawStatus in setOf("pending", "in_progress", "done", "failed")) rawStatus else "pending"
            TaskPlanStep(id, title, status)
        }
        if (parsedSteps.isEmpty()) return ToolResult(false, "steps 不能为空")

        val payload = TaskPlanPayload(goal, parsedSteps)
        val doneCount = parsedSteps.count { it.status == "done" }
        val summaryLines = parsedSteps.joinToString("\n") { s ->
            val mark = when (s.status) {
                "done" -> "[x]"
                "in_progress" -> "[~]"
                "failed" -> "[!]"
                else -> "[ ]"
            }
            "$mark ${s.title}"
        }
        return ToolResult(
            success = true,
            content = "计划已更新（$doneCount/${parsedSteps.size} 完成）：$goal\n$summaryLines",
            uiMetadata = mapOf("taskPlanJson" to json.encodeToString(payload))
        )
    }
}
