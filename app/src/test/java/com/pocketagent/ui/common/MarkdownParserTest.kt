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

    @Test
    fun parse_handlesStandaloneInterleavedGalleryBalancedParensTitleAndStreamingImage() {
        val interleaved = """
            夜鹭是一种中小型涉禽。
            ![夜鹭成鸟](https://upload.wikimedia.org/Night_Heron_(adult).jpg "维基百科")
            它们的头顶和背部为蓝黑色。
        """.trimIndent()
        val blocks = MarkdownParser.parse(interleaved)
        assertEquals(3, blocks.size)
        assertTrue(blocks[0] is MarkdownBlock.Paragraph)
        val img = blocks[1] as MarkdownBlock.Image
        assertEquals("夜鹭成鸟", img.alt)
        assertEquals("https://upload.wikimedia.org/Night_Heron_(adult).jpg", img.source)
        assertTrue(blocks[2] is MarkdownBlock.Paragraph)

        // Inline same-line {text}{image}{text}
        val sameLine = MarkdownParser.parse("前文 ![本地截图](/storage/emulated/0/DCIM/a.png) 后文")
        assertEquals(3, sameLine.size)
        assertTrue(sameLine[0] is MarkdownBlock.Paragraph)
        assertEquals("/storage/emulated/0/DCIM/a.png", (sameLine[1] as MarkdownBlock.Image).source)
        assertTrue(sameLine[2] is MarkdownBlock.Paragraph)

        // Consecutive images grouped into a gallery
        val galleryDoc = """
            ![图1](https://example.com/1.jpg)
            ![图2](<https://example.com/2.png> '标题')

            说明文字
        """.trimIndent()
        val groups = groupConsecutiveImageBlocks(MarkdownParser.parse(galleryDoc))
        assertEquals(2, groups.size)
        val gallery = groups[0] as MarkdownRenderGroup.ImageGallery
        assertEquals(2, gallery.images.size)
        assertEquals("https://example.com/2.png", gallery.images[1].source)
        assertTrue(groups[1] is MarkdownRenderGroup.SingleBlock)

        // Unclosed streaming syntax and unsafe schemes remain literal text
        val partial = MarkdownParser.parse("正在输出 ![夜鹭](https://example.com/half")
        assertEquals(1, partial.size)
        assertTrue(partial[0] is MarkdownBlock.Paragraph)

        val unsafe = MarkdownParser.parse("![bad](javascript:alert(1))")
        assertEquals(1, unsafe.size)
        assertTrue(unsafe[0] is MarkdownBlock.Paragraph)
    }

    @Test
    fun parse_handlesLocalSpacedPathsFileUriBlockedPathsAndListItemImages() {
        val spaced = MarkdownParser.parse("![我的截图](/storage/emulated/0/Download/my photo 01.png)")
        assertEquals(1, spaced.size)
        val spacedImg = spaced[0] as MarkdownBlock.Image
        assertEquals("我的截图", spacedImg.alt)
        assertEquals("/storage/emulated/0/Download/my photo 01.png", spacedImg.source)

        val spacedWithTitle = MarkdownParser.parse("""![图](/storage/emulated/0/a b.jpg "备注")""")
        assertEquals(1, spacedWithTitle.size)
        assertEquals("/storage/emulated/0/a b.jpg", (spacedWithTitle[0] as MarkdownBlock.Image).source)

        val fileUri = MarkdownParser.parse("![相机](file:///sdcard/DCIM/Camera/IMG (1).jpg)")
        assertEquals(1, fileUri.size)
        assertEquals("file:///sdcard/DCIM/Camera/IMG (1).jpg", (fileUri[0] as MarkdownBlock.Image).source)

        val blocked = MarkdownParser.parse("![sys](/system/x.png)")
        assertEquals(1, blocked.size)
        assertTrue(blocked[0] is MarkdownBlock.Paragraph)

        val bulletImages = MarkdownParser.parse(
            """
            - ![图1](/storage/emulated/0/1.jpg)
            1. 标题：![图2](/storage/emulated/0/2.png)
            """.trimIndent()
        )
        assertTrue(bulletImages[0] is MarkdownBlock.Image)
        assertEquals("/storage/emulated/0/1.jpg", (bulletImages[0] as MarkdownBlock.Image).source)
        assertTrue(bulletImages[1] is MarkdownBlock.BulletItem)
        assertTrue(bulletImages[2] is MarkdownBlock.Image)
        assertEquals("/storage/emulated/0/2.png", (bulletImages[2] as MarkdownBlock.Image).source)
    }

    @Test
    fun parse_classifiesAudioAndVideoAndDoesNotMergeThemIntoImageGallery() {
        val doc = """
            先听一下转换后的音频：
            ![会议录音](/storage/emulated/0/Documents/PocketAgent/Sandbox/meeting record.mp3)
            再看一段原视频：
            ![演示视频](https://cdn.example.com/demo.mp4?token=123)
            ![图A](https://example.com/a.jpg)
            ![图B](https://example.com/b.gif)
            - ![语音](content://media/external/audio/1.m4a)
        """.trimIndent()

        val blocks = MarkdownParser.parse(doc)
        assertTrue(blocks[0] is MarkdownBlock.Paragraph)
        val audio = blocks[1] as MarkdownBlock.Audio
        assertEquals("会议录音", audio.alt)
        assertEquals("/storage/emulated/0/Documents/PocketAgent/Sandbox/meeting record.mp3", audio.source)
        assertTrue(blocks[2] is MarkdownBlock.Paragraph)
        val video = blocks[3] as MarkdownBlock.Video
        assertEquals("演示视频", video.alt)
        assertEquals("https://cdn.example.com/demo.mp4?token=123", video.source)
        assertTrue(blocks[4] is MarkdownBlock.Image)
        assertTrue(blocks[5] is MarkdownBlock.Image)
        assertTrue(blocks[6] is MarkdownBlock.Audio)

        val groups = groupConsecutiveImageBlocks(blocks)
        assertEquals(6, groups.size)
        val gallery = groups[4] as MarkdownRenderGroup.ImageGallery
        assertEquals(2, gallery.images.size)
    }

    @Test
    fun parse_handlesLinkedMediaCardsInLinesInlineListsAndRejectsUnsafeOrPartial() {
        val doc = """
            推荐这条攻略：
            [![上海citywalk](https://i0.hdslb.com/bfs/archive/a.jpg)](https://www.bilibili.com/video/BV1xx411c7mD/)
            前文 [![MV封面](https://y.gtimg.cn/music/cover.jpg)](https://y.qq.com/n/yqq/mv/m/014.html) 后文
            - [![小红书笔记](https://ci.xiaohongshu.com/c.jpg)](https://www.xiaohongshu.com/explore/123)
            [![图1](https://example.com/1.jpg)](https://www.bilibili.com/video/BV1a/)
            ![普通图](https://example.com/2.jpg)
            [![危险](https://example.com/x.jpg)](javascript:alert(1))
            [![半截](https://example.com/half.jpg)](https://www.bilibili.com/video/BV
        """.trimIndent()

        val blocks = MarkdownParser.parse(doc)
        val card1 = blocks[1] as MarkdownBlock.LinkMediaCard
        assertEquals("上海citywalk", card1.title)
        assertEquals("https://i0.hdslb.com/bfs/archive/a.jpg", card1.coverUrl)
        assertEquals("https://www.bilibili.com/video/BV1xx411c7mD/", card1.targetUrl)

        // Inline same-line {text}{linkCard}{text}
        assertTrue(blocks[2] is MarkdownBlock.Paragraph)
        assertTrue(blocks[3] is MarkdownBlock.LinkMediaCard)
        assertTrue(blocks[4] is MarkdownBlock.Paragraph)

        // List item containing linked media card
        val listCard = blocks[5] as MarkdownBlock.LinkMediaCard
        assertEquals("小红书笔记", listCard.title)

        // Adjacent LinkMediaCard + plain Image are NOT merged into an image gallery
        val tailGroups = groupConsecutiveImageBlocks(listOf(blocks[6], blocks[7]))
        assertEquals(2, tailGroups.size)
        assertTrue(tailGroups[0] is MarkdownRenderGroup.SingleBlock)
        assertTrue(tailGroups[1] is MarkdownRenderGroup.ImageGallery)

        // Unsafe targetUrl and incomplete streaming syntax stay safe non-card blocks
        assertTrue(blocks.none { it is MarkdownBlock.LinkMediaCard && it.targetUrl.contains("javascript:") })
        assertTrue(blocks.none { it is MarkdownBlock.LinkMediaCard && it.title == "半截" })
    }

    @Test
    fun parse_autoUpgradesPlainVideoDetailLinksAndKeepsHomepagesAsInlineLinks() {
        val sample = """
            1. [超详细上海旅游攻略！三天两晚省心版](https://www.bilibili.com/video/BV1Xs5szVEZ9/)（约3分钟）
            3. [熬夜整理上海3天2晚旅游路线](https://www.douyin.com/video/7694568031825929701)
            普通首页链接：[哔哩哔哩](https://www.bilibili.com)
        """.trimIndent()

        val blocks = MarkdownParser.parse(sample)
        val biliCard = blocks[0] as MarkdownBlock.LinkMediaCard
        assertEquals("超详细上海旅游攻略！三天两晚省心版", biliCard.title)
        assertEquals("https://www.bilibili.com/video/BV1Xs5szVEZ9/", biliCard.targetUrl)
        assertEquals("", biliCard.coverUrl)

        assertTrue(blocks[1] is MarkdownBlock.Paragraph)

        val douyinCard = blocks[2] as MarkdownBlock.LinkMediaCard
        assertEquals("熬夜整理上海3天2晚旅游路线", douyinCard.title)
        assertEquals("https://www.douyin.com/video/7694568031825929701", douyinCard.targetUrl)

        val homepagePara = blocks[3] as MarkdownBlock.Paragraph
        assertTrue(homepagePara.spans.any { it is InlineSpan.Link && it.url == "https://www.bilibili.com" })
    }
}
