package com.pocketagent.core.agent

import com.pocketagent.core.llm.AgentMessage
import com.pocketagent.core.llm.LlmProvider
import com.pocketagent.core.llm.LlmStreamEvent
import com.pocketagent.core.llm.ProviderType
import com.pocketagent.core.llm.ToolCallRequest
import com.pocketagent.core.llm.ToolStepRecord
import com.pocketagent.tools.AgentTool
import com.pocketagent.tools.ToolRegistry
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import java.security.MessageDigest

data class AgentRunConfig(
    val maxSteps: Int = 10,
    val maxToolOutputChars: Int = 6_000,
    val repeatCallThreshold: Int = 5,
    val consecutiveErrorThreshold: Int = 5,
    val toolTimeoutMs: Long = 30_000L,
    val maxTransientRetries: Int = 2,
    val retryBaseDelayMs: Long = 1_000L
)

internal class ToolCircuitBreaker(
    private val repeatThreshold: Int,
    private val errorThreshold: Int
) {
    private var lastSignature: String? = null
    private var repeatCount: Int = 0
    private var consecutiveErrorCount: Int = 0

    fun checkBeforeCall(toolName: String, canonicalArgs: String): String? {
        val signature = "$toolName::${sha256Hex(canonicalArgs)}"
        if (signature == lastSignature) {
            repeatCount++
        } else {
            lastSignature = signature
            repeatCount = 1
        }
        if (repeatThreshold > 0 && repeatCount >= repeatThreshold) {
            return "检测到连续 $repeatCount 次相同工具与参数调用（$toolName），已自动熔断防止死循环。"
        }
        return null
    }

    fun recordOutcome(toolName: String, success: Boolean): String? {
        if (success) {
            consecutiveErrorCount = 0
            return null
        }
        consecutiveErrorCount++
        if (errorThreshold > 0 && consecutiveErrorCount >= errorThreshold) {
            return "检测到连续 $consecutiveErrorCount 次工具调用报错（最近：$toolName），已自动熔断防止异常循环。"
        }
        return null
    }

    companion object {
        fun sha256Hex(input: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
            val hex = StringBuilder(digest.size * 2)
            for (b in digest) {
                hex.append(String.format("%02x", b.toInt() and 0xFF))
            }
            return hex.toString()
        }
    }
}

sealed interface AgentEvent {
    data class AssistantReasoningDelta(val text: String) : AgentEvent
    data class AssistantTextDelta(val text: String) : AgentEvent
    data class StepNarrationFolded(val narration: String) : AgentEvent
    data class ToolStarted(val callId: String, val toolName: String, val argumentsJson: String) : AgentEvent
    data class ToolFinished(
        val record: ToolStepRecord,
        val uiMetadata: Map<String, String>
    ) : AgentEvent
    data class RunCompleted(
        val finalText: String,
        val reasoningText: String,
        val toolSteps: List<ToolStepRecord>,
        val uiMetadata: Map<String, String>,
        val conversationDelta: List<AgentMessage>
    ) : AgentEvent
    data class RunError(val code: String, val message: String) : AgentEvent
}

class AgentRuntime(
    private val toolRegistry: ToolRegistry,
    private val safetyGuard: SafetyGuard,
    private val contextTrimmer: ContextTrimmer = ContextTrimmer(),
    private val config: AgentRunConfig = AgentRunConfig(),
    private val privacyCheck: suspend (List<String>) -> String? = { null },
    private val autoApproveSafeWriteProvider: suspend () -> Boolean = { false },
    private val toolFilter: suspend (AgentTool) -> Boolean = { true },
    private val maxStepsProvider: (suspend () -> Int)? = null,
    private val reasoningEffortProvider: (suspend () -> String?)? = null,
    private val contextLimitProvider: (suspend () -> Int)? = null,
    private val dynamicToolsProvider: (suspend () -> List<AgentTool>)? = null,
    private val executionModeProvider: (suspend () -> ExecutionMode)? = null,
    private val privacyDirectoriesProvider: (suspend () -> Set<String>)? = null,
    private val sandboxChecker: ((AgentTool, JsonObject) -> Boolean)? = null,
    private val onTurnGrantChanged: ((TurnPrivacyGrant) -> Unit)? = null
) {
    private val json = Json { ignoreUnknownKeys = true }

    fun run(
        provider: LlmProvider,
        systemPrompt: String,
        historyMessages: List<AgentMessage>,
        userInput: String,
        userImageBase64List: List<String>? = null
    ): Flow<AgentEvent> = flow {
        val workingMessages = mutableListOf<AgentMessage>()
        if (systemPrompt.isNotBlank()) {
            workingMessages += AgentMessage(role = "system", content = systemPrompt)
        }
        workingMessages += historyMessages
        val userMsg = AgentMessage(
            role = "user",
            content = userInput,
            imageBase64List = userImageBase64List?.takeIf { it.isNotEmpty() }
        )
        workingMessages += userMsg
        val deltaStartIndex = workingMessages.size

        val toolSteps = mutableListOf<ToolStepRecord>()
        val aggregatedUiMeta = linkedMapOf<String, String>()
        val totalReasoning = StringBuilder()
        val finalAssistantText = StringBuilder()

        val mode = executionModeProvider?.invoke()
        val privDirs = privacyDirectoriesProvider?.invoke().orEmpty()
        val effectiveMode = mode ?: ExecutionMode.AUTO_DECIDE
        val unlockedScopes = PrivacyShield.parseUserPromptGrants(userInput, privDirs)
        var turnGrant = TurnPrivacyGrant(
            mode = effectiveMode,
            unlockedScopes = unlockedScopes,
            taintedByUntrustedSource = false
        )
        onTurnGrantChanged?.invoke(turnGrant)

        try {
            // Merge built-in tools with external plugin tools; built-in names can never be shadowed.
            val mergedToolMap = linkedMapOf<String, AgentTool>()
            val builtInTools = toolRegistry.all()
            val builtInNames = builtInTools.map { it.name }.toSet()
            for (tool in builtInTools) {
                mergedToolMap[tool.name] = tool
            }
            val dynamicTools = dynamicToolsProvider?.invoke().orEmpty()
            for (extTool in dynamicTools) {
                if (extTool.name !in builtInNames && extTool.name !in mergedToolMap) {
                    mergedToolMap[extTool.name] = extTool
                }
            }
            val allowedTools = mergedToolMap.values.filter { tool ->
                val baseAllowed = toolFilter(tool)
                if (!baseAllowed) return@filter false
                if (mode != null) {
                    PrivacyShield.isToolExposedInMode(tool, mode, phoneUseEnabled = true)
                } else {
                    true
                }
            }
        val toolDefs = allowedTools.map {
            com.pocketagent.core.llm.ToolDefinition(
                name = it.name,
                description = it.description,
                parametersSchema = it.parametersSchema
            )
        }
        val effectiveMaxSteps = (maxStepsProvider?.invoke() ?: config.maxSteps).coerceAtLeast(1)
        val effectiveReasoningEffort = reasoningEffortProvider?.invoke()
            ?.trim()
            ?.lowercase()
            ?.takeIf { it.isNotEmpty() && it != "default" }
        val overrideContextLimit = contextLimitProvider?.invoke() ?: 0
        val effectiveContextTokens = if (overrideContextLimit > 0) {
            overrideContextLimit.coerceAtLeast(2_000)
        } else {
            provider.profile.capabilities.maxContextTokens
        }

        val circuitBreaker = ToolCircuitBreaker(
            repeatThreshold = config.repeatCallThreshold,
            errorThreshold = config.consecutiveErrorThreshold
        )
        var apiCallCount = 0
        var lastPromptTokens = 0
        var totalPromptTokens = 0
        var totalCompletionTokens = 0
        var hasCacheUsage = false
        var totalCacheHitTokens = 0
        var totalCacheMissTokens = 0

        for (step in 1..effectiveMaxSteps) {
            val pruned = contextTrimmer.pruneOldToolAttachmentImages(
                messages = workingMessages,
                maxKeptImageMessages = 3
            )
            if (pruned !== workingMessages) {
                workingMessages.clear()
                workingMessages.addAll(pruned)
            }
            val folded = contextTrimmer.foldHistoricalScreenSnapshots(
                messages = workingMessages,
                startIndex = deltaStartIndex,
                maxInterveningTokensToFold = 250
            )
            if (folded !== workingMessages) {
                workingMessages.clear()
                workingMessages.addAll(folded)
            }
            var trimmed = contextTrimmer.trim(
                messages = workingMessages,
                maxContextTokens = effectiveContextTokens,
                immutablePrefixCount = workingMessages.size
            )
            val stepText = StringBuilder()
            val stepReasoning = StringBuilder()
            val pendingCalls = mutableListOf<ToolCallRequest>()
            var streamError: LlmStreamEvent.Error? = null

            var attempt = 0
            var strippedToolImages = false
            while (true) {
                streamError = null
                provider.streamChat(trimmed, toolDefs, effectiveReasoningEffort).collect { event ->
                    when (event) {
                        is LlmStreamEvent.ReasoningDelta -> {
                            stepReasoning.append(event.text)
                            totalReasoning.append(event.text)
                            emit(AgentEvent.AssistantReasoningDelta(event.text))
                        }
                        is LlmStreamEvent.TextDelta -> {
                            stepText.append(event.text)
                            emit(AgentEvent.AssistantTextDelta(event.text))
                        }
                        is LlmStreamEvent.ToolCallCompleted -> {
                            pendingCalls.addAll(event.calls)
                        }
                        is LlmStreamEvent.Usage -> {
                            if (event.promptTokens > 0 || event.completionTokens > 0) {
                                apiCallCount++
                                if (event.promptTokens > 0) {
                                    lastPromptTokens = event.promptTokens
                                }
                                totalPromptTokens += event.promptTokens
                                totalCompletionTokens += event.completionTokens
                                if (event.cacheHitTokens >= 0) {
                                    hasCacheUsage = true
                                    totalCacheHitTokens += event.cacheHitTokens
                                    totalCacheMissTokens += if (event.cacheMissTokens >= 0) {
                                        event.cacheMissTokens
                                    } else {
                                        (event.promptTokens - event.cacheHitTokens).coerceAtLeast(0)
                                    }
                                }
                            }
                        }
                        is LlmStreamEvent.Error -> {
                            streamError = event
                        }
                        LlmStreamEvent.Done -> Unit
                    }
                }

                val err = streamError
                val canStripToolImages = err != null &&
                    !strippedToolImages &&
                    (err.code == "HTTP_400" || err.code == "HTTP_422") &&
                    stepText.isEmpty() &&
                    stepReasoning.isEmpty() &&
                    pendingCalls.isEmpty() &&
                    workingMessages.any { it.isToolAttachment && !it.imageBase64List.isNullOrEmpty() }
                if (canStripToolImages) {
                    strippedToolImages = true
                    for (i in workingMessages.indices) {
                        val m = workingMessages[i]
                        if (m.isToolAttachment && !m.imageBase64List.isNullOrEmpty()) {
                            workingMessages[i] = m.copy(
                                content = "[当前模型或中转暂不支持直接接收工具图片，已自动降级为纯文本模式；如需视觉转述可传入 visionQuery]",
                                imageBase64List = null
                            )
                        }
                    }
                    trimmed = contextTrimmer.trim(
                        messages = workingMessages,
                        maxContextTokens = effectiveContextTokens,
                        immutablePrefixCount = workingMessages.size
                    )
                    continue
                }
                val canRetry = err != null &&
                    err.retryable &&
                    attempt < config.maxTransientRetries &&
                    stepText.isEmpty() &&
                    stepReasoning.isEmpty() &&
                    pendingCalls.isEmpty()
                if (canRetry) {
                    attempt++
                    val waitMs = config.retryBaseDelayMs * attempt
                    if (waitMs > 0L) delay(waitMs)
                    continue
                }
                break
            }

            if (streamError != null) {
                emit(AgentEvent.RunError(streamError!!.code, streamError!!.message))
                return@flow
            }

            if (pendingCalls.isEmpty()) {
                val content = stepText.toString()
                if (content.isNotEmpty()) {
                    val assistantMsg = AgentMessage(role = "assistant", content = content)
                    workingMessages += assistantMsg
                    finalAssistantText.append(content)
                }
                if (totalPromptTokens > 0 || totalCompletionTokens > 0) {
                    aggregatedUiMeta["usagePromptTokens"] = totalPromptTokens.toString()
                    aggregatedUiMeta["usageCompletionTokens"] = totalCompletionTokens.toString()
                    aggregatedUiMeta["usageCalls"] = apiCallCount.toString()
                    if (lastPromptTokens > 0) {
                        aggregatedUiMeta["usageLastPromptTokens"] = lastPromptTokens.toString()
                    }
                    if (hasCacheUsage) {
                        aggregatedUiMeta["usageCacheHitTokens"] = totalCacheHitTokens.toString()
                        aggregatedUiMeta["usageCacheMissTokens"] = totalCacheMissTokens.toString()
                    }
                }
                emit(
                    AgentEvent.RunCompleted(
                        finalText = finalAssistantText.toString(),
                        reasoningText = totalReasoning.toString(),
                        toolSteps = toolSteps.toList(),
                        uiMetadata = aggregatedUiMeta.toMap(),
                        conversationDelta = workingMessages
                            .subList(deltaStartIndex, workingMessages.size)
                            .filterNot { it.isToolAttachment }
                            .toList()
                    )
                )
                return@flow
            }

            val stepNarration = stepText.toString().trim()
            if (stepNarration.isNotEmpty()) {
                // Fold intermediate narration into the tool timeline instead of mixing it into the final answer
                emit(AgentEvent.StepNarrationFolded(stepNarration))
            }

            val assistantWithTools = AgentMessage(
                role = "assistant",
                content = stepText.toString(),
                toolCalls = pendingCalls.toList()
            )
            workingMessages += assistantWithTools

            val parsedCalls = pendingCalls.map { call ->
                val args = parseArguments(call.argumentsJson)
                Triple(call, args, mergedToolMap[call.name])
            }
            val canRunParallel = parsedCalls.size > 1 && parsedCalls.all { (_, args, tool) ->
                tool != null &&
                    runCatching { tool.evaluateRiskLevel(args) }.getOrNull() == RiskLevel.READ_ONLY &&
                    (mode != ExecutionMode.CHAT_READ_ONLY || PrivacyShield.isToolActionAllowedInChatReadOnly(tool, args))
            }

            if (canRunParallel) {
                for ((call, args, _) in parsedCalls) {
                    val breakMsg = circuitBreaker.checkBeforeCall(call.name, canonicalizeJson(args))
                    if (breakMsg != null) {
                        emit(AgentEvent.RunError(code = "LOOP_BREAKER", message = breakMsg))
                        return@flow
                    }
                }
                for ((call, _, _) in parsedCalls) {
                    emit(AgentEvent.ToolStarted(call.id, call.name, call.argumentsJson))
                }
                val grantSnapshot = turnGrant
                val batchResults = coroutineScope {
                    parsedCalls.map { (call, args, tool) ->
                        async {
                            val startedAt = System.currentTimeMillis()
                            val safeTool = tool!!
                            val paths = safeTool.extractPaths(args)
                            val shieldError = if (mode != null || privDirs.isNotEmpty()) {
                                PrivacyShield.checkPathPrivacy(paths, privDirs, grantSnapshot)
                            } else null
                            val privacyError = shieldError ?: if (!grantSnapshot.isScopeUnblocked(PrivacyScope.PRIVACY_DIRECTORY)) {
                                privacyCheck(paths)
                            } else null
                            val stepResult = if (privacyError != null) {
                                StepExecutionOutcome(false, privacyError)
                            } else {
                                try {
                                    val result = withTimeout(config.toolTimeoutMs) {
                                        withContext(PrivacyGrantContextElement(grantSnapshot)) {
                                            safeTool.execute(args, null)
                                        }
                                    }
                                    val truncated = truncateOutput(result.content, config.maxToolOutputChars)
                                    StepExecutionOutcome(
                                        success = result.success,
                                        output = truncated,
                                        uiMetadata = result.uiMetadata,
                                        attachedImagesBase64 = result.attachedImagesBase64
                                    )
                                } catch (e: TimeoutCancellationException) {
                                    StepExecutionOutcome(false, "工具 ${safeTool.name} 执行超时（>${config.toolTimeoutMs / 1000}s）")
                                } catch (e: Exception) {
                                    StepExecutionOutcome(false, "工具 ${safeTool.name} 执行异常：${e.message ?: e::class.simpleName}")
                                }
                            }
                            Triple(call, System.currentTimeMillis() - startedAt, stepResult)
                        }
                    }.awaitAll()
                }
                val stepAttachedImages = mutableListOf<String>()
                for ((idx, item) in batchResults.withIndex()) {
                    val (call, durationMs, outcome) = item
                    val ok = outcome.success
                    val output = outcome.output
                    val uiMeta = outcome.uiMetadata
                    aggregatedUiMeta.putAll(uiMeta)
                    if (outcome.attachedImagesBase64.isNotEmpty()) {
                        stepAttachedImages.addAll(outcome.attachedImagesBase64)
                    }
                    if (PrivacyShield.isUntrustedSourceTool(call.name) && ok) {
                        turnGrant = turnGrant.copy(taintedByUntrustedSource = true)
                        onTurnGrantChanged?.invoke(turnGrant)
                    }
                    val summary = if (ok) {
                        "已完成 ${call.name} (${durationMs}ms)"
                    } else {
                        "未完成 ${call.name}: ${output.take(80)}"
                    }
                    val record = ToolStepRecord(
                        callId = call.id,
                        toolName = call.name,
                        argumentsJson = call.argumentsJson,
                        summary = summary,
                        outputPreview = output.take(400),
                        success = ok,
                        durationMs = durationMs,
                        narration = if (idx == 0) stepNarration else ""
                    )
                    toolSteps += record
                    emit(AgentEvent.ToolFinished(record, uiMeta))
                    val errorBreakMsg = circuitBreaker.recordOutcome(call.name, ok)
                    if (errorBreakMsg != null) {
                        emit(AgentEvent.RunError(code = "LOOP_BREAKER", message = errorBreakMsg))
                        return@flow
                    }
                    workingMessages += AgentMessage(
                        role = "tool",
                        content = output,
                        toolCallId = call.id,
                        toolName = call.name
                    )
                }
                if (stepAttachedImages.isNotEmpty() && provider.profile.type == ProviderType.OPENAI_COMPATIBLE) {
                    workingMessages += AgentMessage(
                        role = "user",
                        content = "[工具附带画面（仅供当前轮次视觉查看，非用户新提问）]",
                        imageBase64List = stepAttachedImages.take(4),
                        isToolAttachment = true
                    )
                }
            } else {
                val stepAttachedImages = mutableListOf<String>()
                for ((idx, parsedItem) in parsedCalls.withIndex()) {
                    val (call, parsedArgs, tool) = parsedItem
                    val breakMsg = circuitBreaker.checkBeforeCall(call.name, canonicalizeJson(parsedArgs))
                    if (breakMsg != null) {
                        emit(AgentEvent.RunError(code = "LOOP_BREAKER", message = breakMsg))
                        return@flow
                    }

                    emit(AgentEvent.ToolStarted(call.id, call.name, call.argumentsJson))
                    val startedAt = System.currentTimeMillis()

                    val outcome = if (tool == null) {
                        StepExecutionOutcome(false, "未知工具：${call.name}")
                    } else {
                        val paths = tool.extractPaths(parsedArgs)
                        val shieldError = if (mode != null || privDirs.isNotEmpty()) {
                            PrivacyShield.checkPathPrivacy(paths, privDirs, turnGrant)
                        } else null
                        val privacyError = shieldError ?: if (!turnGrant.isScopeUnblocked(PrivacyScope.PRIVACY_DIRECTORY)) {
                            privacyCheck(paths)
                        } else null
                        if (privacyError != null) {
                            StepExecutionOutcome(false, privacyError)
                        } else {
                            val decision = if (mode != null) {
                                safetyGuard.checkAndAwaitApproval(
                                    tool = tool,
                                    args = parsedArgs,
                                    autoApproveSafeWrite = autoApproveSafeWriteProvider(),
                                    mode = mode,
                                    grant = turnGrant,
                                    isSandboxAction = sandboxChecker?.invoke(tool, parsedArgs) == true
                                )
                            } else {
                                safetyGuard.checkAndAwaitApproval(
                                    tool = tool,
                                    args = parsedArgs,
                                    autoApproveSafeWrite = autoApproveSafeWriteProvider()
                                )
                            }
                            when (decision) {
                                is ApprovalDecision.Rejected -> {
                                    StepExecutionOutcome(
                                        false,
                                        "用户拒绝了本次操作（${decision.reason}）。请询问用户意愿或调整方案。"
                                    )
                                }
                                is ApprovalDecision.Approved -> {
                                    try {
                                        val result = withTimeout(config.toolTimeoutMs) {
                                            withContext(PrivacyGrantContextElement(turnGrant)) {
                                                tool.execute(parsedArgs, decision.selectedIds)
                                            }
                                        }
                                        val truncated = truncateOutput(result.content, config.maxToolOutputChars)
                                        StepExecutionOutcome(
                                            success = result.success,
                                            output = truncated,
                                            uiMetadata = result.uiMetadata,
                                            attachedImagesBase64 = result.attachedImagesBase64
                                        )
                                    } catch (e: TimeoutCancellationException) {
                                        StepExecutionOutcome(false, "工具 ${tool.name} 执行超时（>${config.toolTimeoutMs / 1000}s）")
                                    } catch (e: Exception) {
                                        StepExecutionOutcome(false, "工具 ${tool.name} 执行异常：${e.message ?: e::class.simpleName}")
                                    }
                                }
                            }
                        }
                    }

                    val durationMs = System.currentTimeMillis() - startedAt
                    val ok = outcome.success
                    val output = outcome.output
                    val uiMeta = outcome.uiMetadata
                    aggregatedUiMeta.putAll(uiMeta)
                    if (outcome.attachedImagesBase64.isNotEmpty()) {
                        stepAttachedImages.addAll(outcome.attachedImagesBase64)
                    }
                    if (PrivacyShield.isUntrustedSourceTool(call.name) && ok) {
                        turnGrant = turnGrant.copy(taintedByUntrustedSource = true)
                        onTurnGrantChanged?.invoke(turnGrant)
                    }

                    val summary = if (ok) {
                        "已完成 ${call.name} (${durationMs}ms)"
                    } else {
                        "未完成 ${call.name}: ${output.take(80)}"
                    }
                    val record = ToolStepRecord(
                        callId = call.id,
                        toolName = call.name,
                        argumentsJson = call.argumentsJson,
                        summary = summary,
                        outputPreview = output.take(400),
                        success = ok,
                        durationMs = durationMs,
                        narration = if (idx == 0) stepNarration else ""
                    )
                    toolSteps += record
                    emit(AgentEvent.ToolFinished(record, uiMeta))
                    val errorBreakMsg = circuitBreaker.recordOutcome(call.name, ok)
                    if (errorBreakMsg != null) {
                        emit(AgentEvent.RunError(code = "LOOP_BREAKER", message = errorBreakMsg))
                        return@flow
                    }

                    val toolMsg = AgentMessage(
                        role = "tool",
                        content = output,
                        toolCallId = call.id,
                        toolName = call.name
                    )
                    workingMessages += toolMsg
                }
                if (stepAttachedImages.isNotEmpty() && provider.profile.type == ProviderType.OPENAI_COMPATIBLE) {
                    workingMessages += AgentMessage(
                        role = "user",
                        content = "[工具附带画面（仅供当前轮次视觉查看，非用户新提问）]",
                        imageBase64List = stepAttachedImages.take(4),
                        isToolAttachment = true
                    )
                }
            }
        }

        emit(
            AgentEvent.RunError(
                code = "MAX_STEPS",
                message = "已达到单轮最大推理步数上限（$effectiveMaxSteps 步），任务已停止。如需更多步数，可在「设置 → 单轮最大思考步数」中调整。"
            )
        )
        } finally {
            onTurnGrantChanged?.invoke(TurnPrivacyGrant())
        }
    }

    private data class StepExecutionOutcome(
        val success: Boolean,
        val output: String,
        val uiMetadata: Map<String, String> = emptyMap(),
        val attachedImagesBase64: List<String> = emptyList()
    )

    private fun parseArguments(raw: String): JsonObject {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return buildJsonObject {}
        return runCatching { json.parseToJsonElement(trimmed).jsonObject }
            .getOrDefault(buildJsonObject {})
    }

    private fun canonicalizeJson(element: JsonElement): String = when (element) {
        is JsonObject -> element.entries
            .sortedBy { it.key }
            .joinToString(",", "{", "}") { (k, v) -> "\"$k\":${canonicalizeJson(v)}" }
        is JsonArray -> element.joinToString(",", "[", "]") { canonicalizeJson(it) }
        else -> element.toString()
    }

    private fun truncateOutput(text: String, maxChars: Int): String {
        if (text.length <= maxChars) return text
        return text.take(maxChars) + "\n...[输出已截断，共 ${text.length} 字符，请缩小查询范围或分页读取]"
    }
}
