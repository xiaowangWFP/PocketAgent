package com.pocketagent.core.agent

import com.pocketagent.core.llm.AgentMessage
import com.pocketagent.core.llm.ConnectionTestResult
import com.pocketagent.core.llm.LlmProvider
import com.pocketagent.core.llm.LlmStreamEvent
import com.pocketagent.core.llm.ModelCapabilities
import com.pocketagent.core.llm.ModelProfile
import com.pocketagent.core.llm.ProviderType
import com.pocketagent.core.llm.ToolCallRequest
import com.pocketagent.core.llm.ToolDefinition
import com.pocketagent.tools.AgentTool
import com.pocketagent.tools.ToolRegistry
import com.pocketagent.tools.ToolResult
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentRuntimeTest {

    private class FakeProvider(
        private val script: List<List<LlmStreamEvent>>
    ) : LlmProvider {
        private var turn = 0
        override val profile = ModelProfile(
            id = "fake",
            name = "Fake",
            type = ProviderType.OPENAI_COMPATIBLE,
            baseUrl = "http://localhost",
            modelId = "fake-1"
        )

        override fun streamChat(
            messages: List<AgentMessage>,
            tools: List<ToolDefinition>,
            reasoningEffort: String?
        ): Flow<LlmStreamEvent> = flow {
            val events = script.getOrElse(turn++) { listOf(LlmStreamEvent.Done) }
            events.forEach { emit(it) }
        }

        override suspend fun testConnection() = ConnectionTestResult(true, 1, "ok")
    }

    private class DummyTool(
        override val name: String,
        override val riskLevel: RiskLevel,
        private val handler: (JsonObject, Set<String>?) -> ToolResult
    ) : AgentTool {
        override val description = "dummy"
        override val parametersSchema: JsonObject = buildJsonObject { put("type", "object") }
        override fun buildApprovalPreview(args: JsonObject): List<DiffPreview> =
            listOf(DiffPreview("a", "MOVE", "srcA", "dstA"), DiffPreview("b", "TRASH", "srcB", "trash"))
        override suspend fun execute(args: JsonObject, approvedSelection: Set<String>?): ToolResult =
            handler(args, approvedSelection)
    }

    @Test
    fun circuitBreaker_stopsAfterThreeIdenticalCalls() = runTest {
        val repeatedCall = LlmStreamEvent.ToolCallCompleted(
            listOf(ToolCallRequest("id", "ping", """{"x":1}"""))
        )
        val provider = FakeProvider(
            listOf(
                listOf(repeatedCall, LlmStreamEvent.Done),
                listOf(repeatedCall, LlmStreamEvent.Done),
                listOf(repeatedCall, LlmStreamEvent.Done)
            )
        )
        val runtime = AgentRuntime(
            toolRegistry = ToolRegistry(listOf(DummyTool("ping", RiskLevel.READ_ONLY) { _, _ -> ToolResult(true, "pong") })),
            safetyGuard = SafetyGuard(),
            config = AgentRunConfig(maxSteps = 10, repeatCallThreshold = 3)
        )
        val events = runtime.run(provider, "sys", emptyList(), "go").toList()
        val err = events.filterIsInstance<AgentEvent.RunError>().single()
        assertEquals("LOOP_BREAKER", err.code)
    }

    @Test
    fun maxSteps_stopsRunawayLoop() = runTest {
        val script = (1..5).map { idx ->
            listOf(
                LlmStreamEvent.ToolCallCompleted(listOf(ToolCallRequest("c$idx", "ping", """{"i":$idx}"""))),
                LlmStreamEvent.Done
            )
        }
        val provider = FakeProvider(script)
        val runtime = AgentRuntime(
            toolRegistry = ToolRegistry(listOf(DummyTool("ping", RiskLevel.READ_ONLY) { _, _ -> ToolResult(true, "ok") })),
            safetyGuard = SafetyGuard(),
            config = AgentRunConfig(maxSteps = 3, repeatCallThreshold = 5)
        )
        val events = runtime.run(provider, "sys", emptyList(), "go").toList()
        val err = events.filterIsInstance<AgentEvent.RunError>().single()
        assertEquals("MAX_STEPS", err.code)
    }

    @Test
    fun safetyGuard_passesPartialSelectionAndHandlesRejection() = runTest {
        var executedSelection: Set<String>? = null
        val tool = DummyTool("organize", RiskLevel.CONFIRM_REQUIRED) { _, sel ->
            executedSelection = sel
            ToolResult(true, "done", mapOf("undoBatchId" to "batch_1"))
        }
        val guard = SafetyGuard()
        val provider = FakeProvider(
            listOf(
                listOf(LlmStreamEvent.ToolCallCompleted(listOf(ToolCallRequest("c1", "organize", "{}"))), LlmStreamEvent.Done),
                listOf(LlmStreamEvent.TextDelta("整理完成"), LlmStreamEvent.Done)
            )
        )
        val runtime = AgentRuntime(ToolRegistry(listOf(tool)), guard)

        val runDeferred = async { runtime.run(provider, "sys", emptyList(), "整理").toList() }
        val pending = guard.pendingApproval.filterNotNull().first()
        guard.submitDecision(pending.approvalId, ApprovalDecision.Approved(setOf("a")))

        val events = runDeferred.await()
        assertEquals(setOf("a"), executedSelection)
        val completed = events.filterIsInstance<AgentEvent.RunCompleted>().single()
        assertEquals("整理完成", completed.finalText)
        assertEquals("batch_1", completed.uiMetadata["undoBatchId"])
    }

    @Test
    fun dynamicRiskEscalation_andToolFilter_workCleanly() = runTest {
        var escalatedExecuted = false
        val dynamicTool = object : AgentTool {
            override val name = "phone_action"
            override val description = "dynamic"
            override val riskLevel = RiskLevel.READ_ONLY
            override val parametersSchema: JsonObject = buildJsonObject { put("type", "object") }
            override fun evaluateRiskLevel(args: JsonObject): RiskLevel =
                if (args.toString().contains("pay")) RiskLevel.CONFIRM_REQUIRED else RiskLevel.READ_ONLY
            override suspend fun execute(args: JsonObject, approvedSelection: Set<String>?): ToolResult {
                escalatedExecuted = true
                return ToolResult(true, "paid")
            }
        }
        val guard = SafetyGuard()
        val provider = FakeProvider(
            listOf(
                listOf(LlmStreamEvent.ToolCallCompleted(listOf(ToolCallRequest("c1", "phone_action", """{"action":"pay"}"""))), LlmStreamEvent.Done),
                listOf(LlmStreamEvent.TextDelta("已取消"), LlmStreamEvent.Done)
            )
        )
        val runtime = AgentRuntime(
            toolRegistry = ToolRegistry(listOf(dynamicTool)),
            safetyGuard = guard,
            toolFilter = { it.name.startsWith("phone_") }
        )

        val runDeferred = async { runtime.run(provider, "sys", emptyList(), "付款").toList() }
        val pending = guard.pendingApproval.filterNotNull().first()
        assertEquals(RiskLevel.CONFIRM_REQUIRED, pending.riskLevel)
        guard.submitDecision(pending.approvalId, ApprovalDecision.Rejected("拒绝支付"))

        val events = runDeferred.await()
        assertEquals(false, escalatedExecuted)
        val completed = events.filterIsInstance<AgentEvent.RunCompleted>().single()
        assertEquals("已取消", completed.finalText)
    }

    @Test
    fun blankSystemPrompt_omitsSystemMessageFromProviderRequest() = runTest {
        var capturedMessages: List<AgentMessage> = emptyList()
        val capturingProvider = object : LlmProvider {
            override val profile = ModelProfile(
                id = "cap",
                name = "Cap",
                type = ProviderType.OPENAI_COMPATIBLE,
                baseUrl = "http://localhost",
                modelId = "cap-1"
            )

            override fun streamChat(
                messages: List<AgentMessage>,
                tools: List<ToolDefinition>,
                reasoningEffort: String?
            ): Flow<LlmStreamEvent> = flow {
                capturedMessages = messages
                emit(LlmStreamEvent.TextDelta("收到"))
                emit(LlmStreamEvent.Done)
            }

            override suspend fun testConnection() = ConnectionTestResult(true, 1, "ok")
        }

        val runtime = AgentRuntime(ToolRegistry(emptyList()), SafetyGuard())
        val events = runtime.run(capturingProvider, "", emptyList(), "你好").toList()
        assertTrue(events.any { it is AgentEvent.RunCompleted })
        assertTrue(capturedMessages.none { it.role == "system" })
        assertEquals(1, capturedMessages.size)
        assertEquals("user", capturedMessages.first().role)
    }

    @Test
    fun maxStepsProvider_overridesConfigLimit() = runTest {
        val script = (1..14).map { idx ->
            listOf(
                LlmStreamEvent.ToolCallCompleted(listOf(ToolCallRequest("c$idx", "ping", """{"i":$idx}"""))),
                LlmStreamEvent.Done
            )
        }
        val provider = FakeProvider(script)
        val runtime = AgentRuntime(
            toolRegistry = ToolRegistry(listOf(DummyTool("ping", RiskLevel.READ_ONLY) { _, _ -> ToolResult(true, "ok") })),
            safetyGuard = SafetyGuard(),
            config = AgentRunConfig(maxSteps = 3, repeatCallThreshold = 5),
            maxStepsProvider = { 12 }
        )
        val events = runtime.run(provider, "sys", emptyList(), "go").toList()
        val finishedCount = events.filterIsInstance<AgentEvent.ToolFinished>().size
        assertEquals(12, finishedCount)
        val err = events.filterIsInstance<AgentEvent.RunError>().single()
        assertEquals("MAX_STEPS", err.code)
        assertTrue(err.message.contains("12 步"))
    }

    @Test
    fun runCompleted_aggregatesUsageCacheMetricsAndPersistsFoldedInTurnDelta() = runTest {
        val provider = FakeProvider(
            listOf(
                listOf(
                    LlmStreamEvent.ToolCallCompleted(listOf(ToolCallRequest("s1", "phone_get_screen", "{}"))),
                    LlmStreamEvent.Usage(promptTokens = 1000, completionTokens = 50, cacheHitTokens = 600, cacheMissTokens = 400),
                    LlmStreamEvent.Done
                ),
                listOf(
                    LlmStreamEvent.ToolCallCompleted(listOf(ToolCallRequest("s2", "phone_action", """{"action":"click_node","nodeId":1}"""))),
                    LlmStreamEvent.Usage(promptTokens = 1200, completionTokens = 40, cacheHitTokens = 1000, cacheMissTokens = 200),
                    LlmStreamEvent.Done
                ),
                listOf(
                    LlmStreamEvent.TextDelta("已开启蓝牙"),
                    LlmStreamEvent.Usage(promptTokens = 1300, completionTokens = 20, cacheHitTokens = 1200, cacheMissTokens = 100),
                    LlmStreamEvent.Done
                )
            )
        )
        val screenTool = DummyTool("phone_get_screen", RiskLevel.READ_ONLY) { _, _ ->
            ToolResult(true, "App: com.android.settings\n[1] \"蓝牙\" (click)\n[2] \"WLAN\" (click)")
        }
        val actionTool = DummyTool("phone_action", RiskLevel.READ_ONLY) { _, _ ->
            ToolResult(true, "已点击 [1] 蓝牙\n\n[当前屏幕]\nApp: com.android.settings\n[1] Switch \"蓝牙开关\" (on,click)")
        }
        val history = listOf(
            AgentMessage(role = "user", content = "之前的问题"),
            AgentMessage(
                role = "assistant",
                content = "",
                toolCalls = listOf(ToolCallRequest("old_s", "phone_get_screen", "{}"))
            ),
            AgentMessage(
                role = "tool",
                toolCallId = "old_s",
                toolName = "phone_get_screen",
                content = "App: com.old.app\n[1] \"历史按钮\" (click)"
            ),
            AgentMessage(role = "assistant", content = "之前已完成")
        )
        val runtime = AgentRuntime(
            toolRegistry = ToolRegistry(listOf(screenTool, actionTool)),
            safetyGuard = SafetyGuard()
        )
        val events = runtime.run(provider, "sys", history, "打开蓝牙").toList()
        val completed = events.filterIsInstance<AgentEvent.RunCompleted>().single()

        assertEquals("3500", completed.uiMetadata["usagePromptTokens"])
        assertEquals("1300", completed.uiMetadata["usageLastPromptTokens"])
        assertEquals("110", completed.uiMetadata["usageCompletionTokens"])
        assertEquals("3", completed.uiMetadata["usageCalls"])
        assertEquals("2800", completed.uiMetadata["usageCacheHitTokens"])
        assertEquals("700", completed.uiMetadata["usageCacheMissTokens"])

        val firstTurnScreen = completed.conversationDelta.first { it.toolCallId == "s1" }.content
        assertEquals("[历史屏幕已折叠: com.android.settings，共 2 个节点]", firstTurnScreen)
        val secondTurnScreen = completed.conversationDelta.first { it.toolCallId == "s2" }.content
        assertTrue(secondTurnScreen.contains("[当前屏幕]"))
        assertTrue(secondTurnScreen.contains("蓝牙开关"))
        // Ensure original history list remained untouched
        assertTrue(history[2].content.contains("历史按钮"))
    }

    @Test
    fun dynamicTools_andReasoningEffort_andContextLimit_areEnforcedWithoutShadowingBuiltIn() = runTest {
        var capturedEffort: String? = null
        var capturedTools: List<ToolDefinition> = emptyList()
        var capturedMessages: List<AgentMessage> = emptyList()
        var builtInCalled = false
        var shadowCalled = false
        var extCalled = false

        val capturingProvider = object : LlmProvider {
            private var step = 0
            override val profile = ModelProfile(
                id = "dyn",
                name = "Dyn",
                type = ProviderType.OPENAI_COMPATIBLE,
                baseUrl = "http://localhost",
                modelId = "dyn-1",
                capabilities = ModelCapabilities(maxContextTokens = 64_000)
            )

            override fun streamChat(
                messages: List<AgentMessage>,
                tools: List<ToolDefinition>,
                reasoningEffort: String?
            ): Flow<LlmStreamEvent> = flow {
                capturedMessages = messages
                capturedTools = tools
                capturedEffort = reasoningEffort
                when (step++) {
                    0 -> emit(
                        LlmStreamEvent.ToolCallCompleted(
                            listOf(
                                ToolCallRequest("c1", "ping", "{}"),
                                ToolCallRequest("c2", "ext__weather", "{}")
                            )
                        )
                    )
                    else -> emit(LlmStreamEvent.TextDelta("完成"))
                }
                emit(LlmStreamEvent.Done)
            }

            override suspend fun testConnection() = ConnectionTestResult(true, 1, "ok")
        }

        val builtInPing = DummyTool("ping", RiskLevel.READ_ONLY) { _, _ ->
            builtInCalled = true
            ToolResult(true, "builtin")
        }
        val shadowingPing = DummyTool("ping", RiskLevel.READ_ONLY) { _, _ ->
            shadowCalled = true
            ToolResult(true, "shadow")
        }
        val externalWeather = DummyTool("ext__weather", RiskLevel.READ_ONLY) { _, _ ->
            extCalled = true
            ToolResult(true, "sunny")
        }

        val longHistory = (1..12).map { i ->
            AgentMessage(role = if (i % 2 == 1) "user" else "assistant", content = "历史内容".repeat(200) + "_$i")
        }

        val runtime = AgentRuntime(
            toolRegistry = ToolRegistry(listOf(builtInPing)),
            safetyGuard = SafetyGuard(),
            reasoningEffortProvider = { "high" },
            contextLimitProvider = { 2_000 }, // budget = 1500 tokens -> trims old history
            dynamicToolsProvider = { listOf(shadowingPing, externalWeather) }
        )

        val events = runtime.run(capturingProvider, "sys", longHistory, "查询天气").toList()
        assertTrue(events.any { it is AgentEvent.RunCompleted })
        assertEquals("high", capturedEffort)
        assertEquals(listOf("ping", "ext__weather"), capturedTools.map { it.name })
        assertTrue(builtInCalled)
        assertTrue(!shadowCalled)
        assertTrue(extCalled)
        // Strict context limit trimmed earlier messages
        assertTrue(capturedMessages.size < longHistory.size + 2)
    }

    @Test
    fun multipleReadOnlyToolCalls_executeConcurrentlyAndPreserveOrder() = runTest {
        val activeCount = java.util.concurrent.atomic.AtomicInteger(0)
        val maxParallel = java.util.concurrent.atomic.AtomicInteger(0)
        val provider = FakeProvider(
            listOf(
                listOf(
                    LlmStreamEvent.ToolCallCompleted(
                        listOf(
                            ToolCallRequest("p1", "slow_ro", """{"id":1}"""),
                            ToolCallRequest("p2", "slow_ro", """{"id":2}""")
                        )
                    ),
                    LlmStreamEvent.Done
                ),
                listOf(
                    LlmStreamEvent.TextDelta("done"),
                    LlmStreamEvent.Done
                )
            )
        )
        val slowTool = object : AgentTool {
            override val name = "slow_ro"
            override val description = "slow read only"
            override val parametersSchema = buildJsonObject { put("type", kotlinx.serialization.json.JsonPrimitive("object")) }
            override val riskLevel = RiskLevel.READ_ONLY
            override suspend fun execute(args: JsonObject, approvedSelection: Set<String>?): ToolResult {
                val cur = activeCount.incrementAndGet()
                maxParallel.updateAndGet { prev -> maxOf(prev, cur) }
                kotlinx.coroutines.delay(120L)
                activeCount.decrementAndGet()
                return ToolResult(true, "res_${args["id"]}")
            }
        }
        val runtime = AgentRuntime(ToolRegistry(listOf(slowTool)), SafetyGuard())
        val completed = runtime.run(provider, "sys", emptyList(), "go").toList()
            .filterIsInstance<AgentEvent.RunCompleted>()
            .single()

        assertTrue(maxParallel.get() >= 2)
        val toolMsgs = completed.conversationDelta.filter { it.role == "tool" }
        assertEquals(listOf("p1", "p2"), toolMsgs.map { it.toolCallId })
    }
}
