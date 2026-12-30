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
}
