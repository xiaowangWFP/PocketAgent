package com.pocketagent.core.agent

import com.pocketagent.core.llm.AgentMessage
import com.pocketagent.core.llm.ConnectionTestResult
import com.pocketagent.core.llm.LlmProvider
import com.pocketagent.core.llm.LlmStreamEvent
import com.pocketagent.core.llm.ModelProfile
import com.pocketagent.core.llm.ProviderType
import com.pocketagent.core.llm.ToolCallRequest
import com.pocketagent.core.llm.ToolDefinition
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ContextCompactorTest {

    private val fakeSummaryProvider = object : LlmProvider {
        override val profile = ModelProfile(
            id = "sum",
            name = "SummaryModel",
            type = ProviderType.OPENAI_COMPATIBLE,
            baseUrl = "http://localhost",
            modelId = "sum-1"
        )

        override fun streamChat(
            messages: List<AgentMessage>,
            tools: List<ToolDefinition>,
            reasoningEffort: String?
        ): Flow<LlmStreamEvent> = flow {
            emit(LlmStreamEvent.TextDelta("- 目标：整理发票\n- 已完成：已搜索 /Download 目录"))
            emit(LlmStreamEvent.Done)
        }

        override suspend fun testConnection() = ConnectionTestResult(true, 1, "ok")
    }

    @Test
    fun planCompaction_keepsAtomicToolPairsTogether() = runTest {
        val compactor = ContextCompactor()
        val items = listOf(
            StoredHistoryItem("m1", AgentMessage(role = "user", content = "帮我查发票")),
            StoredHistoryItem(
                "m2",
                AgentMessage(
                    role = "assistant",
                    content = "",
                    toolCalls = listOf(ToolCallRequest("c1", "search_files", "{}"))
                )
            ),
            StoredHistoryItem("m3", AgentMessage(role = "tool", content = "invoice.pdf", toolCallId = "c1", toolName = "search_files")),
            StoredHistoryItem("m4", AgentMessage(role = "assistant", content = "找到 invoice.pdf")),
            StoredHistoryItem("m5", AgentMessage(role = "user", content = "打开看看"))
        )

        val plan = compactor.planCompaction(items, keepRecentGroups = 2)
        assertNotNull(plan)
        // Latest 2 groups (m4, m5) remain untouched; m1..m3 (including paired assistant+tool) stay together
        assertEquals(listOf("m1", "m2", "m3"), plan!!.toSummarize.map { it.id })
        assertEquals(listOf("m4", "m5"), plan.keptTail.map { it.id })

        val result = compactor.compact(fakeSummaryProvider, items, keepRecentGroups = 2).getOrThrow()
        assertEquals(listOf("m1", "m2", "m3"), result.compactedIds)
        assertTrue(result.summaryText.contains("整理发票"))
    }

    @Test
    fun buildEffectiveHistory_replacesCompactedMessagesAndBridgesUserTurns() {
        val compactor = ContextCompactor()
        val items = listOf(
            StoredHistoryItem("m1", AgentMessage(role = "user", content = "老消息1")),
            StoredHistoryItem("m2", AgentMessage(role = "assistant", content = "老回复1")),
            StoredHistoryItem(
                "s1",
                AgentMessage(role = "assistant", content = "摘要：用户需要整理下载目录"),
                isCompactionSummary = true,
                compactedMessageIds = setOf("m1", "m2")
            ),
            StoredHistoryItem("m3", AgentMessage(role = "user", content = "继续下一步"))
        )

        val effective = compactor.buildEffectiveHistory(items)
        assertEquals(3, effective.size)
        assertEquals("user", effective[0].role)
        assertTrue(effective[0].content.contains("整理下载目录"))
        // Bridge assistant message prevents consecutive user turns
        assertEquals("assistant", effective[1].role)
        assertEquals("user", effective[2].role)
        assertEquals("继续下一步", effective[2].content)
    }
}
