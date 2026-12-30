package com.pocketagent.ui.chat

import com.pocketagent.core.llm.ToolStepRecord
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

@Serializable
sealed interface ThinkingTraceItem {
    @Serializable
    @SerialName("thought")
    data class Thought(
        val id: String,
        val text: String,
        val durationMs: Long = 0L
    ) : ThinkingTraceItem

    @Serializable
    @SerialName("tool")
    data class ToolCall(
        val callId: String,
        val toolName: String,
        val argumentsJson: String,
        val isRunning: Boolean = false,
        val success: Boolean = true,
        val summary: String = "",
        val outputPreview: String = "",
        val durationMs: Long = 0L
    ) : ThinkingTraceItem
}

data class ToolRowDisplay(
    val verb: String,
    val subject: String,
    val badge: String? = null
)

/**
 * Pure frontend aggregator that interleaves reasoning deltas, step narrations, and tool calls
 * in arrival order for UI display only (never modifies LLM message history or Room schema).
 */
class ThinkingTraceBuilder(
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {
    private val items = mutableListOf<ThinkingTraceItem>()
    private var nextThoughtSeq = 1
    private var activeThoughtStartedAtMs: Long? = null

    fun appendReasoning(delta: String) {
        if (delta.isEmpty()) return
        val now = clockMs()
        val last = items.lastOrNull()
        if (last is ThinkingTraceItem.Thought) {
            val startMs = activeThoughtStartedAtMs ?: now.also { activeThoughtStartedAtMs = it }
            items[items.lastIndex] = last.copy(
                text = last.text + delta,
                durationMs = (now - startMs).coerceAtLeast(last.durationMs)
            )
        } else {
            activeThoughtStartedAtMs = now
            items += ThinkingTraceItem.Thought(
                id = "t_${nextThoughtSeq++}",
                text = delta,
                durationMs = 0L
            )
        }
    }

    fun appendNarration(narration: String) {
        val cleaned = narration.trim()
        if (cleaned.isEmpty()) return
        val now = clockMs()
        val last = items.lastOrNull()
        if (last is ThinkingTraceItem.Thought && last.text.trim() == cleaned) return
        if (last is ThinkingTraceItem.Thought) {
            val startMs = activeThoughtStartedAtMs ?: now.also { activeThoughtStartedAtMs = it }
            val sep = if (last.text.endsWith('\n')) "" else "\n"
            items[items.lastIndex] = last.copy(
                text = last.text + sep + cleaned,
                durationMs = (now - startMs).coerceAtLeast(last.durationMs)
            )
        } else {
            activeThoughtStartedAtMs = now
            items += ThinkingTraceItem.Thought(
                id = "t_${nextThoughtSeq++}",
                text = cleaned,
                durationMs = 0L
            )
        }
    }

    fun finishActiveThought() {
        val startMs = activeThoughtStartedAtMs ?: return
        val last = items.lastOrNull()
        if (last is ThinkingTraceItem.Thought) {
            items[items.lastIndex] = last.copy(
                durationMs = (clockMs() - startMs).coerceAtLeast(last.durationMs)
            )
        }
        activeThoughtStartedAtMs = null
    }

    fun onToolStarted(callId: String, toolName: String, argumentsJson: String) {
        finishActiveThought()
        val existingIdx = items.indexOfFirst { it is ThinkingTraceItem.ToolCall && it.callId == callId }
        val item = ThinkingTraceItem.ToolCall(
            callId = callId,
            toolName = toolName,
            argumentsJson = argumentsJson,
            isRunning = true
        )
        if (existingIdx >= 0) {
            items[existingIdx] = item
        } else {
            items += item
        }
    }

    fun onToolFinished(record: ToolStepRecord) {
        val existingIdx = items.indexOfFirst { it is ThinkingTraceItem.ToolCall && it.callId == record.callId }
        val finishedItem = ThinkingTraceItem.ToolCall(
            callId = record.callId,
            toolName = record.toolName,
            argumentsJson = record.argumentsJson,
            isRunning = false,
            success = record.success,
            summary = record.summary,
            outputPreview = record.outputPreview,
            durationMs = record.durationMs
        )
        if (existingIdx >= 0) {
            items[existingIdx] = finishedItem
        } else {
            items += finishedItem
        }
    }

    fun finalizeInterrupted(reason: String = "已中断"): List<ThinkingTraceItem> {
        finishActiveThought()
        val finalized = finalizeInterruptedTrace(items, reason)
        items.clear()
        items.addAll(finalized)
        return finalized
    }

    fun snapshot(): List<ThinkingTraceItem> = items.toList()
}

fun finalizeInterruptedTrace(
    items: List<ThinkingTraceItem>,
    reason: String = "已中断"
): List<ThinkingTraceItem> = items.map { item ->
    if (item is ThinkingTraceItem.ToolCall && item.isRunning) {
        item.copy(
            isRunning = false,
            success = false,
            summary = item.summary.ifBlank { reason }
        )
    } else {
        item
    }
}

private val traceJson = Json {
    ignoreUnknownKeys = true
    classDiscriminator = "type"
}

fun encodeThinkingTrace(items: List<ThinkingTraceItem>): String =
    traceJson.encodeToString(items)

fun decodeThinkingTrace(
    raw: String,
    sanitizeInterrupted: Boolean = true
): List<ThinkingTraceItem> {
    val decoded = runCatching { traceJson.decodeFromString<List<ThinkingTraceItem>>(raw) }
        .getOrDefault(emptyList())
    return if (sanitizeInterrupted) finalizeInterruptedTrace(decoded, "已中断") else decoded
}

fun formatWorkDuration(durationMs: Long): String {
    if (durationMs < 1_000L) return "<1s"
    if (durationMs < 60_000L) return "${durationMs / 1_000L}s"
    val totalMin = durationMs / 60_000L
    val remSec = (durationMs % 60_000L) / 1_000L
    if (durationMs < 3_600_000L) {
        return if (remSec == 0L) "${totalMin}m" else "${totalMin}m ${remSec}s"
    }
    val hrs = durationMs / 3_600_000L
    val remMin = (durationMs % 3_600_000L) / 60_000L
    return "${hrs}h ${remMin}m"
}

fun formatThoughtDuration(durationMs: Long): String {
    if (durationMs <= 0L) return ""
    if (durationMs < 1_000L) return "1 秒"
    if (durationMs < 60_000L) return "${(durationMs / 1_000L).coerceAtLeast(1L)} 秒"
    val mins = durationMs / 60_000L
    val remSec = (durationMs % 60_000L) / 1_000L
    return if (remSec == 0L) "${mins} 分钟" else "${mins} 分 ${remSec} 秒"
}

fun summarizeToolCategories(toolCalls: List<ThinkingTraceItem.ToolCall>): String {
    if (toolCalls.isEmpty()) return ""
    val categories = LinkedHashSet<String>()
    for (call in toolCalls) {
        val label = when {
            call.toolName == "list_directory" || call.toolName == "search_files" || call.toolName == "read_file_content" -> "浏览文件"
            call.toolName == "file_organize" || call.toolName == "edit_text_file" || call.toolName == "export_document" -> "编辑文件"
            call.toolName == "ocr_image" || call.toolName == "transcribe_audio" -> "识图/转写"
            call.toolName == "local_shell" -> "运行命令"
            call.toolName == "device_control" -> "设备控制"
            call.toolName == "android_intent" -> "调用应用"
            call.toolName == "content_provider" -> "读取系统数据"
            call.toolName == "phone_get_screen" || call.toolName == "phone_action" -> "屏幕操控"
            call.toolName == "web_browser" -> "浏览网页"
            call.toolName == "search_images" -> "搜索图片"
            call.toolName == "run_ffmpeg" -> "音视频处理"
            call.toolName == "generate_image" -> "生成图片"
            call.toolName == "calculate_data" -> "数据计算"
            call.toolName == "manage_plan" -> "规划步骤"
            call.toolName == "save_memory" -> "更新记忆"
            call.toolName == "scheduled_task" -> "定时任务"
            call.toolName == "read_notifications" -> "查看通知"
            call.toolName == "app_control" -> "应用配置"
            call.toolName == "use_skill" -> "加载技能"
            call.toolName.startsWith("mcp__") || call.toolName.startsWith("ext__") -> "外接插件"
            else -> call.toolName
        }
        categories += label
        if (categories.size >= 4) break
    }
    return categories.joinToString("、")
}

fun formatToolRowDisplay(item: ThinkingTraceItem.ToolCall, isRunning: Boolean): ToolRowDisplay {
    val args = runCatching {
        if (item.argumentsJson.isBlank()) null
        else traceJson.parseToJsonElement(item.argumentsJson).jsonObject
    }.getOrNull()

    fun str(key: String): String? = args?.get(key)?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
    fun baseName(raw: String): String = raw.replace('\\', '/').trimEnd('/').substringAfterLast('/').ifEmpty { raw }

    val doneVerb: (String) -> String = { if (isRunning) "正在$it" else "已$it" }

    return when (item.toolName) {
        "read_file_content" -> {
            val target = str("path")?.let(::baseName)
            ToolRowDisplay(doneVerb("读取"), if (target == null) "本地文件" else "", badge = target)
        }
        "edit_text_file" -> {
            val target = str("path")?.let(::baseName)
            ToolRowDisplay(doneVerb("编辑"), if (target == null) "文本文件" else "", badge = target)
        }
        "export_document" -> {
            val target = (str("path") ?: str("fileName"))?.let(::baseName)
            ToolRowDisplay(doneVerb("导出"), if (target == null) "文档" else "", badge = target)
        }
        "ocr_image" -> {
            val firstPath = (args?.get("paths") as? JsonArray)
                ?.firstOrNull()?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
                ?: str("path")
            val target = firstPath?.let(::baseName)
            ToolRowDisplay(doneVerb("识图"), if (target == null) "图片文字" else "", badge = target)
        }
        "transcribe_audio" -> {
            val target = str("path")?.let(::baseName)
            ToolRowDisplay(doneVerb("转写"), if (target == null) "音频文件" else "", badge = target)
        }
        "list_directory" -> {
            val target = str("path")?.let(::baseName)
            ToolRowDisplay(doneVerb("查看"), if (target == null) "目录" else "", badge = target)
        }
        "search_files" -> {
            val q = str("query")
            ToolRowDisplay(doneVerb("搜索"), q?.let { "「${it.take(24)}」" } ?: "本地文件")
        }
        "file_organize" -> ToolRowDisplay(doneVerb("整理"), "本地文件")
        "local_shell" -> {
            val cmd = str("command")?.replace(Regex("\\s+"), " ")?.take(52) ?: "终端命令"
            ToolRowDisplay(doneVerb("运行"), cmd)
        }
        "device_control" -> {
            val act = str("action")?.lowercase().orEmpty()
            val label = when (act) {
                "get_status" -> "读取设备状态"
                "set_torch" -> {
                    val on = args?.get("enabled")?.jsonPrimitive?.booleanOrNull
                    if (on == true) "开启手电筒" else if (on == false) "关闭手电筒" else "开关手电筒"
                }
                "set_volume" -> "调节音量"
                "set_ringer_mode" -> "切换响铃模式"
                "set_dnd" -> "开关勿扰模式"
                "media_control" -> "媒体控制"
                "vibrate" -> "触发震动"
                "set_brightness" -> "调节屏幕亮度"
                "set_screen_timeout" -> "设置息屏时间"
                "open_quick_panel" -> "弹出快捷面板"
                "global_action" -> "系统全局动作 ${str("command").orEmpty()}".trim()
                "get_location" -> "读取位置"
                "battery_optimization" -> "电池优化状态"
                "clipboard_read" -> "读取剪贴板"
                "clipboard_write" -> "写入剪贴板"
                "speak_text" -> "语音播报"
                "stop_speaking" -> "停止播报"
                else -> act.ifBlank { "设备控制" }
            }
            ToolRowDisplay(doneVerb("执行"), label)
        }
        "android_intent" -> {
            val act = str("action")?.lowercase().orEmpty()
            val detail = when (act) {
                "list_apps" -> "查询应用${str("query")?.let { " $it" }.orEmpty()}"
                "app_info" -> "应用信息 ${str("query") ?: str("packageName").orEmpty()}".trim()
                "launch_app" -> "打开应用 ${str("query") ?: str("packageName").orEmpty()}".trim()
                "open_file" -> "打开文件 ${str("path")?.let(::baseName).orEmpty()}".trim()
                "open_url" -> "打开链接 ${str("url")?.take(32).orEmpty()}".trim()
                "open_settings" -> "打开设置 ${str("panel").orEmpty()}".trim()
                "share_content" -> "分享内容"
                "dial_phone" -> "拨号 ${str("phone").orEmpty()}".trim()
                "compose_sms" -> "编辑短信"
                "compose_email" -> "编辑邮件"
                "navigate_map" -> "地图导航 ${str("destination").orEmpty()}".trim()
                "set_alarm" -> "设置闹钟"
                "set_timer" -> "设置倒计时"
                "start_intent" -> "发起 Intent ${str("intentAction").orEmpty()}".trim()
                else -> act.ifBlank { "应用接口" }
            }
            ToolRowDisplay(doneVerb("调用"), detail)
        }
        "content_provider" -> {
            val act = str("action")?.lowercase().orEmpty()
            val detail = when (act) {
                "media_recent" -> "最近${str("mediaType") ?: "媒体"}"
                "contacts_search" -> "搜索联系人${str("query")?.let { " $it" }.orEmpty()}"
                "contacts_create" -> "新建联系人 ${str("name").orEmpty()}".trim()
                "calendar_list" -> "查询日历"
                "calendar_create" -> "新建日程"
                "calendar_update" -> "修改日程"
                "calendar_delete" -> "删除日程"
                "query" -> str("uri")?.take(28) ?: "系统数据"
                else -> act.ifBlank { "系统数据" }
            }
            ToolRowDisplay(doneVerb("查询"), detail)
        }
        "phone_get_screen" -> ToolRowDisplay(doneVerb("观察"), "当前屏幕")
        "phone_action" -> {
            val act = str("action").orEmpty()
            ToolRowDisplay(doneVerb("操作"), if (act.isBlank()) "当前界面" else "界面 · $act")
        }
        "web_browser" -> {
            val q = str("query")
            val urlHost = str("url")?.substringAfter("://")?.substringBefore("/")?.take(28)
            val detail = q?.let { "搜索「${it.take(22)}」" } ?: urlHost ?: str("action") ?: "网页"
            ToolRowDisplay(doneVerb("浏览"), detail)
        }
        "search_images" -> {
            val q = str("query")?.let { "「${it.take(22)}」" } ?: "图片"
            ToolRowDisplay(doneVerb("搜图"), q)
        }
        "run_ffmpeg" -> {
            val mode = str("mode")?.lowercase() ?: "ffmpeg"
            val verb = if (mode == "ffprobe") doneVerb("探测") else doneVerb("处理")
            val argPreview = str("arguments")?.replace(Regex("\\s+"), " ")?.take(30) ?: "音视频媒体"
            ToolRowDisplay(verb, argPreview)
        }
        "generate_image" -> {
            val p = str("prompt")?.let { "「${it.take(22)}」" } ?: "图片"
            ToolRowDisplay(doneVerb("生图"), p)
        }
        "manage_plan" -> ToolRowDisplay(doneVerb("更新"), "执行计划")
        "calculate_data" -> ToolRowDisplay(doneVerb("计算"), "数据汇总")
        "save_memory" -> ToolRowDisplay(doneVerb("更新"), "长期记忆")
        "scheduled_task" -> ToolRowDisplay(doneVerb("管理"), "定时任务")
        "read_notifications" -> ToolRowDisplay(doneVerb("查看"), "通知摘要")
        "app_control" -> ToolRowDisplay(doneVerb("调整"), "应用配置")
        "use_skill" -> ToolRowDisplay(doneVerb("加载"), str("name") ?: "技能")
        else -> ToolRowDisplay(
            doneVerb("执行"),
            item.summary.takeIf { it.isNotBlank() && !isRunning }?.take(40) ?: "",
            badge = item.toolName
        )
    }
}

/**
 * Compatibility fallback for historical persisted assistant messages saved before
 * `thinkingTraceJson` existed in `uiMetaJson`.
 */
fun buildFallbackThinkingTrace(
    reasoning: String,
    toolSteps: List<ToolStepRecord>
): List<ThinkingTraceItem> {
    if (reasoning.isBlank() && toolSteps.isEmpty()) return emptyList()
    val builder = ThinkingTraceBuilder()
    if (reasoning.isNotBlank()) {
        builder.appendReasoning(reasoning.trim())
    }
    for (step in toolSteps) {
        if (step.narration.isNotBlank()) {
            builder.appendNarration(step.narration)
        }
        builder.onToolFinished(step)
    }
    return builder.snapshot()
}
