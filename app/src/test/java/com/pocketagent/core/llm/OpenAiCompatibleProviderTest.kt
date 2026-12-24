package com.pocketagent.core.llm

import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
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
        server.shutdown()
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
}
