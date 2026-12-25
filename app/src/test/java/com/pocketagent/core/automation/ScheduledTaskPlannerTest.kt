package com.pocketagent.core.automation

import com.pocketagent.core.agent.RiskLevel
import com.pocketagent.tools.system.ScheduledTaskTool
import com.pocketagent.tools.system.ScheduledTaskToolBackend
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

class ScheduledTaskPlannerTest {

    private val zone = ZoneId.of("Asia/Shanghai")

    @Test
    fun computeNextRunAt_handlesOnceDailyWeeklyAndIntervalHours() {
        // Friday 2026-12-25 10:00 +08:00
        val now = ZonedDateTime.of(2026, 12, 25, 10, 0, 0, 0, zone)

        val once = ScheduledTask("t1", "once", "hi", ScheduleKind.ONCE, delayMinutes = 30)
        val onceMs = ScheduledTaskPlanner.computeNextRunAt(once, now)!!
        assertEquals(now.plusMinutes(30).toInstant().toEpochMilli(), onceMs)

        val dailyLater = ScheduledTask("t2", "d1", "hi", ScheduleKind.DAILY, hour = 18, minute = 15)
        val dailyLaterDt = Instant.ofEpochMilli(ScheduledTaskPlanner.computeNextRunAt(dailyLater, now)!!).atZone(zone)
        assertEquals(25, dailyLaterDt.dayOfMonth)
        assertEquals(18, dailyLaterDt.hour)
        assertEquals(15, dailyLaterDt.minute)

        val dailyPassed = ScheduledTask("t3", "d2", "hi", ScheduleKind.DAILY, hour = 8, minute = 0)
        val dailyPassedDt = Instant.ofEpochMilli(ScheduledTaskPlanner.computeNextRunAt(dailyPassed, now)!!).atZone(zone)
        assertEquals(26, dailyPassedDt.dayOfMonth)
        assertEquals(8, dailyPassedDt.hour)

        // Next Monday after Friday 10:00 is Dec 28
        val weekly = ScheduledTask("t4", "w1", "hi", ScheduleKind.WEEKLY, hour = 9, minute = 30, daysOfWeek = listOf(1))
        val weeklyDt = Instant.ofEpochMilli(ScheduledTaskPlanner.computeNextRunAt(weekly, now)!!).atZone(zone)
        assertEquals(28, weeklyDt.dayOfMonth)
        assertEquals(9, weeklyDt.hour)

        val interval = ScheduledTask("t5", "i1", "hi", ScheduleKind.INTERVAL_HOURS, intervalHours = 6)
        assertEquals(now.plusHours(6).toInstant().toEpochMilli(), ScheduledTaskPlanner.computeNextRunAt(interval, now)!!)

        val disabled = dailyLater.copy(enabled = false)
        assertNull(ScheduledTaskPlanner.computeNextRunAt(disabled, now))
    }

    @Test
    fun scheduledTaskTool_checksRiskLevelsAndDispatchesCrud() = runTest {
        val store = mutableListOf<ScheduledTask>()
        val backend = object : ScheduledTaskToolBackend {
            override fun listTasks(): List<ScheduledTask> = store.toList()
            override fun createTask(
                name: String,
                prompt: String,
                scheduleKind: ScheduleKind,
                delayMinutes: Int,
                hour: Int,
                minute: Int,
                daysOfWeek: List<Int>,
                intervalHours: Int
            ): ScheduledTask {
                val t = ScheduledTask("id_${store.size + 1}", name, prompt, scheduleKind, delayMinutes, hour, minute, daysOfWeek, intervalHours, true, 0L, 1_798_250_000_000L)
                store += t
                return t
            }
            override fun toggleTask(idOrName: String, enabled: Boolean): ScheduledTask? {
                val idx = store.indexOfFirst { it.id == idOrName || it.name == idOrName }
                if (idx < 0) return null
                val updated = store[idx].copy(enabled = enabled)
                store[idx] = updated
                return updated
            }
            override fun deleteTask(idOrName: String): ScheduledTask? {
                val idx = store.indexOfFirst { it.id == idOrName || it.name == idOrName }
                if (idx < 0) return null
                return store.removeAt(idx)
            }
            override fun runNow(idOrName: String): ScheduledTask? =
                store.firstOrNull { it.id == idOrName || it.name == idOrName }
        }

        val tool = ScheduledTaskTool(backend)
        assertEquals(RiskLevel.READ_ONLY, tool.evaluateRiskLevel(buildJsonObject { put("action", "list") }))
        assertEquals(RiskLevel.SAFE_WRITE, tool.evaluateRiskLevel(buildJsonObject { put("action", "create") }))
        assertEquals(RiskLevel.CONFIRM_REQUIRED, tool.evaluateRiskLevel(buildJsonObject { put("action", "delete") }))

        val createRes = tool.execute(buildJsonObject {
            put("action", "create")
            put("name", "早间新闻")
            put("prompt", "搜索今日科技要闻")
            put("scheduleKind", "DAILY")
            put("hour", 8)
        })
        assertTrue(createRes.success)
        assertEquals(1, store.size)
        assertNotNull(store.first().nextRunAt)

        val listRes = tool.execute(buildJsonObject { put("action", "list") })
        assertTrue(listRes.content.contains("早间新闻"))

        val toggleRes = tool.execute(buildJsonObject { put("action", "toggle"); put("id", "id_1"); put("enabled", false) })
        assertTrue(toggleRes.success)
        assertTrue(!store.first().enabled)

        val delRes = tool.execute(buildJsonObject { put("action", "delete"); put("id", "id_1") })
        assertTrue(delRes.success)
        assertTrue(store.isEmpty())
    }
}
