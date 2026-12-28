package com.pocketagent.core.agent

import com.pocketagent.core.llm.AgentMessage
import kotlin.math.ceil

/**
 * Slides old conversation history to stay within the token budget while keeping
 * assistant(tool_calls) paired atomically with all subsequent tool result messages.
 */
class ContextTrimmer {

    fun estimateTokens(text: String): Int {
        if (text.isEmpty()) return 0
        return ceil(text.length / 2.5).toInt()
    }

    fun estimateMessageTokens(message: AgentMessage): Int {
        var total = 8 + estimateTokens(message.content)
        message.toolCalls?.forEach { tc ->
            total += 8 + estimateTokens(tc.name) + estimateTokens(tc.argumentsJson)
        }
        val imageCount = message.imageBase64List?.size ?: 0
        if (imageCount > 0) {
            total += imageCount * 250
        }
        return total
    }

    private val appLineRegex = Regex("^App:\\s*([^\\s(]+)", RegexOption.MULTILINE)
    private val nodeLineRegex = Regex("^\\[\\d+]\\s", RegexOption.MULTILINE)

    fun trim(
        messages: List<AgentMessage>,
        maxContextTokens: Int,
        immutablePrefixCount: Int = 0
    ): List<AgentMessage> {
        val budget = (maxContextTokens * 0.75).toInt().coerceAtLeast(1_500)
        val systemMessages = messages.filter { it.role == "system" }
        val nonSystemPrefix = messages
            .take(immutablePrefixCount.coerceIn(0, messages.size))
            .count { it.role != "system" }
        val rest = foldHistoricalScreenSnapshots(
            messages = messages.filter { it.role != "system" },
            startIndex = nonSystemPrefix
        )

        val systemTokens = systemMessages.sumOf { estimateMessageTokens(it) }
        val remainingBudget = (budget - systemTokens).coerceAtLeast(800)

        // Group atomic turns: an assistant with tool_calls plus its immediate following tool messages
        val groups = mutableListOf<List<AgentMessage>>()
        var i = 0
        while (i < rest.size) {
            val msg = rest[i]
            if (msg.role == "assistant" && !msg.toolCalls.isNullOrEmpty()) {
                val group = mutableListOf(msg)
                i++
                while (i < rest.size && (rest[i].role == "tool" || rest[i].isToolAttachment)) {
                    group += rest[i]
                    i++
                }
                groups += group
            } else {
                groups += listOf(msg)
                i++
            }
        }

        val kept = ArrayDeque<List<AgentMessage>>()
        var used = 0
        for (idx in groups.indices.reversed()) {
            val group = groups[idx]
            val groupTokens = group.sumOf { estimateMessageTokens(it) }
            if (kept.isNotEmpty() && used + groupTokens > remainingBudget) {
                break
            }
            kept.addFirst(group)
            used += groupTokens
        }

        // Never start with orphan tool or tool-attachment messages
        while (kept.isNotEmpty() &&
            kept.first().firstOrNull()?.let { it.role == "tool" || it.isToolAttachment } == true
        ) {
            kept.removeFirst()
        }

        return systemMessages + kept.flatten()
    }

    /**
     * Collapses historical Phone Use screen dumps at or after [startIndex] except the single most
     * recent snapshot, keeping earlier turns immutable so KV-cache prefixes are never retroactively
     * invalidated. Skips folding when large non-screen messages sit between the old and new screens.
     */
    fun foldHistoricalScreenSnapshots(
        messages: List<AgentMessage>,
        startIndex: Int = 0,
        maxInterveningTokensToFold: Int = 250
    ): List<AgentMessage> {
        val safeStart = startIndex.coerceAtLeast(0)
        val screenIndices = messages.indices.filter { idx ->
            if (idx < safeStart) return@filter false
            val msg = messages[idx]
            msg.role == "tool" &&
                (msg.toolName == "phone_get_screen" || msg.toolName == "phone_action") &&
                containsScreenSnapshot(msg.content)
        }
        if (screenIndices.size <= 1) return messages
        val lastScreenIdx = screenIndices.last()
        val screenIndexSet = screenIndices.toSet()
        val toFold = screenIndices.dropLast(1).filter { idx ->
            val interveningTokens = ((idx + 1) until lastScreenIdx).sumOf { k ->
                if (k !in screenIndexSet && messages[k].role != "assistant" && !messages[k].isToolAttachment) {
                    estimateMessageTokens(messages[k])
                } else {
                    0
                }
            }
            interveningTokens <= maxInterveningTokensToFold
        }.toSet()
        if (toFold.isEmpty()) return messages

        return messages.mapIndexed { idx, msg ->
            if (idx !in toFold) {
                msg
            } else {
                msg.copy(content = foldSingleScreenMessage(msg.toolName, msg.content))
            }
        }
    }

    /**
     * Releases base64 image payloads from older transient tool-attachment messages while keeping
     * the most recent [maxKeptImageMessages] frames intact. Real user uploads are never touched.
     */
    fun pruneOldToolAttachmentImages(
        messages: List<AgentMessage>,
        maxKeptImageMessages: Int = 3
    ): List<AgentMessage> {
        val imageIndices = messages.indices.filter { idx ->
            val msg = messages[idx]
            msg.isToolAttachment && !msg.imageBase64List.isNullOrEmpty()
        }
        if (imageIndices.size <= maxKeptImageMessages) return messages
        val toPrune = imageIndices.dropLast(maxKeptImageMessages.coerceAtLeast(0)).toSet()
        return messages.mapIndexed { idx, msg ->
            if (idx !in toPrune) {
                msg
            } else {
                msg.copy(
                    content = "[历史工具画面已释放以节省上下文]",
                    imageBase64List = null
                )
            }
        }
    }

    private fun containsScreenSnapshot(content: String): Boolean {
        if (content.contains("[当前屏幕]")) return true
        return content.contains("App: ") && nodeLineRegex.containsMatchIn(content)
    }

    private fun foldSingleScreenMessage(toolName: String?, content: String): String {
        val marker = "\n\n[当前屏幕]\n"
        val hasMarker = content.contains(marker)
        val prefix = if (toolName == "phone_action" && hasMarker) {
            content.substringBefore(marker)
        } else {
            ""
        }
        val screenPart = if (hasMarker) content.substringAfter(marker) else content
        val supplementMarkers = listOf("\n\n[视觉截屏补充]\n", "\n\n[屏幕离线OCR补充]\n")
        val supplementStart = supplementMarkers
            .map { screenPart.indexOf(it) }
            .filter { it >= 0 }
            .minOrNull()
        val nodePart = if (supplementStart != null) screenPart.substring(0, supplementStart) else screenPart
        val supplementPart = if (supplementStart != null) screenPart.substring(supplementStart) else ""
        val pkg = appLineRegex.find(nodePart)?.groupValues?.get(1) ?: "unknown"
        val nodeCount = nodeLineRegex.findAll(nodePart).count()
        val summary = "[历史屏幕已折叠: $pkg，共 $nodeCount 个节点]$supplementPart"
        return if (prefix.isNotEmpty()) "$prefix\n$summary" else summary
    }
}
