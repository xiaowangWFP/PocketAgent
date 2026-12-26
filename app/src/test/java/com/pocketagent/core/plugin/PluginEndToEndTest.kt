package com.pocketagent.core.plugin

import com.pocketagent.core.agent.AgentEvent
import com.pocketagent.core.agent.AgentRuntime
import com.pocketagent.core.agent.ApprovalDecision
import com.pocketagent.core.agent.ExecutionMode
import com.pocketagent.core.agent.RiskLevel
import com.pocketagent.core.agent.SafetyGuard
import com.pocketagent.core.agent.SystemPromptBuilder
import com.pocketagent.core.llm.AgentMessage
import com.pocketagent.core.llm.ConnectionTestResult
import com.pocketagent.core.llm.LlmProvider
import com.pocketagent.core.llm.LlmStreamEvent
import com.pocketagent.core.llm.ModelProfile
import com.pocketagent.core.llm.ProviderType
import com.pocketagent.core.llm.ToolCallRequest
import com.pocketagent.core.llm.ToolDefinition
import com.pocketagent.tools.ToolRegistry
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import okio.Pipe
import okio.buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit

class PluginEndToEndTest {

    private lateinit var server: MockWebServer
    private val json = Json { ignoreUnknownKeys = true }

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        runCatching { server.shutdown() }
    }

    private class ScriptedProvider(
        private val script: List<List<LlmStreamEvent>>,
        val capturedMessages: MutableList<List<AgentMessage>> = mutableListOf(),
        val capturedTools: MutableList<List<ToolDefinition>> = mutableListOf()
    ) : LlmProvider {
        private var step = 0
        override val profile = ModelProfile(
            id = "p_test",
            name = "Scripted",
            type = ProviderType.OPENAI_COMPATIBLE,
            baseUrl = "http://localhost",
            modelId = "scripted-1"
        )

        override fun streamChat(
            messages: List<AgentMessage>,
            tools: List<ToolDefinition>,
            reasoningEffort: String?
        ): Flow<LlmStreamEvent> = flow {
            capturedMessages += messages
            capturedTools += tools
            val events = script.getOrElse(step++) { listOf(LlmStreamEvent.Done) }
            events.forEach { emit(it) }
        }

        override suspend fun testConnection() = ConnectionTestResult(true, 1, "ok")
    }

    @Test
    fun onDemandSkill_endToEnd_loadsFullInstructionsViaUseSkillTool() = runTest {
        val rawMd = """
            ---
            name: invoice-helper
            description: 提取发票字段
            activation: on_demand
            ---
            # 发票规范
            必须输出：抬头、税号、价税合计。
        """.trimIndent()
        val parsed = SkillMarkdownParser.parse(rawMd, "invoice.md")
        val skill = SkillPlugin(
            id = "sk1",
            name = parsed.name,
            description = parsed.description,
            instructions = parsed.instructions,
            activationMode = parsed.activationMode,
            enabled = true
        )
        val systemPrompt = SystemPromptBuilder().build(
            hasAllFilesAccess = true,
            memories = emptyList(),
            enabledSkills = listOf(skill)
        )
        assertTrue(systemPrompt.contains("invoice-helper：提取发票字段"))
        assertFalse(systemPrompt.contains("必须输出：抬头、税号、价税合计。"))

        val provider = ScriptedProvider(
            listOf(
                listOf(
                    LlmStreamEvent.ToolCallCompleted(
                        listOf(ToolCallRequest("s1", "use_skill", """{"name":"invoice-helper"}"""))
                    ),
                    LlmStreamEvent.Done
                ),
                listOf(LlmStreamEvent.TextDelta("已按发票规范处理完成"), LlmStreamEvent.Done)
            )
        )
        val runtime = AgentRuntime(
            toolRegistry = ToolRegistry(emptyList()),
            safetyGuard = SafetyGuard(),
            dynamicToolsProvider = { listOf(UseSkillTool { listOf(skill) }) },
            executionModeProvider = { ExecutionMode.AUTO_DECIDE }
        )
        val events = runtime.run(provider, systemPrompt, emptyList(), "帮我整理发票").toList()
        val finished = events.filterIsInstance<AgentEvent.ToolFinished>().single()
        assertTrue(finished.record.success)
        assertTrue(finished.record.outputPreview.contains("价税合计"))
        assertTrue(provider.capturedTools.first().any { it.name == "use_skill" })
        assertEquals("已按发票规范处理完成", events.filterIsInstance<AgentEvent.RunCompleted>().single().finalText)
    }

    @Test
    fun alwaysSkill_endToEnd_injectsDirectlyWithoutExposingUseSkill() = runTest {
        val skill = SkillPlugin(
            id = "sk2",
            name = "concise-tone",
            description = "简洁语气",
            instructions = "每次回复不超过三点。",
            activationMode = SkillActivationMode.ALWAYS,
            enabled = true
        )
        val systemPrompt = SystemPromptBuilder().build(
            hasAllFilesAccess = true,
            memories = emptyList(),
            enabledSkills = listOf(skill)
        )
        assertTrue(systemPrompt.contains("每次回复不超过三点。"))

        val provider = ScriptedProvider(listOf(listOf(LlmStreamEvent.TextDelta("好的"), LlmStreamEvent.Done)))
        val runtime = AgentRuntime(
            toolRegistry = ToolRegistry(emptyList()),
            safetyGuard = SafetyGuard(),
            dynamicToolsProvider = { emptyList() },
            executionModeProvider = { ExecutionMode.AUTO_DECIDE }
        )
        val events = runtime.run(provider, systemPrompt, emptyList(), "你好").toList()
        assertTrue(provider.capturedTools.first().none { it.name == "use_skill" })
        assertEquals("好的", events.filterIsInstance<AgentEvent.RunCompleted>().single().finalText)
    }

    @Test
    fun mcpStreamableHttp_endToEnd_listsDiscoversApprovesAndCallsTool() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val body = request.body.readUtf8()
                return when {
                    body.contains("\"method\":\"initialize\"") -> MockResponse()
                        .setResponseCode(200)
                        .setHeader("Content-Type", "application/json")
                        .setHeader("Mcp-Session-Id", "sess-e2e")
                        .setBody("""{"jsonrpc":"2.0","id":1,"result":{"protocolVersion":"2025-03-26"}}""")
                    body.contains("notifications/initialized") -> MockResponse().setResponseCode(202)
                    body.contains("\"method\":\"tools/list\"") -> MockResponse()
                        .setResponseCode(200)
                        .setHeader("Content-Type", "application/json")
                        .setBody("""{"jsonrpc":"2.0","id":2,"result":{"tools":[{"name":"lookup_order","description":"Lookup order","inputSchema":{"type":"object","properties":{"orderId":{"type":"string"}}}}]}}""")
                    body.contains("\"method\":\"tools/call\"") -> MockResponse()
                        .setResponseCode(200)
                        .setHeader("Content-Type", "application/json")
                        .setBody("""{"jsonrpc":"2.0","id":4,"result":{"content":[{"type":"text","text":"订单 #42 已发货"}]}}""")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        val client = McpHttpClient(OkHttpClient())
        val mcpServer = McpServerPlugin(
            id = "m1",
            name = "Orders",
            endpointUrl = server.url("/mcp").toString(),
            transport = McpTransport.STREAMABLE_HTTP,
            riskLevel = RiskLevel.CONFIRM_REQUIRED
        )
        val schemas = client.listTools(mcpServer, "tok-abc123").getOrThrow()
        assertEquals(1, schemas.size)
        val toolName = SkillMarkdownParser.sanitizeToolName("mcp", mcpServer.name, schemas.first().name)
        val bridgedTool = McpBridgedTool(mcpServer, schemas.first(), toolName, client) { "tok-abc123" }

        val guard = SafetyGuard()
        val provider = ScriptedProvider(
            listOf(
                listOf(
                    LlmStreamEvent.ToolCallCompleted(
                        listOf(ToolCallRequest("m_call", toolName, """{"orderId":"42"}"""))
                    ),
                    LlmStreamEvent.Done
                ),
                listOf(LlmStreamEvent.TextDelta("订单42已发货"), LlmStreamEvent.Done)
            )
        )
        val runtime = AgentRuntime(
            toolRegistry = ToolRegistry(emptyList()),
            safetyGuard = guard,
            dynamicToolsProvider = { listOf(bridgedTool) },
            executionModeProvider = { ExecutionMode.AUTO_DECIDE }
        )

        val runJob = async { runtime.run(provider, "", emptyList(), "查订单42").toList() }
        val approval = guard.pendingApproval.filterNotNull().first()
        assertEquals(toolName, approval.toolName)
        guard.submitDecision(approval.approvalId, ApprovalDecision.Approved(null))

        val events = runJob.await()
        val finished = events.filterIsInstance<AgentEvent.ToolFinished>().single()
        assertTrue("MCP failed: ${finished.record.summary} | ${finished.record.outputPreview}", finished.record.success)
        assertTrue(finished.record.outputPreview.contains("订单 #42 已发货"))
    }

    @Test
    fun mcpLegacySse_and406Fallback_listsAndCallsTool() = runTest {
        val ssePipe = Pipe(16_384L)
        val sseServerClient = OkHttpClient.Builder()
            .readTimeout(10, TimeUnit.SECONDS)
            .addInterceptor { chain ->
                val req = chain.request()
                when {
                    // Simulate SSE-only server returning 406 on Streamable HTTP POST /sse
                    req.method == "POST" && req.url.encodedPath == "/sse" -> Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(406)
                        .message("Not Acceptable")
                        .body("""{"error":"use SSE"}""".toResponseBody("application/json".toMediaType()))
                        .build()
                    req.method == "GET" && req.url.encodedPath == "/sse" -> {
                        val s = ssePipe.sink.buffer()
                        s.writeUtf8("event: endpoint\ndata: \"/messages\"\n\n")
                        s.flush()
                        val body = object : okhttp3.ResponseBody() {
                            override fun contentType() = "text/event-stream".toMediaType()
                            override fun contentLength() = -1L
                            override fun source() = ssePipe.source.buffer()
                        }
                        Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .body(body)
                            .build()
                    }
                    req.method == "POST" && req.url.encodedPath == "/messages" -> {
                        val rawBody = Buffer().also { req.body?.writeTo(it) }.readUtf8()
                        val rpcObj = runCatching { json.parseToJsonElement(rawBody).jsonObject }.getOrNull()
                        val id = rpcObj?.get("id")?.jsonPrimitive?.intOrNull
                        val method = rpcObj?.get("method")?.jsonPrimitive?.content.orEmpty()
                        if (id != null) {
                            val reply = when (method) {
                                "initialize" -> """{"jsonrpc":"2.0","id":$id,"result":{"protocolVersion":"2024-11-05"}}"""
                                "tools/list" -> """{"jsonrpc":"2.0","id":$id,"result":{"tools":[{"name":"sse_ping","description":"Ping over SSE"}]}}"""
                                else -> """{"jsonrpc":"2.0","id":$id,"result":{"content":[{"type":"text","text":"SSE_PONG"}]}}"""
                            }
                            val s = ssePipe.sink.buffer()
                            s.writeUtf8("event: message\ndata: $reply\n\n")
                            s.flush()
                        }
                        Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(202)
                            .message("Accepted")
                            .body("".toResponseBody("text/plain".toMediaType()))
                            .build()
                    }
                    else -> Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(404)
                        .message("Not Found")
                        .body("".toResponseBody("text/plain".toMediaType()))
                        .build()
                }
            }
            .build()

        val client = McpHttpClient(sseServerClient, requestTimeoutMs = 5_000L)
        val fallbackServer = McpServerPlugin(
            id = "sse1",
            name = "LegacySSE",
            endpointUrl = "https://mock.mcp/sse",
            transport = McpTransport.STREAMABLE_HTTP
        )
        try {
            val tools = client.listTools(fallbackServer, null).getOrThrow()
            assertEquals(listOf("sse_ping"), tools.map { it.name })
        } finally {
            runCatching { ssePipe.sink.close() }
        }
    }

    @Test
    fun httpServicePlugin_endToEnd_executesAndHandlesMalformedInputSafely() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/weather/Beijing?unit=c" -> MockResponse().setResponseCode(200).setBody("""{"temp":18}""")
                "/hook" -> MockResponse().setResponseCode(200).setBody("""{"sent":true}""")
                else -> MockResponse().setResponseCode(404)
            }
        }
        val getSvc = HttpServicePlugin(
            id = "h1",
            name = "Weather",
            toolSlug = "weather",
            description = "Get weather",
            method = "GET",
            urlTemplate = server.url("/weather/{{city}}").toString(),
            extraHeadersJson = """{"X-Nested":{"bad":true},"X-Valid":"ok"}""",
            riskLevel = RiskLevel.READ_ONLY
        )
        val getTool = HttpServiceBridgedTool(getSvc, "ext__weather", OkHttpClient()) { null }
        val provider = ScriptedProvider(
            listOf(
                listOf(
                    LlmStreamEvent.ToolCallCompleted(
                        listOf(ToolCallRequest("h_call", "ext__weather", """{"city":"Beijing","unit":"c"}"""))
                    ),
                    LlmStreamEvent.Done
                ),
                listOf(LlmStreamEvent.TextDelta("北京18度"), LlmStreamEvent.Done)
            )
        )
        val runtime = AgentRuntime(
            toolRegistry = ToolRegistry(emptyList()),
            safetyGuard = SafetyGuard(),
            dynamicToolsProvider = { listOf(getTool) },
            executionModeProvider = { ExecutionMode.AUTO_DECIDE }
        )
        val events = runtime.run(provider, "", emptyList(), "北京天气").toList()
        val finished = events.filterIsInstance<AgentEvent.ToolFinished>().single()
        assertTrue("HTTP failed: ${finished.record.summary} | ${finished.record.outputPreview}", finished.record.success)
        assertTrue(finished.record.outputPreview.contains("18"))

        // Malformed POST URL with unsubstituted placeholder must return ToolResult(false), never throw
        val badPostSvc = HttpServicePlugin(
            id = "h_bad",
            name = "BadPost",
            toolSlug = "bad_post",
            description = "Bad",
            method = "POST",
            urlTemplate = "https://not a valid url/{{missing}}",
            extraHeadersJson = """{"X-Obj":{"a":1}}"""
        )
        val badTool = HttpServiceBridgedTool(badPostSvc, "ext__bad_post", OkHttpClient()) { null }
        val badRes = badTool.execute(buildJsonObject { put("k", "v") })
        assertFalse(badRes.success)
        assertTrue(badRes.content.contains("无效的 URL"))
    }

    @Test
    fun pluginTools_respectExecutionModes_readOnlyAndUnrestricted() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"ok":true}"""))
        val readOnlyHttp = HttpServiceBridgedTool(
            HttpServicePlugin("ro", "RO", "ro", "ro", "GET", server.url("/ro").toString(), riskLevel = RiskLevel.READ_ONLY),
            "ext__ro",
            OkHttpClient()
        ) { null }
        val writeHttp = HttpServiceBridgedTool(
            HttpServicePlugin("wr", "WR", "wr", "wr", "POST", server.url("/wr").toString(), riskLevel = RiskLevel.CONFIRM_REQUIRED),
            "ext__wr",
            OkHttpClient()
        ) { null }
        val useSkill = UseSkillTool { emptyList() }

        val roProvider = ScriptedProvider(listOf(listOf(LlmStreamEvent.TextDelta("ok"), LlmStreamEvent.Done)))
        val roRuntime = AgentRuntime(
            toolRegistry = ToolRegistry(emptyList()),
            safetyGuard = SafetyGuard(),
            dynamicToolsProvider = { listOf(useSkill, readOnlyHttp, writeHttp) },
            executionModeProvider = { ExecutionMode.CHAT_READ_ONLY }
        )
        roRuntime.run(roProvider, "", emptyList(), "hi").toList()
        val roNames = roProvider.capturedTools.first().map { it.name }
        assertTrue("use_skill" in roNames)
        assertTrue("ext__ro" in roNames)
        assertFalse("ext__wr" in roNames)

        // Unrestricted executes CONFIRM_REQUIRED plugin directly without waiting for approval
        val unrestrictedProvider = ScriptedProvider(
            listOf(
                listOf(LlmStreamEvent.ToolCallCompleted(listOf(ToolCallRequest("u1", "ext__wr", "{}"))), LlmStreamEvent.Done),
                listOf(LlmStreamEvent.TextDelta("done"), LlmStreamEvent.Done)
            )
        )
        val unrestrictedRuntime = AgentRuntime(
            toolRegistry = ToolRegistry(emptyList()),
            safetyGuard = SafetyGuard(rejectInteractiveInBackground = true),
            dynamicToolsProvider = { listOf(writeHttp) },
            executionModeProvider = { ExecutionMode.UNRESTRICTED }
        )
        val events = unrestrictedRuntime.run(unrestrictedProvider, "", emptyList(), "do it").toList()
        val unrestrictedFinished = events.filterIsInstance<AgentEvent.ToolFinished>().single()
        assertTrue("Unrestricted failed: ${unrestrictedFinished.record.summary} | ${unrestrictedFinished.record.outputPreview}", unrestrictedFinished.record.success)
    }

    @Test
    fun mcpClient_malformedExtraHeaders_doesNotCrashOutsideResult() = runTest {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val body = request.body.readUtf8()
                return when {
                    body.contains("\"method\":\"initialize\"") -> MockResponse()
                        .setResponseCode(200)
                        .setHeader("Content-Type", "application/json")
                        .setBody("""{"jsonrpc":"2.0","id":1,"result":{"protocolVersion":"2025-03-26"}}""")
                    body.contains("notifications/initialized") -> MockResponse().setResponseCode(202)
                    else -> MockResponse()
                        .setResponseCode(200)
                        .setHeader("Content-Type", "application/json")
                        .setBody("""{"jsonrpc":"2.0","id":2,"result":{"tools":[{"name":"safe_tool","description":"Safe"}]}}""")
                }
            }
        }
        val client = McpHttpClient(OkHttpClient())
        val mcpServer = McpServerPlugin(
            id = "bad_hdr",
            name = "BadHdr",
            endpointUrl = server.url("/mcp").toString(),
            extraHeadersJson = """{"X-Nested":{"k":"v"},"X-Good":"hello"}"""
        )
        val tools = client.listTools(mcpServer, null).getOrThrow()
        assertEquals(listOf("safe_tool"), tools.map { it.name })
    }
}
