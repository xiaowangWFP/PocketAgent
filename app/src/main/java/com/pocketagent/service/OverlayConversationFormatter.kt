package com.pocketagent.service

import com.pocketagent.core.media.InlineMediaType
import com.pocketagent.core.media.MediaSourceClassifier

data class OverlayChatEntry(
    val role: String,
    val content: String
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

    fun formatIdleStatus(sessionTitle: String?, hasMessages: Boolean): String {
        val title = sessionTitle?.trim().orEmpty()
        return when {
            title.isNotEmpty() -> "当前对话：${title.take(24)}"
            hasMessages -> "当前对话"
            else -> "点我展开对话…"
        }
    }
}
