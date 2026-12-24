package com.pocketagent.ui.common

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownParserTest {

    @Test
    fun parse_handlesHeadingsBulletsOrderedListsAndCodeBlocks() {
        val sample = """
            ## 操作步骤
            - 打开 **Chrome**
            1. 输入 `bilibili.com` 或 [哔哩哔哩](https://www.bilibili.com)
            ```kotlin
            println("ok")
            ```
        """.trimIndent()

        val blocks = MarkdownParser.parse(sample)
        assertEquals(4, blocks.size)
        assertTrue(blocks[0] is MarkdownBlock.Heading)
        assertEquals(2, (blocks[0] as MarkdownBlock.Heading).level)

        val bullet = blocks[1] as MarkdownBlock.BulletItem
        assertEquals("•", bullet.marker)
        assertTrue(bullet.spans.any { it is InlineSpan.Bold && it.text == "Chrome" })

        val ordered = blocks[2] as MarkdownBlock.BulletItem
        assertEquals("1.", ordered.marker)
        assertTrue(ordered.spans.any { it is InlineSpan.Code && it.text == "bilibili.com" })
        assertTrue(ordered.spans.any { it is InlineSpan.Link && it.label == "哔哩哔哩" })

        val code = blocks[3] as MarkdownBlock.CodeBlock
        assertEquals("kotlin", code.language)
        assertEquals("""println("ok")""", code.code)
    }

    @Test
    fun parse_isSafeWithUnclosedStreamingSyntax() {
        val partial = "正在整理 **未闭合加粗 和 `代码\n```text\nhello"
        val blocks = MarkdownParser.parse(partial)
        assertEquals(2, blocks.size)
        assertTrue(blocks[0] is MarkdownBlock.Paragraph)
        val code = blocks[1] as MarkdownBlock.CodeBlock
        assertEquals("hello", code.code)
    }

    @Test
    fun parse_handlesTablesBlockquotesAndHorizontalRules() {
        val doc = """
            > 提示：以下为汇总结果

            | 商家 | 金额 |
            | --- | ---: |
            | 星巴克 | **38** |
            | 滴滴 | 26.5 |

            ---
        """.trimIndent()
        val blocks = MarkdownParser.parse(doc)
        assertEquals(3, blocks.size)

        val quote = blocks[0] as MarkdownBlock.Blockquote
        assertTrue(quote.spans.any { it is InlineSpan.Plain && it.text.contains("汇总结果") })

        val table = blocks[1] as MarkdownBlock.Table
        assertEquals(2, table.headers.size)
        assertEquals(2, table.rows.size)
        assertTrue(table.rows[0][1].any { it is InlineSpan.Bold && it.text == "38" })

        assertTrue(blocks[2] is MarkdownBlock.HorizontalRule)
    }

    @Test
    fun parse_partialTableHeaderFallsBackToParagraph() {
        val partial = "| 商家 | 金额 |"
        val blocks = MarkdownParser.parse(partial)
        assertEquals(1, blocks.size)
        assertTrue(blocks[0] is MarkdownBlock.Paragraph)
    }
}
