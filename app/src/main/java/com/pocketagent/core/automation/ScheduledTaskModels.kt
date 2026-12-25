package com.pocketagent.core.automation

import kotlinx.serialization.Serializable
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

@Serializable
enum class ScheduleKind {
    ONCE,
    DAILY,
    WEEKLY,
    INTERVAL_HOURS
}

@Serializable
data class ScheduledTask(
    val id: String,
    val name: String,
    val prompt: String,
    val scheduleKind: ScheduleKind,
    val delayMinutes: Int = 30,
    val hour: Int = 8,
    val minute: Int = 0,
    /** ISO day numbers: 1 = Monday .. 7 = Sunday. */
    val daysOfWeek: List<Int> = listOf(1, 2, 3, 4, 5),
    val intervalHours: Int = 6,
    val enabled: Boolean = true,
    val createdAt: Long = 0L,
    val nextRunAt: Long? = null,
    val lastRunAt: Long? = null,
    val lastStatus: String? = null,
    val lastSummary: String? = null,
    val lastSessionId: String? = null
)

@Serializable
data class ScheduledTaskStoreState(
    val tasks: List<ScheduledTask> = emptyList()
)

object ScheduledTaskPlanner {
    private val TIME_FMT = DateTimeFormatter.ofPattern("HH:mm", Locale.CHINA)
    private val DATE_TIME_FMT = DateTimeFormatter.ofPattern("MM-dd HH:mm", Locale.CHINA)

    private val DAY_LABELS = mapOf(
        1 to "一", 2 to "二", 3 to "三", 4 to "四", 5 to "五", 6 to "六", 7 to "日"
    )

    fun computeNextRunAt(task: ScheduledTask, now: ZonedDateTime): Long? {
        if (!task.enabled) return null
        val next = when (task.scheduleKind) {
            ScheduleKind.ONCE -> {
                now.plusMinutes(task.delayMinutes.coerceAtLeast(1).toLong())
            }
            ScheduleKind.INTERVAL_HOURS -> {
                now.plusHours(task.intervalHours.coerceAtLeast(1).toLong())
            }
            ScheduleKind.DAILY -> {
                val targetTime = LocalTime.of(task.hour.coerceIn(0, 23), task.minute.coerceIn(0, 59))
                val todayTarget = now.toLocalDate().atTime(targetTime).atZone(now.zone)
                if (todayTarget.isAfter(now.plusSeconds(5))) todayTarget else todayTarget.plusDays(1)
            }
            ScheduleKind.WEEKLY -> {
                val validDays = task.daysOfWeek.filter { it in 1..7 }.distinct().sorted()
                    .ifEmpty { listOf(DayOfWeek.MONDAY.value) }
                val targetTime = LocalTime.of(task.hour.coerceIn(0, 23), task.minute.coerceIn(0, 59))
                var candidate: ZonedDateTime? = null
                for (offset in 0L..7L) {
                    val d = now.toLocalDate().plusDays(offset)
                    if (d.dayOfWeek.value in validDays) {
                        val dt = d.atTime(targetTime).atZone(now.zone)
                        if (dt.isAfter(now.plusSeconds(5))) {
                            candidate = dt
                            break
                        }
                    }
                }
                candidate ?: now.plusDays(7)
            }
        }
        return next.toInstant().toEpochMilli()
    }

    fun formatScheduleLabel(task: ScheduledTask): String {
        val hhmm = String.format(Locale.US, "%02d:%02d", task.hour.coerceIn(0, 23), task.minute.coerceIn(0, 59))
        return when (task.scheduleKind) {
            ScheduleKind.ONCE -> "单次（${task.delayMinutes.coerceAtLeast(1)} 分钟后）"
            ScheduleKind.DAILY -> "每天 $hhmm"
            ScheduleKind.WEEKLY -> {
                val days = task.daysOfWeek.filter { it in 1..7 }.distinct().sorted()
                    .joinToString("") { DAY_LABELS[it].orEmpty() }
                "每周$days $hhmm"
            }
            ScheduleKind.INTERVAL_HOURS -> "每隔 ${task.intervalHours.coerceAtLeast(1)} 小时"
        }
    }

    fun formatNextRunTime(epochMs: Long?, zone: ZoneId = ZoneId.systemDefault()): String {
        if (epochMs == null || epochMs <= 0L) return "未排期"
        val dt = Instant.ofEpochMilli(epochMs).atZone(zone)
        val today = ZonedDateTime.now(zone).toLocalDate()
        return when (dt.toLocalDate()) {
            today -> "今天 ${dt.format(TIME_FMT)}"
            today.plusDays(1) -> "明天 ${dt.format(TIME_FMT)}"
            else -> dt.format(DATE_TIME_FMT)
        }
    }
}
