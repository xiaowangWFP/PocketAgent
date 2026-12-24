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
}
