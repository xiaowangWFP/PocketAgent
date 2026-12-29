package com.pocketagent.tools.file

import org.xml.sax.Attributes
import org.xml.sax.helpers.DefaultHandler
import java.io.InputStream
import java.util.zip.ZipInputStream
import javax.xml.parsers.SAXParserFactory

/**
 * Lightweight zero-dependency Office text extractor using ZipInputStream + SAX.
 * Avoids pulling Apache POI (~20+ MB) to keep the APK strictly <= 10 MB.
 */
object OfficeXmlParser {

    private class StopParsingException : RuntimeException()

    fun extractDocxText(inputStream: InputStream, maxChars: Int = 20_000): String {
        val sb = StringBuilder()
        ZipInputStream(inputStream).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                if (entry.name == "word/document.xml") {
                    parseWordDocumentXml(zip, sb, maxChars)
                    break
                }
                entry = zip.nextEntry
            }
        }
        return sb.toString().trim()
    }

    fun extractXlsxText(inputStream: InputStream, maxChars: Int = 20_000): String {
        val sharedStringsBytes: ByteArray?
        val sheets = sortedMapOf<String, ByteArray>()

        ZipInputStream(inputStream).use { zip ->
            var ssb: ByteArray? = null
            var entry = zip.nextEntry
            while (entry != null) {
                val name = entry.name
                when {
                    name == "xl/sharedStrings.xml" -> ssb = zip.readBytes()
                    name.startsWith("xl/worksheets/sheet") && name.endsWith(".xml") -> {
                        sheets[name] = zip.readBytes()
                    }
                }
                entry = zip.nextEntry
            }
            sharedStringsBytes = ssb
        }

        val sharedStrings = if (sharedStringsBytes != null) {
            parseSharedStrings(sharedStringsBytes.inputStream())
        } else {
            emptyList()
        }

        val sb = StringBuilder()
        for ((sheetName, bytes) in sheets) {
            if (sb.length >= maxChars) break
            val displayName = sheetName.substringAfterLast('/').removeSuffix(".xml")
            sb.appendLine("### $displayName")
            parseWorksheetXml(bytes.inputStream(), sharedStrings, sb, maxChars)
            sb.appendLine()
        }
        return sb.toString().trim()
    }

    fun extractPptxText(inputStream: InputStream, maxChars: Int = 20_000): String {
        val slides = sortedMapOf<Int, ByteArray>()
        var fallbackIdx = 10_000
        ZipInputStream(inputStream).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                val name = entry.name
                if (name.startsWith("ppt/slides/slide") && name.endsWith(".xml")) {
                    val num = name.substringAfter("ppt/slides/slide").removeSuffix(".xml").toIntOrNull()
                        ?: (fallbackIdx++)
                    slides[num] = zip.readBytes()
                }
                entry = zip.nextEntry
            }
        }
        val sb = StringBuilder()
        for ((slideNum, bytes) in slides) {
            if (sb.length >= maxChars) break
            sb.appendLine("### 第 $slideNum 页")
            parseDrawingTextXml(bytes.inputStream(), sb, maxChars)
            sb.appendLine()
        }
        return sb.toString().trim()
    }

    fun listZipEntries(inputStream: InputStream, maxEntries: Int = 100): List<String> {
        val entries = mutableListOf<String>()
        ZipInputStream(inputStream).use { zip ->
            var entry = zip.nextEntry
            while (entry != null && entries.size < maxEntries) {
                val name = entry.name
                if (!entry.isDirectory && !name.contains("..") && !name.startsWith("/")) {
                    val sizeKb = if (entry.size > 0) "${(entry.size / 1024.0).coerceAtLeast(0.1).let { String.format(java.util.Locale.US, "%.1f", it) }} KB" else "未知大小"
                    entries += "$name ($sizeKb)"
                }
                entry = zip.nextEntry
            }
        }
        return entries
    }

    fun extractZipEntryText(inputStream: InputStream, entryName: String, maxChars: Int = 20_000): String? {
        val target = entryName.trim().replace('\\', '/')
        if (target.isEmpty() || target.contains("..") || target.startsWith("/")) return null
        ZipInputStream(inputStream).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                if (!entry.isDirectory && entry.name.replace('\\', '/') == target) {
                    val ext = target.substringAfterLast('.', "").lowercase()
                    return when (ext) {
                        "docx" -> extractDocxText(NonClosingInputStream(zip), maxChars)
                        "xlsx" -> extractXlsxText(NonClosingInputStream(zip), maxChars)
                        "pptx" -> extractPptxText(NonClosingInputStream(zip), maxChars)
                        else -> {
                            val maxBytes = (maxChars.coerceAtLeast(1_000) * 4).coerceAtMost(2 * 1024 * 1024)
                            val bytes = readBoundedBytes(zip, maxBytes)
                            String(bytes, Charsets.UTF_8).take(maxChars)
                        }
                    }
                }
                entry = zip.nextEntry
            }
        }
        return null
    }

    private fun parseDrawingTextXml(stream: InputStream, out: StringBuilder, maxChars: Int) {
        val handler = object : DefaultHandler() {
            private var inText = false

            override fun startElement(uri: String?, localName: String?, qName: String, attributes: Attributes?) {
                if (qName == "a:t" || qName == "t") inText = true
            }

            override fun characters(ch: CharArray, start: Int, length: Int) {
                if (inText) appendLimited(out, String(ch, start, length), maxChars)
            }

            override fun endElement(uri: String?, localName: String?, qName: String) {
                when (qName) {
                    "a:t", "t" -> inText = false
                    "a:p", "p" -> appendLimited(out, "\n", maxChars)
                }
            }
        }
        runCatching {
            newSafeSaxParser().parse(stream, handler)
        }.onFailure { if (it !is StopParsingException) throw it }
    }

    private fun newSafeSaxParser() = SAXParserFactory.newInstance().apply {
        isNamespaceAware = false
        runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
        runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
        runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
    }.newSAXParser()

    private fun parseWordDocumentXml(stream: InputStream, out: StringBuilder, maxChars: Int) {
        val handler = object : DefaultHandler() {
            private var inText = false

            override fun startElement(uri: String?, localName: String?, qName: String, attributes: Attributes?) {
                when (qName) {
                    "w:t", "t" -> inText = true
                    "w:tab", "tab" -> appendLimited(out, "\t", maxChars)
                    "w:br", "br" -> appendLimited(out, "\n", maxChars)
                }
            }

            override fun characters(ch: CharArray, start: Int, length: Int) {
                if (inText) {
                    appendLimited(out, String(ch, start, length), maxChars)
                }
            }

            override fun endElement(uri: String?, localName: String?, qName: String) {
                when (qName) {
                    "w:t", "t" -> inText = false
                    "w:p", "p" -> appendLimited(out, "\n", maxChars)
                }
            }
        }
        runCatching {
            newSafeSaxParser().parse(NonClosingInputStream(stream), handler)
        }.onFailure { if (it !is StopParsingException) throw it }
    }

    private fun parseSharedStrings(stream: InputStream): List<String> {
        val strings = mutableListOf<String>()
        val handler = object : DefaultHandler() {
            private var inSi = false
            private var inT = false
            private val buf = StringBuilder()

            override fun startElement(uri: String?, localName: String?, qName: String, attributes: Attributes?) {
                when (qName) {
                    "si" -> {
                        inSi = true
                        buf.clear()
                    }
                    "t" -> if (inSi) inT = true
                }
            }

            override fun characters(ch: CharArray, start: Int, length: Int) {
                if (inSi && inT) buf.append(ch, start, length)
            }

            override fun endElement(uri: String?, localName: String?, qName: String) {
                when (qName) {
                    "t" -> inT = false
                    "si" -> {
                        inSi = false
                        strings += buf.toString()
                    }
                }
            }
        }
        newSafeSaxParser().parse(stream, handler)
        return strings
    }

    private fun parseWorksheetXml(
        stream: InputStream,
        sharedStrings: List<String>,
        out: StringBuilder,
        maxChars: Int
    ) {
        val handler = object : DefaultHandler() {
            private var cellType: String? = null
            private var inValue = false
            private var inInlineText = false
            private val valBuf = StringBuilder()
            private val rowCells = mutableListOf<String>()

            override fun startElement(uri: String?, localName: String?, qName: String, attributes: Attributes?) {
                when (qName) {
                    "row" -> rowCells.clear()
                    "c" -> {
                        cellType = attributes?.getValue("t")
                        valBuf.clear()
                    }
                    "v" -> inValue = true
                    "t" -> if (cellType == "inlineStr") inInlineText = true
                }
            }

            override fun characters(ch: CharArray, start: Int, length: Int) {
                if (inValue || inInlineText) valBuf.append(ch, start, length)
            }

            override fun endElement(uri: String?, localName: String?, qName: String) {
                when (qName) {
                    "v" -> inValue = false
                    "t" -> inInlineText = false
                    "c" -> {
                        val raw = valBuf.toString()
                        val resolved = if (cellType == "s") {
                            val idx = raw.toIntOrNull()
                            if (idx != null && idx in sharedStrings.indices) sharedStrings[idx] else raw
                        } else {
                            raw
                        }
                        if (resolved.isNotEmpty()) {
                            rowCells += resolved.replace('\n', ' ')
                        }
                        cellType = null
                    }
                    "row" -> {
                        if (rowCells.isNotEmpty()) {
                            appendLimited(out, rowCells.joinToString("\t") + "\n", maxChars)
                        }
                    }
                }
            }
        }
        runCatching {
            newSafeSaxParser().parse(stream, handler)
        }.onFailure { if (it !is StopParsingException) throw it }
    }

    private fun appendLimited(out: StringBuilder, text: String, maxChars: Int) {
        val remaining = maxChars - out.length
        if (remaining <= 0) throw StopParsingException()
        if (text.length <= remaining) {
            out.append(text)
        } else {
            out.append(text, 0, remaining)
            throw StopParsingException()
        }
    }

    private fun readBoundedBytes(input: InputStream, maxBytes: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(8 * 1024)
        var total = 0
        while (total < maxBytes) {
            val toRead = minOf(buf.size, maxBytes - total)
            val n = input.read(buf, 0, toRead)
            if (n <= 0) break
            out.write(buf, 0, n)
            total += n
        }
        return out.toByteArray()
    }

    private class NonClosingInputStream(private val delegate: InputStream) : InputStream() {
        override fun read(): Int = delegate.read()
        override fun read(b: ByteArray, off: Int, len: Int): Int = delegate.read(b, off, len)
        override fun close() {
            // Do not close outer ZipInputStream
        }
    }
}
