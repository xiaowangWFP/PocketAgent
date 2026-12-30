package com.pocketagent.core.agent

import com.pocketagent.data.db.UserMemoryEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class SystemPromptBuilderTest {

    private val builder = SystemPromptBuilder()
    private val fixedTime = ZonedDateTime.of(2026, 12, 25, 1, 20, 0, 0, ZoneId.of("Asia/Shanghai"))
    private val sampleMemories = listOf(
        UserMemoryEntity(id = "m1", category = "folder_rule", content = "发票放到 Documents/发票/", updatedAt = 1L)
    )

    @Test
    fun build_defaultEnabled_includesDefaultAndAppendsCustom() {
        val result = builder.build(
            hasAllFilesAccess = true,
            memories = sampleMemories,
            phoneUseEnabled = true,
            accessibilityConnected = true,
            useDefaultPrompt = true,
            customPrompt = "每次回复末尾加上完成时间。",
            now = fixedTime
        )
        assertTrue(result.contains("PocketAgent"))
        assertTrue(result.contains("发票放到 Documents/发票/"))
        assertTrue(result.contains("用户自定义指令："))
        assertTrue(result.contains("每次回复末尾加上完成时间。"))
    }

    @Test
    fun build_defaultDisabledAndEmptyCustom_returnsBlank() {
        val result = builder.build(
            hasAllFilesAccess = true,
            memories = sampleMemories,
            phoneUseEnabled = true,
            accessibilityConnected = true,
            useDefaultPrompt = false,
            customPrompt = "   \n  ",
            now = fixedTime
        )
        assertEquals("", result)
    }

    @Test
    fun build_defaultDisabledWithCustom_returnsOnlyCustomPrompt() {
        val result = builder.build(
            hasAllFilesAccess = true,
            memories = sampleMemories,
            phoneUseEnabled = true,
            accessibilityConnected = true,
            useDefaultPrompt = false,
            customPrompt = "你是一个极简助手，直接回答。",
            now = fixedTime
        )
        assertEquals("你是一个极简助手，直接回答。", result)
        assertFalse(result.contains("PocketAgent"))
        assertFalse(result.contains("常用真实目录参考"))
    }

    @Test
    fun buildDefaultPrompt_isIdenticalAcrossDifferentMinutesSameDay_andStaticPrecedesDynamic() {
        val t1 = ZonedDateTime.of(2026, 12, 25, 1, 20, 0, 0, ZoneId.of("Asia/Shanghai"))
        val t2 = ZonedDateTime.of(2026, 12, 25, 14, 55, 30, 0, ZoneId.of("Asia/Shanghai"))

        val p1 = builder.buildDefaultPrompt(
            hasAllFilesAccess = true,
            memories = sampleMemories,
            phoneUseEnabled = true,
            accessibilityConnected = true,
            now = t1
        )
        val p2 = builder.buildDefaultPrompt(
            hasAllFilesAccess = true,
            memories = sampleMemories,
            phoneUseEnabled = true,
            accessibilityConnected = true,
            now = t2
        )

        assertEquals(p1, p2)
        assertFalse(p1.contains("01:20"))
        assertFalse(p1.contains("14:55"))
        assertTrue(p1.contains("2026-12-25"))
        assertTrue(p1.contains("android_intent"))
        assertTrue(p1.contains("content_provider"))
        assertTrue(p1.contains("device_control"))
        assertTrue(p1.contains("pa-tool"))
        assertTrue(p1.contains("search_images"))
        assertTrue(p1.contains("![简短说明](本机绝对路径)"))
        assertTrue(p1.contains("本机媒体默认内联"))
        assertTrue(p1.contains("在线流媒体留存对话"))
        assertTrue(p1.contains("积极图文并茂"))
        assertTrue(p1.contains("libopenh264"))
        assertTrue(p1.contains("run_ffmpeg"))
        assertTrue(p1.contains("run_python"))
        assertTrue(p1.indexOf("本机媒体默认内联") < p1.indexOf("调用 android_intent"))
        assertTrue(p1.contains("generate_image"))
        assertFalse(p1.contains("system_action"))
        assertFalse(p1.contains("app_manager"))
        assertFalse(p1.contains("media_store"))
        assertFalse(p1.contains("system_calendar_alarm"))
        assertFalse(p1.contains("search_contacts"))
        assertTrue(p1.contains("仅允许用户在「设置」页手动修改"))
        assertTrue(p1.contains("严禁 AI 自行修改"))
        assertTrue(p1.contains("及时止损与汇报"))

        val mode4 = builder.buildDefaultPrompt(
            hasAllFilesAccess = true,
            memories = sampleMemories,
            now = t1,
            executionMode = ExecutionMode.UNRESTRICTED
        )
        assertTrue(mode4.contains("安全设置/私有数据/界面仍严禁 AI 篡改"))
        assertTrue(mode4.contains("跳转外部应用仍须遵循用户在本对话的确认选择"))

        val staticRulesIdx = p1.indexOf("核心规范")
        val dateIdx = p1.indexOf("当前日期：")
        val memoryIdx = p1.indexOf("用户个人长期记忆")
        assertTrue(staticRulesIdx in 0 until dateIdx)
        assertTrue(dateIdx < memoryIdx)
    }

    @Test
    fun build_appendsOnDemandAndAlwaysSkillsAtTail() {
        val onDemand = com.pocketagent.core.plugin.SkillPlugin(
            id = "s1",
            name = "invoice-skill",
            description = "提取发票字段",
            instructions = "详细指令内容不应该直接出现",
            activationMode = com.pocketagent.core.plugin.SkillActivationMode.ON_DEMAND,
            enabled = true
        )
        val always = com.pocketagent.core.plugin.SkillPlugin(
            id = "s2",
            name = "tone-skill",
            description = "语气规范",
            instructions = "总是使用简洁分点中文回答。",
            activationMode = com.pocketagent.core.plugin.SkillActivationMode.ALWAYS,
            enabled = true
        )
        val result = builder.build(
            hasAllFilesAccess = true,
            memories = sampleMemories,
            useDefaultPrompt = true,
            customPrompt = "",
            now = fixedTime,
            enabledSkills = listOf(onDemand, always)
        )
        assertTrue(result.contains("use_skill"))
        assertTrue(result.contains("invoice-skill：提取发票字段"))
        assertFalse(result.contains("详细指令内容不应该直接出现"))
        assertTrue(result.contains("总是使用简洁分点中文回答。"))
        assertTrue(result.indexOf("核心规范") < result.indexOf("invoice-skill"))
    }

    @Test
    fun buildDefaultPrompt_thinkingLanguageDirective_matchesQueryAndPreservesKvPrefix() {
        val zh1 = builder.buildDefaultPrompt(
            hasAllFilesAccess = true,
            memories = sampleMemories,
            now = fixedTime,
            userQueryHint = "帮我查一下下载目录的PDF"
        )
        val zh2 = builder.buildDefaultPrompt(
            hasAllFilesAccess = true,
            memories = sampleMemories,
            now = fixedTime,
            userQueryHint = "今天北京天气怎么样？"
        )
        assertTrue(zh1.contains("内部思考过程（thinking / reasoning）与最终答复均优先使用用户提问时的语言"))
        assertTrue(zh1.contains("当前用户提问语言为中文：请优先使用中文输出思考过程"))
        assertEquals(zh1, zh2)

        val en = builder.buildDefaultPrompt(
            hasAllFilesAccess = true,
            memories = sampleMemories,
            now = fixedTime,
            userQueryHint = "Summarize the latest PDF in Downloads"
        )
        assertTrue(en.contains("请优先使用与用户当前提问一致的语言输出思考过程"))
        assertFalse(en.contains("当前用户提问语言为中文"))
    }

    @Test
    fun buildDefaultPrompt_shizukuActive_appendsDynamicTailOnlyWhenEnabled() {
        val off = builder.buildDefaultPrompt(
            hasAllFilesAccess = true,
            memories = sampleMemories,
            now = fixedTime,
            shizukuActive = false
        )
        val on = builder.buildDefaultPrompt(
            hasAllFilesAccess = true,
            memories = sampleMemories,
            now = fixedTime,
            shizukuActive = true
        )
        assertFalse(off.contains("Shizuku 提权状态"))
        assertTrue(on.contains("Shizuku 提权状态"))
        assertTrue(on.indexOf("核心规范") < on.indexOf("Shizuku 提权状态"))
    }
}
