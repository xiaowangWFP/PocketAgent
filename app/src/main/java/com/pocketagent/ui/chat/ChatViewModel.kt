package com.pocketagent.ui.chat

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.pocketagent.core.agent.AgentEvent
import com.pocketagent.core.agent.ApprovalDecision
import com.pocketagent.core.agent.PendingApproval
import com.pocketagent.core.llm.AgentMessage
import com.pocketagent.core.llm.ModelProfile
import com.pocketagent.core.llm.ToolCallRequest
import com.pocketagent.core.llm.ToolStepRecord
import com.pocketagent.data.db.ChatMessageEntity
import com.pocketagent.data.db.ChatSessionEntity
import com.pocketagent.di.AppContainer
import com.pocketagent.service.AgentForegroundService
import com.pocketagent.tools.phoneuse.AgentAccessibilityService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.util.UUID

data class ChatUiMessage(
    val id: String,
    val role: String,
    val content: String,
    val reasoning: String = "",
    val toolSteps: List<ToolStepRecord> = emptyList(),
    val uiMeta: Map<String, String> = emptyMap(),
    val isStreaming: Boolean = false
)

data class ChatUiState(
    val currentSessionId: String? = null,
    val messages: List<ChatUiMessage> = emptyList(),
    val inputText: String = "",
    val isRunning: Boolean = false,
    val activeToolHint: String? = null,
    val statusBanner: String? = null,
    val hasAllFilesAccess: Boolean = false
)

class ChatViewModel(private val container: AppContainer) : ViewModel() {

    private val json = Json { ignoreUnknownKeys = true }

    private val _uiState = MutableStateFlow(ChatUiState(hasAllFilesAccess = checkAllFilesAccess()))
    val uiState: StateFlow<ChatUiState> = _uiState.asStateFlow()

    val profiles: StateFlow<List<ModelProfile>> = container.modelRouter.observeProfiles()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val activeProfile: StateFlow<ModelProfile?> = container.modelRouter.observeActiveProfile()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val sessions: StateFlow<List<ChatSessionEntity>> = container.database.chatDao().observeSessions()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val pendingApproval: StateFlow<PendingApproval?> = container.safetyGuard.pendingApproval

    private var runJob: Job? = null
    private var messageObserverJob: Job? = null
    private var overlayApprovalJob: Job? = null
    private var hasHandledInitialSession = false

    init {
        viewModelScope.launch {
            container.modelRouter.seedDefaultsIfEmpty()
            val latest = container.database.chatDao().observeSessions()
            latest.collect { list ->
                if (!hasHandledInitialSession &&
                    !_uiState.value.isRunning &&
                    _uiState.value.currentSessionId == null
                ) {
                    hasHandledInitialSession = true
                    if (list.isNotEmpty()) {
                        selectSession(list.first().id)
                    }
                }
            }
        }
    }

    fun refreshStoragePermission() {
        _uiState.value = _uiState.value.copy(hasAllFilesAccess = checkAllFilesAccess())
    }

    fun onInputChange(value: String) {
        _uiState.value = _uiState.value.copy(inputText = value)
    }

    fun dismissBanner() {
        _uiState.value = _uiState.value.copy(statusBanner = null)
    }

    fun switchProfile(profileId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            container.modelRouter.setActive(profileId)
        }
    }

    fun updateProfileModel(profileId: String, newModelId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            container.modelRouter.updateModelId(profileId, newModelId, activate = true)
        }
    }

    suspend fun fetchModelsForProfile(profile: ModelProfile, forceRefresh: Boolean = false): Result<List<String>> {
        return container.modelRouter.fetchModels(profile, forceRefresh = forceRefresh)
    }

    fun createNewSession() {
        stopRunning()
        messageObserverJob?.cancel()
        _uiState.value = _uiState.value.copy(
            currentSessionId = null,
            messages = emptyList(),
            activeToolHint = null,
            statusBanner = null
        )
    }

    fun selectSession(sessionId: String) {
        if (_uiState.value.currentSessionId == sessionId) return
        stopRunning()
        _uiState.value = _uiState.value.copy(currentSessionId = sessionId, statusBanner = null)
        messageObserverJob?.cancel()
        messageObserverJob = viewModelScope.launch {
            container.database.chatDao().observeMessages(sessionId).collect { entities ->
                if (_uiState.value.isRunning) return@collect
                _uiState.value = _uiState.value.copy(
                    messages = entities
                        .filter { it.isVisibleInChatUi() }
                        .distinctBy { it.id }
                        .map { it.toUiMessage() }
                )
            }
        }
    }

    fun deleteSession(sessionId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            container.database.chatDao().deleteSessionWithMessages(sessionId)
            if (_uiState.value.currentSessionId == sessionId) {
                withContext(Dispatchers.Main) { createNewSession() }
            }
        }
    }

    fun sendMessage(overrideText: String? = null) {
        val text = (overrideText ?: _uiState.value.inputText).trim()
        if (text.isEmpty() || _uiState.value.isRunning) return

        // Mark running immediately before any suspend/DB write to prevent init/observer races
        hasHandledInitialSession = true
        val now = System.currentTimeMillis()
        val userMsgId = "msg_${UUID.randomUUID().toString().take(8)}"
        val assistantMsgId = "msg_${UUID.randomUUID().toString().take(8)}"
        val existingSessionId = _uiState.value.currentSessionId
        val uiUser = ChatUiMessage(id = userMsgId, role = "user", content = text)
        val uiAssistantPlaceholder = ChatUiMessage(
            id = assistantMsgId,
            role = "assistant",
            content = "",
            isStreaming = true
        )
        _uiState.value = _uiState.value.copy(
            inputText = if (overrideText == null) "" else _uiState.value.inputText,
            isRunning = true,
            activeToolHint = "思考中…",
            statusBanner = null,
            messages = _uiState.value.messages
                .filterNot { it.id == userMsgId || it.id == assistantMsgId } +
                uiUser + uiAssistantPlaceholder
        )

        runJob = viewModelScope.launch {
            val profile = container.modelRouter.getActiveProfile()
            if (profile == null) {
                val errText = "⚠️ 请先在「设置」中添加至少一个模型配置。"
                updateStreamingMessage(assistantMsgId, errText, "", emptyList(), emptyMap(), false)
                _uiState.value = _uiState.value.copy(
                    isRunning = false,
                    activeToolHint = null,
                    statusBanner = "请先在「设置」中添加至少一个模型配置。"
                )
                return@launch
            }

            val sessionId = existingSessionId ?: createSessionInDb(text)
            _uiState.value = _uiState.value.copy(currentSessionId = sessionId)

            val priorEntities = withContext(Dispatchers.IO) {
                container.database.chatDao().getMessagesSync(sessionId)
            }
            val historyAgentMessages = priorEntities.map { it.toAgentMessage() }

            withContext(Dispatchers.IO) {
                container.database.chatDao().insertMessage(
                    ChatMessageEntity(
                        id = userMsgId,
                        sessionId = sessionId,
                        role = "user",
                        content = text,
                        createdAt = now
                    )
                )
                container.database.chatDao().getSession(sessionId)?.let { s ->
                    container.database.chatDao().upsertSession(s.copy(updatedAt = now))
                }
            }

            val memories = withContext(Dispatchers.IO) {
                container.database.userMemoryDao().getAllSync()
            }
            val settingsSnap = withContext(Dispatchers.IO) {
                container.settingsPrefs.snapshot()
            }
            val phoneUseActive = settingsSnap.phoneUseEnabled
            val systemPrompt = container.systemPromptBuilder.build(
                hasAllFilesAccess = checkAllFilesAccess(),
                memories = memories,
                phoneUseEnabled = phoneUseActive,
                accessibilityConnected = AgentAccessibilityService.isRunning(),
                useDefaultPrompt = settingsSnap.useDefaultSystemPrompt,
                customPrompt = settingsSnap.customSystemPrompt
            )
            val (effectiveProfile, routingNotice) = withContext(Dispatchers.IO) {
                container.modelRouter.resolveProfileForPrompt(text, profile)
            }
            if (routingNotice != null) {
                _uiState.value = _uiState.value.copy(statusBanner = routingNotice)
            }
            val provider = container.modelRouter.createProvider(effectiveProfile)

            val textBuf = StringBuilder()
            val reasoningBuf = StringBuilder()
            val toolSteps = mutableListOf<ToolStepRecord>()
            val uiMeta = linkedMapOf<String, String>()

            container.activeRunCanceller = { stopRunning() }
            AgentForegroundService.start(container.appContext, "思考中…")
            if (phoneUseActive && container.floatingOverlayManager.canDrawOverlays()) {
                container.floatingOverlayManager.show("思考中…")
                overlayApprovalJob?.cancel()
                overlayApprovalJob = viewModelScope.launch {
                    container.safetyGuard.pendingApproval.collect { pending ->
                        if (pending != null) {
                            container.floatingOverlayManager.showApproval(pending)
                        } else {
                            container.floatingOverlayManager.clearApproval()
                        }
                    }
                }
            }

            try {
                container.agentRuntime.run(
                    provider = provider,
                    systemPrompt = systemPrompt,
                    historyMessages = historyAgentMessages,
                    userInput = text
                ).collect { event ->
                    when (event) {
                        is AgentEvent.AssistantReasoningDelta -> {
                            reasoningBuf.append(event.text)
                            updateStreamingMessage(assistantMsgId, textBuf.toString(), reasoningBuf.toString(), toolSteps, uiMeta, true)
                        }
                        is AgentEvent.AssistantTextDelta -> {
                            textBuf.append(event.text)
                            _uiState.value = _uiState.value.copy(activeToolHint = null)
                            updateStreamingMessage(assistantMsgId, textBuf.toString(), reasoningBuf.toString(), toolSteps, uiMeta, true)
                        }
                        is AgentEvent.ToolStarted -> {
                            val hint = "正在执行 ${event.toolName}…"
                            _uiState.value = _uiState.value.copy(activeToolHint = hint)
                            AgentForegroundService.update(container.appContext, hint)
                            if (phoneUseActive) {
                                container.floatingOverlayManager.updateStatus(hint)
                            }
                        }
                        is AgentEvent.ToolFinished -> {
                            toolSteps += event.record
                            uiMeta.putAll(event.uiMetadata)
                            _uiState.value = _uiState.value.copy(activeToolHint = "整理结果中…")
                            updateStreamingMessage(assistantMsgId, textBuf.toString(), reasoningBuf.toString(), toolSteps, uiMeta, true)
                        }
                        is AgentEvent.RunCompleted -> {
                            val finalText = event.finalText.ifBlank { textBuf.toString() }
                            val delta = event.conversationDelta
                            val lastDelta = delta.lastOrNull()
                            val lastIsFinalAssistant = lastDelta != null &&
                                lastDelta.role == "assistant" &&
                                lastDelta.toolCalls.isNullOrEmpty()
                            val persistedContent = if (lastIsFinalAssistant) lastDelta!!.content else finalText
                            val persistedMeta = if (finalText != persistedContent && finalText.isNotBlank()) {
                                event.uiMetadata + ("displayContent" to finalText)
                            } else {
                                event.uiMetadata
                            }
                            withContext(Dispatchers.IO) {
                                // Persist intermediate tool_calls/tool messages verbatim for byte-exact KV-cache replay
                                var ts = System.currentTimeMillis()
                                val intermediateEnd = if (lastIsFinalAssistant) delta.lastIndex else delta.size
                                for (i in 0 until intermediateEnd) {
                                    val dm = delta[i]
                                    container.database.chatDao().insertMessage(
                                        ChatMessageEntity(
                                            id = "msg_${UUID.randomUUID().toString().take(8)}",
                                            sessionId = sessionId,
                                            role = dm.role,
                                            content = dm.content,
                                            toolCallsJson = dm.toolCalls?.let { json.encodeToString(it) },
                                            toolCallId = dm.toolCallId,
                                            toolName = dm.toolName,
                                            createdAt = ts++
                                        )
                                    )
                                }
                                container.database.chatDao().insertMessage(
                                    ChatMessageEntity(
                                        id = assistantMsgId,
                                        sessionId = sessionId,
                                        role = "assistant",
                                        content = persistedContent,
                                        reasoningContent = event.reasoningText.takeIf { it.isNotBlank() },
                                        toolStepsJson = if (event.toolSteps.isNotEmpty()) json.encodeToString(event.toolSteps) else null,
                                        uiMetaJson = if (persistedMeta.isNotEmpty()) json.encodeToString(persistedMeta) else null,
                                        createdAt = ts
                                    )
                                )
                            }
                            updateStreamingMessage(
                                assistantMsgId,
                                finalText,
                                event.reasoningText,
                                event.toolSteps,
                                persistedMeta,
                                false
                            )
                        }
                        is AgentEvent.RunError -> {
                            val errContent = if (textBuf.isEmpty()) {
                                "⚠️ ${event.message}"
                            } else {
                                "${textBuf}\n\n⚠️ ${event.message}"
                            }
                            withContext(Dispatchers.IO) {
                                container.database.chatDao().insertMessage(
                                    ChatMessageEntity(
                                        id = assistantMsgId,
                                        sessionId = sessionId,
                                        role = "assistant",
                                        content = errContent,
                                        reasoningContent = reasoningBuf.toString().takeIf { it.isNotBlank() },
                                        toolStepsJson = if (toolSteps.isNotEmpty()) json.encodeToString(toolSteps) else null,
                                        uiMetaJson = if (uiMeta.isNotEmpty()) json.encodeToString(uiMeta) else null,
                                        createdAt = System.currentTimeMillis()
                                    )
                                )
                            }
                            updateStreamingMessage(assistantMsgId, errContent, reasoningBuf.toString(), toolSteps, uiMeta, false)
                        }
                    }
                }
            } finally {
                container.safetyGuard.clearPending()
                overlayApprovalJob?.cancel()
                overlayApprovalJob = null
                container.floatingOverlayManager.hide()
                container.activeRunCanceller = null
                AgentForegroundService.finish(container.appContext)
                _uiState.value = _uiState.value.copy(isRunning = false, activeToolHint = null)
                // Ensure message observer stays attached for newly created sessions
                ensureMessageObserver(sessionId)
            }
        }
    }

    fun stopRunning() {
        runJob?.cancel()
        runJob = null
        overlayApprovalJob?.cancel()
        overlayApprovalJob = null
        container.safetyGuard.clearPending()
        container.floatingOverlayManager.hide()
        container.activeRunCanceller = null
        AgentForegroundService.finish(container.appContext)
        if (_uiState.value.isRunning) {
            val updated = _uiState.value.messages.map { msg ->
                if (msg.isStreaming) {
                    val text = msg.content.ifBlank { "（已手动停止）" }
                    msg.copy(content = text, isStreaming = false)
                } else msg
            }
            _uiState.value = _uiState.value.copy(isRunning = false, activeToolHint = null, messages = updated)
        }
    }

    fun submitApproval(approvalId: String, decision: ApprovalDecision) {
        container.safetyGuard.submitDecision(approvalId, decision)
    }

    fun revertBatch(messageId: String, batchId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val result = container.undoManager.revertBatch(batchId)
            val updatedMessages = _uiState.value.messages.map { msg ->
                if (msg.id == messageId) {
                    val newMeta = msg.uiMeta.toMutableMap().apply {
                        put("undoReverted", if (result.restoredCount > 0 || result.allSucceeded) "true" else "false")
                    }
                    val metaJson = json.encodeToString(newMeta)
                    container.database.chatDao().updateMessageUiMeta(messageId, metaJson)
                    msg.copy(uiMeta = newMeta)
                } else msg
            }
            val banner = if (result.allSucceeded) {
                "已无损撤销 ${result.restoredCount} 项文件操作。"
            } else {
                "撤销部分完成（还原 ${result.restoredCount} 项）：${result.failures.joinToString("; ")}"
            }
            withContext(Dispatchers.Main) {
                _uiState.value = _uiState.value.copy(messages = updatedMessages, statusBanner = banner)
            }
        }
    }

    fun attachDocumentUri(context: Context, uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            val copiedPath = copyUriToAccessiblePath(context, uri)
            withContext(Dispatchers.Main) {
                if (copiedPath != null) {
                    val cur = _uiState.value.inputText
                    val prefix = if (cur.isBlank()) "" else "$cur\n"
                    _uiState.value = _uiState.value.copy(
                        inputText = "${prefix}请帮我处理文件：$copiedPath",
                        statusBanner = "已附加文件：${File(copiedPath).name}"
                    )
                } else {
                    _uiState.value = _uiState.value.copy(statusBanner = "无法读取所选文件，请重试。")
                }
            }
        }
    }

    fun openExportedFile(context: Context, filePath: String) {
        val file = File(filePath)
        if (!file.exists()) {
            _uiState.value = _uiState.value.copy(statusBanner = "文件不存在：$filePath")
            return
        }
        runCatching {
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                file
            )
            val mime = when (file.extension.lowercase()) {
                "csv" -> "text/csv"
                "md", "txt" -> "text/plain"
                "pdf" -> "application/pdf"
                else -> "*/*"
            }
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mime)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(Intent.createChooser(intent, "打开文件"))
        }.onFailure {
            _uiState.value = _uiState.value.copy(statusBanner = "打开失败：${it.message}")
        }
    }

    fun shareExportedFile(context: Context, filePath: String) {
        val file = File(filePath)
        if (!file.exists()) {
            _uiState.value = _uiState.value.copy(statusBanner = "文件不存在：$filePath")
            return
        }
        runCatching {
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                file
            )
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = when (file.extension.lowercase()) {
                    "csv" -> "text/csv"
                    "md", "txt" -> "text/plain"
                    else -> "*/*"
                }
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(Intent.createChooser(intent, "分享文件"))
        }.onFailure {
            _uiState.value = _uiState.value.copy(statusBanner = "分享失败：${it.message}")
        }
    }

    fun handleIncomingPrompt(prompt: String) {
        if (prompt.isBlank()) return
        createNewSession()
        sendMessage(overrideText = prompt)
    }

    private fun ensureMessageObserver(sessionId: String) {
        if (messageObserverJob?.isActive == true && _uiState.value.currentSessionId == sessionId) return
        messageObserverJob?.cancel()
        messageObserverJob = viewModelScope.launch {
            container.database.chatDao().observeMessages(sessionId).collect { entities ->
                if (_uiState.value.isRunning) return@collect
                _uiState.value = _uiState.value.copy(
                    messages = entities
                        .filter { it.isVisibleInChatUi() }
                        .distinctBy { it.id }
                        .map { it.toUiMessage() }
                )
            }
        }
    }

    private suspend fun createSessionInDb(firstPrompt: String): String = withContext(Dispatchers.IO) {
        val id = "sess_${UUID.randomUUID().toString().take(8)}"
        val title = firstPrompt.take(20).replace('\n', ' ')
        val now = System.currentTimeMillis()
        container.database.chatDao().upsertSession(
            ChatSessionEntity(id = id, title = title, createdAt = now, updatedAt = now)
        )
        id
    }

    private fun updateStreamingMessage(
        messageId: String,
        content: String,
        reasoning: String,
        toolSteps: List<ToolStepRecord>,
        uiMeta: Map<String, String>,
        isStreaming: Boolean
    ) {
        val updated = _uiState.value.messages.map { msg ->
            if (msg.id == messageId) {
                msg.copy(
                    content = content,
                    reasoning = reasoning,
                    toolSteps = toolSteps.toList(),
                    uiMeta = uiMeta.toMap(),
                    isStreaming = isStreaming
                )
            } else msg
        }
        _uiState.value = _uiState.value.copy(messages = updated)
    }

    private fun ChatMessageEntity.isVisibleInChatUi(): Boolean =
        role == "user" || (
            role == "assistant" &&
                toolCallsJson.isNullOrBlank() &&
                (content.isNotBlank() || !toolStepsJson.isNullOrBlank() || !uiMetaJson.isNullOrBlank())
            )

    private fun ChatMessageEntity.toUiMessage(): ChatUiMessage {
        val steps = toolStepsJson?.let {
            runCatching { json.decodeFromString<List<ToolStepRecord>>(it) }.getOrNull()
        }.orEmpty()
        val meta = uiMetaJson?.let {
            runCatching {
                json.decodeFromString<Map<String, String>>(it)
            }.getOrNull() ?: runCatching {
                val obj = json.parseToJsonElement(it) as? JsonObject
                obj?.mapValues { (_, v) -> v.jsonPrimitive.content }
            }.getOrNull()
        }.orEmpty()
        return ChatUiMessage(
            id = id,
            role = role,
            content = meta["displayContent"] ?: content,
            reasoning = reasoningContent.orEmpty(),
            toolSteps = steps,
            uiMeta = meta,
            isStreaming = false
        )
    }

    private fun ChatMessageEntity.toAgentMessage(): AgentMessage {
        val parsedCalls = toolCallsJson?.let {
            runCatching { json.decodeFromString<List<ToolCallRequest>>(it) }.getOrNull()
        }
        return AgentMessage(
            role = role,
            content = content,
            toolCalls = parsedCalls,
            toolCallId = toolCallId,
            toolName = toolName
        )
    }

    private fun copyUriToAccessiblePath(context: Context, uri: Uri): String? {
        return runCatching {
            val fileName = queryDisplayName(context, uri) ?: "attached_${System.currentTimeMillis()}"
            val safeName = fileName.replace(Regex("[\\\\/:*?\"<>|]"), "_")
            val targetDir = File(context.cacheDir, "shared_inputs").apply { mkdirs() }
            val dest = File(targetDir, "${System.currentTimeMillis() % 100000}_$safeName")
            context.contentResolver.openInputStream(uri)?.use { input ->
                dest.outputStream().use { output -> input.copyTo(output) }
            } ?: return null
            dest.absolutePath
        }.getOrNull()
    }

    private fun queryDisplayName(context: Context, uri: Uri): String? {
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) else null
                }
        }.getOrNull()
    }

    private fun checkAllFilesAccess(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            true
        }
    }

    class Factory(private val container: AppContainer) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return ChatViewModel(container) as T
        }
    }
}
