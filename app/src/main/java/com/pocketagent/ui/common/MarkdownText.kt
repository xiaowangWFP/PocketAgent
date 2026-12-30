package com.pocketagent.ui.common

import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pocketagent.core.media.ImageUrlSanitizer
import com.pocketagent.core.media.InlineMediaType
import com.pocketagent.core.media.MediaSourceClassifier
import com.pocketagent.ui.theme.PocketTheme
import kotlinx.coroutines.delay
import java.io.File
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

sealed interface InlineSpan {
    data class Plain(val text: String) : InlineSpan
    data class Bold(val text: String) : InlineSpan
    data class Italic(val text: String) : InlineSpan
    data class Code(val text: String) : InlineSpan
    data class Link(val label: String, val url: String) : InlineSpan
}

sealed interface MarkdownBlock {
    data class Heading(val level: Int, val spans: List<InlineSpan>) : MarkdownBlock
    data class CodeBlock(val language: String, val code: String) : MarkdownBlock
    data class BulletItem(val marker: String, val spans: List<InlineSpan>) : MarkdownBlock
    data class Blockquote(val spans: List<InlineSpan>) : MarkdownBlock
    data object HorizontalRule : MarkdownBlock
    data class Table(
        val headers: List<List<InlineSpan>>,
        val rows: List<List<List<InlineSpan>>>
    ) : MarkdownBlock
    data class Image(val alt: String, val source: String) : MarkdownBlock
    data class Audio(val alt: String, val source: String) : MarkdownBlock
    data class Video(val alt: String, val source: String) : MarkdownBlock
    data class LinkMediaCard(val title: String, val coverUrl: String, val targetUrl: String) : MarkdownBlock
    data class Paragraph(val spans: List<InlineSpan>) : MarkdownBlock
}

sealed interface MarkdownRenderGroup {
    data class SingleBlock(val block: MarkdownBlock) : MarkdownRenderGroup
    data class ImageGallery(val images: List<MarkdownBlock.Image>) : MarkdownRenderGroup
}

fun groupConsecutiveImageBlocks(blocks: List<MarkdownBlock>): List<MarkdownRenderGroup> {
    if (blocks.isEmpty()) return emptyList()
    val groups = mutableListOf<MarkdownRenderGroup>()
    var i = 0
    while (i < blocks.size) {
        val current = blocks[i]
        if (current is MarkdownBlock.Image) {
            val batch = mutableListOf<MarkdownBlock.Image>()
            while (i < blocks.size && blocks[i] is MarkdownBlock.Image) {
                batch += blocks[i] as MarkdownBlock.Image
                i++
            }
            groups += MarkdownRenderGroup.ImageGallery(batch)
        } else {
            groups += MarkdownRenderGroup.SingleBlock(current)
            i++
        }
    }
    return groups
}

/**
 * Pure Kotlin streaming-safe Markdown subset parser (headings, fenced code, bullets, ordered lists,
 * blockquotes, horizontal rules, GFM tables, bold, italic, inline code, links).
 * Unclosed delimiters gracefully stay literal text.
 */
object MarkdownParser {

    private val headingRegex = Regex("^(#{1,4})\\s+(.+)$")
    private val bulletRegex = Regex("^\\s*[-*+]\\s+(.+)$")
    private val orderedRegex = Regex("^\\s*(\\d+\\.)\\s+(.+)$")
    private val hrRegex = Regex("^\\s*([-*_])(\\s*\\1){2,}\\s*$")
    private val tableSepRegex = Regex("^\\|?\\s*:?-{3,}:?\\s*(\\|\\s*:?-{3,}:?\\s*)*\\|?$")

    fun parse(input: String): List<MarkdownBlock> {
        if (input.isEmpty()) return emptyList()
        val lines = input.replace("\r\n", "\n").split('\n')
        val blocks = mutableListOf<MarkdownBlock>()
        var i = 0

        while (i < lines.size) {
            val line = lines[i]
            val trimmed = line.trimStart()

            if (trimmed.startsWith("```")) {
                val lang = trimmed.removePrefix("```").trim()
                val codeLines = mutableListOf<String>()
                i++
                while (i < lines.size && !lines[i].trimStart().startsWith("```")) {
                    codeLines += lines[i]
                    i++
                }
                if (i < lines.size) i++ // skip closing ```
                blocks += MarkdownBlock.CodeBlock(lang, codeLines.joinToString("\n"))
                continue
            }

            if (line.isBlank()) {
                i++
                continue
            }

            if (hrRegex.matches(trimmed)) {
                blocks += MarkdownBlock.HorizontalRule
                i++
                continue
            }

            // GFM table: header row containing '|' followed by separator row
            if (isTableStart(lines, i)) {
                val headerCells = splitTableRow(lines[i]).map { parseInline(it) }
                i += 2 // skip header + separator
                val bodyRows = mutableListOf<List<List<InlineSpan>>>()
                while (i < lines.size && lines[i].isNotBlank() && lines[i].contains('|')) {
                    val rowCells = splitTableRow(lines[i]).map { parseInline(it) }
                    val normalized = if (rowCells.size < headerCells.size) {
                        rowCells + List(headerCells.size - rowCells.size) { emptyList() }
                    } else {
                        rowCells.take(headerCells.size)
                    }
                    bodyRows += normalized
                    i++
                }
                blocks += MarkdownBlock.Table(headerCells, bodyRows)
                continue
            }

            if (trimmed.startsWith(">")) {
                val quoteLines = mutableListOf<String>()
                while (i < lines.size && lines[i].trimStart().startsWith(">")) {
                    val stripped = lines[i].trimStart().removePrefix(">").removePrefix(" ")
                    quoteLines += stripped
                    i++
                }
                blocks += MarkdownBlock.Blockquote(parseInline(quoteLines.joinToString("\n")))
                continue
            }

            val headingMatch = headingRegex.matchEntire(trimmed)
            if (headingMatch != null) {
                val level = headingMatch.groupValues[1].length
                blocks += MarkdownBlock.Heading(level, parseInline(headingMatch.groupValues[2]))
                i++
                continue
            }

            val bulletMatch = bulletRegex.matchEntire(line)
            if (bulletMatch != null) {
                emitListItemWithImages("•", bulletMatch.groupValues[1], blocks)
                i++
                continue
            }

            val orderedMatch = orderedRegex.matchEntire(line)
            if (orderedMatch != null) {
                emitListItemWithImages(orderedMatch.groupValues[1], orderedMatch.groupValues[2], blocks)
                i++
                continue
            }

            val paraLines = mutableListOf(line)
            i++
            while (i < lines.size) {
                val next = lines[i]
                val nextTrimmed = next.trimStart()
                if (next.isBlank() ||
                    nextTrimmed.startsWith("```") ||
                    nextTrimmed.startsWith(">") ||
                    hrRegex.matches(nextTrimmed) ||
                    isTableStart(lines, i) ||
                    headingRegex.matches(nextTrimmed) ||
                    bulletRegex.matches(next) ||
                    orderedRegex.matches(next)
                ) {
                    break
                }
                paraLines += next
                i++
            }
            blocks += splitParagraphAndImages(paraLines.joinToString("\n"))
        }

        return blocks
    }

    private data class ParsedMarkdownImage(
        val alt: String,
        val source: String,
        val endIndexExclusive: Int
    )

    private fun emitListItemWithImages(
        marker: String,
        body: String,
        out: MutableList<MarkdownBlock>
    ) {
        val parts = splitParagraphAndImages(body)
        if (parts.none {
                it is MarkdownBlock.Image ||
                    it is MarkdownBlock.Audio ||
                    it is MarkdownBlock.Video ||
                    it is MarkdownBlock.LinkMediaCard
            }
        ) {
            out += MarkdownBlock.BulletItem(marker, parseInline(body))
            return
        }
        parts.forEachIndexed { idx, block ->
            if (idx == 0 && block is MarkdownBlock.Paragraph) {
                out += MarkdownBlock.BulletItem(marker, block.spans)
            } else {
                out += block
            }
        }
    }

    private fun splitParagraphAndImages(paragraphText: String): List<MarkdownBlock> {
        val blocks = mutableListOf<MarkdownBlock>()
        var cursor = 0
        var scan = 0

        while (scan < paragraphText.length) {
            if (paragraphText[scan] == '[' &&
                scan + 2 < paragraphText.length &&
                paragraphText[scan + 1] == '!' &&
                paragraphText[scan + 2] == '['
            ) {
                val linked = tryParseLinkedImageAt(paragraphText, scan)
                if (linked != null) {
                    val before = paragraphText.substring(cursor, scan).trim()
                    if (before.isNotEmpty()) {
                        blocks += MarkdownBlock.Paragraph(parseInline(before))
                    }
                    blocks += MarkdownBlock.LinkMediaCard(
                        title = linked.title,
                        coverUrl = linked.coverUrl,
                        targetUrl = linked.targetUrl
                    )
                    cursor = linked.endIndexExclusive
                    scan = linked.endIndexExclusive
                    continue
                }
            }
            if (paragraphText[scan] == '[' && (scan == 0 || paragraphText[scan - 1] != '!')) {
                val videoLink = tryParseVideoDetailLinkAt(paragraphText, scan)
                if (videoLink != null) {
                    val before = paragraphText.substring(cursor, scan).trim()
                    if (before.isNotEmpty()) {
                        blocks += MarkdownBlock.Paragraph(parseInline(before))
                    }
                    blocks += MarkdownBlock.LinkMediaCard(
                        title = videoLink.title,
                        coverUrl = "",
                        targetUrl = videoLink.targetUrl
                    )
                    cursor = videoLink.endIndexExclusive
                    scan = videoLink.endIndexExclusive
                    continue
                }
            }
            if (paragraphText[scan] == '!' && scan + 1 < paragraphText.length && paragraphText[scan + 1] == '[') {
                val parsed = tryParseImageAt(paragraphText, scan)
                if (parsed != null) {
                    val before = paragraphText.substring(cursor, scan).trim()
                    if (before.isNotEmpty()) {
                        blocks += MarkdownBlock.Paragraph(parseInline(before))
                    }
                    blocks += when (MediaSourceClassifier.classify(parsed.source)) {
                        InlineMediaType.AUDIO -> MarkdownBlock.Audio(parsed.alt, parsed.source)
                        InlineMediaType.VIDEO -> MarkdownBlock.Video(parsed.alt, parsed.source)
                        InlineMediaType.IMAGE -> MarkdownBlock.Image(parsed.alt, parsed.source)
                    }
                    cursor = parsed.endIndexExclusive
                    scan = parsed.endIndexExclusive
                    continue
                }
            }
            scan++
        }

        val tail = paragraphText.substring(cursor).trim()
        if (tail.isNotEmpty()) {
            blocks += MarkdownBlock.Paragraph(parseInline(tail))
        }
        return blocks
    }

    private data class ParsedLinkedImage(
        val title: String,
        val coverUrl: String,
        val targetUrl: String,
        val endIndexExclusive: Int
    )

    /**
     * Automatically upgrades plain `[title](videoDetailUrl)` Markdown links (Bilibili BV/av,
     * YouTube watch/shorts/youtu.be, Douyin video, QQ Music MV, etc.) into rich preview cards.
     * Platform homepages and search pages remain ordinary inline links.
     */
    private fun tryParseVideoDetailLinkAt(text: String, startIndex: Int): ParsedLinkedImage? {
        if (startIndex >= text.length || text[startIndex] != '[') return null
        if (startIndex > 0 && text[startIndex - 1] == '!') return null
        val labelStart = startIndex + 1
        var idx = labelStart
        var labelEnd = -1
        while (idx < text.length) {
            val ch = text[idx]
            if (ch == '\n' || ch == '\r') return null
            if (ch == ']' && (idx == labelStart || text[idx - 1] != '\\')) {
                labelEnd = idx
                break
            }
            idx++
        }
        if (labelEnd <= labelStart || labelEnd + 1 >= text.length || text[labelEnd + 1] != '(') return null
        val label = text.substring(labelStart, labelEnd).replace("\\]", "]").trim()
        if (label.isEmpty()) return null

        var pos = skipInlineSpaces(text, labelEnd + 2)
        if (pos >= text.length) return null
        val urlStart = pos
        var depth = 0
        var urlEnd = -1
        var foundClose = -1
        while (pos < text.length) {
            val ch = text[pos]
            if (ch == '\n' || ch == '\r') return null
            when (ch) {
                '(' -> depth++
                ')' -> {
                    if (depth == 0) {
                        urlEnd = pos
                        foundClose = pos
                        break
                    } else {
                        depth--
                    }
                }
                ' ', '\t' -> {
                    if (depth == 0) {
                        urlEnd = pos
                        foundClose = skipOptionalTitleAndFindCloseParen(text, pos) ?: return null
                        break
                    }
                }
            }
            pos++
        }
        if (urlEnd < 0 || foundClose < 0) return null
        val targetUrl = text.substring(urlStart, urlEnd).trim()
        if (!MediaSourceClassifier.isRichVideoDetailUrl(targetUrl)) return null
        return ParsedLinkedImage(
            title = label,
            coverUrl = "",
            targetUrl = targetUrl,
            endIndexExclusive = foundClose + 1
        )
    }

    /**
     * Scans standard Markdown linked images `[![title](coverUrl)](targetUrl)` for rich link cards.
     */
    private fun tryParseLinkedImageAt(text: String, startIndex: Int): ParsedLinkedImage? {
        if (!text.startsWith("[![", startIndex)) return null
        val inner = tryParseImageAt(text, startIndex + 1) ?: return null
        var pos = inner.endIndexExclusive
        if (pos + 1 >= text.length || text[pos] != ']' || text[pos + 1] != '(') return null
        pos += 2
        pos = skipInlineSpaces(text, pos)
        if (pos >= text.length) return null

        val targetUrl: String
        val closeParen: Int
        if (text[pos] == '<') {
            val closeAngle = text.indexOf('>', pos + 1)
            if (closeAngle < 0) return null
            val candidate = text.substring(pos + 1, closeAngle).trim()
            if (candidate.contains('\n') || candidate.contains('\r')) return null
            pos = skipInlineSpaces(text, closeAngle + 1)
            closeParen = skipOptionalTitleAndFindCloseParen(text, pos) ?: return null
            targetUrl = candidate
        } else {
            val urlStart = pos
            var depth = 0
            var urlEnd = -1
            var foundClose = -1
            while (pos < text.length) {
                val ch = text[pos]
                if (ch == '\n' || ch == '\r') return null
                when (ch) {
                    '(' -> depth++
                    ')' -> {
                        if (depth == 0) {
                            urlEnd = pos
                            foundClose = pos
                            break
                        } else {
                            depth--
                        }
                    }
                    ' ', '\t' -> {
                        if (depth == 0) {
                            urlEnd = pos
                            foundClose = skipOptionalTitleAndFindCloseParen(text, pos) ?: return null
                            break
                        }
                    }
                }
                pos++
            }
            if (urlEnd < 0 || foundClose < 0) return null
            targetUrl = text.substring(urlStart, urlEnd).trim()
            closeParen = foundClose
        }

        if (!ImageUrlSanitizer.isSafeHttpUrl(targetUrl)) return null
        return ParsedLinkedImage(
            title = inner.alt,
            coverUrl = inner.source,
            targetUrl = targetUrl,
            endIndexExclusive = closeParen + 1
        )
    }

    /**
     * Scans a Markdown image `![alt](url "optional title")` with balanced parenthesis support
     * (for URLs like Wikimedia `File_(adult).jpg`). Returns null for incomplete streaming syntax
     * or unsafe schemes so partial/unsafe inputs remain harmless literal text.
     */
    private fun tryParseImageAt(text: String, startIndex: Int): ParsedMarkdownImage? {
        if (!text.startsWith("![", startIndex)) return null
        val altStart = startIndex + 2
        var idx = altStart
        var altEnd = -1
        while (idx < text.length) {
            val ch = text[idx]
            if (ch == '\n' || ch == '\r') return null
            if (ch == ']' && (idx == altStart || text[idx - 1] != '\\')) {
                altEnd = idx
                break
            }
            idx++
        }
        if (altEnd < 0 || altEnd + 1 >= text.length || text[altEnd + 1] != '(') return null

        val rawAlt = text.substring(altStart, altEnd).replace("\\]", "]").trim()
        var pos = altEnd + 2
        while (pos < text.length && (text[pos] == ' ' || text[pos] == '\t')) pos++
        if (pos >= text.length) return null

        val rawSource: String
        val closeParen: Int

        if (text[pos] == '<') {
            val closeAngle = text.indexOf('>', pos + 1)
            if (closeAngle < 0) return null
            val candidate = text.substring(pos + 1, closeAngle).trim()
            if (candidate.contains('\n') || candidate.contains('\r')) return null
            pos = closeAngle + 1
            while (pos < text.length && (text[pos] == ' ' || text[pos] == '\t')) pos++
            closeParen = skipOptionalTitleAndFindCloseParen(text, pos) ?: return null
            rawSource = candidate
        } else {
            val urlStart = pos
            val isLocalCandidate = text.startsWith("/", pos) ||
                text.startsWith("file://", pos, ignoreCase = true) ||
                text.startsWith("content://", pos, ignoreCase = true)
            var depth = 0
            var urlEnd = -1
            var foundClose = -1
            while (pos < text.length) {
                val ch = text[pos]
                if (ch == '\n' || ch == '\r') return null
                when (ch) {
                    '(' -> depth++
                    ')' -> {
                        if (depth == 0) {
                            urlEnd = pos
                            foundClose = pos
                            break
                        } else {
                            depth--
                        }
                    }
                    ' ', '\t' -> {
                        if (depth == 0) {
                            if (isLocalCandidate) {
                                val titleClose = skipOptionalTitleAndFindCloseParen(text, pos)
                                val nextNonSpace = skipInlineSpaces(text, pos)
                                val looksLikeTitleOrEnd = titleClose != null &&
                                    nextNonSpace < text.length &&
                                    (text[nextNonSpace] == '"' || text[nextNonSpace] == '\'' || text[nextNonSpace] == ')')
                                if (looksLikeTitleOrEnd) {
                                    urlEnd = pos
                                    foundClose = titleClose!!
                                    break
                                }
                            } else {
                                urlEnd = pos
                                foundClose = skipOptionalTitleAndFindCloseParen(text, pos) ?: return null
                                break
                            }
                        }
                    }
                }
                pos++
            }
            if (urlEnd < 0 || foundClose < 0) return null
            rawSource = text.substring(urlStart, urlEnd).trim()
            closeParen = foundClose
        }

        if (rawSource.isEmpty()) return null
        val safe = ImageUrlSanitizer.isSafeRemoteImageUrl(rawSource) ||
            ImageUrlSanitizer.isSafeLocalImageSource(rawSource)
        if (!safe) return null

        return ParsedMarkdownImage(
            alt = rawAlt,
            source = rawSource,
            endIndexExclusive = closeParen + 1
        )
    }

    private fun skipInlineSpaces(text: String, startPos: Int): Int {
        var pos = startPos
        while (pos < text.length && (text[pos] == ' ' || text[pos] == '\t')) pos++
        return pos
    }

    private fun skipOptionalTitleAndFindCloseParen(text: String, startPos: Int): Int? {
        var pos = startPos
        while (pos < text.length && (text[pos] == ' ' || text[pos] == '\t')) pos++
        if (pos >= text.length) return null
        if (text[pos] == ')') return pos
        val quote = text[pos]
        if (quote != '"' && quote != '\'') return null
        pos++
        while (pos < text.length) {
            val ch = text[pos]
            if (ch == '\n' || ch == '\r') return null
            if (ch == quote && text[pos - 1] != '\\') {
                pos++
                while (pos < text.length && (text[pos] == ' ' || text[pos] == '\t')) pos++
                return if (pos < text.length && text[pos] == ')') pos else null
            }
            pos++
        }
        return null
    }

    private fun isTableStart(lines: List<String>, index: Int): Boolean {
        if (index + 1 >= lines.size) return false
        val header = lines[index].trim()
        val sep = lines[index + 1].trim()
        if (!header.contains('|')) return false
        return tableSepRegex.matches(sep)
    }

    private fun splitTableRow(line: String): List<String> {
        val trimmed = line.trim().removePrefix("|").removeSuffix("|")
        return trimmed.split('|').map { it.trim() }
    }

    fun parseInline(text: String): List<InlineSpan> {
        val spans = mutableListOf<InlineSpan>()
        val buf = StringBuilder()
        var i = 0

        fun flushPlain() {
            if (buf.isNotEmpty()) {
                spans += InlineSpan.Plain(buf.toString())
                buf.clear()
            }
        }

        while (i < text.length) {
            when {
                // Inline code: `...`
                text[i] == '`' -> {
                    val end = text.indexOf('`', i + 1)
                    if (end > i + 1) {
                        flushPlain()
                        spans += InlineSpan.Code(text.substring(i + 1, end))
                        i = end + 1
                    } else {
                        buf.append(text[i])
                        i++
                    }
                }
                // Bold: **...**
                text.startsWith("**", i) -> {
                    val end = text.indexOf("**", i + 2)
                    if (end > i + 2) {
                        flushPlain()
                        spans += InlineSpan.Bold(text.substring(i + 2, end))
                        i = end + 2
                    } else {
                        buf.append("**")
                        i += 2
                    }
                }
                // Italic: *...* (single asterisk, not followed by space or newline)
                text[i] == '*' && i + 1 < text.length && !text[i + 1].isWhitespace() -> {
                    val end = text.indexOf('*', i + 1)
                    if (end > i + 1 && !text[end - 1].isWhitespace()) {
                        flushPlain()
                        spans += InlineSpan.Italic(text.substring(i + 1, end))
                        i = end + 1
                    } else {
                        buf.append(text[i])
                        i++
                    }
                }
                // Link: [label](url)
                text[i] == '[' -> {
                    val closeBracket = text.indexOf("](", i + 1)
                    val closeParen = if (closeBracket > i + 1) text.indexOf(')', closeBracket + 2) else -1
                    if (closeBracket > i + 1 && closeParen > closeBracket + 2) {
                        flushPlain()
                        val label = text.substring(i + 1, closeBracket)
                        val url = text.substring(closeBracket + 2, closeParen)
                        spans += InlineSpan.Link(label, url)
                        i = closeParen + 1
                    } else {
                        buf.append(text[i])
                        i++
                    }
                }
                else -> {
                    buf.append(text[i])
                    i++
                }
            }
        }
        flushPlain()
        return spans
    }
}

@Composable
fun MarkdownText(
    text: String,
    color: Color,
    modifier: Modifier = Modifier,
    style: TextStyle = MaterialTheme.typography.bodyMedium
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val pocketColors = PocketTheme.colors
    val groups = remember(text) { groupConsecutiveImageBlocks(MarkdownParser.parse(text)) }
    val codeBg = pocketColors.codeBg
    val codeFg = pocketColors.text
    val linkColor = pocketColors.accentStrong
    val borderColor = pocketColors.borderSoft
    val bodyStyle = style.copy(fontSize = 14.5.sp, lineHeight = 22.5.sp)

    val onOpenUrl: (String) -> Unit = remember(context) {
        { url ->
            val trimmed = url.trim()
            val lower = trimmed.lowercase()
            when {
                lower.startsWith("http://") || lower.startsWith("https://") -> {
                    runCatching {
                        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(trimmed)).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        context.startActivity(intent)
                    }
                }
                ImageUrlSanitizer.isSafeLocalImageSource(trimmed) -> {
                    runCatching {
                        val viewUri: Uri?
                        val mimeType: String
                        if (lower.startsWith("content://")) {
                            viewUri = Uri.parse(trimmed)
                            mimeType = context.contentResolver.getType(viewUri) ?: "*/*"
                        } else {
                            val extRoot = runCatching {
                                Environment.getExternalStorageDirectory().absolutePath
                            }.getOrDefault("/storage/emulated/0")
                            val normPath = ImageUrlSanitizer.normalizeLocalFilePath(trimmed, extRoot)
                            var file = normPath?.let(::File)
                            if ((file == null || !file.exists()) && normPath?.contains('%') == true) {
                                val decoded = runCatching {
                                    URLDecoder.decode(normPath, StandardCharsets.UTF_8.name())
                                }.getOrNull()
                                if (!decoded.isNullOrBlank() && ImageUrlSanitizer.isSafeLocalImageSource(decoded)) {
                                    file = File(decoded)
                                }
                            }
                            if (file == null || !file.exists() || !file.isFile) return@runCatching
                            viewUri = FileProvider.getUriForFile(
                                context,
                                "${context.packageName}.fileprovider",
                                file
                            )
                            val ext = file.extension.lowercase()
                            mimeType = if (ext.isNotEmpty()) {
                                MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "*/*"
                            } else "*/*"
                        }
                        if (viewUri != null) {
                            val intent = Intent(Intent.ACTION_VIEW).apply {
                                setDataAndType(viewUri, mimeType)
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }
                            context.startActivity(intent)
                        }
                    }
                }
            }
        }
    }

    SelectionContainer(modifier = modifier) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
        for (group in groups) {
            if (group is MarkdownRenderGroup.ImageGallery) {
                DisableSelection {
                    InlineImageGallery(
                        images = group.images,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                continue
            }
            val block = (group as MarkdownRenderGroup.SingleBlock).block
            when (block) {
                is MarkdownBlock.Heading -> {
                    val fontSize = when (block.level) {
                        1 -> 18.sp
                        2 -> 16.sp
                        else -> 15.sp
                    }
                    Text(
                        text = buildInlineAnnotated(block.spans, codeBg, codeFg, linkColor, onOpenUrl),
                        style = bodyStyle.copy(fontSize = fontSize, fontWeight = FontWeight.Bold),
                        color = color
                    )
                }
                is MarkdownBlock.CodeBlock -> {
                    var copied by remember(block.code) { mutableStateOf(false) }
                    LaunchedEffect(copied) {
                        if (copied) {
                            delay(1_500L)
                            copied = false
                        }
                    }
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(10.dp),
                        color = codeBg,
                        border = BorderStroke(1.dp, borderColor)
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            DisableSelection {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 10.dp, vertical = 5.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = block.language.ifBlank { "code" },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = pocketColors.text3,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Text(
                                        text = if (copied) "已复制" else "复制",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Medium,
                                        color = if (copied) pocketColors.success else linkColor,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(6.dp))
                                            .clickable {
                                                clipboard.setText(AnnotatedString(block.code))
                                                copied = true
                                            }
                                            .padding(horizontal = 6.dp, vertical = 2.dp)
                                    )
                                }
                            }
                            HorizontalDivider(color = borderColor)
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState())
                                    .padding(horizontal = 10.dp, vertical = 8.dp)
                            ) {
                                Text(
                                    text = block.code,
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        fontFamily = FontFamily.Monospace,
                                        lineHeight = 18.sp
                                    ),
                                    color = codeFg
                                )
                            }
                        }
                    }
                }
                is MarkdownBlock.BulletItem -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.Top
                    ) {
                        Text(
                            text = block.marker,
                            style = bodyStyle.copy(fontWeight = FontWeight.SemiBold),
                            color = pocketColors.accent
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = buildInlineAnnotated(block.spans, codeBg, codeFg, linkColor, onOpenUrl),
                            style = bodyStyle,
                            color = color,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
                is MarkdownBlock.Blockquote -> {
                    val railColor = pocketColors.border
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(codeBg.copy(alpha = 0.65f))
                            .drawBehind {
                                drawRect(
                                    color = railColor,
                                    topLeft = Offset.Zero,
                                    size = Size(2.5.dp.toPx(), size.height)
                                )
                            }
                    ) {
                        Text(
                            text = buildInlineAnnotated(block.spans, codeBg, codeFg, linkColor, onOpenUrl),
                            style = bodyStyle.copy(color = pocketColors.text2),
                            modifier = Modifier.padding(start = 12.5.dp, end = 10.dp, top = 6.dp, bottom = 6.dp)
                        )
                    }
                }
                MarkdownBlock.HorizontalRule -> {
                    HorizontalDivider(
                        thickness = 1.dp,
                        color = borderColor,
                        modifier = Modifier.padding(vertical = 3.dp)
                    )
                }
                is MarkdownBlock.Table -> {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, borderColor),
                        color = pocketColors.surface,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.horizontalScroll(rememberScrollState())
                        ) {
                            Row(
                                modifier = Modifier
                                    .background(codeBg.copy(alpha = 0.85f))
                                    .padding(vertical = 6.dp)
                            ) {
                                block.headers.forEach { cell ->
                                    Text(
                                        text = buildInlineAnnotated(cell, codeBg, codeFg, linkColor, onOpenUrl),
                                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                        color = codeFg,
                                        modifier = Modifier
                                            .width(116.dp)
                                            .padding(horizontal = 8.dp)
                                    )
                                }
                            }
                            block.rows.forEach { row ->
                                HorizontalDivider(color = borderColor)
                                Row(modifier = Modifier.padding(vertical = 6.dp)) {
                                    row.forEach { cell ->
                                        Text(
                                            text = buildInlineAnnotated(cell, codeBg, codeFg, linkColor, onOpenUrl),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = color,
                                            modifier = Modifier
                                                .width(116.dp)
                                                .padding(horizontal = 8.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                is MarkdownBlock.Image -> {
                    DisableSelection {
                        InlineImageGallery(
                            images = listOf(block),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
                is MarkdownBlock.Audio -> {
                    DisableSelection {
                        InlineAudioCard(
                            alt = block.alt,
                            source = block.source,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
                is MarkdownBlock.Video -> {
                    DisableSelection {
                        InlineVideoCard(
                            alt = block.alt,
                            source = block.source,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
                is MarkdownBlock.LinkMediaCard -> {
                    DisableSelection {
                        InlineLinkMediaCard(
                            title = block.title,
                            coverUrl = block.coverUrl,
                            targetUrl = block.targetUrl,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
                is MarkdownBlock.Paragraph -> {
                    Text(
                        text = buildInlineAnnotated(block.spans, codeBg, codeFg, linkColor, onOpenUrl),
                        style = bodyStyle,
                        color = color
                    )
                }
            }
        }
        }
    }
}

private fun buildInlineAnnotated(
    spans: List<InlineSpan>,
    codeBg: Color,
    codeFg: Color,
    linkColor: Color,
    onOpenUrl: (String) -> Unit
): AnnotatedString = buildAnnotatedString {
    for (span in spans) {
        when (span) {
            is InlineSpan.Plain -> append(span.text)
            is InlineSpan.Bold -> {
                pushStyle(SpanStyle(fontWeight = FontWeight.Bold))
                append(span.text)
                pop()
            }
            is InlineSpan.Italic -> {
                pushStyle(SpanStyle(fontStyle = FontStyle.Italic))
                append(span.text)
                pop()
            }
            is InlineSpan.Code -> {
                pushStyle(
                    SpanStyle(
                        fontFamily = FontFamily.Monospace,
                        background = codeBg,
                        color = codeFg,
                        fontSize = 13.sp
                    )
                )
                append(" ${span.text} ")
                pop()
            }
            is InlineSpan.Link -> {
                val link = LinkAnnotation.Url(
                    url = span.url,
                    styles = TextLinkStyles(
                        style = SpanStyle(
                            color = linkColor,
                            textDecoration = TextDecoration.Underline
                        )
                    ),
                    linkInteractionListener = { onOpenUrl(span.url) }
                )
                pushLink(link)
                append(span.label)
                pop()
            }
        }
    }
}
