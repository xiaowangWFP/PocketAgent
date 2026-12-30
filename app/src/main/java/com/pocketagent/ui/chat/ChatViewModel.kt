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
import com.pocketagent.core.agent.ExecutionMode
import com.pocketagent.core.agent.PendingApproval
import com.pocketagent.core.agent.StoredHistoryItem
import com.pocketagent.core.llm.AgentMessage
import com.pocketagent.core.llm.ModelCapabilityCatalog
import com.pocketagent.core.llm.ModelProfile
import com.pocketagent.core.llm.OpenAiCompatibleProvider
import com.pocketagent.core.llm.ProviderType
import com.pocketagent.core.llm.RemoteModelMetadata
import com.pocketagent.core.llm.ResolvedModelCapabilities
import com.pocketagent.core.llm.ToolCallRequest
import com.pocketagent.core.llm.ToolStepRecord
import com.pocketagent.core.llm.displayModelName
import com.pocketagent.data.db.ChatMessageEntity
import com.pocketagent.data.db.ChatSessionEntity
import com.pocketagent.data.prefs.AppSettingsPrefs
import com.pocketagent.data.prefs.AppSettingsSnapshot
import com.pocketagent.di.AppContainer
import com.pocketagent.service.AgentForegroundService
import com.pocketagent.service.OverlayChatEntry
import com.pocketagent.service.OverlaySessionSummary
import com.pocketagent.tools.browser.MiniBrowserEngine
import com.pocketagent.tools.browser.MiniBrowserState
import com.pocketagent.tools.phoneuse.AgentAccessibilityService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.util.UUID

data class ChatUiMessage(
    val id: String,
    val role: String,
    val content: String,
    val reasoning: String = "",
    val toolSteps: List<ToolStepRecord> = emptyList(),
    val thinkingTrace: List<ThinkingTraceItem> = emptyList(),
    val uiMeta: Map<String, String> = emptyMap(),
    val imagePaths: List<String> = emptyList(),
    val isStreaming: Boolean = false
)

data class ChatUiState(
    val currentSessionId: String? = null,
    val messages: List<ChatUiMessage> = emptyList(),
    val inputText: String = "",
    val pendingImages: List<String> = emptyList(),
    val isRunning: Boolean = false,
    val isCompacting: Boolean = false,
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

    val modelMetadataCache: StateFlow<Map<String, Map<String, RemoteModelMetadata>>> =
        container.modelRouter.metadataCacheFlow

    fun resolveCapabilities(profile: ModelProfile): ResolvedModelCapabilities =
        container.modelRouter.resolveCapabilities(profile)

    fun resolveCapabilitiesForModel(profile: ModelProfile, modelId: String): ResolvedModelCapabilities =
        container.modelRouter.resolveCapabilitiesForModel(
            baseUrl = profile.baseUrl,
            modelId = modelId,
            type = profile.type,
            fallback = profile.capabilities
        )

    val sessions: StateFlow<List<ChatSessionEntity>> = container.database.chatDao().observeSessions()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val pendingApproval: StateFlow<PendingApproval?> = container.safetyGuard.pendingApproval

    val settings: StateFlow<AppSettingsSnapshot> = container.settingsPrefs.settingsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AppSettingsSnapshot())

    val miniBrowserEngine: MiniBrowserEngine = container.miniBrowserEngine

    val miniBrowserState: StateFlow<MiniBrowserState> = container.miniBrowserEngine.state

    val speakingMessageId: StateFlow<String?> = container.ttsSpeaker.speakingId

    val sandboxPath: String
        get() = container.pathValidator.sandboxRootCanonical

    private var runJob: Job? = null
    private var messageObserverJob: Job? = null
    private var overlayApprovalJob: Job? = null
    private var hasHandledInitialSession = false

    private val overlaySubmitHandler: (String) -> Unit = { prompt ->
        sendMessage(overrideText = prompt, fromOverlay = true)
    }
    private val overlaySelectSessionHandler: (String) -> Unit = { sid ->
        selectSession(sid)
    }
    private val overlayNewSessionHandler: () -> Unit = {
        createNewSession()
    }

    init {
        container.onOverlayPromptSubmit = overlaySubmitHandler
        container.onOverlaySelectSession = overlaySelectSessionHandler
        container.onOverlayNewSession = overlayNewSessionHandler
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
        viewModelScope.launch {
            combine(
                uiState.map { st ->
                    st.currentSessionId to st.messages
                        .filterNot { it.isStreaming }
                        .filter { it.role == "user" || it.role == "assistant" }
                        .map { OverlayChatEntry(it.role, it.content) }
                }.distinctUntilChanged(),
                container.database.chatDao().observeSessions()
            ) { (sid, entries), sessionList ->
                val title = sessionList.firstOrNull { it.id == sid }?.title
                    ?: entries.firstOrNull { it.role == "user" }?.content?.take(20)
                val summaries = sessionList.take(15).map { s ->
                    OverlaySessionSummary(id = s.id, title = s.title.ifBlank { "未命名对话" })
                }
                Triple(Triple(sid, title, summaries), entries, Unit)
            }
                .distinctUntilChanged()
                .collect { (meta, entries, _) ->
                    val (sid, title, summaries) = meta
                    container.floatingOverlayManager.syncSessions(sid, summaries)
                    container.floatingOverlayManager.syncConversationSnapshot(title, entries)
                }
        }
    }

    fun refreshStoragePermission() {
        _uiState.value = _uiState.value.copy(hasAllFilesAccess = checkAllFilesAccess())
    }

    fun onInputChange(value: String) {
        _uiState.value = _uiState.value.copy(inputText = value)
    }

    fun appendInputText(spoken: String) {
        val merged = VoiceInputPolicy.mergeInputText(_uiState.value.inputText, spoken)
        _uiState.value = _uiState.value.copy(inputText = merged)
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

    fun setReasoningEffort(effort: String) {
        viewModelScope.launch(Dispatchers.IO) {
            container.settingsPrefs.setReasoningEffort(effort)
        }
    }

    fun setContextLimitTokens(tokens: Int) {
        viewModelScope.launch(Dispatchers.IO) {
            container.settingsPrefs.setContextLimitTokens(tokens)
        }
    }

    fun setAutoCompactThresholdPct(pct: Int) {
        viewModelScope.launch(Dispatchers.IO) {
            container.settingsPrefs.setAutoCompactThresholdPct(pct)
        }
    }

    fun setExecutionMode(mode: ExecutionMode) {
        viewModelScope.launch(Dispatchers.IO) {
            container.settingsPrefs.setExecutionMode(mode)
        }
    }

    fun attachImageUris(context: Context, uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            val existing = _uiState.value.pendingImages
            val slots = (ImageAttachmentHelper.MAX_IMAGES_PER_MESSAGE - existing.size).coerceAtLeast(0)
            if (slots == 0) {
                withContext(Dispatchers.Main) {
                    _uiState.value = _uiState.value.copy(
                        statusBanner = "单条消息最多附加 ${ImageAttachmentHelper.MAX_IMAGES_PER_MESSAGE} 张图片。"
                    )
                }
                return@launch
            }
            val added = uris.take(slots).mapNotNull { uri ->
                ImageAttachmentHelper.copyUriToPersistentImage(context, uri)?.absolutePath
            }
            withContext(Dispatchers.Main) {
                if (added.isNotEmpty()) {
                    _uiState.value = _uiState.value.copy(
                        pendingImages = (_uiState.value.pendingImages + added).distinct()
                            .take(ImageAttachmentHelper.MAX_IMAGES_PER_MESSAGE),
                        statusBanner = null
                    )
                } else {
                    _uiState.value = _uiState.value.copy(statusBanner = "未能读取所选图片，请重试。")
                }
            }
        }
    }

    fun attachCapturedImageFile(file: File) {
        if (!file.exists() || file.length() == 0L) return
        val current = _uiState.value.pendingImages
        if (current.size >= ImageAttachmentHelper.MAX_IMAGES_PER_MESSAGE) {
            _uiState.value = _uiState.value.copy(
                statusBanner = "单条消息最多附加 ${ImageAttachmentHelper.MAX_IMAGES_PER_MESSAGE} 张图片。"
            )
            return
        }
        _uiState.value = _uiState.value.copy(
            pendingImages = (current + file.absolutePath).distinct()
                .take(ImageAttachmentHelper.MAX_IMAGES_PER_MESSAGE),
            statusBanner = null
        )
    }

    fun removePendingImage(path: String) {
        _uiState.value = _uiState.value.copy(
            pendingImages = _uiState.value.pendingImages.filterNot { it == path }
        )
    }

    fun compactCurrentSession(manual: Boolean = true) {
        if (_uiState.value.isRunning || _uiState.value.isCompacting) return
        val sessionId = _uiState.value.currentSessionId
        if (sessionId.isNullOrBlank()) {
            if (manual) {
                _uiState.value = _uiState.value.copy(statusBanner = "当前没有可压缩的对话。")
            }
            return
        }
        _uiState.value = _uiState.value.copy(isCompacting = true, statusBanner = "正在总结压缩历史上下文…")
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val profile = container.modelRouter.getActiveProfile()
                if (profile == null) {
                    withContext(Dispatchers.Main) {
                        _uiState.value = _uiState.value.copy(
                            isCompacting = false,
                            statusBanner = "请先在「设置」中配置可用模型。"
                        )
                    }
                    return@launch
                }
                val priorEntities = container.database.chatDao().getMessagesSync(sessionId)
                val storedItems = priorEntities.mapNotNull { it.toStoredHistoryItem(emptyList()) }
                val provider = container.modelRouter.createProvider(profile)
                val res = container.contextCompactor.compact(provider, storedItems)
                res.fold(
                    onSuccess = { compacted ->
                        val summaryMsgId = "msg_cmp_${UUID.randomUUID().toString().take(8)}"
                        val savedTokens = (compacted.estimatedTokensBefore - compacted.estimatedTokensAfter).coerceAtLeast(0)
                        val meta = mapOf(
                            "isCompactionSummary" to "true",
                            "compactedMessageIds" to json.encodeToString(compacted.compactedIds),
                            "compactedCount" to compacted.compactedIds.size.toString(),
                            "savedTokens" to savedTokens.toString(),
                            "usagePromptTokens" to compacted.estimatedTokensAfter.toString(),
                            "usageLastPromptTokens" to compacted.estimatedTokensAfter.toString(),
                            "usageCompletionTokens" to "0",
                            "usageCalls" to "1"
                        )
                        container.database.chatDao().insertMessage(
                            ChatMessageEntity(
                                id = summaryMsgId,
                                sessionId = sessionId,
                                role = "assistant",
                                content = compacted.summaryText,
                                uiMetaJson = json.encodeToString(meta),
                                createdAt = System.currentTimeMillis()
                            )
                        )
                        withContext(Dispatchers.Main) {
                            ensureMessageObserver(sessionId)
                            _uiState.value = _uiState.value.copy(
                                isCompacting = false,
                                statusBanner = "已压缩 ${compacted.compactedIds.size} 条历史消息，节省约 ${formatCompactTokens(savedTokens)} Tokens。"
                            )
                        }
                    },
                    onFailure = { err ->
                        withContext(Dispatchers.Main) {
                            _uiState.value = _uiState.value.copy(
                                isCompacting = false,
                                statusBanner = err.message ?: "上下文压缩失败。"
                            )
                        }
                    }
                )
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    _uiState.value = _uiState.value.copy(
                        isCompacting = false,
                        statusBanner = "上下文压缩异常：${e.message}"
                    )
                }
            }
        }
    }

    fun openMiniBrowser(url: String? = null) {
        container.miniBrowserEngine.showOverlay(url)
    }

    fun hideMiniBrowser() {
        container.miniBrowserEngine.hideOverlay()
    }

    fun toggleSpeakMessage(messageId: String, text: String) {
        container.ttsSpeaker.toggle(messageId, text)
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
        container.safetyGuard.clearSessionPolicies(sessionId)
        viewModelScope.launch(Dispatchers.IO) {
            container.database.chatDao().deleteSessionWithMessages(sessionId)
            if (_uiState.value.currentSessionId == sessionId) {
                withContext(Dispatchers.Main) { createNewSession() }
            }
        }
    }

    fun sendMessage(overrideText: String? = null, fromOverlay: Boolean = false) {
        val rawText = (overrideText ?: _uiState.value.inputText).trim()
        val attachedImages = if (overrideText == null) _uiState.value.pendingImages else emptyList()

        if (overrideText == null && attachedImages.isEmpty() && rawText.equals("/compact", ignoreCase = true)) {
            _uiState.value = _uiState.value.copy(inputText = "")
            compactCurrentSession(manual = true)
            return
        }

        if ((rawText.isEmpty() && attachedImages.isEmpty()) || _uiState.value.isRunning || _uiState.value.isCompacting) return
        val text = if (rawText.isEmpty()) "请分析这张图片" else rawText

        // Mark running immediately before any suspend/DB write to prevent init/observer races
        hasHandledInitialSession = true
        val now = System.currentTimeMillis()
        val userMsgId = "msg_${UUID.randomUUID().toString().take(8)}"
        val assistantMsgId = "msg_${UUID.randomUUID().toString().take(8)}"
        val existingSessionId = _uiState.value.currentSessionId
        val uiUser = ChatUiMessage(
            id = userMsgId,
            role = "user",
            content = text,
            imagePaths = attachedImages
        )
        val uiAssistantPlaceholder = ChatUiMessage(
            id = assistantMsgId,
            role = "assistant",
            content = "",
            isStreaming = true
        )
        _uiState.value = _uiState.value.copy(
            inputText = if (overrideText == null) "" else _uiState.value.inputText,
            pendingImages = if (overrideText == null) emptyList() else _uiState.value.pendingImages,
            isRunning = true,
            activeToolHint = "思考中…",
            statusBanner = null,
            messages = _uiState.value.messages
                .filterNot { it.id == userMsgId || it.id == assistantMsgId } +
                uiUser + uiAssistantPlaceholder
        )

        runJob = viewModelScope.launch {
            var sessionId: String? = existingSessionId
            val textBuf = StringBuilder()
            val reasoningBuf = StringBuilder()
            val toolSteps = mutableListOf<ToolStepRecord>()
            val traceBuilder = ThinkingTraceBuilder()
            val runStartedAtMs = System.currentTimeMillis()
            val uiMeta = linkedMapOf<String, String>()
            var wasCancelled = false
            var startedService = false
            var keepOverlayAfterFinish = fromOverlay
            var useOverlay = fromOverlay && container.floatingOverlayManager.canDrawOverlays()
            var overlayFinishStatus: String? = null

            try {
                val profile = container.modelRouter.getActiveProfile()
                if (profile == null) {
                    val errText = "⚠️ 请先在「设置」中添加至少一个模型配置。"
                    updateStreamingMessage(assistantMsgId, errText, "", emptyList(), emptyList(), emptyMap(), false)
                    _uiState.value = _uiState.value.copy(
                        isRunning = false,
                        activeToolHint = null,
                        statusBanner = "请先在「设置」中添加至少一个模型配置。"
                    )
                    return@launch
                }

                val activeSessionId = existingSessionId ?: createSessionInDb(text)
                sessionId = activeSessionId
                _uiState.value = _uiState.value.copy(currentSessionId = activeSessionId)

                var priorEntities = withContext(Dispatchers.IO) {
                    container.database.chatDao().getMessagesSync(activeSessionId)
                }

                val userMetaJson = if (attachedImages.isNotEmpty()) {
                    json.encodeToString(mapOf("imagePaths" to json.encodeToString(attachedImages)))
                } else null

                withContext(Dispatchers.IO) {
                    container.database.chatDao().insertMessage(
                        ChatMessageEntity(
                            id = userMsgId,
                            sessionId = activeSessionId,
                            role = "user",
                            content = text,
                            uiMetaJson = userMetaJson,
                            createdAt = now
                        )
                    )
                    container.database.chatDao().getSession(activeSessionId)?.let { s ->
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
                customPrompt = settingsSnap.customSystemPrompt,
                enabledSkills = container.pluginManager.enabledSkills(),
                userQueryHint = text,
                executionMode = ExecutionMode.fromKey(settingsSnap.executionMode),
                sandboxPath = container.pathValidator.sandboxRootCanonical,
                shizukuActive = container.shizukuManager.isActiveAndReady()
            )
            val (effectiveProfile, routingNotice) = withContext(Dispatchers.IO) {
                container.modelRouter.resolveProfileForPrompt(text, profile)
            }
            val effectiveCaps = container.modelRouter.resolveCapabilities(effectiveProfile)
            val effectiveEffort = ModelCapabilityCatalog.resolveEffectiveReasoningEffort(
                requested = settingsSnap.reasoningEffort,
                supportedEfforts = effectiveCaps.supportedReasoningEfforts
            ) ?: AppSettingsPrefs.REASONING_NONE
            val displayModelName = effectiveProfile.displayModelName()
            if (displayModelName.isNotBlank()) {
                uiMeta["modelName"] = displayModelName
            }
            uiMeta["reasoningEffort"] = effectiveEffort
            val provider = container.modelRouter.createProvider(effectiveProfile)

            // User-configured auto-compaction before running the new turn
            var effectiveHistory = withContext(Dispatchers.IO) {
                val baseItems = priorEntities.mapNotNull { it.toStoredHistoryItem(emptyList()) }
                val baseEffective = container.contextCompactor.buildEffectiveHistory(baseItems)
                val threshold = settingsSnap.autoCompactThresholdPct
                if (threshold > 0 && baseItems.size >= 3) {
                    val modelMax = container.modelRouter.resolveCapabilities(effectiveProfile).maxContextTokens
                    val effectiveLimit = if (settingsSnap.contextLimitTokens > 0) {
                        settingsSnap.contextLimitTokens.coerceIn(AppSettingsPrefs.MIN_CONTEXT_LIMIT_TOKENS, modelMax)
                    } else {
                        modelMax
                    }
                    val lastPromptFromMeta = priorEntities.lastOrNull { e ->
                        e.role == "assistant" && !e.uiMetaJson.isNullOrBlank()
                    }?.let { e ->
                        val m = parseUiMeta(e.uiMetaJson)
                        m["usageLastPromptTokens"]?.toIntOrNull()?.takeIf { it > 0 }
                            ?: m["usagePromptTokens"]?.toIntOrNull()?.takeIf { it > 0 }
                    } ?: 0
                    val estHistoryTokens = baseEffective.sumOf { container.contextTrimmer.estimateMessageTokens(it) }
                    val usedEstimate = maxOf(lastPromptFromMeta, estHistoryTokens)
                    val pct = if (effectiveLimit > 0) (usedEstimate * 100) / effectiveLimit else 0
                    if (pct >= threshold && container.contextCompactor.planCompaction(baseItems) != null) {
                        withContext(Dispatchers.Main) {
                            _uiState.value = _uiState.value.copy(
                                activeToolHint = "上下文已达 ${pct}%（阈值 ${threshold}%），正在自动压缩前文…"
                            )
                        }
                        val compactedRes = container.contextCompactor.compact(provider, baseItems)
                        compactedRes.getOrNull()?.let { compacted ->
                            val savedTokens = (compacted.estimatedTokensBefore - compacted.estimatedTokensAfter).coerceAtLeast(0)
                            val cmpMeta = mapOf(
                                "isCompactionSummary" to "true",
                                "compactedMessageIds" to json.encodeToString(compacted.compactedIds),
                                "compactedCount" to compacted.compactedIds.size.toString(),
                                "savedTokens" to savedTokens.toString(),
                                "usagePromptTokens" to compacted.estimatedTokensAfter.toString(),
                                "usageLastPromptTokens" to compacted.estimatedTokensAfter.toString(),
                                "usageCalls" to "1"
                            )
                            container.database.chatDao().insertMessage(
                                ChatMessageEntity(
                                    id = "msg_cmp_${UUID.randomUUID().toString().take(8)}",
                                    sessionId = activeSessionId,
                                    role = "assistant",
                                    content = compacted.summaryText,
                                    uiMetaJson = json.encodeToString(cmpMeta),
                                    createdAt = now - 1L
                                )
                            )
                            priorEntities = container.database.chatDao().getMessagesSync(activeSessionId)
                                .filterNot { it.id == userMsgId }
                            val refreshedItems = priorEntities.mapNotNull { it.toStoredHistoryItem(emptyList()) }
                            return@withContext container.contextCompactor.buildEffectiveHistory(refreshedItems)
                        }
                    }
                }
                baseEffective
            }

            // Direct Vision encoding or graceful offline OCR fallback for text-only models
            val canSendVision = effectiveProfile.type == ProviderType.OPENAI_COMPATIBLE && (
                effectiveProfile.capabilities.supportsVision ||
                    OpenAiCompatibleProvider.isLikelyVisionModel(effectiveProfile.modelId)
                )
            var effectiveUserInput = text
            var userImagesB64: List<String>? = null
            var bannerMessage = routingNotice

            if (canSendVision) {
                val encodedPair = withContext(Dispatchers.IO) {
                    val currentB64 = attachedImages.mapNotNull { path ->
                        ImageAttachmentHelper.encodeFileToBase64Jpeg(File(path))
                    }
                    // Include images from up to the latest 2 historical image turns
                    val recentImageIds = priorEntities
                        .filter { it.role == "user" && parseImagePaths(parseUiMeta(it.uiMetaJson)).isNotEmpty() }
                        .takeLast(2)
                        .map { it.id }
                        .toSet()
                    val histWithImages = if (recentImageIds.isNotEmpty()) {
                        val enriched = priorEntities.mapNotNull { entity ->
                            val b64s = if (entity.id in recentImageIds) {
                                parseImagePaths(parseUiMeta(entity.uiMetaJson))
                                    .mapNotNull { ImageAttachmentHelper.encodeFileToBase64Jpeg(File(it)) }
                            } else emptyList()
                            entity.toStoredHistoryItem(b64s)
                        }
                        container.contextCompactor.buildEffectiveHistory(enriched)
                    } else {
                        effectiveHistory
                    }
                    currentB64 to histWithImages
                }
                userImagesB64 = encodedPair.first.takeIf { it.isNotEmpty() }
                effectiveHistory = encodedPair.second
            } else if (attachedImages.isNotEmpty()) {
                val ocrFallback = withContext(Dispatchers.IO) {
                    attachedImages.mapIndexed { idx, path ->
                        val res = container.offlineOcrEngine.recognizeFile(File(path))
                        val snippet = res.getOrNull().orEmpty().trim().take(1_500)
                        "图片${idx + 1} (${path}): ${snippet.ifBlank { "未识别到文字" }}"
                    }.joinToString("\n")
                }
                effectiveUserInput = "$text\n\n[附带图片（当前模型未开启视觉，以下为端侧离线 OCR 识别结果）]\n$ocrFallback"
                bannerMessage = "当前模型未启用视觉，已改用离线 OCR 提取文字（如模型支持看图，请在设置开启「支持视觉」）。"
            }

            if (bannerMessage != null) {
                _uiState.value = _uiState.value.copy(statusBanner = bannerMessage)
            }

            container.activeRunCanceller = { stopRunning() }
            AgentForegroundService.start(container.appContext, "思考中…")
            startedService = true
            keepOverlayAfterFinish = fromOverlay || settingsSnap.persistentFloatingIcon
            useOverlay = (fromOverlay || settingsSnap.persistentFloatingIcon || phoneUseActive) &&
                container.floatingOverlayManager.canDrawOverlays()
            if (useOverlay) {
                container.floatingOverlayManager.onAgentRunStarted("思考中…")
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

            container.activeSessionId = activeSessionId
            container.agentRuntime.run(
                    provider = provider,
                    systemPrompt = systemPrompt,
                    historyMessages = effectiveHistory,
                    userInput = effectiveUserInput,
                    userImageBase64List = userImagesB64,
                    onToolProgress = { hint ->
                        if (hint.isNotBlank()) {
                            _uiState.value = _uiState.value.copy(activeToolHint = hint)
                            AgentForegroundService.update(container.appContext, hint)
                            if (useOverlay) {
                                container.floatingOverlayManager.updateStatus(hint)
                            }
                        }
                    },
                    sessionId = activeSessionId
                ).collect { event ->
                    when (event) {
                        is AgentEvent.AssistantReasoningDelta -> {
                            reasoningBuf.append(event.text)
                            traceBuilder.appendReasoning(event.text)
                            updateStreamingMessage(
                                assistantMsgId,
                                textBuf.toString(),
                                reasoningBuf.toString(),
                                toolSteps,
                                traceBuilder.snapshot(),
                                uiMeta,
                                true
                            )
                        }
                        is AgentEvent.AssistantTextDelta -> {
                            textBuf.append(event.text)
                            traceBuilder.finishActiveThought()
                            _uiState.value = _uiState.value.copy(activeToolHint = null)
                            if (useOverlay) {
                                container.floatingOverlayManager.updateOutput(textBuf.toString())
                            }
                            updateStreamingMessage(
                                assistantMsgId,
                                textBuf.toString(),
                                reasoningBuf.toString(),
                                toolSteps,
                                traceBuilder.snapshot(),
                                uiMeta,
                                true
                            )
                        }
                        is AgentEvent.StepNarrationFolded -> {
                            val hadProse = textBuf.isNotEmpty()
                            textBuf.clear()
                            traceBuilder.appendNarration(event.narration)
                            if (useOverlay && hadProse) {
                                container.floatingOverlayManager.updateOutput("", immediate = true)
                            }
                            updateStreamingMessage(
                                assistantMsgId,
                                "",
                                reasoningBuf.toString(),
                                toolSteps,
                                traceBuilder.snapshot(),
                                uiMeta,
                                true
                            )
                        }
                        is AgentEvent.ToolStarted -> {
                            traceBuilder.onToolStarted(event.callId, event.toolName, event.argumentsJson)
                            val hint = friendlyToolHint(event.toolName)
                            _uiState.value = _uiState.value.copy(activeToolHint = hint)
                            AgentForegroundService.update(container.appContext, hint)
                            if (useOverlay) {
                                container.floatingOverlayManager.updateStatus(hint)
                            }
                            updateStreamingMessage(
                                assistantMsgId,
                                textBuf.toString(),
                                reasoningBuf.toString(),
                                toolSteps,
                                traceBuilder.snapshot(),
                                uiMeta,
                                true
                            )
                        }
                        is AgentEvent.ToolFinished -> {
                            toolSteps += event.record
                            traceBuilder.onToolFinished(event.record)
                            uiMeta.putAll(event.uiMetadata)
                            _uiState.value = _uiState.value.copy(activeToolHint = "整理结果中…")
                            if (useOverlay) {
                                container.floatingOverlayManager.updateStatus("整理结果中…")
                            }
                            updateStreamingMessage(
                                assistantMsgId,
                                textBuf.toString(),
                                reasoningBuf.toString(),
                                toolSteps,
                                traceBuilder.snapshot(),
                                uiMeta,
                                true
                            )
                        }
                        is AgentEvent.RunCompleted -> {
                            val finalText = event.finalText.ifBlank { textBuf.toString() }
                            if (useOverlay) {
                                container.floatingOverlayManager.updateOutput(finalText, immediate = true)
                                overlayFinishStatus = "已完成"
                            }
                            val delta = event.conversationDelta
                            val lastDelta = delta.lastOrNull()
                            val lastIsFinalAssistant = lastDelta != null &&
                                lastDelta.role == "assistant" &&
                                lastDelta.toolCalls.isNullOrEmpty()
                            val persistedContent = if (lastIsFinalAssistant) lastDelta!!.content else finalText
                            traceBuilder.finishActiveThought()
                            val finalTrace = traceBuilder.snapshot()
                            val workDurationMs = (System.currentTimeMillis() - runStartedAtMs).coerceAtLeast(0L)
                            val baseMeta = (if (finalText != persistedContent && finalText.isNotBlank()) {
                                event.uiMetadata + ("displayContent" to finalText)
                            } else {
                                event.uiMetadata
                            }) + ("workDurationMs" to workDurationMs.toString())
                            val persistedMeta = if (finalTrace.isNotEmpty()) {
                                baseMeta + ("thinkingTraceJson" to encodeThinkingTrace(finalTrace))
                            } else {
                                baseMeta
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
                                            sessionId = activeSessionId,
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
                                        sessionId = activeSessionId,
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
                                finalTrace,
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
                            if (useOverlay) {
                                container.floatingOverlayManager.updateOutput(errContent, immediate = true)
                                overlayFinishStatus = "运行异常"
                            }
                            val finalTrace = traceBuilder.finalizeInterrupted("执行中断")
                            val workDurationMs = (System.currentTimeMillis() - runStartedAtMs).coerceAtLeast(0L)
                            val errorMeta = uiMeta.toMutableMap().apply {
                                put("isError", "true")
                                put("workDurationMs", workDurationMs.toString())
                                if (finalTrace.isNotEmpty()) {
                                    put("thinkingTraceJson", encodeThinkingTrace(finalTrace))
                                }
                            }
                            withContext(Dispatchers.IO) {
                                container.database.chatDao().insertMessage(
                                    ChatMessageEntity(
                                        id = assistantMsgId,
                                        sessionId = activeSessionId,
                                        role = "assistant",
                                        content = errContent,
                                        reasoningContent = reasoningBuf.toString().takeIf { it.isNotBlank() },
                                        toolStepsJson = if (toolSteps.isNotEmpty()) json.encodeToString(toolSteps) else null,
                                        uiMetaJson = json.encodeToString(errorMeta),
                                        createdAt = System.currentTimeMillis()
                                    )
                                )
                            }
                            updateStreamingMessage(
                                assistantMsgId,
                                errContent,
                                reasoningBuf.toString(),
                                toolSteps,
                                finalTrace,
                                errorMeta,
                                false
                            )
                        }
                    }
                }
            } catch (e: CancellationException) {
                wasCancelled = true
                val sid = sessionId
                val finalTrace = traceBuilder.finalizeInterrupted("已手动停止")
                val workDurationMs = (System.currentTimeMillis() - runStartedAtMs).coerceAtLeast(0L)
                if (sid != null && (textBuf.isNotEmpty() || reasoningBuf.isNotEmpty() || toolSteps.isNotEmpty())) {
                    val cancelMeta = uiMeta.toMutableMap().apply {
                        put("workDurationMs", workDurationMs.toString())
                        if (finalTrace.isNotEmpty()) {
                            put("thinkingTraceJson", encodeThinkingTrace(finalTrace))
                        }
                    }
                    runCatching {
                        withContext(NonCancellable + Dispatchers.IO) {
                            container.database.chatDao().insertMessage(
                                ChatMessageEntity(
                                    id = assistantMsgId,
                                    sessionId = sid,
                                    role = "assistant",
                                    content = textBuf.toString().ifBlank { "（已手动停止）" },
                                    reasoningContent = reasoningBuf.toString().takeIf { it.isNotBlank() },
                                    toolStepsJson = if (toolSteps.isNotEmpty()) json.encodeToString(toolSteps) else null,
                                    uiMetaJson = if (cancelMeta.isNotEmpty()) json.encodeToString(cancelMeta) else null,
                                    createdAt = System.currentTimeMillis()
                                )
                            )
                        }
                    }
                }
                throw e
            } catch (e: Exception) {
                val message = e.message ?: e::class.simpleName ?: "未知异常"
                val errContent = if (textBuf.isEmpty()) {
                    "⚠️ 运行异常：$message"
                } else {
                    "${textBuf}\n\n⚠️ 运行异常：$message"
                }
                val finalTrace = traceBuilder.finalizeInterrupted("执行中断")
                val workDurationMs = (System.currentTimeMillis() - runStartedAtMs).coerceAtLeast(0L)
                val errorMeta = uiMeta.toMutableMap().apply {
                    put("isError", "true")
                    put("workDurationMs", workDurationMs.toString())
                    if (finalTrace.isNotEmpty()) {
                        put("thinkingTraceJson", encodeThinkingTrace(finalTrace))
                    }
                }
                val sid = sessionId
                if (sid != null) {
                    runCatching {
                        withContext(Dispatchers.IO) {
                            container.database.chatDao().insertMessage(
                                ChatMessageEntity(
                                    id = assistantMsgId,
                                    sessionId = sid,
                                    role = "assistant",
                                    content = errContent,
                                    reasoningContent = reasoningBuf.toString().takeIf { it.isNotBlank() },
                                    toolStepsJson = if (toolSteps.isNotEmpty()) json.encodeToString(toolSteps) else null,
                                    uiMetaJson = json.encodeToString(errorMeta),
                                    createdAt = System.currentTimeMillis()
                                )
                            )
                        }
                    }
                }
                updateStreamingMessage(
                    assistantMsgId,
                    errContent,
                    reasoningBuf.toString(),
                    toolSteps,
                    finalTrace,
                    errorMeta,
                    false
                )
            } finally {
                container.safetyGuard.clearPending()
                overlayApprovalJob?.cancel()
                overlayApprovalJob = null
                if (keepOverlayAfterFinish) {
                    val finalStatus = overlayFinishStatus ?: if (wasCancelled) "已停止" else "已完成"
                    val shouldCelebrate = !wasCancelled && finalStatus != "运行异常" && finalStatus != "已停止"
                    container.floatingOverlayManager.onAgentRunFinished(
                        summaryStatus = finalStatus,
                        celebrate = shouldCelebrate
                    )
                } else {
                    container.floatingOverlayManager.hide()
                }
                container.activeRunCanceller = null
                if (container.activeSessionId == sessionId) {
                    container.activeSessionId = null
                }
                if (startedService) {
                    AgentForegroundService.finish(container.appContext)
                }
                val sid = sessionId
                if (_uiState.value.currentSessionId == sid) {
                    _uiState.value = _uiState.value.copy(
                        isRunning = false,
                        activeToolHint = null,
                        messages = _uiState.value.messages.map { msg ->
                            if (msg.isStreaming) {
                                msg.copy(
                                    content = msg.content.ifBlank { "（运行已中断，可点击重试）" },
                                    thinkingTrace = finalizeInterruptedTrace(
                                        msg.thinkingTrace,
                                        if (wasCancelled) "已手动停止" else "执行中断"
                                    ),
                                    uiMeta = msg.uiMeta + uiMeta,
                                    isStreaming = false
                                )
                            } else {
                                msg
                            }
                        }
                    )
                    // Force re-subscribe only when still viewing this session and not preserving
                    // an empty manual-stop placeholder.
                    val hasPartialOrFinished = !wasCancelled ||
                        textBuf.isNotEmpty() || reasoningBuf.isNotEmpty() || toolSteps.isNotEmpty()
                    if (sid != null && hasPartialOrFinished) {
                        resyncMessageObserver(sid)
                    }
                } else if (_uiState.value.isRunning && runJob?.isActive != true) {
                    _uiState.value = _uiState.value.copy(
                        isRunning = false,
                        activeToolHint = null
                    )
                }
            }
        }
    }

    fun stopRunning() {
        runJob?.cancel()
        runJob = null
        overlayApprovalJob?.cancel()
        overlayApprovalJob = null
        container.safetyGuard.clearPending()
        if (settings.value.persistentFloatingIcon) {
            container.floatingOverlayManager.onAgentRunFinished("已停止", celebrate = false)
        } else {
            container.floatingOverlayManager.hide()
        }
        container.activeRunCanceller = null
        AgentForegroundService.finish(container.appContext)
        if (_uiState.value.isRunning) {
            val updated = _uiState.value.messages.map { msg ->
                if (msg.isStreaming) {
                    val text = msg.content.ifBlank { "（已手动停止）" }
                    msg.copy(
                        content = text,
                        thinkingTrace = finalizeInterruptedTrace(msg.thinkingTrace, "已手动停止"),
                        isStreaming = false
                    )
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
        resyncMessageObserver(sessionId)
    }

    private fun resyncMessageObserver(sessionId: String) {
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

    private fun friendlyToolHint(toolName: String): String = when (toolName) {
        "web_browser" -> "正在用浏览器查资料…"
        "search_images" -> "正在联网搜索图片…"
        "run_ffmpeg" -> "正在处理音视频…"
        "run_python" -> "正在运行内置 Python 脚本…"
        "generate_image" -> "正在生成图片…"
        "android_intent" -> "正在调用系统与应用接口…"
        "content_provider" -> "正在查询系统数据…"
        "device_control" -> "正在调节手机系统…"
        "local_shell" -> "正在运行终端命令…"
        "list_directory", "search_files", "read_file_content" -> "正在翻看本地文件…"
        "file_organize", "edit_text_file", "export_document" -> "正在整理编辑文档…"
        "phone_get_screen" -> "正在观察当前屏幕…"
        "phone_action" -> "正在操作当前界面…"
        "ocr_image" -> "正在识别图片文字…"
        "read_notifications" -> "正在查看通知摘要…"
        "scheduled_task" -> "正在设置定时任务…"
        "transcribe_audio" -> "正在转写音频内容…"
        "calculate_data" -> "正在精确计算数据…"
        "save_memory" -> "正在整理长期记忆…"
        "manage_plan" -> "正在更新任务清单…"
        "app_control" -> "正在调整应用配置…"
        else -> "正在执行 $toolName…"
    }

    private fun updateStreamingMessage(
        messageId: String,
        content: String,
        reasoning: String,
        toolSteps: List<ToolStepRecord>,
        thinkingTrace: List<ThinkingTraceItem>,
        uiMeta: Map<String, String>,
        isStreaming: Boolean
    ) {
        val updated = _uiState.value.messages.map { msg ->
            if (msg.id == messageId) {
                msg.copy(
                    content = content,
                    reasoning = reasoning,
                    toolSteps = toolSteps.toList(),
                    thinkingTrace = thinkingTrace.toList(),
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

    private fun parseUiMeta(raw: String?): Map<String, String> {
        if (raw.isNullOrBlank()) return emptyMap()
        return runCatching {
            json.decodeFromString<Map<String, String>>(raw)
        }.getOrNull() ?: runCatching {
            val obj = json.parseToJsonElement(raw) as? JsonObject
            obj?.mapValues { (_, v) -> v.jsonPrimitive.content }
        }.getOrNull().orEmpty()
    }

    private fun parseImagePaths(meta: Map<String, String>): List<String> {
        val raw = meta["imagePaths"] ?: return emptyList()
        return runCatching {
            (json.parseToJsonElement(raw) as? JsonArray)
                ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.takeIf { p -> p.isNotBlank() } }
                .orEmpty()
        }.getOrDefault(emptyList())
    }

    private fun parseCompactedIds(meta: Map<String, String>): Set<String> {
        val raw = meta["compactedMessageIds"] ?: return emptySet()
        return runCatching {
            (json.parseToJsonElement(raw) as? JsonArray)
                ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                ?.toSet()
                .orEmpty()
        }.getOrDefault(emptySet())
    }

    private fun ChatMessageEntity.toUiMessage(): ChatUiMessage {
        val steps = toolStepsJson?.let {
            runCatching { json.decodeFromString<List<ToolStepRecord>>(it) }.getOrNull()
        }.orEmpty()
        val meta = parseUiMeta(uiMetaJson)
        val reasoningStr = reasoningContent.orEmpty()
        val trace = meta["thinkingTraceJson"]
            ?.let { decodeThinkingTrace(it) }
            ?.takeIf { it.isNotEmpty() }
            ?: buildFallbackThinkingTrace(reasoningStr, steps)
        return ChatUiMessage(
            id = id,
            role = role,
            content = meta["displayContent"] ?: content,
            reasoning = reasoningStr,
            toolSteps = steps,
            thinkingTrace = trace,
            uiMeta = meta,
            imagePaths = parseImagePaths(meta),
            isStreaming = false
        )
    }

    private fun ChatMessageEntity.toStoredHistoryItem(imageBase64List: List<String>): StoredHistoryItem? {
        val meta = parseUiMeta(uiMetaJson)
        // Error notices are UI-only; replaying them as assistant turns pollutes later prompts.
        val trimmedContent = content.trimStart()
        val isLegacyError = role == "assistant" && toolCallsJson.isNullOrBlank() && (
            trimmedContent.startsWith("⚠️ 运行异常：") ||
                trimmedContent.startsWith("⚠️ 请先在") ||
                trimmedContent.startsWith("⚠️ 网络") ||
                trimmedContent.startsWith("⚠️ HTTP ") ||
                trimmedContent.startsWith("⚠️ 模型")
            )
        if (meta["isError"] == "true" || isLegacyError) {
            return null
        }
        val parsedCalls = toolCallsJson?.let {
            runCatching { json.decodeFromString<List<ToolCallRequest>>(it) }.getOrNull()
        }
        val isSummary = meta["isCompactionSummary"] == "true"
        val compactedIds = if (isSummary) parseCompactedIds(meta) else emptySet()
        return StoredHistoryItem(
            id = id,
            message = AgentMessage(
                role = role,
                content = content,
                toolCalls = parsedCalls,
                toolCallId = toolCallId,
                toolName = toolName,
                imageBase64List = imageBase64List.takeIf { it.isNotEmpty() }
            ),
            isCompactionSummary = isSummary,
            compactedMessageIds = compactedIds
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

    override fun onCleared() {
        if (container.onOverlayPromptSubmit === overlaySubmitHandler) {
            container.onOverlayPromptSubmit = null
        }
        if (container.onOverlaySelectSession === overlaySelectSessionHandler) {
            container.onOverlaySelectSession = null
        }
        if (container.onOverlayNewSession === overlayNewSessionHandler) {
            container.onOverlayNewSession = null
        }
        super.onCleared()
    }

    class Factory(private val container: AppContainer) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return ChatViewModel(container) as T
        }
    }
}
