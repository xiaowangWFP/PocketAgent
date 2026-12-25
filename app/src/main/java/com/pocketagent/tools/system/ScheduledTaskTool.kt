package com.pocketagent.tools.system

import com.pocketagent.core.agent.DiffPreview
import com.pocketagent.core.agent.RiskLevel
import com.pocketagent.core.automation.ScheduleKind
import com.pocketagent.core.automation.ScheduledTask
import com.pocketagent.core.automation.ScheduledTaskPlanner
import com.pocketagent.tools.AgentTool
import com.pocketagent.tools.ToolResult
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
import kotlinx.serialization.json.putJsonObject

interface ScheduledTaskToolBackend {
    fun listTasks(): List<ScheduledTask>
    fun createTask(
        name: String,
        prompt: String,
        scheduleKind: ScheduleKind,
        delayMinutes: Int,
        hour: Int,
        minute: Int,
        daysOfWeek: List<Int>,
        intervalHours: Int
    ): ScheduledTask
    fun toggleTask(idOrName: String, enabled: Boolean): ScheduledTask?
    fun deleteTask(idOrName: String): ScheduledTask?
    fun runNow(idOrName: String): ScheduledTask?
}

/**
 * Built-in tool letting the Agent create, inspect, toggle, delete, or trigger
 * proactive background tasks that run via WorkManager and report via notifications.
 */
class ScheduledTaskTool(
    private val backend: ScheduledTaskToolBackend
) : AgentTool {

    override val name: String = "scheduled_task"

    override val description: String =
        "创建和管理后台定时/周期自动化任务（到点自动运行 Agent 指令并发送系统通知回报）。" +
            "动作：list（查看全部任务）、create（创建一次性延迟/每天/每周/每隔N小时任务）、" +
            "toggle（启停）、run_now（立即在后台执行一次）、delete（删除）。" +
            "注：后台任务仅使用只读/非交互工具（如 web_browser、search_files、list_directory、read_file_content、ocr_image、export_document 等）。"

    override val riskLevel: RiskLevel = RiskLevel.SAFE_WRITE

    override val parametersSchema: JsonObject = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            putJsonObject("action") {
                put("type", "string")
                put(
                    "enum",
                    buildJsonArray {
                        listOf("list", "create", "toggle", "delete", "run_now").forEach { add(JsonPrimitive(it)) }
                    }
                )
            }
            putJsonObject("id") {
                put("type", "string")
                put("description", "toggle/delete/run_now 时指定任务 ID 或任务名称")
            }
            putJsonObject("name") {
                put("type", "string")
                put("description", "action=create 时的任务名称")
            }
            putJsonObject("prompt") {
                put("type", "string")
                put("description", "action=create 时到点自动执行的用户指令")
            }
            putJsonObject("scheduleKind") {
                put("type", "string")
                put(
                    "enum",
                    buildJsonArray {
                        listOf("ONCE", "DAILY", "WEEKLY", "INTERVAL_HOURS").forEach { add(JsonPrimitive(it)) }
                    }
                )
                put("description", "排期类型：ONCE（延迟一次性）/ DAILY（每天）/ WEEKLY（每周）/ INTERVAL_HOURS（每隔 N 小时）")
            }
            putJsonObject("delayMinutes") {
                put("type", "integer")
                put("description", "scheduleKind=ONCE 时延迟分钟数，如 30")
            }
            putJsonObject("hour") {
                put("type", "integer")
                put("description", "DAILY/WEEKLY 时的小时（0-23）")
            }
            putJsonObject("minute") {
                put("type", "integer")
                put("description", "DAILY/WEEKLY 时的分钟（0-59）")
            }
            putJsonObject("daysOfWeek") {
                put("type", "array")
                putJsonObject("items") { put("type", "integer") }
                put("description", "WEEKLY 时的星期数组（1=周一 .. 7=周日）")
            }
            putJsonObject("intervalHours") {
                put("type", "integer")
                put("description", "INTERVAL_HOURS 时的间隔小时数（≥1）")
            }
            putJsonObject("enabled") {
                put("type", "boolean")
                put("description", "action=toggle 时的目标开关状态")
            }
        }
        put("required", buildJsonArray { add(JsonPrimitive("action")) })
    }

    override fun evaluateRiskLevel(args: JsonObject): RiskLevel {
        val action = args["action"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase().orEmpty()
        return when (action) {
            "list" -> RiskLevel.READ_ONLY
            "delete" -> RiskLevel.CONFIRM_REQUIRED
            else -> RiskLevel.SAFE_WRITE
        }
    }

    override fun buildApprovalPreview(args: JsonObject): List<DiffPreview> {
        val action = args["action"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase().orEmpty()
        return when (action) {
            "create" -> {
                val name = args["name"]?.jsonPrimitive?.contentOrNull ?: "未命名任务"
                val kind = args["scheduleKind"]?.jsonPrimitive?.contentOrNull?.uppercase() ?: "DAILY"
                val prompt = args["prompt"]?.jsonPrimitive?.contentOrNull.orEmpty().take(80)
                listOf(DiffPreview("sched_create", "新建定时任务", "$name ($kind)", prompt))
            }
            "delete" -> {
                val id = args["id"]?.jsonPrimitive?.contentOrNull ?: ""
                listOf(DiffPreview("sched_del", "删除定时任务", id))
            }
            else -> emptyList()
        }
    }

    override suspend fun execute(args: JsonObject, approvedSelection: Set<String>?): ToolResult {
        val action = args["action"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase().orEmpty()
        return when (action) {
            "list" -> {
                val tasks = backend.listTasks()
                if (tasks.isEmpty()) {
                    ToolResult(true, "当前暂无定时任务。")
                } else {
                    val lines = tasks.joinToString("\n") { t ->
                        val status = if (t.enabled) "启用" else "暂停"
                        val next = ScheduledTaskPlanner.formatNextRunTime(t.nextRunAt)
                        "- [${t.id}] ${t.name} | ${ScheduledTaskPlanner.formatScheduleLabel(t)} | $status | 下次：$next\n  指令：${t.prompt}"
                    }
                    ToolResult(true, "共 ${tasks.size} 个定时任务：\n$lines")
                }
            }
            "create" -> {
                val name = args["name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                val prompt = args["prompt"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                if (name.isEmpty() || prompt.isEmpty()) {
                    return ToolResult(false, "创建定时任务需要同时提供 name 与 prompt。")
                }
                val kindRaw = args["scheduleKind"]?.jsonPrimitive?.contentOrNull?.trim()?.uppercase() ?: "DAILY"
                val kind = runCatching { ScheduleKind.valueOf(kindRaw) }.getOrDefault(ScheduleKind.DAILY)
                val delayMinutes = (args["delayMinutes"]?.jsonPrimitive?.intOrNull ?: 30).coerceAtLeast(1)
                val hour = (args["hour"]?.jsonPrimitive?.intOrNull ?: 8).coerceIn(0, 23)
                val minute = (args["minute"]?.jsonPrimitive?.intOrNull ?: 0).coerceIn(0, 59)
                val intervalHours = (args["intervalHours"]?.jsonPrimitive?.intOrNull ?: 6).coerceAtLeast(1)
                val daysOfWeek = (args["daysOfWeek"] as? JsonArray)
                    ?.mapNotNull { it.jsonPrimitive.intOrNull }
                    ?.filter { it in 1..7 }
                    ?.distinct()
                    ?.sorted()
                    .orEmpty()
                    .ifEmpty { listOf(1, 2, 3, 4, 5) }

                val created = backend.createTask(
                    name = name,
                    prompt = prompt,
                    scheduleKind = kind,
                    delayMinutes = delayMinutes,
                    hour = hour,
                    minute = minute,
                    daysOfWeek = daysOfWeek,
                    intervalHours = intervalHours
                )
                val nextStr = ScheduledTaskPlanner.formatNextRunTime(created.nextRunAt)
                ToolResult(
                    true,
                    "已创建定时任务「${created.name}」（ID：${created.id}），排期：${ScheduledTaskPlanner.formatScheduleLabel(created)}，下次执行：$nextStr。"
                )
            }
            "toggle" -> {
                val target = args["id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                val enabled = args["enabled"]?.jsonPrimitive?.booleanOrNull ?: true
                val updated = backend.toggleTask(target, enabled)
                    ?: return ToolResult(false, "未找到定时任务：$target")
                val stateLabel = if (updated.enabled) {
                    "已启用，下次执行：${ScheduledTaskPlanner.formatNextRunTime(updated.nextRunAt)}"
                } else {
                    "已暂停"
                }
                ToolResult(true, "定时任务「${updated.name}」$stateLabel。")
            }
            "delete" -> {
                val target = args["id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                val removed = backend.deleteTask(target)
                    ?: return ToolResult(false, "未找到定时任务：$target")
                ToolResult(true, "已删除定时任务「${removed.name}」。")
            }
            "run_now" -> {
                val target = args["id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                val task = backend.runNow(target)
                    ?: return ToolResult(false, "未找到定时任务：$target")
                ToolResult(true, "已将定时任务「${task.name}」提交后台立即执行，完成后将推送系统通知。")
            }
            else -> ToolResult(false, "不支持的 scheduled_task action：$action")
        }
    }
}
