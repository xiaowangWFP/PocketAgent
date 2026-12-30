package com.pocketagent.service

import com.pocketagent.core.media.InlineMediaType
import com.pocketagent.core.media.MediaSourceClassifier

data class OverlayChatEntry(
    val role: String,
    val content: String
)

data class OverlaySessionSummary(
    val id: String,
    val title: String
)

data class OverlayMediaRef(
    val kind: String,
    val title: String,
    val target: String? = null
)

sealed class OverlayInlineRun {
    data class Plain(val text: String) : OverlayInlineRun()
    data class Bold(val text: String) : OverlayInlineRun()
    data class Code(val text: String) : OverlayInlineRun()
}

sealed class OverlayContentSegment {
    data class TextSegment(val runs: List<OverlayInlineRun>) : OverlayContentSegment()
    data class MediaCardSegment(val media: OverlayMediaRef) : OverlayContentSegment()
}

data class OverlayDisplayMessage(
    val role: String,
    val text: String,
    val isLive: Boolean = false,
    val segments: List<OverlayContentSegment> = emptyList()
)

/**
 * Pure-JVM formatter preparing a compact, readable transcript of the active conversation
 * for the floating overlay bubble.
 */
object OverlayConversationFormatter {

    private val linkedImageRegex = Regex(
        "\\[!\\[([^]]*)]\\((?:<[^>]+>|[^()\\n]*(?:\\([^()\\n]*\\)[^()\\n]*)*)\\)]\\((<[^>]+>|[^()\\n]*(?:\\([^()\\n]*\\)[^()\\n]*)*)\\)"
    )
    private val markdownImageRegex = Regex("!\\[([^]]*)]\\((<[^>]+>|[^()\\n]*(?:\\([^()\\n]*\\)[^()\\n]*)*)\\)")
    private val bracketMediaRegex = Regex("\\[(视频链接|视频|音频|图片|链接)[：:]\\s*([^\\]\\n]+)]")
    private val inlineTokenRegex = Regex("(`[^`\\n]+`|\\*\\*[^*\\n]+\\*\\*)")
    private val headingPrefixRegex = Regex("^#{1,4}\\s+(.+)$")

    fun replaceMarkdownImages(raw: String): String {
        val afterLinked = linkedImageRegex.replace(raw) { match ->
            val alt = match.groupValues[1].trim()
            val targetUrl = match.groupValues[2].trim().removePrefix("<").removeSuffix(">")
            val isVideo = MediaSourceClassifier.detectPlatform(targetUrl).isVideoPlatform
            val kind = if (isVideo) "视频链接" else "链接"
            if (alt.isNotEmpty()) "[$kind：$alt]" else "[$kind]"
        }
        return markdownImageRegex.replace(afterLinked) { match ->
            val alt = match.groupValues[1].trim()
            val target = match.groupValues[2].trim().removePrefix("<").removeSuffix(">")
            val kind = when (MediaSourceClassifier.classify(target)) {
                InlineMediaType.AUDIO -> "音频"
                InlineMediaType.VIDEO -> "视频"
                InlineMediaType.IMAGE -> "图片"
            }
            if (alt.isNotEmpty()) "[$kind：$alt]" else "[$kind]"
        }
    }

    /**
     * Parses inline `**bold**` and `` `code` `` spans cleanly without leaking raw markdown tokens.
     */
    fun parseInlineRuns(text: String): List<OverlayInlineRun> {
        if (text.isEmpty()) return emptyList()
        val out = ArrayList<OverlayInlineRun>()
        val lines = text.split('\n')
        lines.forEachIndexed { lineIdx, rawLine ->
            if (lineIdx > 0) {
                out.add(OverlayInlineRun.Plain("\n"))
            }
            val headingMatch = headingPrefixRegex.matchEntire(rawLine.trim())
            if (headingMatch != null) {
                out.add(OverlayInlineRun.Bold(headingMatch.groupValues[1].trim()))
            } else {
                var cursor = 0
                for (m in inlineTokenRegex.findAll(rawLine)) {
                    if (m.range.first > cursor) {
                        out.add(OverlayInlineRun.Plain(rawLine.substring(cursor, m.range.first)))
                    }
                    val token = m.value
                    when {
                        token.startsWith("`") && token.endsWith("`") && token.length >= 2 -> {
                            out.add(OverlayInlineRun.Code(token.substring(1, token.length - 1)))
                        }
                        token.startsWith("**") && token.endsWith("**") && token.length >= 4 -> {
                            out.add(OverlayInlineRun.Bold(token.substring(2, token.length - 2)))
                        }
                        else -> out.add(OverlayInlineRun.Plain(token))
                    }
                    cursor = m.range.last + 1
                }
                if (cursor < rawLine.length) {
                    out.add(OverlayInlineRun.Plain(rawLine.substring(cursor)))
                }
            }
        }
        return out
    }

    /**
     * Splits raw assistant markdown into ordered text + inline media card segments so the overlay
     * can render rich text alongside clickable video/audio/image attachment cards.
     */
    fun parseRichSegments(raw: String): List<OverlayContentSegment> {
        if (raw.isBlank()) return emptyList()
        data class MediaMatch(val range: IntRange, val media: OverlayMediaRef)

        val matches = ArrayList<MediaMatch>()

        for (m in linkedImageRegex.findAll(raw)) {
            val alt = m.groupValues[1].trim()
            val url = m.groupValues[2].trim().removePrefix("<").removeSuffix(">")
            val isVideo = MediaSourceClassifier.detectPlatform(url).isVideoPlatform
            val kind = if (isVideo) "视频链接" else "链接"
            val title = alt.ifEmpty { url.substringAfterLast('/').ifBlank { url } }
            matches.add(MediaMatch(m.range, OverlayMediaRef(kind = kind, title = title, target = url)))
        }
        for (m in markdownImageRegex.findAll(raw)) {
            if (matches.any { it.range.first <= m.range.first && it.range.last >= m.range.last }) continue
            val alt = m.groupValues[1].trim()
            val target = m.groupValues[2].trim().removePrefix("<").removeSuffix(">")
            val kind = when (MediaSourceClassifier.classify(target)) {
                InlineMediaType.AUDIO -> "音频"
                InlineMediaType.VIDEO -> "视频"
                InlineMediaType.IMAGE -> "图片"
            }
            val fallbackName = target.substringAfterLast('/').substringBefore('?').ifBlank { kind }
            matches.add(MediaMatch(m.range, OverlayMediaRef(kind = kind, title = alt.ifEmpty { fallbackName }, target = target)))
        }
        for (m in bracketMediaRegex.findAll(raw)) {
            if (matches.any { !(m.range.last < it.range.first || m.range.first > it.range.last) }) continue
            val kind = m.groupValues[1].trim()
            val title = m.groupValues[2].trim()
            if (title.isNotEmpty()) {
                matches.add(MediaMatch(m.range, OverlayMediaRef(kind = kind, title = title, target = null)))
            }
        }

        if (matches.isEmpty()) {
            return listOf(OverlayContentSegment.TextSegment(parseInlineRuns(raw.trim())))
        }

        matches.sortBy { it.range.first }
        val segments = ArrayList<OverlayContentSegment>()
        var cursor = 0
        for (mm in matches) {
            if (mm.range.first > cursor) {
                val chunk = raw.substring(cursor, mm.range.first).trim()
                if (chunk.isNotEmpty()) {
                    segments.add(OverlayContentSegment.TextSegment(parseInlineRuns(chunk)))
                }
            }
            segments.add(OverlayContentSegment.MediaCardSegment(mm.media))
            cursor = mm.range.last + 1
        }
        if (cursor < raw.length) {
            val tail = raw.substring(cursor).trim()
            if (tail.isNotEmpty()) {
                segments.add(OverlayContentSegment.TextSegment(parseInlineRuns(tail)))
            }
        }
        return segments
    }

    fun formatTranscript(
        entries: List<OverlayChatEntry>,
        maxEntries: Int = 10,
        maxCharsPerOldEntry: Int = 450,
        maxCharsLastEntry: Int = 1_400,
        maxTotalChars: Int = 3_600
    ): String {
        val visible = entries
            .filter { (it.role == "user" || it.role == "assistant") && it.content.isNotBlank() }
            .takeLast(maxEntries.coerceAtLeast(1))
        if (visible.isEmpty()) return ""

        val blocks = visible.mapIndexed { idx, entry ->
            val isLast = idx == visible.lastIndex
            val maxChars = if (isLast) maxCharsLastEntry else maxCharsPerOldEntry
            val cleaned = replaceMarkdownImages(entry.content.trim())
            val body = if (cleaned.length > maxChars) {
                cleaned.take(maxChars).trimEnd() + "…"
            } else {
                cleaned
            }
            when (entry.role) {
                "user" -> {
                    if (!body.contains('\n') && body.length <= 36) "你：$body"
                    else "你：\n$body"
                }
                else -> "助手：\n$body"
            }
        }

        val kept = ArrayList<String>(blocks.size)
        var total = 0
        for (i in blocks.lastIndex downTo 0) {
            val block = blocks[i]
            val added = if (kept.isEmpty()) block.length else block.length + 2
            if (kept.isNotEmpty() && total + added > maxTotalChars) {
                break
            }
            kept.add(block)
            total += added
        }
        kept.reverse()
        val joined = kept.joinToString("\n\n")
        return if (joined.length > maxTotalChars) {
            "…\n" + joined.takeLast((maxTotalChars - 2).coerceAtLeast(1))
        } else {
            joined
        }
    }

    fun composeLiveDisplay(
        historyTranscript: String,
        liveAssistantOutput: String
    ): String {
        val live = replaceMarkdownImages(liveAssistantOutput.trim())
        if (live.isEmpty()) return historyTranscript
        if (historyTranscript.isBlank()) return "助手：\n$live"
        return "$historyTranscript\n\n助手：\n$live"
    }

    fun buildDisplayMessages(
        entries: List<OverlayChatEntry>,
        liveAssistantOutput: String = "",
        maxEntries: Int = 12,
        maxCharsPerOldEntry: Int = 450,
        maxCharsLastEntry: Int = 1_400,
        maxTotalChars: Int = 4_000
    ): List<OverlayDisplayMessage> {
        val safeCap = maxTotalChars.coerceAtLeast(1)
        val liveRaw = liveAssistantOutput.trim()
        val liveCleaned = replaceMarkdownImages(liveRaw)
        val hasLive = liveCleaned.isNotEmpty()
        val visible = entries
            .filter { (it.role == "user" || it.role == "assistant") && it.content.isNotBlank() }
            .takeLast(maxEntries.coerceAtLeast(1))

        val candidates = ArrayList<OverlayDisplayMessage>(visible.size + if (hasLive) 1 else 0)
        visible.forEachIndexed { idx, entry ->
            val isLastCommitted = idx == visible.lastIndex && !hasLive
            val maxChars = if (isLastCommitted) maxCharsLastEntry else maxCharsPerOldEntry
            val rawTrimmed = entry.content.trim()
            val cleaned = replaceMarkdownImages(rawTrimmed)
            val body = if (cleaned.length > maxChars) {
                cleaned.take(maxChars.coerceAtLeast(0)).trimEnd() + "…"
            } else {
                cleaned
            }
            if (body.isNotBlank()) {
                val segSource = if (cleaned.length > maxChars) body else rawTrimmed
                val segments = if (entry.role == "assistant") parseRichSegments(segSource) else emptyList()
                candidates.add(OverlayDisplayMessage(role = entry.role, text = body, isLive = false, segments = segments))
            }
        }
        if (hasLive) {
            val liveText = if (liveCleaned.length > safeCap) {
                "…" + liveCleaned.takeLast((safeCap - 1).coerceAtLeast(1))
            } else {
                liveCleaned
            }
            val liveSegSource = if (liveCleaned.length > safeCap) liveText else liveRaw
            candidates.add(
                OverlayDisplayMessage(
                    role = "assistant",
                    text = liveText,
                    isLive = true,
                    segments = parseRichSegments(liveSegSource)
                )
            )
        }
        if (candidates.isEmpty()) return emptyList()

        val kept = ArrayList<OverlayDisplayMessage>(candidates.size)
        var total = 0
        for (i in candidates.lastIndex downTo 0) {
            val msg = candidates[i]
            if (kept.isEmpty()) {
                val fitted = if (msg.text.length > safeCap) {
                    if (msg.isLive) {
                        "…" + msg.text.takeLast((safeCap - 1).coerceAtLeast(1))
                    } else {
                        msg.text.take((safeCap - 1).coerceAtLeast(1)).trimEnd() + "…"
                    }
                } else {
                    msg.text
                }
                val fittedSegs = if (fitted == msg.text) {
                    msg.segments
                } else if (msg.role == "assistant") {
                    parseRichSegments(fitted)
                } else {
                    emptyList()
                }
                kept.add(msg.copy(text = fitted, segments = fittedSegs))
                total = fitted.length
            } else {
                if (total + msg.text.length > safeCap) break
                kept.add(msg)
                total += msg.text.length
            }
        }
        kept.reverse()
        return kept
    }

    fun formatIdleStatus(sessionTitle: String?, hasMessages: Boolean): String {
        val title = sessionTitle?.trim().orEmpty()
        return when {
            title.isNotEmpty() -> "当前对话：${title.take(24)}"
            hasMessages -> "当前对话"
            else -> "点我展开对话…"
        }
    }
}
