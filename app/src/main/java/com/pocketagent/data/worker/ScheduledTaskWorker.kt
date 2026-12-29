package com.pocketagent.data.worker

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.pocketagent.MainActivity
import com.pocketagent.PocketAgentApp
import com.pocketagent.core.agent.AgentEvent
import com.pocketagent.core.agent.AgentRunConfig
import com.pocketagent.core.agent.AgentRuntime
import com.pocketagent.core.agent.ExecutionMode
import com.pocketagent.core.agent.SafetyGuard
import com.pocketagent.core.llm.ModelCapabilityCatalog
import com.pocketagent.core.llm.displayModelName
import com.pocketagent.data.db.ChatMessageEntity
import com.pocketagent.data.db.ChatSessionEntity
import com.pocketagent.data.prefs.AppSettingsPrefs
import com.pocketagent.tools.phoneuse.AgentAccessibilityService
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

/**
 * Executes a scheduled Agent prompt in the background using non-interactive tools
 * and posts a clickable system notification linked directly to the generated chat session.
 */
class ScheduledTaskWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun doWork(): Result {
        val app = applicationContext as? PocketAgentApp ?: return Result.failure()
        val container = app.container
        val taskId = inputData.getString(KEY_TASK_ID) ?: return Result.failure()
        val manualRun = inputData.getBoolean(KEY_MANUAL_RUN, false)

        val task = container.scheduledTaskManager.getTaskById(taskId) ?: return Result.success()
        if (!task.enabled && !manualRun) {
            return Result.success()
        }

        val profile = container.modelRouter.getActiveProfile()
        if (profile == null) {
            val msg = "未配置可用模型，定时任务未能执行。"
            container.scheduledTaskManager.recordRunResult(taskId, manualRun, "失败", msg, null)
            postNotification(task.id.hashCode(), "⏰ ${task.name}", msg, null)
            return Result.success()
        }

        val sessionId = "sess_auto_${UUID.randomUUID().toString().take(8)}"
        val now = System.currentTimeMillis()
        container.database.chatDao().upsertSession(
            ChatSessionEntity(
                id = sessionId,
                title = "⏰ ${task.name}",
                createdAt = now,
                updatedAt = now
            )
        )
        container.database.chatDao().insertMessage(
            ChatMessageEntity(
                id = "msg_${UUID.randomUUID().toString().take(8)}",
                sessionId = sessionId,
                role = "user",
                content = task.prompt,
                createdAt = now
            )
        )

        val settings = container.settingsPrefs.snapshot()
        val memories = container.database.userMemoryDao().getAllSync()
        val hasAllFilesAccess = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            true
        }
        val execMode = ExecutionMode.fromKey(settings.executionMode)
        val allowUnrestrictedBg = execMode == ExecutionMode.UNRESTRICTED
        val bgModeLabel = if (allowUnrestrictedBg) "当前为 4 档无限制后台自动化模式，可自主完成文件整理、编辑与非交互操作" else "请使用只读或非交互工具直接完成任务"
        val systemPrompt = container.systemPromptBuilder.build(
            hasAllFilesAccess = hasAllFilesAccess,
            memories = memories,
            phoneUseEnabled = false,
            accessibilityConnected = AgentAccessibilityService.isRunning(),
            useDefaultPrompt = settings.useDefaultSystemPrompt,
            customPrompt = settings.customSystemPrompt,
            enabledSkills = container.pluginManager.enabledSkills(),
            executionMode = execMode,
            sandboxPath = container.pathValidator.sandboxRootCanonical,
            shizukuActive = container.shizukuManager.isActiveAndReady()
        ) + "\n\n（当前为后台定时任务模式：$bgModeLabel，并输出简洁中文摘要。）"

        val bgRuntime = AgentRuntime(
            toolRegistry = container.toolRegistry,
            safetyGuard = SafetyGuard(rejectInteractiveInBackground = !allowUnrestrictedBg),
            contextTrimmer = container.contextTrimmer,
            config = AgentRunConfig(maxSteps = settings.maxAgentSteps.coerceIn(1, if (allowUnrestrictedBg) 30 else 12)),
            privacyCheck = { paths ->
                container.modelRouter.checkPrivacyViolation(paths, profile)
            },
            autoApproveSafeWriteProvider = { allowUnrestrictedBg },
            toolFilter = { tool ->
                if (allowUnrestrictedBg) {
                    !tool.name.startsWith("phone_") && tool.name != "scheduled_task"
                } else {
                    !tool.name.startsWith("phone_") &&
                        tool.name != "file_organize" &&
                        tool.name != "edit_text_file" &&
                        tool.name != "local_shell" &&
                        tool.name != "scheduled_task"
                }
            },
            reasoningEffortProvider = { runProfile ->
                val resolved = container.modelRouter.resolveCapabilities(runProfile)
                ModelCapabilityCatalog.resolveEffectiveReasoningEffort(
                    requested = settings.reasoningEffort,
                    supportedEfforts = resolved.supportedReasoningEfforts
                )
            },
            contextLimitProvider = {
                val modelMax = container.modelRouter.resolveCapabilities(profile).maxContextTokens
                if (settings.contextLimitTokens > 0) {
                    settings.contextLimitTokens.coerceIn(AppSettingsPrefs.MIN_CONTEXT_LIMIT_TOKENS, modelMax)
                } else {
                    modelMax
                }
            },
            dynamicToolsProvider = { container.pluginManager.buildDynamicTools() },
            executionModeProvider = { execMode },
            privacyDirectoriesProvider = { settings.privacyDirectories }
        )

        val provider = container.modelRouter.createProvider(profile)
        var finalText = ""
        var errorText: String? = null
        val toolSteps = mutableListOf<com.pocketagent.core.llm.ToolStepRecord>()
        val initialEffort = ModelCapabilityCatalog.resolveEffectiveReasoningEffort(
            requested = settings.reasoningEffort,
            supportedEfforts = container.modelRouter.resolveCapabilities(profile).supportedReasoningEfforts
        ) ?: AppSettingsPrefs.REASONING_NONE
        var uiMeta: Map<String, String> = buildMap {
            val modelName = profile.displayModelName()
            if (modelName.isNotBlank()) put("modelName", modelName)
            put("reasoningEffort", initialEffort)
        }

        val completedWithinLimit = runCatching {
            withTimeout(180_000L) {
                bgRuntime.run(
                    provider = provider,
                    systemPrompt = systemPrompt,
                    historyMessages = emptyList(),
                    userInput = task.prompt
                ).collect { ev ->
                    when (ev) {
                        is AgentEvent.ToolFinished -> toolSteps += ev.record
                        is AgentEvent.RunCompleted -> {
                            finalText = ev.finalText.trim()
                            uiMeta = ev.uiMetadata
                        }
                        is AgentEvent.RunError -> {
                            errorText = ev.message
                        }
                        else -> Unit
                    }
                }
            }
        }

        val statusLabel: String
        val displayBody: String
        if (completedWithinLimit.isFailure) {
            statusLabel = "超时/异常"
            displayBody = "后台执行超时或发生异常：${completedWithinLimit.exceptionOrNull()?.message.orEmpty()}"
        } else if (errorText != null) {
            statusLabel = "失败"
            displayBody = "⚠️ $errorText"
        } else {
            statusLabel = "成功"
            displayBody = finalText.ifBlank { "任务已执行完成，无额外输出。" }
        }

        container.database.chatDao().insertMessage(
            ChatMessageEntity(
                id = "msg_${UUID.randomUUID().toString().take(8)}",
                sessionId = sessionId,
                role = "assistant",
                content = displayBody,
                toolStepsJson = if (toolSteps.isNotEmpty()) json.encodeToString(toolSteps) else null,
                uiMetaJson = if (uiMeta.isNotEmpty()) json.encodeToString(uiMeta) else null,
                createdAt = System.currentTimeMillis()
            )
        )
        container.database.chatDao().getSession(sessionId)?.let { s ->
            container.database.chatDao().upsertSession(s.copy(updatedAt = System.currentTimeMillis()))
        }

        val notifSummary = displayBody.replace('\n', ' ').trim().take(200)
        container.scheduledTaskManager.recordRunResult(
            taskId = taskId,
            manualRun = manualRun,
            status = statusLabel,
            summary = notifSummary,
            sessionId = sessionId
        )
        postNotification(
            notifId = (taskId.hashCode() and 0x7FFFFFFF) + 2000,
            title = "⏰ ${task.name}（$statusLabel）",
            body = notifSummary,
            sessionId = sessionId
        )
        return Result.success()
    }

    private fun postNotification(notifId: Int, title: String, body: String, sessionId: String?) {
        val manager = applicationContext.getSystemService(NotificationManager::class.java) ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            if (manager.getNotificationChannel(CHANNEL_ID) == null) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    "定时任务回报",
                    NotificationManager.IMPORTANCE_DEFAULT
                ).apply {
                    description = "PocketAgent 后台定时任务执行完成后发送结果摘要"
                }
                manager.createNotificationChannel(channel)
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(applicationContext, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }

        val openIntent = Intent(applicationContext, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            if (!sessionId.isNullOrBlank()) {
                putExtra(MainActivity.EXTRA_OPEN_SESSION_ID, sessionId)
            }
        }
        val pi = PendingIntent.getActivity(
            applicationContext,
            notifId,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_recent_history)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()

        runCatching {
            NotificationManagerCompat.from(applicationContext).notify(notifId, notification)
        }
    }

    companion object {
        const val CHANNEL_ID = "pocket_agent_automation"
        const val KEY_TASK_ID = "task_id"
        const val KEY_MANUAL_RUN = "manual_run"
    }
}
