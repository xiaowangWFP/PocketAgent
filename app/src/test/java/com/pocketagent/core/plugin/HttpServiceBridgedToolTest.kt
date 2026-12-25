package com.pocketagent.core.plugin

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class HttpServiceBridgedToolTest {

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
    fun get_substitutesTemplateAndAppendsRemainingQueryParams() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"temp":22}"""))
        val service = HttpServicePlugin(
            id = "h1",
            name = "Weather",
            toolSlug = "weather",
            description = "Get weather",
            method = "GET",
            urlTemplate = server.url("/city/{{city}}").toString()
        )
        val tool = HttpServiceBridgedTool(service, "ext__weather", OkHttpClient()) { "tok-123456" }
        val res = tool.execute(buildJsonObject {
            put("city", "Shanghai")
            put("unit", "metric")
        })
        assertTrue(res.success)
        assertEquals("""{"temp":22}""", res.content)
        val req = server.takeRequest()
        assertEquals("GET", req.method)
        assertEquals("/city/Shanghai?unit=metric", req.path)
        assertEquals("Bearer tok-123456", req.getHeader("Authorization"))
    }

    @Test
    fun post_sendsJsonBodyAndSanitizesSecretOnError() = runTest {
        val secret = "webhook-secret-999"
        server.enqueue(MockResponse().setResponseCode(403).setBody("""{"msg":"bad $secret"}"""))
        val service = HttpServicePlugin(
            id = "h2",
            name = "Notify",
            toolSlug = "notify",
            description = "Push note",
            method = "POST",
            urlTemplate = server.url("/hook").toString(),
            authHeaderName = "X-Token"
        )
        val tool = HttpServiceBridgedTool(service, "ext__notify", OkHttpClient()) { secret }
        val res = tool.execute(buildJsonObject { put("title", "hi") })
        assertFalse(res.success)
        assertTrue(res.content.contains("403"))
        assertFalse(res.content.contains(secret))
        assertTrue(res.content.contains("***"))
        val req = server.takeRequest()
        assertEquals("POST", req.method)
        assertEquals(secret, req.getHeader("X-Token"))
        assertEquals("""{"title":"hi"}""", req.body.readUtf8())
    }
}
