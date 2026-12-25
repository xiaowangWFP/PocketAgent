package com.pocketagent.tools.system

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.AlarmClock
import android.provider.CalendarContract
import androidx.core.content.ContextCompat
import com.pocketagent.core.agent.DiffPreview
import com.pocketagent.core.agent.RiskLevel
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
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.TimeZone

class CalendarAlarmTool(
    private val context: Context
) : AgentTool {

    override val name = "system_calendar_alarm"
    override val description =
        "查询/创建/修改/删除手机系统日历日程，或静默设置闹钟/倒计时器。" +
            "动作 action：create（默认，新建日程/闹钟/计时器）、list（查询指定时间范围日程，返回 eventId）、" +
            "update（按 eventId 修改日程）、delete（按 eventId 删除日程）。" +
            "type 可选 CALENDAR（默认）/ ALARM（默认静默设置）/ TIMER（倒计时，配合 durationSeconds 或 durationMinutes）。"
    override val riskLevel = RiskLevel.SAFE_WRITE
    override val parametersSchema: JsonObject = buildJsonObject {
        put("type", "object")
        put(
            "properties",
            buildJsonObject {
                put("action", buildJsonObject {
                    put("type", "string")
                    put("enum", buildJsonArray {
                        listOf("create", "list", "update", "delete").forEach { add(JsonPrimitive(it)) }
                    })
                    put("description", "操作类型：create（默认）/ list / update / delete")
                })
                put("type", buildJsonObject {
                    put("type", "string")
                    put("enum", buildJsonArray {
                        add(JsonPrimitive("CALENDAR"))
                        add(JsonPrimitive("ALARM"))
                        add(JsonPrimitive("TIMER"))
                    })
                })
                put("durationSeconds", buildJsonObject {
                    put("type", "integer")
                    put("description", "type=TIMER 时的倒计时秒数（如 300 表示 5 分钟）")
                })
                put("durationMinutes", buildJsonObject {
                    put("type", "integer")
                    put("description", "type=TIMER 时的倒计时分钟数（如 10 表示 10 分钟）")
                })
                put("skipUi", buildJsonObject {
                    put("type", "boolean")
                    put("description", "闹钟/计时器是否静默创建不弹界面（默认 true）")
                })
                put("eventId", buildJsonObject {
                    put("type", "integer")
                    put("description", "update / delete 时要操作的目标日程 ID（来自 list）")
                })
                put("title", buildJsonObject {
                    put("type", "string")
                    put("description", "日程标题或闹钟备注")
                })
                put("startTimeIso", buildJsonObject {
                    put("type", "string")
                    put("description", "ISO 时间，如 2026-12-25T15:00:00（list 默认今天 00:00）")
                })
                put("endTimeIso", buildJsonObject {
                    put("type", "string")
                    put("description", "可选结束时间 ISO（create 默认开始后 1 小时；list 默认开始后 7 天）")
                })
                put("location", buildJsonObject {
                    put("type", "string")
                    put("description", "可选日程地点")
                })
                put("description", buildJsonObject {
                    put("type", "string")
                    put("description", "可选日程备注")
                })
                put("remindMinutesBefore", buildJsonObject {
                    put("type", "integer")
                    put("description", "可选提前提醒分钟数，如 30")
                })
            }
        )
    }

    override fun evaluateRiskLevel(args: JsonObject): RiskLevel {
        return when (args["action"]?.jsonPrimitive?.contentOrNull?.lowercase()?.trim()) {
            "list" -> RiskLevel.READ_ONLY
            "delete" -> RiskLevel.CONFIRM_REQUIRED
            else -> RiskLevel.SAFE_WRITE
        }
    }

    override fun buildApprovalPreview(args: JsonObject): List<DiffPreview> {
        val action = args["action"]?.jsonPrimitive?.contentOrNull?.lowercase()?.trim() ?: "create"
        val type = args["type"]?.jsonPrimitive?.contentOrNull?.uppercase() ?: "CALENDAR"
        val title = args["title"]?.jsonPrimitive?.contentOrNull ?: "未命名"
        val start = args["startTimeIso"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val eventId = args["eventId"]?.jsonPrimitive?.longOrNull
        return when (action) {
            "delete" -> listOf(DiffPreview("sys_del", "删日程", "eventId=$eventId $title", null))
            "update" -> listOf(DiffPreview("sys_upd", "改日程", "eventId=$eventId", "$title · $start"))
            else -> listOf(
                DiffPreview(
                    id = "sys_1",
                    actionLabel = when (type) {
                        "ALARM" -> "设闹钟"
                        "TIMER" -> "设计时器"
                        else -> "加日历"
                    },
                    source = if (type == "TIMER") {
                        val secs = resolveTimerSeconds(args)
                        "$title · ${secs}秒"
                    } else "$title · $start",
                    target = null
                )
            )
        }
    }

    override fun buildApprovalTitle(args: JsonObject, previews: List<DiffPreview>): String {
        val action = args["action"]?.jsonPrimitive?.contentOrNull?.lowercase()?.trim() ?: "create"
        return when (action) {
            "delete" -> "确认删除日历日程"
            "update" -> "确认修改日历日程"
            else -> if (args["type"]?.jsonPrimitive?.contentOrNull?.uppercase() == "ALARM") "确认设置闹钟" else "确认添加日程"
        }
    }

    override suspend fun execute(args: JsonObject, approvedSelection: Set<String>?): ToolResult =
        withContext(Dispatchers.IO) {
            val action = args["action"]?.jsonPrimitive?.contentOrNull?.lowercase()?.trim() ?: "create"
            when (action) {
                "list" -> listCalendarEvents(args)
                "update" -> updateCalendarEvent(args)
                "delete" -> deleteCalendarEvent(args)
                else -> createCalendarOrAlarm(args)
            }
        }

    private fun hasReadCal(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED

    private fun hasWriteCal(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_CALENDAR) == PackageManager.PERMISSION_GRANTED

    private fun listCalendarEvents(args: JsonObject): ToolResult {
        if (!hasReadCal()) {
            return ToolResult(false, "尚未授予日历读取权限，请引导用户前往「设置 → 权限与工具 → 日历读写权限」开启后重试。")
        }
        val zone = ZoneId.systemDefault()
        val start = args["startTimeIso"]?.jsonPrimitive?.contentOrNull?.let { parseDateTime(it) }
            ?: LocalDate.now(zone).atStartOfDay(zone)
        val end = args["endTimeIso"]?.jsonPrimitive?.contentOrNull?.let { parseDateTime(it) }
            ?: start.plusDays(7)
        val fmt = DateTimeFormatter.ofPattern("MM-dd HH:mm", Locale.CHINA)

        return runCatching {
            val builder = CalendarContract.Instances.CONTENT_URI.buildUpon()
            ContentUris.appendId(builder, start.toInstant().toEpochMilli())
            ContentUris.appendId(builder, end.toInstant().toEpochMilli())
            val projection = arrayOf(
                CalendarContract.Instances.EVENT_ID,
                CalendarContract.Instances.TITLE,
                CalendarContract.Instances.BEGIN,
                CalendarContract.Instances.END,
                CalendarContract.Instances.EVENT_LOCATION
            )
            val rows = mutableListOf<String>()
            context.contentResolver.query(
                builder.build(),
                projection,
                null,
                null,
                "${CalendarContract.Instances.BEGIN} ASC"
            )?.use { cursor ->
                while (cursor.moveToNext() && rows.size < 30) {
                    val eventId = cursor.getLong(0)
                    val title = cursor.getString(1).orEmpty().ifBlank { "(无标题)" }
                    val beginDt = Instant.ofEpochMilli(cursor.getLong(2)).atZone(zone).format(fmt)
                    val endDt = Instant.ofEpochMilli(cursor.getLong(3)).atZone(zone).format(fmt)
                    val loc = cursor.getString(4).orEmpty()
                    val locSuffix = if (loc.isNotBlank()) " @ $loc" else ""
                    rows += "- [eventId=$eventId] $beginDt ~ $endDt | $title$locSuffix"
                }
            }
            if (rows.isEmpty()) {
                ToolResult(true, "在 ${start.format(fmt)} ~ ${end.format(fmt)} 期间暂无日程。")
            } else {
                ToolResult(true, "共查到 ${rows.size} 条日程：\n${rows.joinToString("\n")}")
            }
        }.getOrElse { err ->
            ToolResult(false, "查询日历失败：${err.message}")
        }
    }

    private fun updateCalendarEvent(args: JsonObject): ToolResult {
        if (!hasWriteCal() || !hasReadCal()) {
            return ToolResult(false, "尚未授予日历读写权限，请在「设置 → 权限与工具」开启。")
        }
        val eventId = args["eventId"]?.jsonPrimitive?.longOrNull
            ?: return ToolResult(false, "缺少 eventId 参数（请先用 action=list 查询日程 ID）。")
        val values = ContentValues()
        args["title"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }?.let {
            values.put(CalendarContract.Events.TITLE, it)
        }
        args["startTimeIso"]?.jsonPrimitive?.contentOrNull?.let { raw ->
            val dt = parseDateTime(raw) ?: return ToolResult(false, "无法解析 startTimeIso：$raw")
            values.put(CalendarContract.Events.DTSTART, dt.toInstant().toEpochMilli())
        }
        args["endTimeIso"]?.jsonPrimitive?.contentOrNull?.let { raw ->
            val dt = parseDateTime(raw) ?: return ToolResult(false, "无法解析 endTimeIso：$raw")
            values.put(CalendarContract.Events.DTEND, dt.toInstant().toEpochMilli())
        }
        args["location"]?.jsonPrimitive?.contentOrNull?.let {
            values.put(CalendarContract.Events.EVENT_LOCATION, it.trim())
        }
        args["description"]?.jsonPrimitive?.contentOrNull?.let {
            values.put(CalendarContract.Events.DESCRIPTION, it.trim())
        }
        if (values.size() == 0) {
            return ToolResult(false, "请至少提供一个要修改的字段（title/startTimeIso/endTimeIso/location/description）。")
        }
        return runCatching {
            val uri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, eventId)
            val count = context.contentResolver.update(uri, values, null, null)
            if (count > 0) {
                ToolResult(true, "已更新日程 eventId=$eventId。")
            } else {
                ToolResult(false, "未找到或无法修改日程 eventId=$eventId。")
            }
        }.getOrElse { ToolResult(false, "修改日程失败：${it.message}") }
    }

    private fun deleteCalendarEvent(args: JsonObject): ToolResult {
        if (!hasWriteCal() || !hasReadCal()) {
            return ToolResult(false, "尚未授予日历读写权限，请在「设置 → 权限与工具」开启。")
        }
        val eventId = args["eventId"]?.jsonPrimitive?.longOrNull
            ?: return ToolResult(false, "缺少 eventId 参数（请先用 action=list 查询日程 ID）。")
        return runCatching {
            val uri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, eventId)
            val count = context.contentResolver.delete(uri, null, null)
            if (count > 0) {
                ToolResult(true, "已删除日程 eventId=$eventId。")
            } else {
                ToolResult(false, "未找到日程 eventId=$eventId。")
            }
        }.getOrElse { ToolResult(false, "删除日程失败：${it.message}") }
    }

    private fun createCalendarOrAlarm(args: JsonObject): ToolResult {
        val type = args["type"]?.jsonPrimitive?.contentOrNull?.uppercase() ?: "CALENDAR"
        val title = args["title"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            .ifEmpty { "PocketAgent 提醒" }
        val skipUi = args["skipUi"]?.jsonPrimitive?.booleanOrNull ?: true

        if (type == "TIMER") {
            val seconds = resolveTimerSeconds(args)
            if (seconds <= 0) {
                return ToolResult(false, "设置倒计时需要提供正整数 durationSeconds 或 durationMinutes。")
            }
            return launchTimer(title, seconds, skipUi)
        }

        val startRaw = args["startTimeIso"]?.jsonPrimitive?.contentOrNull
            ?: return ToolResult(false, "缺少 startTimeIso 参数")
        val startTime = parseDateTime(startRaw)
            ?: return ToolResult(false, "无法解析时间格式：$startRaw")

        if (type == "ALARM") {
            return launchAlarm(title, startTime, skipUi)
        }

        val endTime = args["endTimeIso"]?.jsonPrimitive?.contentOrNull?.let { parseDateTime(it) }
            ?: startTime.plusHours(1)
        val remindBefore = args["remindMinutesBefore"]?.jsonPrimitive?.intOrNull ?: 15
        val location = args["location"]?.jsonPrimitive?.contentOrNull?.trim()
        val desc = args["description"]?.jsonPrimitive?.contentOrNull?.trim()

        if (hasWriteCal() && hasReadCal()) {
            val inserted = runCatching { insertCalendarEvent(title, startTime, endTime, remindBefore, location, desc) }
            if (inserted.isSuccess) {
                val idInfo = inserted.getOrNull()?.let { " (eventId=$it)" }.orEmpty()
                return ToolResult(
                    true,
                    "已写入系统日历：「$title」 (${startTime.toLocalDateTime()})$idInfo"
                )
            }
        }

        // Permission-free graceful fallback: open pre-filled system Calendar editor
        val intent = Intent(Intent.ACTION_INSERT).apply {
            data = CalendarContract.Events.CONTENT_URI
            putExtra(CalendarContract.Events.TITLE, title)
            putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, startTime.toInstant().toEpochMilli())
            putExtra(CalendarContract.EXTRA_EVENT_END_TIME, endTime.toInstant().toEpochMilli())
            if (!location.isNullOrBlank()) putExtra(CalendarContract.Events.EVENT_LOCATION, location)
            if (!desc.isNullOrBlank()) putExtra(CalendarContract.Events.DESCRIPTION, desc)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(intent)
            ToolResult(true, "已拉起系统日历创建页（预填「$title」），请点保存确认。")
        }.getOrElse {
            ToolResult(false, "无法打开系统日历：${it.message}")
        }
    }

    private fun resolveTimerSeconds(args: JsonObject): Int {
        val sec = args["durationSeconds"]?.jsonPrimitive?.intOrNull
        if (sec != null && sec > 0) return sec.coerceAtMost(86_400)
        val min = args["durationMinutes"]?.jsonPrimitive?.intOrNull
        if (min != null && min > 0) return (min * 60).coerceAtMost(86_400)
        return 0
    }

    private fun launchTimer(title: String, seconds: Int, skipUi: Boolean): ToolResult {
        val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
            putExtra(AlarmClock.EXTRA_LENGTH, seconds)
            putExtra(AlarmClock.EXTRA_MESSAGE, title)
            putExtra(AlarmClock.EXTRA_SKIP_UI, skipUi)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(intent)
            val mins = seconds / 60
            val rem = seconds % 60
            val label = if (mins > 0 && rem == 0) "${mins} 分钟" else "${seconds} 秒"
            ToolResult(
                true,
                if (skipUi) "已静默启动系统倒计时（$label · $title）。" else "已拉起系统倒计时界面（$label · $title）。"
            )
        }.getOrElse {
            ToolResult(false, "无法设置倒计时：${it.message}")
        }
    }

    private fun launchAlarm(title: String, time: ZonedDateTime, skipUi: Boolean): ToolResult {
        val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
            putExtra(AlarmClock.EXTRA_HOUR, time.hour)
            putExtra(AlarmClock.EXTRA_MINUTES, time.minute)
            putExtra(AlarmClock.EXTRA_MESSAGE, title)
            putExtra(AlarmClock.EXTRA_SKIP_UI, skipUi)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(intent)
            val hm = String.format(Locale.US, "%02d:%02d", time.hour, time.minute)
            ToolResult(
                true,
                if (skipUi) "已静默设置系统闹钟（$hm · $title）。" else "已拉起系统闹钟界面（$hm · $title）。"
            )
        }.getOrElse {
            ToolResult(false, "无法设置闹钟：${it.message}")
        }
    }

    private fun insertCalendarEvent(
        title: String,
        start: ZonedDateTime,
        end: ZonedDateTime,
        remindMinutesBefore: Int,
        location: String?,
        description: String?
    ): Long? {
        val calId = findPrimaryCalendarId() ?: error("未找到可用的系统日历账户")
        val values = ContentValues().apply {
            put(CalendarContract.Events.DTSTART, start.toInstant().toEpochMilli())
            put(CalendarContract.Events.DTEND, end.toInstant().toEpochMilli())
            put(CalendarContract.Events.TITLE, title)
            put(CalendarContract.Events.CALENDAR_ID, calId)
            put(CalendarContract.Events.EVENT_TIMEZONE, TimeZone.getDefault().id)
            if (!location.isNullOrBlank()) put(CalendarContract.Events.EVENT_LOCATION, location)
            if (!description.isNullOrBlank()) put(CalendarContract.Events.DESCRIPTION, description)
        }
        val uri = context.contentResolver.insert(CalendarContract.Events.CONTENT_URI, values)
            ?: error("日历写入失败")
        val eventId = uri.lastPathSegment?.toLongOrNull()
        if (eventId != null && remindMinutesBefore >= 0) {
            val remValues = ContentValues().apply {
                put(CalendarContract.Reminders.EVENT_ID, eventId)
                put(CalendarContract.Reminders.MINUTES, remindMinutesBefore)
                put(CalendarContract.Reminders.METHOD, CalendarContract.Reminders.METHOD_ALERT)
            }
            context.contentResolver.insert(CalendarContract.Reminders.CONTENT_URI, remValues)
        }
        return eventId
    }

    private fun findPrimaryCalendarId(): Long? {
        val projection = arrayOf(CalendarContract.Calendars._ID, CalendarContract.Calendars.IS_PRIMARY)
        context.contentResolver.query(
            CalendarContract.Calendars.CONTENT_URI,
            projection,
            "${CalendarContract.Calendars.VISIBLE} = 1",
            null,
            null
        )?.use { cursor ->
            var fallback: Long? = null
            while (cursor.moveToNext()) {
                val id = cursor.getLong(0)
                val primary = cursor.getInt(1) == 1
                if (primary) return id
                if (fallback == null) fallback = id
            }
            return fallback
        }
        return null
    }

    private fun parseDateTime(raw: String): ZonedDateTime? {
        val s = raw.trim()
        val zone = ZoneId.systemDefault()
        return runCatching { OffsetDateTime.parse(s).atZoneSameInstant(zone) }.getOrNull()
            ?: runCatching { ZonedDateTime.parse(s).withZoneSameInstant(zone) }.getOrNull()
            ?: runCatching { LocalDateTime.parse(s).atZone(zone) }.getOrNull()
            ?: runCatching { Instant.parse(s).atZone(zone) }.getOrNull()
            ?: runCatching { LocalDate.parse(s).atStartOfDay(zone) }.getOrNull()
    }
}
