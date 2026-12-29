package com.pocketagent.tools.file

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class OfficeXmlParserTest {

    @Test
    fun extractDocxText_readsParagraphs() {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zip ->
            zip.putNextEntry(ZipEntry("word/document.xml"))
            zip.write(
                """
                <?xml version="1.0" encoding="UTF-8"?>
                <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
                  <w:body>
                    <w:p><w:r><w:t>PocketAgent 测试合同</w:t></w:r></w:p>
                    <w:p><w:r><w:t>违约金条款：10%</w:t></w:r></w:p>
                  </w:body>
                </w:document>
                """.trimIndent().toByteArray(Charsets.UTF_8)
            )
            zip.closeEntry()
        }

        val text = OfficeXmlParser.extractDocxText(baos.toByteArray().inputStream())
        assertTrue(text.contains("PocketAgent 测试合同"))
        assertTrue(text.contains("违约金条款：10%"))
    }

    @Test
    fun extractXlsxText_resolvesSharedStringsAndRows() {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zip ->
            zip.putNextEntry(ZipEntry("xl/sharedStrings.xml"))
            zip.write(
                """
                <?xml version="1.0" encoding="UTF-8"?>
                <sst><si><t>商家</t></si><si><t>高铁票</t></si></sst>
                """.trimIndent().toByteArray(Charsets.UTF_8)
            )
            zip.closeEntry()

            zip.putNextEntry(ZipEntry("xl/worksheets/sheet1.xml"))
            zip.write(
                """
                <?xml version="1.0" encoding="UTF-8"?>
                <worksheet><sheetData>
                  <row r="1"><c t="s"><v>0</v></c><c t="inlineStr"><is><t>金额</t></is></c></row>
                  <row r="2"><c t="s"><v>1</v></c><c><v>553.0</v></c></row>
                </sheetData></worksheet>
                """.trimIndent().toByteArray(Charsets.UTF_8)
            )
            zip.closeEntry()
        }

        val text = OfficeXmlParser.extractXlsxText(baos.toByteArray().inputStream())
        assertTrue(text.contains("商家\t金额"))
        assertTrue(text.contains("高铁票\t553.0"))
    }

    @Test
    fun extractPptxText_andZipHelpers_workSafely() {
        val pptx = ByteArrayOutputStream()
        ZipOutputStream(pptx).use { zip ->
            zip.putNextEntry(ZipEntry("ppt/slides/slide2.xml"))
            zip.write("""<p:sld xmlns:p="http://p" xmlns:a="http://a"><a:p><a:r><a:t>第二页总结</a:t></a:r></a:p></p:sld>""".toByteArray())
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("ppt/slides/slide1.xml"))
            zip.write("""<p:sld xmlns:p="http://p" xmlns:a="http://a"><a:p><a:r><a:t>第一页标题</a:t></a:r></a:p></p:sld>""".toByteArray())
            zip.closeEntry()
        }
        val pptText = OfficeXmlParser.extractPptxText(pptx.toByteArray().inputStream())
        assertTrue(pptText.indexOf("第 1 页") < pptText.indexOf("第 2 页"))
        assertTrue(pptText.contains("第一页标题") && pptText.contains("第二页总结"))

        val archive = ByteArrayOutputStream()
        ZipOutputStream(archive).use { zip ->
            zip.putNextEntry(ZipEntry("docs/note.txt"))
            zip.write("你好世界".toByteArray(Charsets.UTF_8))
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("../evil.txt"))
            zip.write("bad".toByteArray(Charsets.UTF_8))
            zip.closeEntry()
        }
        val list = OfficeXmlParser.listZipEntries(archive.toByteArray().inputStream())
        assertTrue(list.any { it.startsWith("docs/note.txt") })
        assertTrue(list.none { it.contains("..") })
        val content = OfficeXmlParser.extractZipEntryText(archive.toByteArray().inputStream(), "docs/note.txt")
        assertTrue(content == "你好世界")
        assertTrue(OfficeXmlParser.extractZipEntryText(archive.toByteArray().inputStream(), "../evil.txt") == null)
    }

    @Test
    fun extractZipEntryText_readsBoundedPrefixFromLargeArchiveEntry() {
        val jar = ByteArrayOutputStream()
        val bigText = "A".repeat(20_000)
        ZipOutputStream(jar).use { zip ->
            zip.putNextEntry(ZipEntry("index-v1.json"))
            zip.write(bigText.toByteArray(Charsets.UTF_8))
            zip.closeEntry()
        }
        val extracted = OfficeXmlParser.extractZipEntryText(
            inputStream = jar.toByteArray().inputStream(),
            entryName = "index-v1.json",
            maxChars = 1_500
        )
        assertTrue(extracted != null && extracted.length == 1_500)
    }
}
