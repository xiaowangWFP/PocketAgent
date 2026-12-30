package com.pocketagent.core.llm

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.sse.EventSource
import okhttp3.sse.EventSourceListener
import okhttp3.sse.EventSources
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

class OpenAiCompatibleProvider(
    override val profile: ModelProfile,
    private val apiKey: String?,
    private val httpClient: OkHttpClient,
    private val finishSettleMs: Long = FINISH_SETTLE_MS
) : LlmProvider {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    private class ToolCallAccumulator(
        var id: String = "",
        var name: String = "",
        val args: StringBuilder = StringBuilder()
    )

    override fun streamChat(
        messages: List<AgentMessage>,
        tools: List<ToolDefinition>,
        reasoningEffort: String?
    ): Flow<LlmStreamEvent> = callbackFlow {
        val baseUrl = profile.baseUrl?.trim()?.trimEnd('/')
        if (baseUrl.isNullOrBlank()) {
            trySend(LlmStreamEvent.Error("CONFIG_ERROR", "模型 Base URL 不能为空，请在设置中配置。"))
            close()
            return@callbackFlow
        }

        val flowScope = this
        val bufferLock = Any()
        val useNativeTools = profile.capabilities.supportsToolCalling && tools.isNotEmpty()
        val toolBuffers = linkedMapOf<Int, ToolCallAccumulator>()
        val toolCallsEmitted = AtomicBoolean(false)
        val toolCallStartedEmitted = AtomicBoolean(false)
        val finished = AtomicBoolean(false)
        val finishSettleScheduled = AtomicBoolean(false)
        val fallbackBuffer = StringBuilder()
        var thinkSplitter = InlineThinkTagSplitter()
        val activeSource = java.util.concurrent.atomic.AtomicReference<EventSource?>(null)

        fun emitEvents(events: List<LlmStreamEvent>) {
            events.forEach { trySend(it) }
        }

        fun flushToolCallsIfPending() {
            val calls = synchronized(bufferLock) {
                if (toolBuffers.isEmpty()) return@synchronized emptyList()
                if (!toolCallsEmitted.compareAndSet(false, true)) return@synchronized emptyList()
                toolBuffers.entries
                    .sortedBy { it.key }
                    .mapNotNull { (_, acc) ->
                        val name = acc.name.trim()
                        if (name.isEmpty()) return@mapNotNull null
                        val callId = acc.id.ifBlank { "call_${UUID.randomUUID().toString().take(8)}" }
                        val rawArgs = acc.args.toString().trim().ifEmpty { "{}" }
                        ToolCallRequest(id = callId, name = name, argumentsJson = rawArgs)
                    }
            }
            if (calls.isNotEmpty()) {
                trySend(LlmStreamEvent.ToolCallCompleted(calls))
            }
        }

        fun completeStream() {
            if (!finished.compareAndSet(false, true)) return
            activeSource.get()?.cancel()
            emitEvents(synchronized(bufferLock) { thinkSplitter.flush() })
            if (profile.capabilities.supportsToolCalling) {
                flushToolCallsIfPending()
            } else if (tools.isNotEmpty()) {
                val rawFallback = synchronized(bufferLock) {
                    if (fallbackBuffer.isEmpty()) "" else {
                        fallbackBuffer.toString().also { fallbackBuffer.clear() }
                    }
                }
                if (rawFallback.isNotEmpty()) {
                    val (cleanedText, calls) = PromptToolFallback.extractToolCalls(rawFallback)
                    if (cleanedText.isNotEmpty()) {
                        val fallbackSplitter = InlineThinkTagSplitter()
                        emitEvents(fallbackSplitter.feed(cleanedText))
                        emitEvents(fallbackSplitter.flush())
                    }
                    if (calls.isNotEmpty()) {
                        trySend(LlmStreamEvent.ToolCallCompleted(calls))
                    }
                }
            }
            trySend(LlmStreamEvent.Done)
            close()
        }

        fun scheduleSettleCompletionIfNeeded() {
            if (!finishSettleScheduled.compareAndSet(false, true)) return
            // Some OpenAI-compatible gateways send finish_reason but omit [DONE] and keep the
            // SSE connection alive. Without this fallback the UI stays in "生成中" until the
            // 120s read timeout fires even though the answer is already complete.
            flowScope.launch {
                delay(finishSettleMs)
                if (!finished.get()) completeStream()
            }
        }

        fun launchStream(effort: String?, isRetry: Boolean) {
            if (isRetry) {
                synchronized(bufferLock) {
                    thinkSplitter = InlineThinkTagSplitter()
                    fallbackBuffer.clear()
                    toolBuffers.clear()
                }
                toolCallsEmitted.set(false)
                toolCallStartedEmitted.set(false)
            }
            val requestBuilder: Request.Builder
            try {
                val requestBodyJson = buildChatRequestBody(
                    messages = messages,
                    tools = tools,
                    useNativeTools = useNativeTools,
                    stream = true,
                    reasoningEffort = effort
                )
                requestBuilder = Request.Builder()
                    .url("$baseUrl/chat/completions")
                    .header("Accept", "text/event-stream")
                    .post(requestBodyJson.toString().toRequestBody(jsonMediaType))
                if (!apiKey.isNullOrBlank()) {
                    requestBuilder.header("Authorization", "Bearer $apiKey")
                }
            } catch (e: Exception) {
                if (finished.compareAndSet(false, true)) {
                    val msg = sanitizeMessage("模型请求配置错误：${e.message ?: e::class.simpleName}")
                    trySend(LlmStreamEvent.Error("CONFIG_ERROR", msg, retryable = false))
                    close()
                }
                return
            }

            val listener = object : EventSourceListener() {
                override fun onEvent(
                    eventSource: EventSource,
                    id: String?,
                    type: String?,
                    data: String
                ) {
                    val payload = data.trim()
                    if (payload.isEmpty()) return
                    if (payload == "[DONE]") {
                        completeStream()
                        return
                    }

                    val root = runCatching { json.parseToJsonElement(payload).jsonObject }
                        .getOrNull() ?: return

                    val errorObj = root["error"]?.let { it as? JsonObject }
                    if (errorObj != null) {
                        val msg = errorObj["message"]?.jsonPrimitive?.contentOrNull ?: errorObj.toString()
                        val code = errorObj["code"]?.jsonPrimitive?.contentOrNull ?: "API_ERROR"
                        if (finished.compareAndSet(false, true)) {
                            trySend(LlmStreamEvent.Error(code, msg, retryable = false))
                            close()
                        }
                        return
                    }

                    val usageObj = root["usage"] as? JsonObject
                    if (usageObj != null) {
                        val prompt = usageObj["prompt_tokens"]?.jsonPrimitive?.intOrNull ?: 0
                        val completion = usageObj["completion_tokens"]?.jsonPrimitive?.intOrNull ?: 0
                        val detailsObj = usageObj["prompt_tokens_details"] as? JsonObject
                        val cacheHit = usageObj["prompt_cache_hit_tokens"]?.jsonPrimitive?.intOrNull
                            ?: detailsObj?.get("cached_tokens")?.jsonPrimitive?.intOrNull
                            ?: -1
                        val cacheMiss = usageObj["prompt_cache_miss_tokens"]?.jsonPrimitive?.intOrNull
                            ?: if (cacheHit >= 0 && prompt >= cacheHit) (prompt - cacheHit).coerceAtLeast(0) else -1
                        if (prompt > 0 || completion > 0) {
                            trySend(LlmStreamEvent.Usage(prompt, completion, cacheHit, cacheMiss))
                        }
                    }

                    val choices = root["choices"] as? JsonArray ?: return
                    val firstChoice = choices.firstOrNull() as? JsonObject ?: return
                    val delta = firstChoice["delta"] as? JsonObject

                    if (delta != null) {
                        val reasoning = delta["reasoning_content"]?.jsonPrimitive?.contentOrNull
                            ?: delta["reasoning"]?.jsonPrimitive?.contentOrNull
                        if (!reasoning.isNullOrEmpty()) {
                            trySend(LlmStreamEvent.ReasoningDelta(reasoning))
                        }

                        val content = delta["content"]?.jsonPrimitive?.contentOrNull
                        if (!content.isNullOrEmpty()) {
                            if (!useNativeTools && tools.isNotEmpty()) {
                                synchronized(bufferLock) { fallbackBuffer.append(content) }
                            } else {
                                val parsedEvents = synchronized(bufferLock) { thinkSplitter.feed(content) }
                                emitEvents(parsedEvents)
                            }
                        }

                        val toolCallsDelta = delta["tool_calls"] as? JsonArray
                        if (toolCallsDelta != null) {
                            if (toolCallsDelta.isNotEmpty() && toolCallStartedEmitted.compareAndSet(false, true)) {
                                trySend(LlmStreamEvent.ToolCallStarted)
                            }
                            synchronized(bufferLock) {
                                for (element in toolCallsDelta) {
                                    val tcObj = element as? JsonObject ?: continue
                                    val idx = tcObj["index"]?.jsonPrimitive?.intOrNull ?: 0
                                    val acc = toolBuffers.getOrPut(idx) { ToolCallAccumulator() }
                                    val tcId = tcObj["id"]?.jsonPrimitive?.contentOrNull
                                    if (!tcId.isNullOrEmpty()) acc.id = tcId

                                    val fnObj = tcObj["function"] as? JsonObject
                                    if (fnObj != null) {
                                        val fnName = fnObj["name"]?.jsonPrimitive?.contentOrNull
                                        if (!fnName.isNullOrEmpty()) acc.name += fnName
                                        val fnArgs = fnObj["arguments"]?.jsonPrimitive?.contentOrNull
                                        if (!fnArgs.isNullOrEmpty()) acc.args.append(fnArgs)
                                    }
                                }
                            }
                        }
                    }

                    val finishReason = firstChoice["finish_reason"]?.jsonPrimitive?.contentOrNull
                    if (!finishReason.isNullOrBlank()) {
                        if (finishReason == "tool_calls") {
                            flushToolCallsIfPending()
                        }
                        scheduleSettleCompletionIfNeeded()
                    }
                }

                override fun onClosed(eventSource: EventSource) {
                    completeStream()
                }

                override fun onFailure(
                    eventSource: EventSource,
                    t: Throwable?,
                    response: Response?
                ) {
                    if (finished.get()) return
                    if (finishSettleScheduled.get()) {
                        completeStream()
                        return
                    }
                    val code = response?.code
                    val bodySnippet = runCatching { response?.body?.string()?.take(300) }.getOrNull()
                    if (!isRetry && !effort.isNullOrBlank() && effort.lowercase() != "default" &&
                        shouldRetryWithoutReasoningEffort(code, bodySnippet)
                    ) {
                        eventSource.cancel()
                        launchStream(effort = null, isRetry = true)
                        return
                    }
                    if (!finished.compareAndSet(false, true)) return
                    val errCode = if (code != null) "HTTP_$code" else "NETWORK_ERROR"
                    val message = when {
                        code != null && !bodySnippet.isNullOrBlank() -> "HTTP $code: $bodySnippet"
                        code != null -> "HTTP $code: ${response.message}"
                        t is IOException -> "网络连接失败：${t.message ?: "无法连接到模型服务"}"
                        else -> t?.message ?: "未知网络错误"
                    }
                    val retryable = code == 429 || (code != null && code >= 500) || t is IOException
                    trySend(LlmStreamEvent.Error(errCode, sanitizeMessage(message), retryable))
                    close()
                }
            }

            val src = EventSources.createFactory(httpClient)
                .newEventSource(requestBuilder.build(), listener)
            activeSource.set(src)
        }

        launchStream(effort = reasoningEffort, isRetry = false)

        awaitClose {
            finished.set(true)
            activeSource.get()?.cancel()
        }
    }

    override suspend fun testConnection(): ConnectionTestResult = withContext(Dispatchers.IO) {
        val baseUrl = profile.baseUrl?.trim()?.trimEnd('/')
        if (baseUrl.isNullOrBlank()) {
            return@withContext ConnectionTestResult(false, 0L, "Base URL 不能为空")
        }
        val body = buildJsonObject {
            put("model", profile.modelId)
            put("max_tokens", 1)
            put("stream", false)
            put(
                "messages",
                buildJsonArray {
                    add(buildJsonObject {
                        put("role", "user")
                        put("content", "hi")
                    })
                }
            )
        }
        val reqBuilder = Request.Builder()
            .url("$baseUrl/chat/completions")
            .post(body.toString().toRequestBody(jsonMediaType))
        if (!apiKey.isNullOrBlank()) {
            reqBuilder.header("Authorization", "Bearer $apiKey")
        }
        val start = System.currentTimeMillis()
        try {
            httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                val latency = System.currentTimeMillis() - start
                val respText = resp.body?.string().orEmpty()
                if (resp.isSuccessful) {
                    ConnectionTestResult(true, latency, "连接成功 (${latency}ms)")
                } else {
                    val snippet = sanitizeMessage(respText.take(200))
                    ConnectionTestResult(false, latency, "HTTP ${resp.code}: $snippet")
                }
            }
        } catch (e: Exception) {
            val latency = System.currentTimeMillis() - start
            ConnectionTestResult(
                false,
                latency,
                sanitizeMessage(e.message ?: "无法连接到 $baseUrl")
            )
        }
    }

    override suspend fun fetchAvailableModels(): Result<List<String>> =
        fetchAvailableModelsWithMetadata().map { list -> list.map { it.id } }

    override suspend fun fetchAvailableModelsWithMetadata(): Result<List<RemoteModelMetadata>> =
        withContext(Dispatchers.IO) {
            val baseUrl = profile.baseUrl?.trim()?.trimEnd('/')
            if (baseUrl.isNullOrBlank()) {
                return@withContext Result.failure(IllegalArgumentException("Base URL 不能为空"))
            }
            val reqBuilder = Request.Builder()
                .url("$baseUrl/models")
                .get()
            if (!apiKey.isNullOrBlank()) {
                reqBuilder.header("Authorization", "Bearer $apiKey")
            }
            runCatching {
                httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        error("HTTP ${resp.code}: ${sanitizeMessage(raw.take(200))}")
                    }
                    val parsed = parseModelsMetadataResponse(raw)
                    if (parsed.isEmpty()) {
                        error("服务未返回可用模型列表，请手动输入 Model ID")
                    }
                    parsed
                }
            }.recoverCatching { err ->
                throw IllegalStateException(sanitizeMessage(err.message ?: "拉取模型列表失败"), err)
            }
        }

    internal fun parseModelsMetadataResponse(raw: String): List<RemoteModelMetadata> {
        val element = runCatching { json.parseToJsonElement(raw) }.getOrNull() ?: return emptyList()
        val array = when (element) {
            is JsonArray -> element
            is JsonObject -> (element["data"] as? JsonArray) ?: (element["models"] as? JsonArray)
            else -> null
        } ?: return emptyList()

        val now = System.currentTimeMillis()
        val merged = linkedMapOf<String, RemoteModelMetadata>()

        for (item in array) {
            val meta = when (item) {
                is JsonPrimitive -> {
                    val id = item.contentOrNull?.trim().orEmpty()
                    if (id.isEmpty()) null else RemoteModelMetadata(id = id, fetchedAt = now)
                }
                is JsonObject -> parseSingleModelObject(item, now)
                else -> null
            } ?: continue

            val prev = merged[meta.id]
            merged[meta.id] = if (prev == null) {
                meta
            } else {
                prev.copy(
                    contextLength = prev.contextLength ?: meta.contextLength,
                    supportsReasoning = prev.supportsReasoning ?: meta.supportsReasoning,
                    supportedReasoningEfforts = prev.supportedReasoningEfforts ?: meta.supportedReasoningEfforts,
                    supportsVision = prev.supportsVision ?: meta.supportsVision,
                    supportsImageGeneration = prev.supportsImageGeneration ?: meta.supportsImageGeneration,
                    supportsToolCalling = prev.supportsToolCalling ?: meta.supportsToolCalling
                )
            }
        }
        return merged.values.sortedBy { it.id }
    }

    private fun parseSingleModelObject(obj: JsonObject, fetchedAt: Long): RemoteModelMetadata? {
        val id = (obj["id"] as? JsonPrimitive)?.contentOrNull?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: (obj["name"] as? JsonPrimitive)?.contentOrNull?.trim()
                ?.takeIf { it.isNotEmpty() }
            ?: return null

        val topProvider = obj["top_provider"] as? JsonObject
        val limitsObj = obj["limits"] as? JsonObject
        val archObj = obj["architecture"] as? JsonObject
        val capObj = obj["capabilities"] as? JsonObject
        val capArray = obj["capabilities"] as? JsonArray
        val supportedParams = obj["supported_parameters"] as? JsonArray
        val tagsArray = obj["tags"] as? JsonArray
        val featuresArray = obj["features"] as? JsonArray

        fun extractPositiveContext(container: JsonObject?, vararg keys: String): Int? {
            if (container == null) return null
            for (key in keys) {
                val prim = container[key] as? JsonPrimitive ?: continue
                val value = prim.intOrNull ?: prim.contentOrNull?.toIntOrNull() ?: continue
                if (value >= 1_000) return value
            }
            return null
        }

        val contextLength = extractPositiveContext(
            obj,
            "context_length",
            "input_token_limit",
            "inputTokenLimit",
            "max_context_length",
            "max_model_len",
            "context_window",
            "max_input_tokens"
        ) ?: extractPositiveContext(topProvider, "context_length", "max_context_length")
            ?: extractPositiveContext(limitsObj, "context", "context_length", "input_tokens", "max_input_tokens")
            ?: extractPositiveContext(capObj, "context_length", "context_window")
            ?: extractPositiveContext(archObj, "context_length")

        fun extractEffortArray(container: JsonObject?, vararg keys: String): List<String>? {
            if (container == null) return null
            for (key in keys) {
                val arr = container[key] as? JsonArray ?: continue
                val values = arr.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                val normalized = ModelCapabilityCatalog.normalizeEfforts(values)
                if (normalized != null && normalized.isNotEmpty()) return normalized
            }
            return null
        }

        val supportedEfforts = extractEffortArray(
            obj,
            "supported_reasoning_efforts",
            "reasoning_efforts",
            "reasoning_levels",
            "supported_thinking_levels"
        ) ?: extractEffortArray(
            capObj,
            "supported_reasoning_efforts",
            "reasoning_efforts",
            "reasoning_levels",
            "supported_thinking_levels"
        )

        fun arrayHasAny(arr: JsonArray?, vararg tokens: String): Boolean {
            if (arr == null) return false
            val set = arr.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase() }.toSet()
            return tokens.any { it in set }
        }

        fun extractBool(container: JsonObject?, vararg keys: String): Boolean? {
            if (container == null) return null
            for (key in keys) {
                val prim = container[key] as? JsonPrimitive ?: continue
                prim.booleanOrNull?.let { return it }
            }
            return null
        }

        val supportsReasoning = when {
            supportedEfforts != null -> true
            extractBool(obj, "supports_reasoning", "supports_thinking", "reasoning", "thinking") != null ->
                extractBool(obj, "supports_reasoning", "supports_thinking", "reasoning", "thinking")
            extractBool(capObj, "reasoning", "thinking", "supports_reasoning", "supports_thinking") != null ->
                extractBool(capObj, "reasoning", "thinking", "supports_reasoning", "supports_thinking")
            supportedParams != null ->
                arrayHasAny(supportedParams, "reasoning", "include_reasoning", "reasoning_effort")
            capArray != null ->
                arrayHasAny(capArray, "thinking", "reasoning")
            tagsArray != null && arrayHasAny(tagsArray, "thinking", "reasoning") -> true
            featuresArray != null && arrayHasAny(featuresArray, "thinking", "reasoning") -> true
            else -> null
        }

        val inputModalities = archObj?.get("input_modalities") as? JsonArray
        val outputModalities = archObj?.get("output_modalities") as? JsonArray
        val modalityStr = (archObj?.get("modality") as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase()
        val inputModalityPart = modalityStr?.takeIf { it.contains("->") }?.substringBefore("->")
        val outputModalityPart = modalityStr?.takeIf { it.contains("->") }?.substringAfter("->")

        val supportsVision = extractBool(obj, "supports_vision", "vision")
            ?: extractBool(capObj, "vision", "supports_vision")
            ?: if (inputModalities != null) arrayHasAny(inputModalities, "image") else null
            ?: inputModalityPart?.let { it.contains("image") }
            ?: if (capArray != null && arrayHasAny(capArray, "vision", "image")) true else null

        val supportsImageGeneration = extractBool(obj, "supports_image_generation", "image_generation")
            ?: extractBool(capObj, "image_generation", "supports_image_generation")
            ?: if (outputModalities != null) arrayHasAny(outputModalities, "image") else null
            ?: outputModalityPart?.let { it.contains("image") }
            ?: if (capArray != null && arrayHasAny(capArray, "image_generation")) true else null
            ?: if (tagsArray != null && arrayHasAny(tagsArray, "image_generation", "text-to-image")) true else null
            ?: if (featuresArray != null && arrayHasAny(featuresArray, "image_generation")) true else null

        val supportsTools = extractBool(obj, "supports_tools", "supports_tool_calling", "tool_calling")
            ?: extractBool(capObj, "tools", "tool_calling", "supports_tools")
            ?: if (supportedParams != null) arrayHasAny(supportedParams, "tools", "tool_choice") else null
            ?: if (capArray != null && arrayHasAny(capArray, "tools")) true else null

        return RemoteModelMetadata(
            id = id,
            contextLength = contextLength,
            supportsReasoning = supportsReasoning,
            supportedReasoningEfforts = supportedEfforts,
            supportsVision = supportsVision,
            supportsImageGeneration = supportsImageGeneration,
            supportsToolCalling = supportsTools,
            fetchedAt = fetchedAt
        )
    }

    override suspend fun describeImage(imageBase64Jpeg: String, prompt: String): Result<String> =
        withContext(Dispatchers.IO) {
            val baseUrl = profile.baseUrl?.trim()?.trimEnd('/')
                ?: return@withContext Result.failure(IllegalStateException("Base URL 未配置"))

            val body = buildJsonObject {
                put("model", profile.modelId)
                put("temperature", 0.1)
                put("stream", false)
                put(
                    "messages",
                    buildJsonArray {
                        add(buildJsonObject {
                            put("role", "user")
                            put(
                                "content",
                                buildJsonArray {
                                    add(buildJsonObject {
                                        put("type", "text")
                                        put("text", prompt)
                                    })
                                    add(buildJsonObject {
                                        put("type", "image_url")
                                        put(
                                            "image_url",
                                            buildJsonObject {
                                                put("url", "data:image/jpeg;base64,$imageBase64Jpeg")
                                            }
                                        )
                                    })
                                }
                            )
                        })
                    }
                )
            }
            val reqBuilder = Request.Builder()
                .url("$baseUrl/chat/completions")
                .post(body.toString().toRequestBody(jsonMediaType))
            if (!apiKey.isNullOrBlank()) {
                reqBuilder.header("Authorization", "Bearer $apiKey")
            }
            runCatching {
                httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        error("HTTP ${resp.code}: ${sanitizeMessage(raw.take(240))}")
                    }
                    val root = json.parseToJsonElement(raw).jsonObject
                    val content = root["choices"]?.jsonArray?.firstOrNull()
                        ?.jsonObject?.get("message")?.jsonObject?.get("content")
                        ?.jsonPrimitive?.contentOrNull
                    content ?: error("视觉模型未返回文本内容")
                }
            }
        }

    internal fun buildChatRequestBody(
        messages: List<AgentMessage>,
        tools: List<ToolDefinition>,
        useNativeTools: Boolean,
        stream: Boolean,
        reasoningEffort: String? = null
    ): JsonObject {
        val adjustedMessages = if (!useNativeTools && tools.isNotEmpty()) {
            val instruction = PromptToolFallback.buildToolsInstruction(tools)
            val firstSystemIdx = messages.indexOfFirst { it.role == "system" }
            if (firstSystemIdx >= 0) {
                messages.mapIndexed { idx, msg ->
                    if (idx == firstSystemIdx) msg.copy(content = msg.content + instruction) else msg
                }
            } else {
                listOf(AgentMessage(role = "system", content = instruction.trim())) + messages
            }
        } else {
            messages
        }
        val normalizedEffort = reasoningEffort?.trim()?.lowercase()
            ?.takeIf { it.isNotEmpty() && it != "default" }

        return buildJsonObject {
            put("model", profile.modelId)
            put("stream", stream)
            put("temperature", profile.temperature.toDouble())
            if (normalizedEffort != null) {
                put("reasoning_effort", normalizedEffort)
            }
            put(
                "messages",
                buildJsonArray {
                    for (msg in adjustedMessages) {
                        add(encodeMessage(msg, useNativeTools))
                    }
                }
            )
            if (useNativeTools && tools.isNotEmpty()) {
                put(
                    "tools",
                    buildJsonArray {
                        for (tool in tools) {
                            add(buildJsonObject {
                                put("type", "function")
                                put(
                                    "function",
                                    buildJsonObject {
                                        put("name", tool.name)
                                        put("description", tool.description)
                                        put("parameters", tool.parametersSchema)
                                    }
                                )
                            })
                        }
                    }
                )
            }
        }
    }

    private fun encodeMessage(msg: AgentMessage, useNativeTools: Boolean): JsonObject =
        buildJsonObject {
            if (!useNativeTools && msg.role == "tool") {
                put("role", "user")
                put("content", "[工具结果 ${msg.toolName ?: ""}] ${msg.content.ifBlank { "(无输出)" }}")
                return@buildJsonObject
            }
            put("role", msg.role)
            if (msg.role == "assistant" && !msg.toolCalls.isNullOrEmpty()) {
                if (useNativeTools) {
                    if (msg.content.isEmpty()) {
                        put("content", kotlinx.serialization.json.JsonNull)
                    } else {
                        put("content", msg.content)
                    }
                    put(
                        "tool_calls",
                        buildJsonArray {
                            for (tc in msg.toolCalls) {
                                add(buildJsonObject {
                                    put("id", tc.id)
                                    put("type", "function")
                                    put(
                                        "function",
                                        buildJsonObject {
                                            put("name", tc.name)
                                            put("arguments", tc.argumentsJson)
                                        }
                                    )
                                })
                            }
                        }
                    )
                } else {
                    val callsSummary = msg.toolCalls.joinToString("; ") { tc ->
                        "${tc.name}(${tc.argumentsJson.trim().take(200)})"
                    }
                    val serialized = if (msg.content.isNotBlank()) {
                        "${msg.content}\n[已调用工具：$callsSummary]"
                    } else {
                        "[已调用工具：$callsSummary]"
                    }
                    put("content", serialized)
                }
            } else if (msg.role == "user" && !msg.imageBase64List.isNullOrEmpty()) {
                put(
                    "content",
                    buildJsonArray {
                        if (msg.content.isNotBlank()) {
                            add(buildJsonObject {
                                put("type", "text")
                                put("text", msg.content)
                            })
                        }
                        for (b64 in msg.imageBase64List) {
                            add(buildJsonObject {
                                put("type", "image_url")
                                put(
                                    "image_url",
                                    buildJsonObject {
                                        put("url", "data:image/jpeg;base64,$b64")
                                    }
                                )
                            })
                        }
                    }
                )
            } else {
                val safeContent = if (msg.content.isEmpty() && msg.role != "system") {
                    if (msg.role == "tool") "(无输出)" else "（空）"
                } else {
                    msg.content
                }
                put("content", safeContent)
                if (msg.role == "tool" && !msg.toolCallId.isNullOrBlank()) {
                    put("tool_call_id", msg.toolCallId)
                    if (!msg.toolName.isNullOrBlank()) {
                        put("name", msg.toolName)
                    }
                }
            }
        }

    private fun sanitizeMessage(raw: String): String {
        val secret = apiKey?.takeIf { it.length >= 8 } ?: return raw
        return raw.replace(secret, "***")
    }

    companion object {
        private const val FINISH_SETTLE_MS = 1_500L

        private val VISION_MODEL_TOKENS = listOf(
            "gpt-4o", "gpt-4.1", "gpt-4.5", "gpt-5",
            "claude-3", "claude-4", "claude-5",
            "gemini", "qwen-vl", "qwen2.5-vl", "qwen3-vl",
            "glm-4v", "glm-5", "llama-3.2-vision",
            "pixtral", "internvl", "omni", "vision", "-vl", "_vl"
        )

        private val IMAGE_GEN_MODEL_TOKENS = listOf(
            "dall-e", "gpt-image", "imagen", "flux", "sdxl",
            "stable-diffusion", "midjourney", "ideogram", "kolors",
            "hunyuan-image", "cogview", "wanx", "seedream", "qwen-image",
            "-image", "_image"
        )

        fun isLikelyVisionModel(modelId: String): Boolean {
            val lower = modelId.trim().lowercase()
            if (lower.isEmpty()) return false
            return VISION_MODEL_TOKENS.any { lower.contains(it) }
        }

        fun isLikelyImageGenerationModel(modelId: String): Boolean {
            val lower = modelId.trim().lowercase()
            if (lower.isEmpty()) return false
            return IMAGE_GEN_MODEL_TOKENS.any { lower.contains(it) }
        }

        internal fun shouldRetryWithoutReasoningEffort(httpCode: Int?, body: String?): Boolean {
            if (httpCode != 400 && httpCode != 422) return false
            val lower = body?.lowercase().orEmpty()
            return listOf(
                "reasoning_effort", "reasoning", "unknown", "unrecognized",
                "unsupported", "extra_forbidden", "invalid"
            ).any { lower.contains(it) }
        }
    }
}

/**
 * Pure-JVM streaming splitter that routes inline `<think>...</think>` and `<thought>...</thought>`
 * blocks embedded inside `delta.content` to [LlmStreamEvent.ReasoningDelta] across arbitrary chunk splits.
 */
internal class InlineThinkTagSplitter {
    private val pending = StringBuilder()
    private var insideThink = false
    private var trimLeadingNewlines = false

    fun feed(chunk: String): List<LlmStreamEvent> {
        if (chunk.isEmpty()) return emptyList()
        pending.append(chunk)
        val out = mutableListOf<LlmStreamEvent>()
        val proseBuf = StringBuilder()
        val reasonBuf = StringBuilder()

        fun flushBufs() {
            if (proseBuf.isNotEmpty()) {
                out += LlmStreamEvent.TextDelta(proseBuf.toString())
                proseBuf.clear()
            }
            if (reasonBuf.isNotEmpty()) {
                out += LlmStreamEvent.ReasoningDelta(reasonBuf.toString())
                reasonBuf.clear()
            }
        }

        fun appendOut(text: String) {
            if (text.isEmpty()) return
            if (insideThink) {
                reasonBuf.append(text)
            } else {
                var slice = text
                if (trimLeadingNewlines) {
                    val firstNonNewline = slice.indexOfFirst { it != '\n' && it != '\r' }
                    if (firstNonNewline < 0) return
                    slice = slice.substring(firstNonNewline)
                    trimLeadingNewlines = false
                }
                proseBuf.append(slice)
            }
        }

        var idx = 0
        while (idx < pending.length) {
            val lt = pending.indexOf('<', startIndex = idx)
            if (lt < 0) {
                appendOut(pending.substring(idx))
                idx = pending.length
                break
            }
            if (lt > idx) {
                appendOut(pending.substring(idx, lt))
                idx = lt
            }

            val candidates = if (insideThink) CLOSE_TAGS else OPEN_TAGS
            val remainingLen = pending.length - idx
            val exact = candidates.firstOrNull { tag ->
                remainingLen >= tag.length && pending.substring(idx, idx + tag.length).equals(tag, ignoreCase = true)
            }
            if (exact != null) {
                flushBufs()
                insideThink = !insideThink
                if (!insideThink) {
                    trimLeadingNewlines = true
                }
                idx += exact.length
                continue
            }

            val partialMatch = candidates.any { tag ->
                remainingLen < tag.length && tag.startsWith(pending.substring(idx), ignoreCase = true)
            }
            if (partialMatch) {
                // Hold the partial tag prefix until more bytes arrive
                break
            }

            // Not a matching think/thought tag: emit '<' and continue scanning safely
            appendOut("<")
            idx += 1
        }

        if (idx > 0) {
            pending.delete(0, idx)
        }
        flushBufs()
        return out
    }

    fun flush(): List<LlmStreamEvent> {
        if (pending.isEmpty()) return emptyList()
        val tail = pending.toString()
        pending.clear()
        return if (insideThink) {
            listOf(LlmStreamEvent.ReasoningDelta(tail))
        } else {
            val cleaned = if (trimLeadingNewlines) {
                trimLeadingNewlines = false
                tail.trimStart('\r', '\n')
            } else {
                tail
            }
            if (cleaned.isEmpty()) emptyList() else listOf(LlmStreamEvent.TextDelta(cleaned))
        }
    }

    companion object {
        private val OPEN_TAGS = listOf("<think>", "<thought>")
        private val CLOSE_TAGS = listOf("</think>", "</thought>")
    }
}
