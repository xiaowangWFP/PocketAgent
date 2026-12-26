package com.pocketagent.ui.chat

import com.pocketagent.core.llm.ToolStepRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ThinkingTraceBuilderTest {

    @Test
    fun interleavesThoughtsAndParallelToolsInArrivalOrder_andRoundTripsJson() {
        val builder = ThinkingTraceBuilder()
        builder.appendReasoning("先思考")
        builder.appendReasoning("一下需要查什么")
        builder.onToolStarted("c1", "web_browser", """{"query":"kotlin"}""")
        builder.onToolFinished(
            ToolStepRecord(
                callId = "c1",
                toolName = "web_browser",
                argumentsJson = """{"query":"kotlin"}""",
                summary = "已完成 web_browser (120ms)",
                outputPreview = "search results...",
                success = true,
                durationMs = 120L
            )
        )
        builder.appendReasoning("拿到结果后继续分析")
        builder.onToolStarted("p1", "list_directory", """{"path":"Download"}""")
        builder.onToolStarted("p2", "search_files", """{"query":"pdf"}""")
        builder.onToolFinished(
            ToolStepRecord("p2", "search_files", """{"query":"pdf"}""", "ok p2", "pdf list", true, 50L)
        )
        builder.onToolFinished(
            ToolStepRecord("p1", "list_directory", """{"path":"Download"}""", "ok p1", "dir list", true, 80L)
        )
        builder.appendReasoning("整理最终答复")

        val snap = builder.snapshot()
        assertEquals(6, snap.size)
        assertEquals("先思考一下需要查什么", (snap[0] as ThinkingTraceItem.Thought).text)
        val c1 = snap[1] as ThinkingTraceItem.ToolCall
        assertFalse(c1.isRunning)
        assertEquals(120L, c1.durationMs)
        assertEquals("search results...", c1.outputPreview)
        assertEquals("拿到结果后继续分析", (snap[2] as ThinkingTraceItem.Thought).text)
        assertEquals("p1", (snap[3] as ThinkingTraceItem.ToolCall).callId)
        assertEquals("ok p1", (snap[3] as ThinkingTraceItem.ToolCall).summary)
        assertEquals("p2", (snap[4] as ThinkingTraceItem.ToolCall).callId)
        assertEquals("ok p2", (snap[4] as ThinkingTraceItem.ToolCall).summary)
        assertEquals("整理最终答复", (snap[5] as ThinkingTraceItem.Thought).text)

        val encoded = encodeThinkingTrace(snap)
        val decoded = decodeThinkingTrace(encoded)
        assertEquals(snap, decoded)
    }

    @Test
    fun fallbackTrace_rebuildsLegacyReasoningAndToolSteps() {
        val fallback = buildFallbackThinkingTrace(
            reasoning = "旧版思考内容",
            toolSteps = listOf(
                ToolStepRecord("x1", "ping", "{}", "done", "pong", true, 10L, narration = "准备调用")
            )
        )
        assertEquals(2, fallback.size)
        assertTrue((fallback[0] as ThinkingTraceItem.Thought).text.contains("旧版思考内容"))
        assertTrue((fallback[0] as ThinkingTraceItem.Thought).text.contains("准备调用"))
        assertEquals("x1", (fallback[1] as ThinkingTraceItem.ToolCall).callId)
    }
}
