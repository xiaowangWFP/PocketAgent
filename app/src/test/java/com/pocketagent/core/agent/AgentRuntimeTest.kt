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
        assertTrue(events.none { it is AgentEvent.RunError })
        val completed = events.filterIsInstance<AgentEvent.RunCompleted>().single()
        assertEquals("LOOP_BREAKER", completed.uiMetadata["stopReason"])
        assertTrue(completed.finalText.isNotBlank())
        val expectedToolIds = completed.conversationDelta
            .flatMap { it.toolCalls.orEmpty() }
            .map { it.id }
            .toSet()
        val actualToolIds = completed.conversationDelta
            .filter { it.role == "tool" }
            .mapNotNull { it.toolCallId }
            .toSet()
        assertEquals(expectedToolIds, actualToolIds)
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
            config = AgentRunConfig(maxSteps = 3, graceSteps = 0, repeatCallThreshold = 5)
        )
        val events = runtime.run(provider, "sys", emptyList(), "go").toList()
        assertTrue(events.none { it is AgentEvent.RunError })
        val completed = events.filterIsInstance<AgentEvent.RunCompleted>().single()
        assertEquals("MAX_STEPS", completed.uiMetadata["stopReason"])
        assertTrue(completed.finalText.isNotBlank())
        val expectedToolIds = completed.conversationDelta
            .flatMap { it.toolCalls.orEmpty() }
            .map { it.id }
            .toSet()
        val actualToolIds = completed.conversationDelta
            .filter { it.role == "tool" }
            .mapNotNull { it.toolCallId }
            .toSet()
        assertEquals(expectedToolIds, actualToolIds)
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
            config = AgentRunConfig(maxSteps = 3, graceSteps = 0, repeatCallThreshold = 5),
            maxStepsProvider = { 12 }
        )
        val events = runtime.run(provider, "sys", emptyList(), "go").toList()
        val finishedCount = events.filterIsInstance<AgentEvent.ToolFinished>().size
        assertEquals(12, finishedCount)
        assertTrue(events.none { it is AgentEvent.RunError })
        val completed = events.filterIsInstance<AgentEvent.RunCompleted>().single()
        assertEquals("MAX_STEPS", completed.uiMetadata["stopReason"])
        assertTrue(completed.uiMetadata["stopReasonMessage"].orEmpty().contains("12 步"))
        assertTrue(completed.finalText.isNotBlank())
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

    @Test
    fun transientRetryableError_retriesAndRecoversBeforeAnyOutput() = runTest {
        val provider = FakeProvider(
            listOf(
                listOf(LlmStreamEvent.Error("NETWORK_ERROR", "failed to connect", retryable = true)),
                listOf(LlmStreamEvent.TextDelta("恢复成功"), LlmStreamEvent.Done)
            )
        )
        val runtime = AgentRuntime(
            toolRegistry = ToolRegistry(emptyList()),
            safetyGuard = SafetyGuard(),
            config = AgentRunConfig(maxTransientRetries = 2, retryBaseDelayMs = 10L)
        )
        val events = runtime.run(provider, "sys", emptyList(), "hi").toList()
        assertTrue(events.none { it is AgentEvent.RunError })
        val completed = events.filterIsInstance<AgentEvent.RunCompleted>().single()
        assertEquals("恢复成功", completed.finalText)
    }

    @Test
    fun transientRetryableError_doesNotRetryAfterPartialTextEmitted() = runTest {
        val provider = FakeProvider(
            listOf(
                listOf(
                    LlmStreamEvent.TextDelta("前半段"),
                    LlmStreamEvent.Error("NETWORK_ERROR", "stream dropped", retryable = true)
                ),
                listOf(LlmStreamEvent.TextDelta("不应重试"), LlmStreamEvent.Done)
            )
        )
        val runtime = AgentRuntime(
            toolRegistry = ToolRegistry(emptyList()),
            safetyGuard = SafetyGuard(),
            config = AgentRunConfig(maxTransientRetries = 2, retryBaseDelayMs = 10L)
        )
        val events = runtime.run(provider, "sys", emptyList(), "hi").toList()
        val err = events.filterIsInstance<AgentEvent.RunError>().single()
        assertEquals("NETWORK_ERROR", err.code)
        assertTrue(events.none { it is AgentEvent.RunCompleted })
    }

    @Test
    fun nonRetryableError_doesNotRetry() = runTest {
        val provider = FakeProvider(
            listOf(
                listOf(LlmStreamEvent.Error("HTTP_401", "unauthorized", retryable = false)),
                listOf(LlmStreamEvent.TextDelta("不应执行"), LlmStreamEvent.Done)
            )
        )
        val runtime = AgentRuntime(
            toolRegistry = ToolRegistry(emptyList()),
            safetyGuard = SafetyGuard(),
            config = AgentRunConfig(maxTransientRetries = 2, retryBaseDelayMs = 10L)
        )
        val events = runtime.run(provider, "sys", emptyList(), "hi").toList()
        val err = events.filterIsInstance<AgentEvent.RunError>().single()
        assertEquals("HTTP_401", err.code)
        assertTrue(events.none { it is AgentEvent.RunCompleted })
    }

    @Test
    fun intermediateToolNarration_foldsIntoToolStepsAndKeepsFinalAnswerClean() = runTest {
        val provider = FakeProvider(
            listOf(
                listOf(
                    LlmStreamEvent.TextDelta("先查看第一步。"),
                    LlmStreamEvent.ToolCallCompleted(listOf(ToolCallRequest("c1", "ping", """{"step":1}"""))),
                    LlmStreamEvent.Done
                ),
                listOf(
                    LlmStreamEvent.TextDelta("再检查第二步。"),
                    LlmStreamEvent.ToolCallCompleted(listOf(ToolCallRequest("c2", "ping", """{"step":2}"""))),
                    LlmStreamEvent.Done
                ),
                listOf(
                    LlmStreamEvent.TextDelta("这是最终结论。"),
                    LlmStreamEvent.Done
                )
            )
        )
        val runtime = AgentRuntime(
            toolRegistry = ToolRegistry(listOf(DummyTool("ping", RiskLevel.READ_ONLY) { _, _ -> ToolResult(true, "ok") })),
            safetyGuard = SafetyGuard()
        )
        val events = runtime.run(provider, "sys", emptyList(), "go").toList()
        val foldedEvents = events.filterIsInstance<AgentEvent.StepNarrationFolded>()
        assertEquals(listOf("先查看第一步。", "再检查第二步。"), foldedEvents.map { it.narration })

        // Verify ZERO intermediate narration spilled out as AssistantTextDelta before final answer
        val firstFoldIdx = events.indexOfFirst { it is AgentEvent.StepNarrationFolded }
        val secondFoldIdx = events.indexOfLast { it is AgentEvent.StepNarrationFolded }
        val proseBeforeFold = events.subList(0, secondFoldIdx + 1)
            .filterIsInstance<AgentEvent.AssistantTextDelta>()
        assertTrue("Intermediate narration must not flash as prose before tool calls", proseBeforeFold.isEmpty())
        assertTrue(firstFoldIdx in 0..secondFoldIdx)

        val completed = events.filterIsInstance<AgentEvent.RunCompleted>().single()
        assertEquals("这是最终结论。", completed.finalText)
        assertEquals(
            "这是最终结论。",
            events.filterIsInstance<AgentEvent.AssistantTextDelta>().joinToString("") { it.text }
        )
        assertEquals(2, completed.toolSteps.size)
        assertEquals("先查看第一步。", completed.toolSteps[0].narration)
        assertEquals("再检查第二步。", completed.toolSteps[1].narration)

        val assistantToolTurns = completed.conversationDelta.filter {
            it.role == "assistant" && !it.toolCalls.isNullOrEmpty()
        }
        assertEquals(2, assistantToolTurns.size)
        assertEquals("先查看第一步。", assistantToolTurns[0].content)
        assertEquals("再检查第二步。", assistantToolTurns[1].content)
    }

    @Test
    fun stepProseGate_streamsLongOrStructuredFinalAnswerLive_andSuppressesOnToolCallStarted() = runTest {
        // 1. Long / structured answer streams before Done
        val gate = StepProseGate(deferUntilCommitted = true, commitCharThreshold = 160)
        assertEquals(null, gate.onTextDelta("短句开头"))
        val flushed = gate.onTextDelta("\n\n正文段落")
        assertEquals("短句开头\n\n正文段落", flushed)
        assertEquals("继续流式", gate.onTextDelta("继续流式"))
        assertEquals(null, gate.flushFinalProseIfUncommitted())

        // 2. Threshold-based live streaming
        val longGate = StepProseGate(deferUntilCommitted = true, commitCharThreshold = 10)
        assertEquals(null, longGate.onTextDelta("123456"))
        assertEquals("12345678901", longGate.onTextDelta("78901"))
        assertEquals("more", longGate.onTextDelta("more"))

        // 3. ToolCallStarted suppresses further prose emission
        val toolGate = StepProseGate(deferUntilCommitted = true, commitCharThreshold = 160)
        assertEquals(null, toolGate.onTextDelta("准备调用工具"))
        toolGate.onToolCallsStarted()
        assertEquals(null, toolGate.onTextDelta("后续多余文本"))
        assertEquals(null, toolGate.flushFinalProseIfUncommitted())
    }

    @Test
    fun defaultCircuitBreaker_allowsFourIdenticalCallsAndStopsOnFifth() = runTest {
        val repeatedCall = LlmStreamEvent.ToolCallCompleted(
            listOf(ToolCallRequest("id", "web_browser", """{"query":"weather"}"""))
        )
        val fourTimesProvider = FakeProvider(
            List(4) { listOf(repeatedCall, LlmStreamEvent.Done) } +
                listOf(listOf(LlmStreamEvent.TextDelta("完成"), LlmStreamEvent.Done))
        )
        val runtime = AgentRuntime(
            toolRegistry = ToolRegistry(listOf(DummyTool("web_browser", RiskLevel.READ_ONLY) { _, _ -> ToolResult(true, "ok") })),
            safetyGuard = SafetyGuard()
        )
        val okEvents = runtime.run(fourTimesProvider, "sys", emptyList(), "go").toList()
        assertTrue(okEvents.none { it is AgentEvent.RunError })
        assertEquals("完成", okEvents.filterIsInstance<AgentEvent.RunCompleted>().single().finalText)

        // 5th call with differently ordered JSON keys still hashes identically and trips LOOP_BREAKER
        val reorderedCall = LlmStreamEvent.ToolCallCompleted(
            listOf(ToolCallRequest("id", "web_browser", """{"a":1,"b":2}"""))
        )
        val reorderedCallAlt = LlmStreamEvent.ToolCallCompleted(
            listOf(ToolCallRequest("id", "web_browser", """{"b":2,"a":1}"""))
        )
        val fiveTimesProvider = FakeProvider(
            listOf(
                listOf(reorderedCall, LlmStreamEvent.Done),
                listOf(reorderedCallAlt, LlmStreamEvent.Done),
                listOf(reorderedCall, LlmStreamEvent.Done),
                listOf(reorderedCallAlt, LlmStreamEvent.Done),
                listOf(reorderedCall, LlmStreamEvent.Done)
            )
        )
        val breakEvents = runtime.run(fiveTimesProvider, "sys", emptyList(), "go").toList()
        assertEquals(4, breakEvents.filterIsInstance<AgentEvent.ToolFinished>().size)
        assertTrue(breakEvents.none { it is AgentEvent.RunError })
        val breakCompleted = breakEvents.filterIsInstance<AgentEvent.RunCompleted>().single()
        assertEquals("LOOP_BREAKER", breakCompleted.uiMetadata["stopReason"])
        assertTrue(breakCompleted.finalText.isNotBlank())
    }

    @Test
    fun defaultCircuitBreaker_differentArgsResetRepeatCount() = runTest {
        val script = listOf(
            listOf(LlmStreamEvent.ToolCallCompleted(listOf(ToolCallRequest("c1", "ping", """{"x":1}"""))), LlmStreamEvent.Done),
            listOf(LlmStreamEvent.ToolCallCompleted(listOf(ToolCallRequest("c2", "ping", """{"x":1}"""))), LlmStreamEvent.Done),
            listOf(LlmStreamEvent.ToolCallCompleted(listOf(ToolCallRequest("c3", "ping", """{"x":1}"""))), LlmStreamEvent.Done),
            listOf(LlmStreamEvent.ToolCallCompleted(listOf(ToolCallRequest("c4", "ping", """{"x":1}"""))), LlmStreamEvent.Done),
            listOf(LlmStreamEvent.ToolCallCompleted(listOf(ToolCallRequest("c5", "ping", """{"x":2}"""))), LlmStreamEvent.Done),
            listOf(LlmStreamEvent.ToolCallCompleted(listOf(ToolCallRequest("c6", "ping", """{"x":1}"""))), LlmStreamEvent.Done),
            listOf(LlmStreamEvent.ToolCallCompleted(listOf(ToolCallRequest("c7", "ping", """{"x":1}"""))), LlmStreamEvent.Done),
            listOf(LlmStreamEvent.ToolCallCompleted(listOf(ToolCallRequest("c8", "ping", """{"x":1}"""))), LlmStreamEvent.Done),
            listOf(LlmStreamEvent.ToolCallCompleted(listOf(ToolCallRequest("c9", "ping", """{"x":1}"""))), LlmStreamEvent.Done),
            listOf(LlmStreamEvent.TextDelta("ok"), LlmStreamEvent.Done)
        )
        val runtime = AgentRuntime(
            toolRegistry = ToolRegistry(listOf(DummyTool("ping", RiskLevel.READ_ONLY) { _, _ -> ToolResult(true, "pong") })),
            safetyGuard = SafetyGuard()
        )
        val events = runtime.run(FakeProvider(script), "sys", emptyList(), "go").toList()
        assertTrue(events.none { it is AgentEvent.RunError })
        assertEquals("ok", events.filterIsInstance<AgentEvent.RunCompleted>().single().finalText)
    }

    @Test
    fun defaultCircuitBreaker_consecutiveErrorsBreakOnFifthAndResetOnSuccess() = runTest {
        var callIndex = 0
        val failingTool = DummyTool("flaky", RiskLevel.READ_ONLY) { _, _ ->
            callIndex++
            ToolResult(false, "error #$callIndex")
        }
        val fiveFailScript = (1..5).map { i ->
            listOf(LlmStreamEvent.ToolCallCompleted(listOf(ToolCallRequest("e$i", "flaky", """{"i":$i}"""))), LlmStreamEvent.Done)
        }
        val runtime = AgentRuntime(ToolRegistry(listOf(failingTool)), SafetyGuard())
        val breakEvents = runtime.run(FakeProvider(fiveFailScript), "sys", emptyList(), "go").toList()
        assertEquals(5, breakEvents.filterIsInstance<AgentEvent.ToolFinished>().size)
        assertTrue(breakEvents.none { it is AgentEvent.RunError })
        val breakCompleted = breakEvents.filterIsInstance<AgentEvent.RunCompleted>().single()
        assertEquals("LOOP_BREAKER", breakCompleted.uiMetadata["stopReason"])
        assertTrue(breakCompleted.uiMetadata["stopReasonMessage"].orEmpty().contains("报错"))
        assertTrue(breakCompleted.finalText.isNotBlank())

        var stepCounter = 0
        val recoverTool = DummyTool("flaky", RiskLevel.READ_ONLY) { _, _ ->
            stepCounter++
            if (stepCounter == 5) ToolResult(true, "recovered") else ToolResult(false, "boom")
        }
        val recoverScript = (1..9).map { i ->
            listOf(LlmStreamEvent.ToolCallCompleted(listOf(ToolCallRequest("r$i", "flaky", """{"i":$i}"""))), LlmStreamEvent.Done)
        } + listOf(listOf(LlmStreamEvent.TextDelta("done"), LlmStreamEvent.Done))
        val recoverRuntime = AgentRuntime(ToolRegistry(listOf(recoverTool)), SafetyGuard())
        val okEvents = recoverRuntime.run(FakeProvider(recoverScript), "sys", emptyList(), "go").toList()
        assertTrue(okEvents.none { it is AgentEvent.RunError })
        assertEquals("done", okEvents.filterIsInstance<AgentEvent.RunCompleted>().single().finalText)
    }

    @Test
    fun toolAttachedImages_deliveredToLlmButExcludedFromPersistedDelta() = runTest {
        val seenMessagesPerTurn = mutableListOf<List<AgentMessage>>()
        val provider = object : LlmProvider {
            private var callCount = 0
            override val profile = ModelProfile(
                id = "vision",
                name = "Vision",
                type = ProviderType.OPENAI_COMPATIBLE,
                baseUrl = "http://localhost",
                modelId = "vision-1",
                capabilities = ModelCapabilities(supportsToolCalling = true, supportsVision = true, maxContextTokens = 64_000)
            )
            override fun streamChat(
                messages: List<AgentMessage>,
                tools: List<ToolDefinition>,
                reasoningEffort: String?
            ): Flow<LlmStreamEvent> = flow {
                seenMessagesPerTurn += messages.toList()
                if (callCount++ == 0) {
                    emit(LlmStreamEvent.ToolCallCompleted(listOf(ToolCallRequest("img1", "snap", "{}"))))
                    emit(LlmStreamEvent.Done)
                } else {
                    emit(LlmStreamEvent.TextDelta("已直接看到画面"))
                    emit(LlmStreamEvent.Done)
                }
            }
            override suspend fun testConnection() = ConnectionTestResult(true, 1L, "ok")
        }
        val snapTool = DummyTool("snap", RiskLevel.READ_ONLY) { _, _ ->
            ToolResult(
                success = true,
                content = "[已附带画面]",
                attachedImagesBase64 = listOf("BASE64_FRAME_1")
            )
        }
        val runtime = AgentRuntime(ToolRegistry(listOf(snapTool)), SafetyGuard())
        val completed = runtime.run(provider, "sys", emptyList(), "看屏幕")
            .toList()
            .filterIsInstance<AgentEvent.RunCompleted>()
            .single()

        assertEquals(2, seenMessagesPerTurn.size)
        val secondTurnMsgs = seenMessagesPerTurn[1]
        val toolMsgIdx = secondTurnMsgs.indexOfFirst { it.toolCallId == "img1" }
        val attachMsgIdx = secondTurnMsgs.indexOfFirst { it.isToolAttachment }
        assertTrue(toolMsgIdx >= 0 && attachMsgIdx == toolMsgIdx + 1)
        assertEquals(listOf("BASE64_FRAME_1"), secondTurnMsgs[attachMsgIdx].imageBase64List)

        assertTrue(completed.conversationDelta.none { it.isToolAttachment })
        assertEquals("已直接看到画面", completed.finalText)
    }

    @Test
    fun toolAttachedImages_http400TriggersStripAndPlainTextRetry() = runTest {
        val seenMessagesPerTurn = mutableListOf<List<AgentMessage>>()
        val provider = object : LlmProvider {
            private var callCount = 0
            override val profile = ModelProfile(
                id = "relay",
                name = "Relay",
                type = ProviderType.OPENAI_COMPATIBLE,
                baseUrl = "http://localhost",
                modelId = "relay-1",
                capabilities = ModelCapabilities(supportsToolCalling = true, supportsVision = true, maxContextTokens = 64_000)
            )
            override fun streamChat(
                messages: List<AgentMessage>,
                tools: List<ToolDefinition>,
                reasoningEffort: String?
            ): Flow<LlmStreamEvent> = flow {
                seenMessagesPerTurn += messages.toList()
                when (callCount++) {
                    0 -> {
                        emit(LlmStreamEvent.ToolCallCompleted(listOf(ToolCallRequest("img1", "snap", "{}"))))
                        emit(LlmStreamEvent.Done)
                    }
                    1 -> {
                        emit(LlmStreamEvent.Error("HTTP_400", "image_url not supported", retryable = false))
                    }
                    else -> {
                        emit(LlmStreamEvent.TextDelta("已降级纯文本继续"))
                        emit(LlmStreamEvent.Done)
                    }
                }
            }
            override suspend fun testConnection() = ConnectionTestResult(true, 1L, "ok")
        }
        val snapTool = DummyTool("snap", RiskLevel.READ_ONLY) { _, _ ->
            ToolResult(
                success = true,
                content = "[已附带画面]",
                attachedImagesBase64 = listOf("BASE64_FRAME_1")
            )
        }
        val runtime = AgentRuntime(ToolRegistry(listOf(snapTool)), SafetyGuard())
        val events = runtime.run(provider, "sys", emptyList(), "看屏幕").toList()
        assertTrue(events.none { it is AgentEvent.RunError })
        val completed = events.filterIsInstance<AgentEvent.RunCompleted>().single()
        assertEquals("已降级纯文本继续", completed.finalText)

        assertEquals(3, seenMessagesPerTurn.size)
        val firstAttemptAttach = seenMessagesPerTurn[1].first { it.isToolAttachment }
        assertEquals(listOf("BASE64_FRAME_1"), firstAttemptAttach.imageBase64List)
        val retryAttach = seenMessagesPerTurn[2].first { it.isToolAttachment }
        assertEquals(null, retryAttach.imageBase64List)
        assertTrue(retryAttach.content.contains("纯文本模式"))
    }

    @Test
    fun runCompleted_recordsModelNameAndReasoningEffort() = runTest {
        var receivedOnlineProfile: ModelProfile? = null
        val onlineProvider = object : LlmProvider {
            override val profile = ModelProfile(
                id = "online_1",
                name = "DeepSeek API",
                type = ProviderType.OPENAI_COMPATIBLE,
                baseUrl = "https://api.deepseek.com/v1",
                modelId = "deepseek-reasoner"
            )
            override fun streamChat(
                messages: List<AgentMessage>,
                tools: List<ToolDefinition>,
                reasoningEffort: String?
            ): Flow<LlmStreamEvent> = flow {
                emit(LlmStreamEvent.TextDelta("完成"))
                emit(LlmStreamEvent.Done)
            }
            override suspend fun testConnection() = ConnectionTestResult(true, 1L, "ok")
        }
        val onlineRuntime = AgentRuntime(
            toolRegistry = ToolRegistry(emptyList()),
            safetyGuard = SafetyGuard(),
            reasoningEffortProvider = { p ->
                receivedOnlineProfile = p
                "high"
            }
        )
        val onlineCompleted = onlineRuntime.run(onlineProvider, "sys", emptyList(), "hi")
            .toList()
            .filterIsInstance<AgentEvent.RunCompleted>()
            .single()
        assertEquals(onlineProvider.profile, receivedOnlineProfile)
        assertEquals("deepseek-reasoner", onlineCompleted.uiMetadata["modelName"])
        assertEquals("high", onlineCompleted.uiMetadata["reasoningEffort"])

        var receivedLocalProfile: ModelProfile? = null
        val localProvider = object : LlmProvider {
            override val profile = ModelProfile(
                id = "local_1",
                name = "端侧小模型",
                type = ProviderType.LOCAL_ON_DEVICE,
                modelId = "qwen-local"
            )
            override fun streamChat(
                messages: List<AgentMessage>,
                tools: List<ToolDefinition>,
                reasoningEffort: String?
            ): Flow<LlmStreamEvent> = flow {
                emit(LlmStreamEvent.TextDelta("本地完成"))
                emit(LlmStreamEvent.Done)
            }
            override suspend fun testConnection() = ConnectionTestResult(true, 1L, "ok")
        }
        val localRuntime = AgentRuntime(
            toolRegistry = ToolRegistry(emptyList()),
            safetyGuard = SafetyGuard(),
            reasoningEffortProvider = { p ->
                receivedLocalProfile = p
                null
            }
        )
        val localCompleted = localRuntime.run(localProvider, "sys", emptyList(), "hi")
            .toList()
            .filterIsInstance<AgentEvent.RunCompleted>()
            .single()
        assertEquals(localProvider.profile, receivedLocalProfile)
        assertEquals("端侧小模型", localCompleted.uiMetadata["modelName"])
        assertEquals("none", localCompleted.uiMetadata["reasoningEffort"])
    }

    @Test
    fun maxSteps_requestsToollessWrapUpReportAndPreservesConversationDelta() = runTest {
        val capturedToolsPerCall = mutableListOf<List<ToolDefinition>>()
        val capturedMessagesPerCall = mutableListOf<List<AgentMessage>>()
        var turn = 0
        val provider = object : LlmProvider {
            override val profile = ModelProfile(
                id = "wrap",
                name = "Wrap",
                type = ProviderType.OPENAI_COMPATIBLE,
                baseUrl = "http://localhost",
                modelId = "wrap-model"
            )
            override fun streamChat(
                messages: List<AgentMessage>,
                tools: List<ToolDefinition>,
                reasoningEffort: String?
            ): Flow<LlmStreamEvent> = flow {
                capturedToolsPerCall += tools.toList()
                capturedMessagesPerCall += messages.toList()
                when (turn++) {
                    0 -> emit(LlmStreamEvent.ToolCallCompleted(listOf(ToolCallRequest("s1", "ping", """{"i":1}"""))))
                    1 -> emit(LlmStreamEvent.ToolCallCompleted(listOf(ToolCallRequest("s2", "ping", """{"i":2}"""))))
                    else -> emit(LlmStreamEvent.TextDelta("已完成前两步探测，因步数上限暂停，建议下一步检查网络。"))
                }
                emit(LlmStreamEvent.Done)
            }
            override suspend fun testConnection() = ConnectionTestResult(true, 1L, "ok")
        }
        val runtime = AgentRuntime(
            toolRegistry = ToolRegistry(listOf(DummyTool("ping", RiskLevel.READ_ONLY) { _, _ -> ToolResult(true, "pong") })),
            safetyGuard = SafetyGuard(),
            config = AgentRunConfig(maxSteps = 2, repeatCallThreshold = 5)
        )
        val events = runtime.run(provider, "sys", emptyList(), "go").toList()
        assertTrue(events.none { it is AgentEvent.RunError })
        val completed = events.filterIsInstance<AgentEvent.RunCompleted>().single()
        assertEquals("MAX_STEPS", completed.uiMetadata["stopReason"])
        assertEquals("已完成前两步探测，因步数上限暂停，建议下一步检查网络。", completed.finalText)
        assertEquals(3, capturedToolsPerCall.size)
        assertTrue(capturedToolsPerCall[0].isNotEmpty())
        assertTrue(capturedToolsPerCall[1].isNotEmpty())
        assertTrue(capturedToolsPerCall[2].isNotEmpty())
        assertTrue(capturedMessagesPerCall[2].last().role == "user")
        assertTrue(capturedMessagesPerCall[2].last().content.contains("步数上限"))

        val delta = completed.conversationDelta
        assertTrue(delta.none { it.role == "user" && it.content.contains("工具调用已暂停，本轮请勿再调用任何工具") })
        assertEquals(2, delta.count { it.role == "tool" })
        assertEquals("assistant", delta.last().role)
        assertEquals("已完成前两步探测，因步数上限暂停，建议下一步检查网络。", delta.last().content)
    }

    @Test
    fun maxSteps_whenModelTriesToolCallDuringWrapUp_fallsBackToToollessCall() = runTest {
        val capturedToolsPerCall = mutableListOf<List<ToolDefinition>>()
        var turn = 0
        val provider = object : LlmProvider {
            override val profile = ModelProfile(
                id = "wrap2",
                name = "Wrap2",
                type = ProviderType.OPENAI_COMPATIBLE,
                baseUrl = "http://localhost",
                modelId = "wrap-model-2"
            )
            override fun streamChat(
                messages: List<AgentMessage>,
                tools: List<ToolDefinition>,
                reasoningEffort: String?
            ): Flow<LlmStreamEvent> = flow {
                capturedToolsPerCall += tools.toList()
                when (turn++) {
                    0 -> emit(LlmStreamEvent.ToolCallCompleted(listOf(ToolCallRequest("s1", "ping", """{"i":1}"""))))
                    // Attempt 1 ignores no-tool prompt and emits another tool call with no text
                    1 -> emit(LlmStreamEvent.ToolCallCompleted(listOf(ToolCallRequest("s2", "ping", """{"i":2}"""))))
                    // Attempt 2 runs with emptyList() and returns real summary text
                    else -> emit(LlmStreamEvent.TextDelta("已强制无工具收尾：第 1 步完成，因达到上限暂停。"))
                }
                emit(LlmStreamEvent.Done)
            }
            override suspend fun testConnection() = ConnectionTestResult(true, 1L, "ok")
        }
        val runtime = AgentRuntime(
            toolRegistry = ToolRegistry(listOf(DummyTool("ping", RiskLevel.READ_ONLY) { _, _ -> ToolResult(true, "pong") })),
            safetyGuard = SafetyGuard(),
            config = AgentRunConfig(maxSteps = 1, repeatCallThreshold = 5)
        )
        val events = runtime.run(provider, "sys", emptyList(), "go").toList()
        assertTrue(events.none { it is AgentEvent.RunError })
        val completed = events.filterIsInstance<AgentEvent.RunCompleted>().single()
        assertEquals("MAX_STEPS", completed.uiMetadata["stopReason"])
        assertEquals("已强制无工具收尾：第 1 步完成，因达到上限暂停。", completed.finalText)
        assertEquals(3, capturedToolsPerCall.size)
        assertTrue(capturedToolsPerCall[0].isNotEmpty())
        assertTrue(capturedToolsPerCall[1].isNotEmpty())
        assertTrue(capturedToolsPerCall[2].isEmpty())
    }

    @Test
    fun circuitBreaker_midBatchFailureBalancesAllToolCallsBeforeWrapUp() = runTest {
        val capturedMessagesPerCall = mutableListOf<List<AgentMessage>>()
        var turn = 0
        val provider = object : LlmProvider {
            override val profile = ModelProfile(
                id = "batch",
                name = "Batch",
                type = ProviderType.OPENAI_COMPATIBLE,
                baseUrl = "http://localhost",
                modelId = "batch-model"
            )
            override fun streamChat(
                messages: List<AgentMessage>,
                tools: List<ToolDefinition>,
                reasoningEffort: String?
            ): Flow<LlmStreamEvent> = flow {
                capturedMessagesPerCall += messages.toList()
                if (turn++ == 0) {
                    emit(
                        LlmStreamEvent.ToolCallCompleted(
                            listOf(
                                ToolCallRequest("b1", "fail_write", """{"i":1}"""),
                                ToolCallRequest("b2", "fail_write", """{"i":2}"""),
                                ToolCallRequest("b3", "fail_write", """{"i":3}""")
                            )
                        )
                    )
                } else {
                    emit(LlmStreamEvent.TextDelta("连续报错已暂停，已保留执行记录。"))
                }
                emit(LlmStreamEvent.Done)
            }
            override suspend fun testConnection() = ConnectionTestResult(true, 1L, "ok")
        }
        val failingWriteTool = DummyTool("fail_write", RiskLevel.SAFE_WRITE) { _, _ ->
            ToolResult(false, "boom")
        }
        val runtime = AgentRuntime(
            toolRegistry = ToolRegistry(listOf(failingWriteTool)),
            safetyGuard = SafetyGuard(),
            autoApproveSafeWriteProvider = { true },
            config = AgentRunConfig(maxSteps = 5, consecutiveErrorThreshold = 2)
        )
        val events = runtime.run(provider, "sys", emptyList(), "go").toList()
        assertTrue(events.none { it is AgentEvent.RunError })
        val completed = events.filterIsInstance<AgentEvent.RunCompleted>().single()
        assertEquals("LOOP_BREAKER", completed.uiMetadata["stopReason"])
        assertEquals("连续报错已暂停，已保留执行记录。", completed.finalText)

        // All 3 tool call IDs must have matching role="tool" messages in both wrap-up input and persisted delta
        val expectedIds = setOf("b1", "b2", "b3")
        val wrapUpToolIds = capturedMessagesPerCall[1]
            .filter { it.role == "tool" }
            .mapNotNull { it.toolCallId }
            .toSet()
        assertEquals(expectedIds, wrapUpToolIds)
        val deltaToolIds = completed.conversationDelta
            .filter { it.role == "tool" }
            .mapNotNull { it.toolCallId }
            .toSet()
        assertEquals(expectedIds, deltaToolIds)
    }

    @Test
    fun graceSteps_allowsFinishingTaskJustPastMaxStepsWhenMakingProgress() = runTest {
        val capturedMessagesPerCall = mutableListOf<List<AgentMessage>>()
        var turn = 0
        val provider = object : LlmProvider {
            override val profile = ModelProfile(
                id = "grace1",
                name = "Grace1",
                type = ProviderType.OPENAI_COMPATIBLE,
                baseUrl = "http://localhost",
                modelId = "grace-model"
            )
            override fun streamChat(
                messages: List<AgentMessage>,
                tools: List<ToolDefinition>,
                reasoningEffort: String?
            ): Flow<LlmStreamEvent> = flow {
                capturedMessagesPerCall += messages.toList()
                val current = turn++
                if (current < 5) {
                    emit(LlmStreamEvent.ToolCallCompleted(listOf(ToolCallRequest("g$current", "ping", """{"i":$current}"""))))
                } else {
                    emit(LlmStreamEvent.TextDelta("宽限内顺利完成全部步骤！"))
                }
                emit(LlmStreamEvent.Done)
            }
            override suspend fun testConnection() = ConnectionTestResult(true, 1L, "ok")
        }
        val runtime = AgentRuntime(
            toolRegistry = ToolRegistry(listOf(DummyTool("ping", RiskLevel.READ_ONLY) { _, _ -> ToolResult(true, "ok") })),
            safetyGuard = SafetyGuard(),
            config = AgentRunConfig(maxSteps = 4, graceSteps = 3, repeatCallThreshold = 5)
        )
        val events = runtime.run(provider, "sys", emptyList(), "go").toList()
        assertTrue(events.none { it is AgentEvent.RunError })
        val completed = events.filterIsInstance<AgentEvent.RunCompleted>().single()
        assertEquals(null, completed.uiMetadata["stopReason"])
        assertEquals("宽限内顺利完成全部步骤！", completed.finalText)
        assertEquals(6, capturedMessagesPerCall.size)
        // Step 3 (index 2) has 2 base steps remaining (4 - 3 + 1 == 2)
        assertTrue(capturedMessagesPerCall[2].last().content.contains("步数提醒"))
        // Steps 5 and 6 (indices 4 and 5) receive grace nudges
        assertTrue(capturedMessagesPerCall[4].last().content.contains("额外宽限第 1/3 步"))
        assertTrue(capturedMessagesPerCall[5].last().content.contains("额外宽限第 2/3 步"))
        // None of the transient nudges may be persisted in conversationDelta
        assertTrue(completed.conversationDelta.none { it.content.contains("步数提醒") || it.content.contains("系统宽限提示") })
    }

    @Test
    fun graceSteps_doesNotExtendWhenLastBaseStepFails() = runTest {
        var callCount = 0
        val tool = DummyTool("step_tool", RiskLevel.READ_ONLY) { _, _ ->
            callCount++
            if (callCount == 3) ToolResult(false, "network reset") else ToolResult(true, "ok")
        }
        val script = (1..8).map { idx ->
            listOf(LlmStreamEvent.ToolCallCompleted(listOf(ToolCallRequest("f$idx", "step_tool", """{"i":$idx}"""))), LlmStreamEvent.Done)
        }
        val runtime = AgentRuntime(
            toolRegistry = ToolRegistry(listOf(tool)),
            safetyGuard = SafetyGuard(),
            config = AgentRunConfig(maxSteps = 3, graceSteps = 3, repeatCallThreshold = 5)
        )
        val events = runtime.run(FakeProvider(script), "sys", emptyList(), "go").toList()
        assertEquals(3, callCount)
        val completed = events.filterIsInstance<AgentEvent.RunCompleted>().single()
        assertEquals("MAX_STEPS", completed.uiMetadata["stopReason"])
        assertTrue(!completed.uiMetadata["stopReasonMessage"].orEmpty().contains("额外宽限"))
    }

    @Test
    fun graceSteps_stopsImmediatelyIfGraceStepFails() = runTest {
        var callCount = 0
        val tool = DummyTool("step_tool", RiskLevel.READ_ONLY) { _, _ ->
            callCount++
            if (callCount == 4) ToolResult(false, "failed on grace") else ToolResult(true, "ok")
        }
        val script = (1..8).map { idx ->
            listOf(LlmStreamEvent.ToolCallCompleted(listOf(ToolCallRequest("gf$idx", "step_tool", """{"i":$idx}"""))), LlmStreamEvent.Done)
        }
        val runtime = AgentRuntime(
            toolRegistry = ToolRegistry(listOf(tool)),
            safetyGuard = SafetyGuard(),
            config = AgentRunConfig(maxSteps = 3, graceSteps = 3, repeatCallThreshold = 5)
        )
        val events = runtime.run(FakeProvider(script), "sys", emptyList(), "go").toList()
        assertEquals(4, callCount)
        val completed = events.filterIsInstance<AgentEvent.RunCompleted>().single()
        assertEquals("MAX_STEPS", completed.uiMetadata["stopReason"])
        assertTrue(completed.uiMetadata["stopReasonMessage"].orEmpty().contains("额外宽限 1 步"))
    }

    @Test
    fun graceSteps_capsAtConfiguredGraceBudgetAndReports() = runTest {
        var callCount = 0
        val tool = DummyTool("step_tool", RiskLevel.READ_ONLY) { _, _ ->
            callCount++
            ToolResult(true, "ok")
        }
        val script = (1..10).map { idx ->
            listOf(LlmStreamEvent.ToolCallCompleted(listOf(ToolCallRequest("gc$idx", "step_tool", """{"i":$idx}"""))), LlmStreamEvent.Done)
        }
        val runtime = AgentRuntime(
            toolRegistry = ToolRegistry(listOf(tool)),
            safetyGuard = SafetyGuard(),
            config = AgentRunConfig(maxSteps = 3, graceSteps = 2, repeatCallThreshold = 5)
        )
        val events = runtime.run(FakeProvider(script), "sys", emptyList(), "go").toList()
        assertEquals(5, callCount)
        val completed = events.filterIsInstance<AgentEvent.RunCompleted>().single()
        assertEquals("MAX_STEPS", completed.uiMetadata["stopReason"])
        assertTrue(completed.uiMetadata["stopReasonMessage"].orEmpty().contains("额外宽限 2 步"))
    }

    @Test
    fun toolExecutionTimeoutOverride_andLiveProgressReporting_workEndToEnd() = runTest {
        val progressLog = mutableListOf<String>()
        val slowProgressTool = object : AgentTool {
            override val name = "slow_dl"
            override val description = "slow download with progress"
            override val riskLevel = RiskLevel.READ_ONLY
            override val parametersSchema: JsonObject = buildJsonObject { put("type", "object") }
            override fun executionTimeoutMs(args: JsonObject, defaultTimeoutMs: Long): Long = 5_000L
            override suspend fun execute(args: JsonObject, approvedSelection: Set<String>?): ToolResult {
                com.pocketagent.tools.reportToolProgress("正在下载 50%…")
                kotlinx.coroutines.delay(2_000L)
                com.pocketagent.tools.reportToolProgress("下载完成")
                return ToolResult(true, "file ready")
            }
        }
        val provider = FakeProvider(
            listOf(
                listOf(LlmStreamEvent.ToolCallCompleted(listOf(ToolCallRequest("d1", "slow_dl", "{}"))), LlmStreamEvent.Done),
                listOf(LlmStreamEvent.TextDelta("已收到完整文件"), LlmStreamEvent.Done)
            )
        )
        val runtime = AgentRuntime(
            toolRegistry = ToolRegistry(listOf(slowProgressTool)),
            safetyGuard = SafetyGuard(),
            config = AgentRunConfig(toolTimeoutMs = 1_000L)
        )
        val events = runtime.run(
            provider = provider,
            systemPrompt = "sys",
            historyMessages = emptyList(),
            userInput = "下载",
            onToolProgress = { progressLog += it }
        ).toList()
        assertTrue(events.none { it is AgentEvent.RunError })
        val completed = events.filterIsInstance<AgentEvent.RunCompleted>().single()
        assertEquals("已收到完整文件", completed.finalText)
        assertEquals(listOf("正在下载 50%…", "下载完成"), progressLog)
    }
}
