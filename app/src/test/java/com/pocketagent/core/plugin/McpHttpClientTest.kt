package com.pocketagent.core.plugin

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class McpHttpClientTest {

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
    fun streamableHttp_listsToolsAndCallsToolWithSessionId() = runTest {
        val seenSessions = mutableListOf<String?>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                assertEquals("Bearer secret-token-12345", request.getHeader("Authorization"))
                seenSessions += request.getHeader("Mcp-Session-Id")
                val body = request.body.readUtf8()
                return when {
                    body.contains("\"method\":\"initialize\"") -> MockResponse()
                        .setResponseCode(200)
                        .setHeader("Content-Type", "application/json")
                        .setHeader("Mcp-Session-Id", "sess-abc")
                        .setBody("""{"jsonrpc":"2.0","id":1,"result":{"protocolVersion":"2025-03-26","capabilities":{"tools":{}}}}""")
                    body.contains("notifications/initialized") -> MockResponse().setResponseCode(202)
                    body.contains("\"method\":\"tools/list\"") -> MockResponse()
                        .setResponseCode(200)
                        .setHeader("Content-Type", "application/json")
                        .setBody("""{"jsonrpc":"2.0","id":2,"result":{"tools":[{"name":"echo","description":"Echo text","inputSchema":{"type":"object","properties":{"text":{"type":"string"}}}}]}}""")
                    body.contains("\"method\":\"tools/call\"") -> MockResponse()
                        .setResponseCode(200)
                        .setHeader("Content-Type", "text/event-stream")
                        .setBody("event: message\ndata: {\"jsonrpc\":\"2.0\",\"id\":4,\"result\":{\"content\":[{\"type\":\"text\",\"text\":\"ECHO: hello\"}]}}\n\n")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val client = McpHttpClient(OkHttpClient())
        val mcpServer = McpServerPlugin(
            id = "s1",
            name = "DemoMCP",
            endpointUrl = server.url("/mcp").toString(),
            transport = McpTransport.STREAMABLE_HTTP
        )

        val tools = client.listTools(mcpServer, "secret-token-12345").getOrThrow()
        assertEquals(1, tools.size)
        assertEquals("echo", tools[0].name)
        assertTrue(seenSessions.contains("sess-abc"))

        val callResult = client.callTool(
            server = mcpServer,
            authSecret = "secret-token-12345",
            toolName = "echo",
            arguments = buildJsonObject { put("text", "hello") }
        ).getOrThrow()
        assertEquals("ECHO: hello", callResult)
    }

    @Test
    fun streamableHttp_sanitizesAuthSecretOn401() = runTest {
        val secret = "super-secret-mcp-key"
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = MockResponse()
                .setResponseCode(401)
                .setBody("""{"error":"Rejected token $secret"}""")
        }
        val client = McpHttpClient(OkHttpClient())
        val mcpServer = McpServerPlugin(
            id = "s2",
            name = "AuthMCP",
            endpointUrl = server.url("/mcp").toString()
        )
        val res = client.listTools(mcpServer, secret)
        assertTrue(res.isFailure)
        val msg = res.exceptionOrNull()?.message.orEmpty()
        assertTrue(msg.contains("401"))
        assertFalse(msg.contains(secret))
        assertTrue(msg.contains("***"))
    }

    @Test
    fun streamableHttp_sseResponseMatchesRpcId() = runTest {
        val step = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val n = step.incrementAndGet()
                return when (n) {
                    1 -> MockResponse()
                        .setResponseCode(200)
                        .setHeader("Content-Type", "text/event-stream")
                        .setBody("data: {\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{\"protocolVersion\":\"2025-03-26\"}}\n\n")
                    2 -> MockResponse().setResponseCode(202)
                    else -> MockResponse()
                        .setResponseCode(200)
                        .setHeader("Content-Type", "text/event-stream")
                        .setBody(
                            "data: {\"jsonrpc\":\"2.0\",\"method\":\"notifications/progress\",\"params\":{\"progress\":1}}\n\n" +
                                "data: {\"jsonrpc\":\"2.0\",\"id\":2,\"result\":{\"tools\":[{\"name\":\"ping\",\"description\":\"Ping\"}]}}\n\n"
                        )
                }
            }
        }
        val client = McpHttpClient(OkHttpClient())
        val mcpServer = McpServerPlugin(
            id = "s3",
            name = "SseResp",
            endpointUrl = server.url("/mcp").toString(),
            transport = McpTransport.STREAMABLE_HTTP
        )
        val tools = client.listTools(mcpServer, null).getOrThrow()
        assertEquals(listOf("ping"), tools.map { it.name })
    }
}
