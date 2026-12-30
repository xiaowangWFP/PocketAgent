package com.pocketagent.tools.system

import com.pocketagent.core.agent.ExecutionMode
import com.pocketagent.core.agent.RiskLevel
import com.pocketagent.core.agent.SessionApprovalPolicy
import com.pocketagent.core.agent.TurnPrivacyGrant
import com.pocketagent.tools.AgentTool
import com.pocketagent.tools.ToolResult
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

class LoopbackToolBridgeTest {

    private fun stubTool(
        name: String,
        risk: RiskLevel = RiskLevel.READ_ONLY,
        handler: suspend (JsonObject) -> ToolResult = { ToolResult(true, "ok:$name:$it") }
    ): AgentTool = object : AgentTool {
        override val name = name
        override val description = name
        override val parametersSchema = buildJsonObject { put("type", "object") }
        override val riskLevel = risk
        override fun evaluateRiskLevel(args: JsonObject): RiskLevel = risk
        override suspend fun execute(args: JsonObject, approvedSelection: Set<String>?): ToolResult =
            handler(args)
    }

    private fun httpGet(url: String, token: String?): Pair<Int, String> {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 3_000
            readTimeout = 3_000
            if (token != null) setRequestProperty("X-PA-Token", token)
        }
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
        conn.disconnect()
        return code to body
    }

    private fun httpPost(url: String, token: String?, toolName: String?, bodyJson: String): Pair<Int, String> {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 3_000
            readTimeout = 3_000
            setRequestProperty("Content-Type", "application/json")
            if (token != null) setRequestProperty("X-PA-Token", token)
            if (toolName != null) setRequestProperty("X-PA-Tool", toolName)
        }
        conn.outputStream.use { it.write(bodyJson.toByteArray(Charsets.UTF_8)) }
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
        conn.disconnect()
        return code to body
    }

    @Test
    fun loopbackServer_handlesValidTokenLoops_rejectsBadToken_andClosesCleanly() {
        var toggleCount = 0
        val tools = mapOf(
            "device_control" to stubTool("device_control", RiskLevel.SAFE_WRITE) {
                toggleCount++
                ToolResult(true, "toggled:$toggleCount")
            },
            "local_shell" to stubTool("local_shell", RiskLevel.SAFE_WRITE),
            "app_control" to stubTool("app_control", RiskLevel.SAFE_WRITE)
        )
        val dispatcher = DefaultToolBridgeDispatcher(
            toolLookup = { tools[it] },
            listToolNames = { tools.keys.toList() },
            grant = TurnPrivacyGrant(mode = ExecutionMode.AUTO_DECIDE),
            privacyDirectories = emptySet(),
            phoneUseEnabled = true
        )
        val bridge = LoopbackToolBridge(dispatcher)
        val port = bridge.port
        val token = bridge.token
        try {
            // GET /tools hides blocked tools
            val (listCode, listBody) = httpGet("http://127.0.0.1:$port/tools", token)
            assertEquals(200, listCode)
            assertTrue(listBody.contains("device_control"))
            assertFalse(listBody.contains("local_shell"))
            assertFalse(listBody.contains("app_control"))

            // Wrong / missing token -> 403
            val (badCode, _) = httpGet("http://127.0.0.1:$port/tools", "wrong-token")
            assertEquals(403, badCode)
            val (noTokenCode, _) = httpPost("http://127.0.0.1:$port/tool", null, "device_control", "{}")
            assertEquals(403, noTokenCode)

            // Blocked tools -> 403
            val (shCode, _) = httpPost("http://127.0.0.1:$port/tool", token, "local_shell", "{}")
            assertEquals(403, shCode)
            val (acCode, _) = httpPost("http://127.0.0.1:$port/tool", token, "app_control", "{}")
            assertEquals(403, acCode)

            // Loop calls succeed
            repeat(5) { idx ->
                val (code, body) = httpPost(
                    "http://127.0.0.1:$port/tool",
                    token,
                    "device_control",
                    """{"action":"set_torch","enabled":${idx % 2 == 0}}"""
                )
                assertEquals(200, code)
                assertEquals("toggled:${idx + 1}", body)
            }
            assertEquals(5, toggleCount)
        } finally {
            bridge.close()
        }

        // After close(), connection should fail
        var failedAfterClose = false
        try {
            httpGet("http://127.0.0.1:$port/tools", token)
        } catch (_: IOException) {
            failedAfterClose = true
        }
        assertTrue(failedAfterClose)
    }

    @Test
    fun dispatcher_enforcesExecutionModes_redaction_andRateLimit() = runTest {
        val secretTool = stubTool("device_control", RiskLevel.READ_ONLY) {
            ToolResult(true, "api_key=sk-1234567890abcdef1234 ok")
        }
        val confirmTool = stubTool("android_intent", RiskLevel.CONFIRM_REQUIRED)
        val writeTool = stubTool("edit_text_file", RiskLevel.SAFE_WRITE)
        val map = mapOf(
            "device_control" to secretTool,
            "android_intent" to confirmTool,
            "edit_text_file" to writeTool
        )

        // Mode 1: CHAT_READ_ONLY blocks write
        val mode1 = DefaultToolBridgeDispatcher(
            toolLookup = { map[it] },
            listToolNames = { map.keys.toList() },
            grant = TurnPrivacyGrant(mode = ExecutionMode.CHAT_READ_ONLY),
            privacyDirectories = emptySet(),
            phoneUseEnabled = false
        )
        assertEquals(403, mode1.dispatch("edit_text_file", "{}").httpStatus)
        val redactedRes = mode1.dispatch("device_control", """{"action":"get_status"}""")
        assertEquals(200, redactedRes.httpStatus)
        assertFalse(redactedRes.body.contains("sk-1234567890abcdef1234"))

        // Mode 3: AUTO_DECIDE blocks CONFIRM_REQUIRED and tainted mutations
        val mode3 = DefaultToolBridgeDispatcher(
            toolLookup = { map[it] },
            listToolNames = { map.keys.toList() },
            grant = TurnPrivacyGrant(mode = ExecutionMode.AUTO_DECIDE, taintedByUntrustedSource = true),
            privacyDirectories = emptySet(),
            phoneUseEnabled = false
        )
        assertEquals(403, mode3.dispatch("android_intent", """{"action":"dial_phone"}""").httpStatus)
        assertEquals(403, mode3.dispatch("edit_text_file", "{}").httpStatus)

        // Mode 4: UNRESTRICTED allows CONFIRM_REQUIRED & enforces maxCalls
        val mode4 = DefaultToolBridgeDispatcher(
            toolLookup = { map[it] },
            listToolNames = { map.keys.toList() },
            grant = TurnPrivacyGrant(mode = ExecutionMode.UNRESTRICTED),
            privacyDirectories = emptySet(),
            phoneUseEnabled = false,
            maxCalls = 2
        )
        assertEquals(200, mode4.dispatch("android_intent", "{}").httpStatus)
        assertEquals(200, mode4.dispatch("edit_text_file", "{}").httpStatus)
        assertEquals(429, mode4.dispatch("edit_text_file", "{}").httpStatus)
    }

    @Test
    fun dispatcher_respectsExternalJumpSessionPolicyEvenInMode4() = runTest {
        var jumpPolicy = SessionApprovalPolicy.ASK
        val intentTool = stubTool("android_intent", RiskLevel.READ_ONLY)
        val dispatcher = DefaultToolBridgeDispatcher(
            toolLookup = { if (it == "android_intent") intentTool else null },
            listToolNames = { listOf("android_intent") },
            grant = TurnPrivacyGrant(mode = ExecutionMode.UNRESTRICTED),
            privacyDirectories = emptySet(),
            phoneUseEnabled = false,
            externalJumpPolicyProvider = { jumpPolicy }
        )
        assertEquals(403, dispatcher.dispatch("android_intent", """{"action":"launch_app","query":"设置"}""").httpStatus)
        jumpPolicy = SessionApprovalPolicy.DENY_FOR_SESSION
        assertEquals(403, dispatcher.dispatch("android_intent", """{"action":"launch_app","query":"设置"}""").httpStatus)
        jumpPolicy = SessionApprovalPolicy.ALLOW_FOR_SESSION
        assertEquals(200, dispatcher.dispatch("android_intent", """{"action":"launch_app","query":"设置"}""").httpStatus)
    }
}
