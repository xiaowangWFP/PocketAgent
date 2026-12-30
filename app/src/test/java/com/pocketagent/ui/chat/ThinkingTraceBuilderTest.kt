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

    @Test
    fun finalizeInterrupted_stopsOnlyInFlightTools_andDecodeSanitizesStaleRunningState() {
        val builder = ThinkingTraceBuilder()
        builder.appendReasoning("开始执行")
        builder.onToolStarted("done1", "list_directory", "{}")
        builder.onToolFinished(
            ToolStepRecord("done1", "list_directory", "{}", "已完成 list_directory", "files", true, 25L)
        )
        builder.onToolStarted("stuck1", "local_shell", """{"command":"sleep 10"}""")

        val finalized = builder.finalizeInterrupted("已手动停止")
        val done = finalized[1] as ThinkingTraceItem.ToolCall
        val stuck = finalized[2] as ThinkingTraceItem.ToolCall
        assertFalse(done.isRunning)
        assertTrue(done.success)
        assertEquals("已完成 list_directory", done.summary)
        assertFalse(stuck.isRunning)
        assertFalse(stuck.success)
        assertEquals("已手动停止", stuck.summary)

        val staleJson = """[{"type":"tool","callId":"c_stale","toolName":"local_shell","argumentsJson":"{}","isRunning":true}]"""
        val decoded = decodeThinkingTrace(staleJson)
        val item = decoded.single() as ThinkingTraceItem.ToolCall
        assertFalse(item.isRunning)
        assertFalse(item.success)
        assertEquals("已中断", item.summary)
    }

    @Test
    fun thoughtDurationTracking_andSemanticFormatters_andLegacyJsonDecode() {
        var now = 1_000L
        val builder = ThinkingTraceBuilder(clockMs = { now })
        builder.appendReasoning("第一步思考")
        now = 9_500L
        builder.appendReasoning("继续分析")
        now = 10_200L
        builder.onToolStarted("c1", "local_shell", """{"command":"id"}""")
        now = 10_500L
        builder.onToolFinished(ToolStepRecord("c1", "local_shell", """{"command":"id"}""", "ok", "uid=2000", true, 300L))
        now = 12_000L
        builder.appendReasoning("最终总结")
        now = 15_400L
        builder.finishActiveThought()

        val snap = builder.snapshot()
        assertEquals(9_200L, (snap[0] as ThinkingTraceItem.Thought).durationMs)
        assertEquals(3_400L, (snap[2] as ThinkingTraceItem.Thought).durationMs)

        // Duration formatting
        assertEquals("<1s", formatWorkDuration(400L))
        assertEquals("12s", formatWorkDuration(12_800L))
        assertEquals("3m", formatWorkDuration(180_000L))
        assertEquals("3m 5s", formatWorkDuration(185_000L))
        assertEquals("", formatThoughtDuration(0L))
        assertEquals("1 秒", formatThoughtDuration(500L))
        assertEquals("9 秒", formatThoughtDuration(9_200L))
        assertEquals("1 分 5 秒", formatThoughtDuration(65_000L))

        // Category summary
        val summary = summarizeToolCategories(
            listOf(
                ThinkingTraceItem.ToolCall("1", "read_file_content", "{}"),
                ThinkingTraceItem.ToolCall("2", "search_files", "{}"),
                ThinkingTraceItem.ToolCall("3", "local_shell", "{}"),
                ThinkingTraceItem.ToolCall("4", "device_control", "{}")
            )
        )
        assertEquals("浏览文件、运行命令、设备控制", summary)

        // Semantic tool row displays
        val shellDisplay = formatToolRowDisplay(
            ThinkingTraceItem.ToolCall("1", "local_shell", """{"command":"echo hi\n  world"}"""),
            isRunning = false
        )
        assertEquals("已运行", shellDisplay.verb)
        assertEquals("echo hi world", shellDisplay.subject)

        val readDisplay = formatToolRowDisplay(
            ThinkingTraceItem.ToolCall("2", "read_file_content", """{"path":"/storage/emulated/0/Documents/notes.md"}"""),
            isRunning = false
        )
        assertEquals("已读取", readDisplay.verb)
        assertEquals("notes.md", readDisplay.badge)

        val torchDisplay = formatToolRowDisplay(
            ThinkingTraceItem.ToolCall("3", "device_control", """{"action":"set_torch","enabled":true}"""),
            isRunning = true
        )
        assertEquals("正在执行", torchDisplay.verb)
        assertEquals("开启手电筒", torchDisplay.subject)

        val intentDisplay = formatToolRowDisplay(
            ThinkingTraceItem.ToolCall("4", "android_intent", """{"action":"launch_app","query":"微信"}"""),
            isRunning = false
        )
        assertEquals("已调用", intentDisplay.verb)
        assertEquals("打开应用 微信", intentDisplay.subject)

        val cpDisplay = formatToolRowDisplay(
            ThinkingTraceItem.ToolCall("5", "content_provider", """{"action":"query","uri":"sms"}"""),
            isRunning = false
        )
        assertEquals("已查询", cpDisplay.verb)
        assertEquals("sms", cpDisplay.subject)

        val webDisplay = formatToolRowDisplay(
            ThinkingTraceItem.ToolCall("6", "web_browser", """{"action":"open","url":"https://example.com/a/b"}"""),
            isRunning = false
        )
        assertEquals("已浏览", webDisplay.verb)
        assertEquals("example.com", webDisplay.subject)

        val imgDisplay = formatToolRowDisplay(
            ThinkingTraceItem.ToolCall("6b", "search_images", """{"query":"夜鹭"}"""),
            isRunning = false
        )
        assertEquals("已搜图", imgDisplay.verb)
        assertEquals("「夜鹭」", imgDisplay.subject)
        assertEquals(
            "搜索图片",
            summarizeToolCategories(listOf(ThinkingTraceItem.ToolCall("6b", "search_images", "{}")))
        )

        val ffDisplay = formatToolRowDisplay(
            ThinkingTraceItem.ToolCall("6c", "run_ffmpeg", """{"mode":"ffprobe","arguments":"-show_format a.mp4"}"""),
            isRunning = false
        )
        assertEquals("已探测", ffDisplay.verb)
        val genDisplay = formatToolRowDisplay(
            ThinkingTraceItem.ToolCall("6d", "generate_image", """{"prompt":"水彩夜鹭"}"""),
            isRunning = true
        )
        assertEquals("正在生图", genDisplay.verb)
        assertEquals("「水彩夜鹭」", genDisplay.subject)
        assertEquals(
            "音视频处理、生成图片",
            summarizeToolCategories(
                listOf(
                    ThinkingTraceItem.ToolCall("6c", "run_ffmpeg", "{}"),
                    ThinkingTraceItem.ToolCall("6d", "generate_image", "{}")
                )
            )
        )

        val badJsonDisplay = formatToolRowDisplay(
            ThinkingTraceItem.ToolCall("7", "local_shell", "not-json"),
            isRunning = false
        )
        assertEquals("已运行", badJsonDisplay.verb)

        // Legacy Thought JSON without durationMs decodes cleanly
        val legacyJson = """[{"type":"thought","id":"t_old","text":"old reasoning"}]"""
        val decoded = decodeThinkingTrace(legacyJson)
        val oldThought = decoded.single() as ThinkingTraceItem.Thought
        assertEquals(0L, oldThought.durationMs)
        assertEquals("old reasoning", oldThought.text)
    }
}
