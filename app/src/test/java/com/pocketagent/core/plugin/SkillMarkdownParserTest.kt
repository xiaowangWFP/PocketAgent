package com.pocketagent.core.plugin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SkillMarkdownParserTest {

    @Test
    fun parse_withFrontmatter_extractsMetadataAndBody() {
        val raw = """
            ---
            name: invoice-helper
            description: Extract Chinese invoice fields
            activation: always
            ---
            # 发票提取指南
            请提取抬头、税号、金额、日期。
        """.trimIndent()

        val parsed = SkillMarkdownParser.parse(raw, fallbackName = "fallback.md")
        assertEquals("invoice-helper", parsed.name)
        assertEquals("Extract Chinese invoice fields", parsed.description)
        assertEquals(SkillActivationMode.ALWAYS, parsed.activationMode)
        assertTrue(parsed.instructions.startsWith("# 发票提取指南"))
        assertTrue(!parsed.instructions.contains("activation: always"))
    }

    @Test
    fun parse_withoutFrontmatter_fallsBackToHeadingAndFirstParagraph() {
        val raw = """
            # 周报生成规范

            根据用户提供的条目整理为本周进展、风险与下周计划。
        """.trimIndent()

        val parsed = SkillMarkdownParser.parse(raw, fallbackName = "weekly.md")
        assertEquals("周报生成规范", parsed.name)
        assertEquals("根据用户提供的条目整理为本周进展、风险与下周计划。", parsed.description)
        assertEquals(SkillActivationMode.ON_DEMAND, parsed.activationMode)
    }

    @Test
    fun sanitizeToolName_enforcesOpenAiFormatAndMaxLength() {
        assertEquals("mcp__my_server__search_docs", SkillMarkdownParser.sanitizeToolName("mcp", "My Server!", "search.docs"))
        val veryLong = SkillMarkdownParser.sanitizeToolName("mcp", "a".repeat(40), "b".repeat(40))
        assertTrue(veryLong.length <= 64)
        assertTrue(veryLong.matches(Regex("^[a-z0-9_-]+$")))
    }
}
