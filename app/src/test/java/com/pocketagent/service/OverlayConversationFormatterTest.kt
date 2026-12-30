package com.pocketagent.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OverlayConversationFormatterTest {

    @Test
    fun formatTranscript_handlesEmptyAndMultiTurnConversation() {
        assertEquals("", OverlayConversationFormatter.formatTranscript(emptyList()))
        assertEquals(
            "",
            OverlayConversationFormatter.formatTranscript(listOf(OverlayChatEntry("tool", "ignored"), OverlayChatEntry("user", "  ")))
        )

        val text = OverlayConversationFormatter.formatTranscript(
            listOf(
                OverlayChatEntry("user", "帮我开手电筒"),
                OverlayChatEntry("assistant", "手电筒已经打开啦。")
            )
        )
        assertEquals("你：帮我开手电筒\n\n助手：\n手电筒已经打开啦。", text)
    }

    @Test
    fun formatTranscript_respectsWindowTruncationAndTotalCap() {
        val entries = (1..12).map { i ->
            if (i % 2 == 1) OverlayChatEntry("user", "问题$i " + "甲".repeat(500))
            else OverlayChatEntry("assistant", "回答$i " + "乙".repeat(1_600))
        }
        val formatted = OverlayConversationFormatter.formatTranscript(
            entries = entries,
            maxEntries = 10,
            maxCharsPerOldEntry = 60,
            maxCharsLastEntry = 120,
            maxTotalChars = 300
        )
        assertFalse(formatted.contains("问题1 "))
        assertTrue(formatted.contains("回答12 "))
        assertTrue(formatted.contains("…"))
        assertTrue(formatted.length <= 300)
    }

    @Test
    fun composeLiveDisplay_andFormatIdleStatus_coverAllCases() {
        assertEquals("历史内容", OverlayConversationFormatter.composeLiveDisplay("历史内容", "  "))
        assertEquals("助手：\n你好", OverlayConversationFormatter.composeLiveDisplay("", "你好"))
        assertEquals(
            "你：在吗\n\n助手：\n在的",
            OverlayConversationFormatter.composeLiveDisplay("你：在吗", "在的")
        )

        assertEquals("当前对话：帮我开手电筒", OverlayConversationFormatter.formatIdleStatus("帮我开手电筒", true))
        assertEquals("当前对话", OverlayConversationFormatter.formatIdleStatus(null, true))
        assertEquals("点我展开对话…", OverlayConversationFormatter.formatIdleStatus("   ", false))
    }

    @Test
    fun formatTranscript_replacesMarkdownImagesWithCompactPlaceholders() {
        val transcript = OverlayConversationFormatter.formatTranscript(
            listOf(
                OverlayChatEntry("user", "夜鹭长什么样？"),
                OverlayChatEntry(
                    "assistant",
                    "这是夜鹭：\n![夜鹭成鸟](https://upload.wikimedia.org/Night_Heron_(adult).jpg)\n![](https://example.com/2.jpg)"
                )
            )
        )
        assertTrue(transcript.contains("[图片：夜鹭成鸟]"))
        assertTrue(transcript.contains("[图片]"))
        assertFalse(transcript.contains("https://upload.wikimedia.org"))
        assertFalse(transcript.contains("https://example.com"))

        val mediaTranscript = OverlayConversationFormatter.formatTranscript(
            listOf(
                OverlayChatEntry(
                    "assistant",
                    "![会议录音](/storage/emulated/0/a.mp3)\n![](https://cdn.example.com/clip.mp4?x=1)"
                )
            )
        )
        assertTrue(mediaTranscript.contains("[音频：会议录音]"))
        assertTrue(mediaTranscript.contains("[视频]"))
        assertFalse(mediaTranscript.contains("a.mp3"))
        assertFalse(mediaTranscript.contains("clip.mp4"))

        val linkedTranscript = OverlayConversationFormatter.formatTranscript(
            listOf(
                OverlayChatEntry(
                    "assistant",
                    "[![上海攻略](https://i0.hdslb.com/a.jpg)](https://www.bilibili.com/video/BV1xx/)\n[![笔记](https://ci.xiaohongshu.com/b.jpg)](https://www.xiaohongshu.com/explore/1)"
                )
            )
        )
        assertTrue(linkedTranscript.contains("[视频链接：上海攻略]"))
        assertTrue(linkedTranscript.contains("[链接：笔记]"))
        assertFalse(linkedTranscript.contains("hdslb.com"))
    }

    @Test
    fun buildDisplayMessages_filtersRolesAndCleansMediaPlaceholders() {
        val messages = OverlayConversationFormatter.buildDisplayMessages(
            entries = listOf(
                OverlayChatEntry("tool", "ignored"),
                OverlayChatEntry("user", "   "),
                OverlayChatEntry("user", "夜鹭长什么样？"),
                OverlayChatEntry(
                    "assistant",
                    "这是夜鹭：\n![夜鹭成鸟](https://upload.wikimedia.org/Night_Heron_(adult).jpg)\n![音频](https://example.com/a.mp3)\n![](https://example.com/b.mp4)"
                )
            )
        )
        assertEquals(2, messages.size)
        assertEquals("user", messages[0].role)
        assertEquals("夜鹭长什么样？", messages[0].text)
        assertFalse(messages[0].isLive)
        assertEquals("assistant", messages[1].role)
        assertFalse(messages[1].isLive)
        assertTrue(messages[1].text.contains("[图片：夜鹭成鸟]"))
        assertTrue(messages[1].text.contains("[音频：音频]"))
        assertTrue(messages[1].text.contains("[视频]"))
        assertFalse(messages[1].text.contains("wikimedia.org"))
    }

    @Test
    fun buildDisplayMessages_appendsLiveOutputWithoutMutatingHistory() {
        val history = listOf(
            OverlayChatEntry("user", "在吗"),
            OverlayChatEntry("assistant", "在的，请说。")
        )
        val messages = OverlayConversationFormatter.buildDisplayMessages(
            entries = history,
            liveAssistantOutput = "正在查询 ![示例](https://example.com/x.png)"
        )
        assertEquals(3, messages.size)
        assertEquals("在的，请说。", messages[1].text)
        assertFalse(messages[1].isLive)
        assertEquals("assistant", messages[2].role)
        assertTrue(messages[2].isLive)
        assertEquals("正在查询 [图片：示例]", messages[2].text)

        val blankLive = OverlayConversationFormatter.buildDisplayMessages(
            entries = history,
            liveAssistantOutput = "   "
        )
        assertEquals(2, blankLive.size)
        assertFalse(blankLive.last().isLive)
    }

    @Test
    fun buildDisplayMessages_respectsWindowAndTotalCharCapsKeepingNewest() {
        val entries = (1..10).map { i ->
            if (i % 2 == 1) OverlayChatEntry("user", "问题$i " + "甲".repeat(80))
            else OverlayChatEntry("assistant", "回答$i " + "乙".repeat(80))
        }
        val capped = OverlayConversationFormatter.buildDisplayMessages(
            entries = entries,
            maxEntries = 6,
            maxCharsPerOldEntry = 20,
            maxCharsLastEntry = 30,
            maxTotalChars = 55
        )
        assertTrue(capped.isNotEmpty())
        assertTrue(capped.last().text.startsWith("回答10 "))
        assertTrue(capped.sumOf { it.text.length } <= 55)
        assertFalse(capped.any { it.text.startsWith("问题1 ") })

        val singleLongLive = OverlayConversationFormatter.buildDisplayMessages(
            entries = entries,
            liveAssistantOutput = "头" + "丙".repeat(120) + "尾",
            maxTotalChars = 40
        )
        assertEquals(1, singleLongLive.size)
        assertTrue(singleLongLive[0].isLive)
        assertEquals(40, singleLongLive[0].text.length)
        assertTrue(singleLongLive[0].text.startsWith("…"))
        assertTrue(singleLongLive[0].text.endsWith("尾"))
    }

    @Test
    fun parseRichSegments_parsesBoldInlineCodeAndMediaCards() {
        val raw = """
            修好了，这次完整 10 秒都有声音：

            [视频: 猫和老鼠_10秒上半画面_新配乐_修复版]

            **原因**：之前用的 `-shortest` 参数有问题，已存到 `Download`。
        """.trimIndent()
        val segments = OverlayConversationFormatter.parseRichSegments(raw)
        assertEquals(3, segments.size)

        val mediaSeg = segments[1] as OverlayContentSegment.MediaCardSegment
        assertEquals("视频", mediaSeg.media.kind)
        assertEquals("猫和老鼠_10秒上半画面_新配乐_修复版", mediaSeg.media.title)

        val tailSeg = segments[2] as OverlayContentSegment.TextSegment
        assertTrue(tailSeg.runs.contains(OverlayInlineRun.Bold("原因")))
        assertTrue(tailSeg.runs.contains(OverlayInlineRun.Code("-shortest")))
        assertTrue(tailSeg.runs.contains(OverlayInlineRun.Code("Download")))
    }

    @Test
    fun parseRichSegments_preservesMarkdownMediaTargets() {
        val raw = "成品：\n![修复视频](/storage/emulated/0/Download/demo.mp4)\n[![B站](https://i0.hdslb.com/a.jpg)](https://www.bilibili.com/video/BV1xx/)"
        val segments = OverlayConversationFormatter.parseRichSegments(raw)
        val cards = segments.filterIsInstance<OverlayContentSegment.MediaCardSegment>()
        assertEquals(2, cards.size)
        assertEquals("视频", cards[0].media.kind)
        assertEquals("/storage/emulated/0/Download/demo.mp4", cards[0].media.target)
        assertEquals("视频链接", cards[1].media.kind)
        assertEquals("https://www.bilibili.com/video/BV1xx/", cards[1].media.target)
    }
}
