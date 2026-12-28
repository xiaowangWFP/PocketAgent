package com.pocketagent.core.agent

import com.pocketagent.core.llm.AgentMessage
import com.pocketagent.core.llm.ToolCallRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContextTrimmerTest {

    private val trimmer = ContextTrimmer()

    @Test
    fun foldHistoricalScreenSnapshots_keepsOnlyLatestAndPreservesActionPrefix() {
        val messages = listOf(
            AgentMessage(role = "system", content = "sys"),
            AgentMessage(role = "user", content = "打开蓝牙"),
            AgentMessage(
                role = "assistant",
                content = "",
                toolCalls = listOf(ToolCallRequest("c1", "phone_get_screen", "{}"))
            ),
            AgentMessage(
                role = "tool",
                toolCallId = "c1",
                toolName = "phone_get_screen",
                content = "App: com.android.settings\n[1] \"蓝牙\" (click)\n[2] \"WLAN\" (click)"
            ),
            AgentMessage(
                role = "assistant",
                content = "",
                toolCalls = listOf(ToolCallRequest("c2", "phone_action", """{"action":"click_node","nodeId":1}"""))
            ),
            AgentMessage(
                role = "tool",
                toolCallId = "c2",
                toolName = "phone_action",
                content = "已点击 [1] 蓝牙\n\n[当前屏幕]\nApp: com.android.settings\n[1] Switch \"蓝牙开关\" (off,click)\n[2] \"设备名称\" (click)\n[3] \"更多\" (click)"
            ),
            AgentMessage(
                role = "tool",
                toolCallId = "c_file",
                toolName = "read_file_content",
                content = "这是普通文件内容，不应被折叠。"
            ),
            AgentMessage(
                role = "assistant",
                content = "",
                toolCalls = listOf(ToolCallRequest("c3", "phone_action", """{"action":"click_node","nodeId":1}"""))
            ),
            AgentMessage(
                role = "tool",
                toolCallId = "c3",
                toolName = "phone_action",
                content = "已点击 [1] 蓝牙开关\n\n[当前屏幕]\nApp: com.android.settings\n[1] Switch \"蓝牙开关\" (on,click)"
            )
        )

        val trimmed = trimmer.trim(messages, maxContextTokens = 32_000)

        val firstScreen = trimmed.first { it.toolCallId == "c1" }.content
        assertEquals("[历史屏幕已折叠: com.android.settings，共 2 个节点]", firstScreen)

        val secondScreen = trimmed.first { it.toolCallId == "c2" }.content
        assertTrue(secondScreen.startsWith("已点击 [1] 蓝牙\n"))
        assertTrue(secondScreen.contains("[历史屏幕已折叠: com.android.settings，共 3 个节点]"))
        assertFalse(secondScreen.contains("设备名称"))

        val fileMsg = trimmed.first { it.toolCallId == "c_file" }.content
        assertEquals("这是普通文件内容，不应被折叠。", fileMsg)

        val latestScreen = trimmed.first { it.toolCallId == "c3" }.content
        assertTrue(latestScreen.contains("[当前屏幕]"))
        assertTrue(latestScreen.contains("[1] Switch \"蓝牙开关\" (on,click)"))
    }

    @Test
    fun trim_immutablePrefixCount_protectsEarlierTurnScreenFromRetroactiveFolding() {
        val messages = listOf(
            AgentMessage(role = "system", content = "sys"),
            AgentMessage(role = "user", content = "上一轮"),
            AgentMessage(
                role = "assistant",
                content = "",
                toolCalls = listOf(ToolCallRequest("old_c1", "phone_get_screen", "{}"))
            ),
            AgentMessage(
                role = "tool",
                toolCallId = "old_c1",
                toolName = "phone_get_screen",
                content = "App: com.old.app\n[1] \"旧按钮\" (click)\n[2] \"旧文本\" (text)"
            ),
            AgentMessage(role = "assistant", content = "上一轮完成"),
            AgentMessage(role = "user", content = "新一轮"),
            AgentMessage(
                role = "assistant",
                content = "",
                toolCalls = listOf(ToolCallRequest("new_c1", "phone_get_screen", "{}"))
            ),
            AgentMessage(
                role = "tool",
                toolCallId = "new_c1",
                toolName = "phone_get_screen",
                content = "App: com.new.app\n[1] \"新按钮\" (click)"
            )
        )

        // Messages 0..5 belong to previous turn + current user prompt and must remain immutable
        val trimmed = trimmer.trim(messages, maxContextTokens = 32_000, immutablePrefixCount = 6)

        val oldScreen = trimmed.first { it.toolCallId == "old_c1" }.content
        assertTrue(oldScreen.contains("旧按钮"))
        assertFalse(oldScreen.contains("历史屏幕已折叠"))

        val newScreen = trimmed.first { it.toolCallId == "new_c1" }.content
        assertTrue(newScreen.contains("新按钮"))
    }

    @Test
    fun foldHistoricalScreenSnapshots_skipsFoldingAcrossLargeNonScreenOutput() {
        val largeDoc = "文件内容".repeat(300) // ~480 estimated tokens (> 250)
        val messages = listOf(
            AgentMessage(
                role = "tool",
                toolCallId = "s1",
                toolName = "phone_get_screen",
                content = "App: com.android.settings\n[1] \"蓝牙\" (click)"
            ),
            AgentMessage(
                role = "tool",
                toolCallId = "doc1",
                toolName = "read_file_content",
                content = largeDoc
            ),
            AgentMessage(
                role = "tool",
                toolCallId = "s2",
                toolName = "phone_get_screen",
                content = "App: com.android.settings\n[1] \"WLAN\" (click)"
            )
        )

        val result = trimmer.foldHistoricalScreenSnapshots(
            messages = messages,
            startIndex = 0,
            maxInterveningTokensToFold = 250
        )

        val firstScreen = result.first { it.toolCallId == "s1" }.content
        assertTrue(firstScreen.contains("蓝牙"))
        assertFalse(firstScreen.contains("历史屏幕已折叠"))
    }

    @Test
    fun foldHistoricalScreenSnapshots_preservesVisionAndOfflineOcrSupplements() {
        val messages = listOf(
            AgentMessage(
                role = "tool",
                toolCallId = "s1",
                toolName = "phone_get_screen",
                content = "App: com.example.app\n[1] List (scroll)\n[2] Input \"q\" (edit)\n\n[视觉截屏补充]\n页面显示条目 A 与条目 B。"
            ),
            AgentMessage(
                role = "tool",
                toolCallId = "s2",
                toolName = "phone_action",
                content = "已执行滑动：up\n\n[当前屏幕]\nApp: com.example.app\n[1] List (scroll)\n\n[屏幕离线OCR补充]\n第一行  100\n第二行  200"
            ),
            AgentMessage(
                role = "tool",
                toolCallId = "s3",
                toolName = "phone_get_screen",
                content = "App: com.example.app\n[1] List (scroll)"
            )
        )

        val folded = trimmer.foldHistoricalScreenSnapshots(messages)
        val first = folded.first { it.toolCallId == "s1" }.content
        assertTrue(first.startsWith("[历史屏幕已折叠: com.example.app，共 2 个节点]"))
        assertTrue(first.contains("[视觉截屏补充]\n页面显示条目 A 与条目 B。"))

        val second = folded.first { it.toolCallId == "s2" }.content
        assertTrue(second.startsWith("已执行滑动：up\n[历史屏幕已折叠: com.example.app，共 1 个节点]"))
        assertTrue(second.contains("[屏幕离线OCR补充]\n第一行  100\n第二行  200"))

        assertEquals("App: com.example.app\n[1] List (scroll)", folded.first { it.toolCallId == "s3" }.content)
    }

    @Test
    fun pruneOldToolAttachmentImages_keepsLatestThreeAndProtectsRealUserImages() {
        val userImg = AgentMessage(role = "user", content = "用户上传图", imageBase64List = listOf("user_b64"), isToolAttachment = false)
        val att1 = AgentMessage(role = "user", content = "tool1", imageBase64List = listOf("t1"), isToolAttachment = true)
        val att2 = AgentMessage(role = "user", content = "tool2", imageBase64List = listOf("t2"), isToolAttachment = true)
        val att3 = AgentMessage(role = "user", content = "tool3", imageBase64List = listOf("t3"), isToolAttachment = true)
        val att4 = AgentMessage(role = "user", content = "tool4", imageBase64List = listOf("t4"), isToolAttachment = true)

        val pruned = trimmer.pruneOldToolAttachmentImages(listOf(userImg, att1, att2, att3, att4), maxKeptImageMessages = 3)
        assertEquals(listOf("user_b64"), pruned[0].imageBase64List)
        assertEquals(null, pruned[1].imageBase64List)
        assertTrue(pruned[1].content.contains("已释放"))
        assertEquals(listOf("t2"), pruned[2].imageBase64List)
        assertEquals(listOf("t3"), pruned[3].imageBase64List)
        assertEquals(listOf("t4"), pruned[4].imageBase64List)
    }

    @Test
    fun trim_keepsToolAttachmentGroupedWithItsToolCall() {
        val messages = listOf(
            AgentMessage(role = "system", content = "sys"),
            AgentMessage(role = "user", content = "旧对话".repeat(1800)),
            AgentMessage(
                role = "assistant",
                content = "",
                toolCalls = listOf(ToolCallRequest("c1", "phone_get_screen", "{}"))
            ),
            AgentMessage(role = "tool", toolCallId = "c1", toolName = "phone_get_screen", content = "ok"),
            AgentMessage(role = "user", content = "tool img", imageBase64List = listOf("img1"), isToolAttachment = true)
        )
        val trimmed = trimmer.trim(messages, maxContextTokens = 2_000)
        assertTrue(trimmed.any { it.toolCallId == "c1" })
        assertTrue(trimmed.any { it.isToolAttachment && it.imageBase64List == listOf("img1") })
        assertFalse(trimmed.any { !it.isToolAttachment && it.content.startsWith("旧对话") })
    }
}
