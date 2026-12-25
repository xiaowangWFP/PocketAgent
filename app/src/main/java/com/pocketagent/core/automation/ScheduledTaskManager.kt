package com.pocketagent.core.automation

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.pocketagent.data.worker.ScheduledTaskWorker
import com.pocketagent.tools.system.ScheduledTaskToolBackend
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.time.ZonedDateTime
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Persists scheduled tasks atomically in `filesDir/automations/scheduled_tasks.json`
 * and manages per-task WorkManager triggers.
 */
class ScheduledTaskManager(
    private val context: Context
) : ScheduledTaskToolBackend {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    private val lock = Any()
    private val configDir = File(context.filesDir, "automations").apply { mkdirs() }
    private val configFile = File(configDir, "scheduled_tasks.json")

    private val _tasks = MutableStateFlow(loadFromDisk())
    val tasks: StateFlow<List<ScheduledTask>> = _tasks.asStateFlow()

    override fun listTasks(): List<ScheduledTask> = synchronized(lock) { _tasks.value }

    fun getTaskById(id: String): ScheduledTask? = synchronized(lock) {
        _tasks.value.firstOrNull { it.id == id }
    }

    override fun createTask(
        name: String,
        prompt: String,
        scheduleKind: ScheduleKind,
        delayMinutes: Int,
        hour: Int,
        minute: Int,
        daysOfWeek: List<Int>,
        intervalHours: Int
    ): ScheduledTask = synchronized(lock) {
        val now = ZonedDateTime.now()
        val id = "task_${UUID.randomUUID().toString().take(8)}"
        val draft = ScheduledTask(
            id = id,
            name = name.trim().take(60),
            prompt = prompt.trim(),
            scheduleKind = scheduleKind,
            delayMinutes = delayMinutes.coerceAtLeast(1),
            hour = hour.coerceIn(0, 23),
            minute = minute.coerceIn(0, 59),
            daysOfWeek = daysOfWeek.filter { it in 1..7 }.distinct().sorted().ifEmpty { listOf(1, 2, 3, 4, 5) },
            intervalHours = intervalHours.coerceAtLeast(1),
            enabled = true,
            createdAt = System.currentTimeMillis()
        )
        val nextRunAt = ScheduledTaskPlanner.computeNextRunAt(draft, now)
        val created = draft.copy(nextRunAt = nextRunAt)
        val updated = _tasks.value + created
        saveLocked(updated)
        scheduleWork(created)
        created
    }

    override fun toggleTask(idOrName: String, enabled: Boolean): ScheduledTask? = synchronized(lock) {
        val existing = findLocked(idOrName) ?: return@synchronized null
        val nextRunAt = if (enabled) {
            ScheduledTaskPlanner.computeNextRunAt(existing.copy(enabled = true), ZonedDateTime.now())
        } else {
            null
        }
        val updatedTask = existing.copy(enabled = enabled, nextRunAt = nextRunAt)
        val updatedList = _tasks.value.map { if (it.id == existing.id) updatedTask else it }
        saveLocked(updatedList)
        if (enabled) scheduleWork(updatedTask) else cancelWork(existing.id)
        updatedTask
    }

    override fun deleteTask(idOrName: String): ScheduledTask? = synchronized(lock) {
        val existing = findLocked(idOrName) ?: return@synchronized null
        val updatedList = _tasks.value.filterNot { it.id == existing.id }
        saveLocked(updatedList)
        cancelWork(existing.id)
        existing
    }

    override fun runNow(idOrName: String): ScheduledTask? = synchronized(lock) {
        val existing = findLocked(idOrName) ?: return@synchronized null
        val req = OneTimeWorkRequestBuilder<ScheduledTaskWorker>()
            .setInputData(
                workDataOf(
                    ScheduledTaskWorker.KEY_TASK_ID to existing.id,
                    ScheduledTaskWorker.KEY_MANUAL_RUN to true
                )
            )
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            "pa_sched_manual_${existing.id}",
            ExistingWorkPolicy.REPLACE,
            req
        )
        existing
    }

    fun recordRunResult(
        taskId: String,
        manualRun: Boolean,
        status: String,
        summary: String,
        sessionId: String?
    ) = synchronized(lock) {
        val existing = _tasks.value.firstOrNull { it.id == taskId } ?: return@synchronized
        val nowMs = System.currentTimeMillis()
        val nowDt = ZonedDateTime.now()

        val shouldDisableAfterOnce = !manualRun && existing.scheduleKind == ScheduleKind.ONCE
        val nextEnabled = if (shouldDisableAfterOnce) false else existing.enabled
        val nextRunAt = when {
            !nextEnabled -> null
            manualRun && existing.nextRunAt != null && existing.nextRunAt > nowMs -> existing.nextRunAt
            else -> ScheduledTaskPlanner.computeNextRunAt(existing.copy(enabled = true), nowDt)
        }
        val updatedTask = existing.copy(
            enabled = nextEnabled,
            nextRunAt = nextRunAt,
            lastRunAt = nowMs,
            lastStatus = status,
            lastSummary = summary.take(300),
            lastSessionId = sessionId ?: existing.lastSessionId
        )
        val updatedList = _tasks.value.map { if (it.id == existing.id) updatedTask else it }
        saveLocked(updatedList)

        if (!manualRun) {
            if (nextEnabled && nextRunAt != null) {
                scheduleWork(updatedTask)
            } else {
                cancelWork(existing.id)
            }
        }
    }

    fun rescheduleAllEnabled() = synchronized(lock) {
        val nowMs = System.currentTimeMillis()
        val nowDt = ZonedDateTime.now()
        var changed = false
        val updatedList = _tasks.value.map { task ->
            if (!task.enabled) {
                task
            } else {
                val target = if (task.nextRunAt != null && task.nextRunAt > nowMs + 5_000L) {
                    task.nextRunAt
                } else {
                    changed = true
                    ScheduledTaskPlanner.computeNextRunAt(task, nowDt)
                }
                val fixed = task.copy(nextRunAt = target)
                scheduleWork(fixed)
                fixed
            }
        }
        if (changed) {
            saveLocked(updatedList)
        }
    }

    private fun scheduleWork(task: ScheduledTask) {
        val nextAt = task.nextRunAt ?: return
        val delayMs = (nextAt - System.currentTimeMillis()).coerceAtLeast(1_000L)
        val constraints = Constraints.Builder()
            .setRequiresBatteryNotLow(false)
            .build()
        val req = OneTimeWorkRequestBuilder<ScheduledTaskWorker>()
            .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
            .setConstraints(constraints)
            .setInputData(
                workDataOf(
                    ScheduledTaskWorker.KEY_TASK_ID to task.id,
                    ScheduledTaskWorker.KEY_MANUAL_RUN to false
                )
            )
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            workName(task.id),
            ExistingWorkPolicy.REPLACE,
            req
        )
    }

    private fun cancelWork(taskId: String) {
        runCatching {
            WorkManager.getInstance(context).cancelUniqueWork(workName(taskId))
        }
    }

    private fun workName(taskId: String): String = "pa_sched_$taskId"

    private fun findLocked(idOrName: String): ScheduledTask? {
        val key = idOrName.trim()
        if (key.isEmpty()) return null
        return _tasks.value.firstOrNull { it.id == key }
            ?: _tasks.value.firstOrNull { it.name.equals(key, ignoreCase = true) }
            ?: _tasks.value.firstOrNull { it.name.contains(key, ignoreCase = true) }
    }

    private fun loadFromDisk(): List<ScheduledTask> {
        if (!configFile.exists()) return emptyList()
        return runCatching {
            val raw = configFile.readText(Charsets.UTF_8)
            json.decodeFromString<ScheduledTaskStoreState>(raw).tasks
        }.getOrDefault(emptyList())
    }

    private fun saveLocked(list: List<ScheduledTask>) {
        _tasks.value = list
        runCatching {
            if (!configDir.exists()) configDir.mkdirs()
            val tmp = File(configDir, "scheduled_tasks.json.tmp")
            tmp.writeText(json.encodeToString(ScheduledTaskStoreState(list)), Charsets.UTF_8)
            if (!tmp.renameTo(configFile)) {
                configFile.writeText(json.encodeToString(ScheduledTaskStoreState(list)), Charsets.UTF_8)
                tmp.delete()
            }
        }
    }
}
