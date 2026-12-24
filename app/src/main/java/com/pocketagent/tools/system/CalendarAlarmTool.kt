package com.pocketagent.tools.system

import android.Manifest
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
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.TimeZone

class CalendarAlarmTool(
    private val context: Context
) : AgentTool {

    override val name = "system_calendar_alarm"
    override val description = "将识别出的机票、会议、截止日期写入手机系统日历或设置闹钟。"
    override val riskLevel = RiskLevel.SAFE_WRITE
    override val parametersSchema: JsonObject = buildJsonObject {
        put("type", "object")
        put(
            "properties",
            buildJsonObject {
                put("type", buildJsonObject {
                    put("type", "string")
                    put("enum", buildJsonArray {
                        add(JsonPrimitive("CALENDAR"))
                        add(JsonPrimitive("ALARM"))
                    })
                })
                put("title", buildJsonObject {
                    put("type", "string")
                    put("description", "日程标题或闹钟备注")
                })
                put("startTimeIso", buildJsonObject {
                    put("type", "string")
                    put("description", "ISO 时间，例如 2026-12-25T15:00:00 或 2026-12-25T15:00:00+08:00")
                })
                put("endTimeIso", buildJsonObject {
                    put("type", "string")
                    put("description", "可选结束时间 ISO（默认开始后 1 小时）")
                })
                put("remindMinutesBefore", buildJsonObject {
                    put("type", "integer")
                    put("description", "可选提前提醒分钟数，如 30")
                })
            }
        )
        put("required", buildJsonArray {
            add(JsonPrimitive("type"))
            add(JsonPrimitive("title"))
            add(JsonPrimitive("startTimeIso"))
        })
    }

    override fun buildApprovalPreview(args: JsonObject): List<DiffPreview> {
        val type = args["type"]?.jsonPrimitive?.contentOrNull?.uppercase() ?: "CALENDAR"
        val title = args["title"]?.jsonPrimitive?.contentOrNull ?: "未命名"
        val start = args["startTimeIso"]?.jsonPrimitive?.contentOrNull.orEmpty()
        return listOf(
            DiffPreview(
                id = "sys_1",
                actionLabel = if (type == "ALARM") "设闹钟" else "加日历",
                source = "$title · $start",
                target = null
            )
        )
    }

    override fun buildApprovalTitle(args: JsonObject, previews: List<DiffPreview>): String =
        if (args["type"]?.jsonPrimitive?.contentOrNull?.uppercase() == "ALARM") "确认设置闹钟" else "确认添加日程"

    override suspend fun execute(args: JsonObject, approvedSelection: Set<String>?): ToolResult =
        withContext(Dispatchers.IO) {
            val type = args["type"]?.jsonPrimitive?.contentOrNull?.uppercase() ?: "CALENDAR"
            val title = args["title"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                .ifEmpty { "PocketAgent 提醒" }
            val startRaw = args["startTimeIso"]?.jsonPrimitive?.contentOrNull
                ?: return@withContext ToolResult(false, "缺少 startTimeIso 参数")
            val startTime = parseDateTime(startRaw)
                ?: return@withContext ToolResult(false, "无法解析时间格式：$startRaw")

            if (type == "ALARM") {
                return@withContext launchAlarm(title, startTime)
            }

            val endTime = args["endTimeIso"]?.jsonPrimitive?.contentOrNull?.let { parseDateTime(it) }
                ?: startTime.plusHours(1)
            val remindBefore = args["remindMinutesBefore"]?.jsonPrimitive?.intOrNull ?: 15

            val hasWriteCal = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.WRITE_CALENDAR
            ) == PackageManager.PERMISSION_GRANTED
            val hasReadCal = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.READ_CALENDAR
            ) == PackageManager.PERMISSION_GRANTED

            if (hasWriteCal && hasReadCal) {
                val inserted = runCatching { insertCalendarEvent(title, startTime, endTime, remindBefore) }
                if (inserted.isSuccess) {
                    return@withContext ToolResult(
                        true,
                        "已写入系统日历：「$title」 (${startTime.toLocalDateTime()})"
                    )
                }
            }

            // Permission-free graceful fallback: open pre-filled system Calendar editor
            val intent = Intent(Intent.ACTION_INSERT).apply {
                data = CalendarContract.Events.CONTENT_URI
                putExtra(CalendarContract.Events.TITLE, title)
                putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, startTime.toInstant().toEpochMilli())
                putExtra(CalendarContract.EXTRA_EVENT_END_TIME, endTime.toInstant().toEpochMilli())
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            runCatching {
                context.startActivity(intent)
                ToolResult(true, "已拉起系统日历创建页（预填「$title」），请点保存确认。")
            }.getOrElse {
                ToolResult(false, "无法打开系统日历：${it.message}")
            }
        }

    private fun launchAlarm(title: String, time: ZonedDateTime): ToolResult {
        val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
            putExtra(AlarmClock.EXTRA_HOUR, time.hour)
            putExtra(AlarmClock.EXTRA_MINUTES, time.minute)
            putExtra(AlarmClock.EXTRA_MESSAGE, title)
            putExtra(AlarmClock.EXTRA_SKIP_UI, false)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(intent)
            ToolResult(
                true,
                "已拉起系统闹钟界面（${String.format("%02d:%02d", time.hour, time.minute)} · $title）。"
            )
        }.getOrElse {
            ToolResult(false, "无法设置闹钟：${it.message}")
        }
    }

    private fun insertCalendarEvent(
        title: String,
        start: ZonedDateTime,
        end: ZonedDateTime,
        remindMinutesBefore: Int
    ) {
        val calId = findPrimaryCalendarId() ?: error("未找到可用的系统日历账户")
        val values = ContentValues().apply {
            put(CalendarContract.Events.DTSTART, start.toInstant().toEpochMilli())
            put(CalendarContract.Events.DTEND, end.toInstant().toEpochMilli())
            put(CalendarContract.Events.TITLE, title)
            put(CalendarContract.Events.CALENDAR_ID, calId)
            put(CalendarContract.Events.EVENT_TIMEZONE, TimeZone.getDefault().id)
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
    }
}
