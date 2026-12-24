package com.pocketagent.core.llm

import com.pocketagent.core.agent.AgentEvent
import com.pocketagent.core.agent.AgentRuntime
import com.pocketagent.core.agent.RiskLevel
import com.pocketagent.core.agent.SafetyGuard
import com.pocketagent.tools.AgentTool
import com.pocketagent.tools.ToolRegistry
import com.pocketagent.tools.ToolResult
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class LocalOnDeviceProviderTest {

    private class FakeLocalBackend(
        private val responses: List<List<String>>
    ) : LocalInferenceBackend {
        private var turn = 0
        override val runtimeState: StateFlow<LocalRuntimeState> =
            MutableStateFlow(LocalRuntimeState.Idle)

        override fun streamGenerate(
            modelPath: String,
            systemPrompt: String,
            userPrompt: String,
            temperature: Float,
            maxTokens: Int
        ): Flow<String> = flow {
            val chunks = responses.getOrElse(turn++) { emptyList() }
            chunks.forEach { emit(it) }
        }

        override suspend fun testModel(modelPath: String): ConnectionTestResult =
            ConnectionTestResult(true, 10L, "ok")

        override fun release(reason: String) = Unit
    }

    @Test
    fun streamChat_missingModelFile_emitsUnavailableError() = runTest {
        val profile = ModelProfile(
            id = "local_missing",
            name = "本地",
            type = ProviderType.LOCAL_ON_DEVICE,
            modelId = "missing.litertlm",
            localModelPath = "/nonexistent/path/model.litertlm"
        )
        val provider = LocalOnDeviceProvider(profile, FakeLocalBackend(emptyList()))
        val events = provider.streamChat(
            listOf(AgentMessage(role = "user", content = "hi")),
            emptyList()
        ).toList()

        val err = events.filterIsInstance<LlmStreamEvent.Error>().single()
        assertEquals("LOCAL_MODEL_UNAVAILABLE", err.code)
    }

    @Test
    fun streamChat_validFileStreamsTextAndDone() = runTest {
        val tmp = File.createTempFile("pocket_local_test", ".litertlm").apply {
            writeText("dummy model bytes")
            deleteOnExit()
        }
        val profile = ModelProfile(
            id = "local_ok",
            name = "本地",
            type = ProviderType.LOCAL_ON_DEVICE,
            modelId = tmp.name,
            localModelPath = tmp.absolutePath
        )
        val provider = LocalOnDeviceProvider(
            profile,
            FakeLocalBackend(listOf(listOf("你好，", "我是端侧模型。")))
        )
        val events = provider.streamChat(
            listOf(AgentMessage(role = "user", content = "你是谁")),
            emptyList()
        ).toList()

        val text = events.filterIsInstance<LlmStreamEvent.TextDelta>().joinToString("") { it.text }
        assertEquals("你好，我是端侧模型。", text)
        assertTrue(events.last() is LlmStreamEvent.Done)
    }

    @Test
    fun localProvider_withAgentRuntime_executesToolCallFallbackLoop() = runTest {
        val tmp = File.createTempFile("pocket_local_tool", ".litertlm").apply {
            writeText("dummy model bytes")
            deleteOnExit()
        }
        val profile = ModelProfile(
            id = "local_tool",
            name = "本地",
            type = ProviderType.LOCAL_ON_DEVICE,
            modelId = tmp.name,
            localModelPath = tmp.absolutePath,
            capabilities = ModelCapabilities(supportsToolCalling = false, maxContextTokens = 4_096)
        )
        val backend = FakeLocalBackend(
            listOf(
                listOf("<tool_call>{\"name\":\"ping\",\"arguments\":{}}</tool_call>"),
                listOf("工具已完成：pong")
            )
        )
        val provider = LocalOnDeviceProvider(profile, backend)
        val pingTool = object : AgentTool {
            override val name = "ping"
            override val description = "ping"
            override val riskLevel = RiskLevel.READ_ONLY
            override val parametersSchema: JsonObject = buildJsonObject { put("type", "object") }
            override suspend fun execute(args: JsonObject, approvedSelection: Set<String>?): ToolResult =
                ToolResult(true, "pong")
        }
        val runtime = AgentRuntime(ToolRegistry(listOf(pingTool)), SafetyGuard())
        val events = runtime.run(provider, "sys", emptyList(), "测一下").toList()

        val completed = events.filterIsInstance<AgentEvent.RunCompleted>().single()
        assertEquals(1, completed.toolSteps.size)
        assertEquals("ping", completed.toolSteps.first().toolName)
        assertEquals("工具已完成：pong", completed.finalText)
    }

    @Test
    fun privacyDirectoryMatch_detectsFullRelativeAndLeafNames() {
        val dirs = setOf("/storage/emulated/0/Documents/证件", "/storage/emulated/0/Download/财务")
        assertNotNull(ModelRouter.matchPrivacyDirectoryInPrompt("看看 Documents/证件 里有什么", dirs))
        assertNotNull(ModelRouter.matchPrivacyDirectoryInPrompt("总结财务报表", dirs))
        assertNotNull(ModelRouter.matchPrivacyDirectoryInPrompt("读取 /storage/emulated/0/Documents/证件/id.pdf", dirs))
        assertNull(ModelRouter.matchPrivacyDirectoryInPrompt("今天天气怎么样", dirs))
    }
}
