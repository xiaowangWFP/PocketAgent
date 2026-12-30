package com.pocketagent.core.llm

import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class OpenAiCompatibleProviderTest {

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        runCatching { server.shutdown() }
    }

    @Test
    fun streamChat_assemblesSplitToolCallsAndReasoning() = runTest {
        val sseBody = buildString {
            appendLine("""data: {"choices":[{"delta":{"reasoning_content":"先查目录"}}]}""")
            appendLine()
            appendLine("""data: {"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call_1","type":"function","function":{"name":"list_","arguments":"{\"path\":"}}]}}]}""")
            appendLine()
            appendLine("""data: {"choices":[{"delta":{"tool_calls":[{"index":1,"id":"call_2","type":"function","function":{"name":"search_files","arguments":"{\"query\":\"pdf\"}"}}]}}]}""")
            appendLine()
            appendLine("""data: {"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"name":"directory","arguments":"\"Download\"}"}}]},"finish_reason":"tool_calls"}]}""")
            appendLine()
            appendLine("data: [DONE]")
            appendLine()
        }
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/event-stream")
                .setBody(sseBody)
        )

        val profile = ModelProfile(
            id = "t1",
            name = "Test",
            type = ProviderType.OPENAI_COMPATIBLE,
            baseUrl = server.url("/v1").toString().trimEnd('/'),
            modelId = "test-model",
            capabilities = ModelCapabilities(supportsToolCalling = true)
        )
        val provider = OpenAiCompatibleProvider(profile, apiKey = "sk-test-secret", httpClient = OkHttpClient())
        val events = provider.streamChat(
            messages = listOf(AgentMessage(role = "user", content = "hi")),
            tools = emptyList()
        ).toList()

        val reasoning = events.filterIsInstance<LlmStreamEvent.ReasoningDelta>().joinToString("") { it.text }
        assertEquals("先查目录", reasoning)

        val toolEvents = events.filterIsInstance<LlmStreamEvent.ToolCallCompleted>()
        assertEquals(1, toolEvents.size)
        val calls = toolEvents.first().calls
        assertEquals(2, calls.size)
        assertEquals("call_1", calls[0].id)
        assertEquals("list_directory", calls[0].name)
        assertEquals("""{"path":"Download"}""", calls[0].argumentsJson)
        assertEquals("call_2", calls[1].id)
        assertEquals("search_files", calls[1].name)
        assertEquals("""{"query":"pdf"}""", calls[1].argumentsJson)
        assertTrue(events.last() is LlmStreamEvent.Done)
    }

    @Test
    fun streamChat_flushesToolCallsOnDoneWithoutFinishReason() = runTest {
        val sseBody = buildString {
            appendLine("""data: {"choices":[{"delta":{"tool_calls":[{"index":0,"id":"c9","type":"function","function":{"name":"list_directory","arguments":"{\"path\":\"Documents\"}"}}]}}]}""")
            appendLine()
            appendLine("data: [DONE]")
            appendLine()
        }
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/event-stream")
                .setBody(sseBody)
        )
        val profile = ModelProfile(
            id = "t2",
            name = "Test",
            type = ProviderType.OPENAI_COMPATIBLE,
            baseUrl = server.url("/v1").toString().trimEnd('/'),
            modelId = "local-ollama",
            capabilities = ModelCapabilities(supportsToolCalling = true)
        )
        val provider = OpenAiCompatibleProvider(profile, apiKey = null, httpClient = OkHttpClient())
        val events = provider.streamChat(
            messages = listOf(AgentMessage(role = "user", content = "list")),
            tools = emptyList()
        ).toList()

        val toolCalls = events.filterIsInstance<LlmStreamEvent.ToolCallCompleted>().flatMap { it.calls }
        assertEquals(1, toolCalls.size)
        assertEquals("list_directory", toolCalls.first().name)
    }

    @Test
    fun promptToolFallback_parsesTaggedToolCallBlocks() {
        val raw = """好的，我来先查看下载目录。
<tool_call>{"name": "list_directory", "arguments": {"path": "Download", "limit": 5}}</tool_call>"""
        val (cleaned, calls) = PromptToolFallback.extractToolCalls(raw)
        assertEquals("好的，我来先查看下载目录。", cleaned)
        assertEquals(1, calls.size)
        assertEquals("list_directory", calls.first().name)
        assertTrue(calls.first().argumentsJson.contains("\"Download\""))
    }

    @Test
    fun fetchAvailableModels_parsesStandardOpenAiDataList() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody("""{"object":"list","data":[{"id":"deepseek-reasoner"},{"id":"deepseek-chat"},{"id":"deepseek-chat"}]}""")
        )
        val profile = ModelProfile(
            id = "m1",
            name = "Test",
            type = ProviderType.OPENAI_COMPATIBLE,
            baseUrl = server.url("/v1").toString().trimEnd('/'),
            modelId = "deepseek-chat"
        )
        val provider = OpenAiCompatibleProvider(profile, apiKey = "sk-test-12345678", httpClient = OkHttpClient())
        val result = provider.fetchAvailableModels()
        assertTrue(result.isSuccess)
        assertEquals(listOf("deepseek-chat", "deepseek-reasoner"), result.getOrNull())
        val req = server.takeRequest()
        assertEquals("/v1/models", req.path)
        assertEquals("GET", req.method)
        assertEquals("Bearer sk-test-12345678", req.getHeader("Authorization"))
    }

    @Test
    fun fetchAvailableModels_parsesOllamaModelsFormat() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody("""{"models":[{"name":"qwen2.5:14b"},{"name":"gemma3:4b"}]}""")
        )
        val profile = ModelProfile(
            id = "m2",
            name = "Ollama",
            type = ProviderType.OPENAI_COMPATIBLE,
            baseUrl = server.url("/v1").toString().trimEnd('/'),
            modelId = "qwen2.5:7b"
        )
        val provider = OpenAiCompatibleProvider(profile, apiKey = null, httpClient = OkHttpClient())
        val result = provider.fetchAvailableModels()
        assertTrue(result.isSuccess)
        assertEquals(listOf("gemma3:4b", "qwen2.5:14b"), result.getOrNull())
    }

    @Test
    fun fetchAvailableModels_sanitizesApiKeyOnError() = runTest {
        val secret = "sk-super-secret-value"
        server.enqueue(
            MockResponse()
                .setResponseCode(401)
                .setBody("""{"error":"Invalid key $secret"}""")
        )
        val profile = ModelProfile(
            id = "m3",
            name = "BadKey",
            type = ProviderType.OPENAI_COMPATIBLE,
            baseUrl = server.url("/v1").toString().trimEnd('/'),
            modelId = "deepseek-chat"
        )
        val provider = OpenAiCompatibleProvider(profile, apiKey = secret, httpClient = OkHttpClient())
        val result = provider.fetchAvailableModels()
        assertTrue(result.isFailure)
        val msg = result.exceptionOrNull()?.message.orEmpty()
        assertTrue(msg.contains("HTTP 401"))
        assertTrue(!msg.contains(secret))
        assertTrue(msg.contains("***"))
    }

    @Test
    fun streamChat_parsesDeepSeekAndOpenAiPromptCacheUsage() = runTest {
        val deepSeekSse = buildString {
            appendLine("""data: {"choices":[{"delta":{"content":"hi"}}],"usage":{"prompt_tokens":1000,"completion_tokens":20,"prompt_cache_hit_tokens":800,"prompt_cache_miss_tokens":200}}""")
            appendLine()
            appendLine("data: [DONE]")
            appendLine()
        }
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/event-stream")
                .setBody(deepSeekSse)
        )
        val profile = ModelProfile(
            id = "u1",
            name = "DS",
            type = ProviderType.OPENAI_COMPATIBLE,
            baseUrl = server.url("/v1").toString().trimEnd('/'),
            modelId = "deepseek-chat"
        )
        val provider = OpenAiCompatibleProvider(profile, apiKey = null, httpClient = OkHttpClient())
        val dsUsage = provider.streamChat(listOf(AgentMessage(role = "user", content = "hi")), emptyList())
            .toList()
            .filterIsInstance<LlmStreamEvent.Usage>()
            .single()
        assertEquals(1000, dsUsage.promptTokens)
        assertEquals(20, dsUsage.completionTokens)
        assertEquals(800, dsUsage.cacheHitTokens)
        assertEquals(200, dsUsage.cacheMissTokens)

        val openAiSse = buildString {
            appendLine("""data: {"choices":[{"delta":{"content":"ok"}}],"usage":{"prompt_tokens":500,"completion_tokens":15,"prompt_tokens_details":{"cached_tokens":400}}}""")
            appendLine()
            appendLine("data: [DONE]")
            appendLine()
        }
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/event-stream")
                .setBody(openAiSse)
        )
        val oaUsage = provider.streamChat(listOf(AgentMessage(role = "user", content = "hi")), emptyList())
            .toList()
            .filterIsInstance<LlmStreamEvent.Usage>()
            .single()
        assertEquals(500, oaUsage.promptTokens)
        assertEquals(15, oaUsage.completionTokens)
        assertEquals(400, oaUsage.cacheHitTokens)
        assertEquals(100, oaUsage.cacheMissTokens)
    }

    @Test
    fun buildChatRequestBody_includesReasoningEffortOnlyWhenExplicit() {
        val profile = ModelProfile(
            id = "r1",
            name = "DS",
            type = ProviderType.OPENAI_COMPATIBLE,
            baseUrl = "https://api.example.com/v1",
            modelId = "deepseek-reasoner"
        )
        val provider = OpenAiCompatibleProvider(profile, apiKey = null, httpClient = OkHttpClient())
        val msgs = listOf(AgentMessage(role = "user", content = "hi"))

        val bodyDefault = provider.buildChatRequestBody(msgs, emptyList(), useNativeTools = false, stream = true, reasoningEffort = "default")
        assertTrue(!bodyDefault.containsKey("reasoning_effort"))

        val bodyNull = provider.buildChatRequestBody(msgs, emptyList(), useNativeTools = false, stream = true, reasoningEffort = null)
        assertTrue(!bodyNull.containsKey("reasoning_effort"))

        val bodyHigh = provider.buildChatRequestBody(msgs, emptyList(), useNativeTools = false, stream = true, reasoningEffort = "high")
        assertEquals("\"high\"", bodyHigh["reasoning_effort"].toString())

        val bodyXHigh = provider.buildChatRequestBody(msgs, emptyList(), useNativeTools = false, stream = true, reasoningEffort = "xhigh")
        assertEquals("\"xhigh\"", bodyXHigh["reasoning_effort"].toString())

        val bodyNone = provider.buildChatRequestBody(msgs, emptyList(), useNativeTools = false, stream = true, reasoningEffort = "NONE")
        assertEquals("\"none\"", bodyNone["reasoning_effort"].toString())
    }

    @Test
    fun buildChatRequestBody_encodesMultimodalUserImagesAndDetectsVisionModels() {
        val profile = ModelProfile(
            id = "v1",
            name = "Vision",
            type = ProviderType.OPENAI_COMPATIBLE,
            baseUrl = "https://api.example.com/v1",
            modelId = "gpt-4o"
        )
        val provider = OpenAiCompatibleProvider(profile, apiKey = null, httpClient = OkHttpClient())
        val msgs = listOf(
            AgentMessage(
                role = "user",
                content = "分析图表趋势",
                imageBase64List = listOf("AAAA")
            )
        )
        val body = provider.buildChatRequestBody(msgs, emptyList(), useNativeTools = false, stream = true)
        val raw = body.toString()
        assertTrue(raw.contains("\"type\":\"text\""))
        assertTrue(raw.contains("分析图表趋势"))
        assertTrue(raw.contains("\"type\":\"image_url\""))
        assertTrue(raw.contains("data:image/jpeg;base64,AAAA"))

        assertTrue(OpenAiCompatibleProvider.isLikelyVisionModel("gpt-4o"))
        assertTrue(OpenAiCompatibleProvider.isLikelyVisionModel("gemini-2.5-flash"))
        assertTrue(OpenAiCompatibleProvider.isLikelyVisionModel("qwen2.5-vl-7b"))
        assertTrue(!OpenAiCompatibleProvider.isLikelyVisionModel("deepseek-chat"))
    }

    @Test
    fun streamChat_retriesOnceWithoutReasoningEffortOnHttp400Unsupported() = runTest {
        val errBody = """{"error":{"message":"Unknown parameter: reasoning_effort"}}"""
        server.enqueue(MockResponse().setResponseCode(400).setBody(errBody))
        val okSse = buildString {
            appendLine("""data: {"choices":[{"delta":{"content":"retry_ok"}}]}""")
            appendLine()
            appendLine("data: [DONE]")
            appendLine()
        }
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/event-stream")
                .setBody(okSse)
        )
        val profile = ModelProfile(
            id = "rt1",
            name = "Legacy",
            type = ProviderType.OPENAI_COMPATIBLE,
            baseUrl = server.url("/v1").toString().trimEnd('/'),
            modelId = "legacy-chat"
        )
        val provider = OpenAiCompatibleProvider(profile, apiKey = null, httpClient = OkHttpClient())
        val events = provider.streamChat(
            messages = listOf(AgentMessage(role = "user", content = "hi")),
            tools = emptyList(),
            reasoningEffort = "medium"
        ).toList()

        val text = events.filterIsInstance<LlmStreamEvent.TextDelta>().joinToString("") { it.text }
        assertEquals("retry_ok", text)

        val firstReqBody = server.takeRequest().body.readUtf8()
        val secondReqBody = server.takeRequest().body.readUtf8()
        assertTrue(firstReqBody.contains("\"reasoning_effort\":\"medium\""))
        assertTrue(!secondReqBody.contains("reasoning_effort"))
    }

    @Test
    fun streamChat_settlesAfterFinishReasonWithoutDone() = runTest {
        val firstChunk = """data: {"choices":[{"delta":{"content":"你好"},"finish_reason":"stop"}]}""" + "\n\n"
        val stalledTail = ": " + "k".repeat(200) + "\n\n"
        val fullBody = firstChunk + stalledTail
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/event-stream")
                .setChunkedBody(fullBody, firstChunk.toByteArray().size)
                .throttleBody(firstChunk.toByteArray().size.toLong(), 1, TimeUnit.SECONDS)
        )
        val profile = ModelProfile(
            id = "settle1",
            name = "Settle",
            type = ProviderType.OPENAI_COMPATIBLE,
            baseUrl = server.url("/v1").toString().trimEnd('/'),
            modelId = "settle-chat"
        )
        val provider = OpenAiCompatibleProvider(
            profile = profile,
            apiKey = null,
            httpClient = OkHttpClient(),
            finishSettleMs = 150L
        )
        val events = provider.streamChat(
            messages = listOf(AgentMessage(role = "user", content = "hi")),
            tools = emptyList()
        ).toList()

        val text = events.filterIsInstance<LlmStreamEvent.TextDelta>().joinToString("") { it.text }
        assertEquals("你好", text)
        assertTrue(events.none { it is LlmStreamEvent.Error })
        assertTrue(events.last() is LlmStreamEvent.Done)
    }

    @Test
    fun streamChat_treatsDisconnectAfterFinishReasonAsCompletion() = runTest {
        val sse = """data: {"choices":[{"delta":{"content":"已完成"},"finish_reason":"stop"}]}""" +
            "\n\n: " + "x".repeat(4000) + "\n\n"
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/event-stream")
                .setBody(sse)
                .setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY)
        )
        val profile = ModelProfile(
            id = "eof1",
            name = "Eof",
            type = ProviderType.OPENAI_COMPATIBLE,
            baseUrl = server.url("/v1").toString().trimEnd('/'),
            modelId = "eof-chat"
        )
        val provider = OpenAiCompatibleProvider(
            profile = profile,
            apiKey = null,
            httpClient = OkHttpClient(),
            finishSettleMs = 5_000L
        )
        val events = provider.streamChat(
            messages = listOf(AgentMessage(role = "user", content = "hi")),
            tools = emptyList()
        ).toList()

        val text = events.filterIsInstance<LlmStreamEvent.TextDelta>().joinToString("") { it.text }
        assertEquals("已完成", text)
        assertTrue(events.none { it is LlmStreamEvent.Error })
        assertTrue(events.last() is LlmStreamEvent.Done)
    }

    @Test
    fun streamChat_invalidBaseUrlEmitsConfigError() = runTest {
        val profile = ModelProfile(
            id = "bad1",
            name = "Bad",
            type = ProviderType.OPENAI_COMPATIBLE,
            baseUrl = "not a valid url",
            modelId = "bad-chat"
        )
        val provider = OpenAiCompatibleProvider(profile, apiKey = null, httpClient = OkHttpClient())
        val events = provider.streamChat(
            messages = listOf(AgentMessage(role = "user", content = "hi")),
            tools = emptyList()
        ).toList()

        val err = events.filterIsInstance<LlmStreamEvent.Error>().single()
        assertEquals("CONFIG_ERROR", err.code)
        assertTrue(!err.retryable)
    }

    @Test
    fun parseModelsMetadataResponse_extractsOpenRouterGeminiVllmAndEffortMetadata() {
        val profile = ModelProfile(
            id = "meta1",
            name = "Meta",
            type = ProviderType.OPENAI_COMPATIBLE,
            baseUrl = "https://api.example.com/v1",
            modelId = "test"
        )
        val provider = OpenAiCompatibleProvider(profile, apiKey = null, httpClient = OkHttpClient())
        val raw = """
            {
              "data": [
                {
                  "id": "anthropic/claude-opus-4.6",
                  "context_length": 200000,
                  "top_provider": {"context_length": 200000},
                  "supported_parameters": ["tools", "reasoning", "include_reasoning"],
                  "architecture": {"input_modalities": ["text", "image"]},
                  "supported_reasoning_efforts": ["off", "low", "medium", "high", "xhigh"]
                },
                {
                  "id": "google/gemini-2.5-flash",
                  "inputTokenLimit": 1048576,
                  "thinking": true
                },
                {
                  "id": "local/vllm-qwen3",
                  "max_model_len": 131072,
                  "capabilities": ["thinking", "tools", "vision"]
                },
                {
                  "id": "plain-no-think",
                  "context_window": 64000,
                  "supports_reasoning": false
                }
              ]
            }
        """.trimIndent()
        val parsed = provider.parseModelsMetadataResponse(raw).associateBy { it.id }
        val claude = parsed["anthropic/claude-opus-4.6"]!!
        assertEquals(200_000, claude.contextLength)
        assertEquals(true, claude.supportsReasoning)
        assertEquals(listOf("none", "low", "medium", "high", "xhigh"), claude.supportedReasoningEfforts)
        assertEquals(true, claude.supportsVision)
        assertEquals(true, claude.supportsToolCalling)

        val gemini = parsed["google/gemini-2.5-flash"]!!
        assertEquals(1_048_576, gemini.contextLength)
        assertEquals(true, gemini.supportsReasoning)

        val vllm = parsed["local/vllm-qwen3"]!!
        assertEquals(131_072, vllm.contextLength)
        assertEquals(true, vllm.supportsReasoning)
        assertEquals(true, vllm.supportsVision)
        assertEquals(true, vllm.supportsToolCalling)

        val plain = parsed["plain-no-think"]!!
        assertEquals(64_000, plain.contextLength)
        assertEquals(false, plain.supportsReasoning)
    }

    @Test
    fun buildChatRequestBody_whenToolsEmpty_serializesAssistantToolCallHistoryWithoutEmptyContent() {
        val profile = ModelProfile(
            id = "wrap1",
            name = "Wrap",
            type = ProviderType.OPENAI_COMPATIBLE,
            baseUrl = "https://example.com/v1",
            modelId = "kimi-k3.2-flash",
            capabilities = ModelCapabilities(supportsToolCalling = true)
        )
        val provider = OpenAiCompatibleProvider(profile, apiKey = null, httpClient = OkHttpClient())
        val messages = listOf(
            AgentMessage(role = "user", content = "帮我下个应用"),
            AgentMessage(
                role = "assistant",
                content = "",
                toolCalls = listOf(
                    ToolCallRequest(
                        id = "c1",
                        name = "web_browser",
                        argumentsJson = """{"action":"open","url":"https://github.com"}"""
                    )
                )
            ),
            AgentMessage(role = "tool", content = "", toolCallId = "c1", toolName = "web_browser")
        )
        val body = provider.buildChatRequestBody(
            messages = messages,
            tools = emptyList(),
            useNativeTools = false,
            stream = true
        )
        val encodedMessages = body["messages"] as kotlinx.serialization.json.JsonArray
        assertEquals(3, encodedMessages.size)
        for (elem in encodedMessages) {
            val obj = elem as kotlinx.serialization.json.JsonObject
            val content = obj["content"]!!.toString().trim('"')
            assertTrue("Message content must not be empty: $obj", content.isNotBlank())
        }
        val assistantMsg = encodedMessages[1].toString()
        assertTrue(assistantMsg.contains("web_browser"))
        assertTrue(assistantMsg.contains("https://github.com"))
    }

    @Test
    fun inlineThinkTagSplitter_handlesSplitTagsNonTagsAndUnclosedTail() {
        val splitter = InlineThinkTagSplitter()
        val events = mutableListOf<LlmStreamEvent>()
        listOf(
            "前言 ",
            "<th",
            "ink>先想一下",
            "a < b</th",
            "ink>\n\n正文开始",
            " <THOUGHT>第二段",
            "</thought>\n结尾 1 < 2 <div",
            ">hi</div>"
        ).forEach { chunk ->
            events += splitter.feed(chunk)
        }
        events += splitter.flush()

        val reasoning = events.filterIsInstance<LlmStreamEvent.ReasoningDelta>().joinToString("") { it.text }
        val text = events.filterIsInstance<LlmStreamEvent.TextDelta>().joinToString("") { it.text }
        assertEquals("先想一下a < b第二段", reasoning)
        assertEquals("前言 正文开始 结尾 1 < 2 <div>hi</div>", text)

        val unclosed = InlineThinkTagSplitter()
        val tailEvents = unclosed.feed("<think>未闭合思考") + unclosed.flush()
        assertEquals(
            "未闭合思考",
            tailEvents.filterIsInstance<LlmStreamEvent.ReasoningDelta>().joinToString("") { it.text }
        )
        assertTrue(tailEvents.none { it is LlmStreamEvent.TextDelta })
    }

    @Test
    fun streamChat_emitsToolCallStartedFirst_andSplitsInlineThinkTags() = runTest {
        val sseBody = buildString {
            appendLine("""data: {"choices":[{"delta":{"content":"<think>内联"}}]}""")
            appendLine()
            appendLine("""data: {"choices":[{"delta":{"content":"推理</think>\n\n准备调用"}}]}""")
            appendLine()
            appendLine("""data: {"choices":[{"delta":{"tool_calls":[{"index":0,"id":"c1","type":"function","function":{"name":"list_directory","arguments":"{}"}}]}}]}""")
            appendLine()
            appendLine("""data: {"choices":[{"delta":{},"finish_reason":"tool_calls"}]}""")
            appendLine()
            appendLine("data: [DONE]")
            appendLine()
        }
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/event-stream")
                .setBody(sseBody)
        )
        val profile = ModelProfile(
            id = "t_think",
            name = "ThinkTest",
            type = ProviderType.OPENAI_COMPATIBLE,
            baseUrl = server.url("/v1").toString().trimEnd('/'),
            modelId = "test-model",
            capabilities = ModelCapabilities(supportsToolCalling = true)
        )
        val provider = OpenAiCompatibleProvider(profile, apiKey = null, httpClient = OkHttpClient())
        val events = provider.streamChat(
            messages = listOf(AgentMessage(role = "user", content = "go")),
            tools = listOf(ToolDefinition("list_directory", "list", kotlinx.serialization.json.buildJsonObject {}))
        ).toList()

        assertEquals(
            "内联推理",
            events.filterIsInstance<LlmStreamEvent.ReasoningDelta>().joinToString("") { it.text }
        )
        assertEquals(
            "准备调用",
            events.filterIsInstance<LlmStreamEvent.TextDelta>().joinToString("") { it.text }
        )
        val startedIdx = events.indexOfFirst { it is LlmStreamEvent.ToolCallStarted }
        val completedIdx = events.indexOfFirst { it is LlmStreamEvent.ToolCallCompleted }
        assertTrue(startedIdx in 0 until completedIdx)
    }
}
