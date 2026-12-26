package com.pocketagent.ui.chat

import com.pocketagent.core.llm.ToolStepRecord
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
sealed interface ThinkingTraceItem {
    @Serializable
    @SerialName("thought")
    data class Thought(
        val id: String,
        val text: String
    ) : ThinkingTraceItem

    @Serializable
    @SerialName("tool")
    data class ToolCall(
        val callId: String,
        val toolName: String,
        val argumentsJson: String,
        val isRunning: Boolean = false,
        val success: Boolean = true,
        val summary: String = "",
        val outputPreview: String = "",
        val durationMs: Long = 0L
    ) : ThinkingTraceItem
}

/**
 * Pure frontend aggregator that interleaves reasoning deltas, step narrations, and tool calls
 * in arrival order for UI display only (never modifies LLM message history or Room schema).
 */
class ThinkingTraceBuilder {
    private val items = mutableListOf<ThinkingTraceItem>()
    private var nextThoughtSeq = 1

    fun appendReasoning(delta: String) {
        if (delta.isEmpty()) return
        val last = items.lastOrNull()
        if (last is ThinkingTraceItem.Thought) {
            items[items.lastIndex] = last.copy(text = last.text + delta)
        } else {
            items += ThinkingTraceItem.Thought(
                id = "t_${nextThoughtSeq++}",
                text = delta
            )
        }
    }

    fun appendNarration(narration: String) {
        val cleaned = narration.trim()
        if (cleaned.isEmpty()) return
        val last = items.lastOrNull()
        if (last is ThinkingTraceItem.Thought && last.text.trim() == cleaned) return
        if (last is ThinkingTraceItem.Thought) {
            val sep = if (last.text.endsWith('\n')) "" else "\n"
            items[items.lastIndex] = last.copy(text = last.text + sep + cleaned)
        } else {
            items += ThinkingTraceItem.Thought(
                id = "t_${nextThoughtSeq++}",
                text = cleaned
            )
        }
    }

    fun onToolStarted(callId: String, toolName: String, argumentsJson: String) {
        val existingIdx = items.indexOfFirst { it is ThinkingTraceItem.ToolCall && it.callId == callId }
        val item = ThinkingTraceItem.ToolCall(
            callId = callId,
            toolName = toolName,
            argumentsJson = argumentsJson,
            isRunning = true
        )
        if (existingIdx >= 0) {
            items[existingIdx] = item
        } else {
            items += item
        }
    }

    fun onToolFinished(record: ToolStepRecord) {
        val existingIdx = items.indexOfFirst { it is ThinkingTraceItem.ToolCall && it.callId == record.callId }
        val finishedItem = ThinkingTraceItem.ToolCall(
            callId = record.callId,
            toolName = record.toolName,
            argumentsJson = record.argumentsJson,
            isRunning = false,
            success = record.success,
            summary = record.summary,
            outputPreview = record.outputPreview,
            durationMs = record.durationMs
        )
        if (existingIdx >= 0) {
            items[existingIdx] = finishedItem
        } else {
            items += finishedItem
        }
    }

    fun snapshot(): List<ThinkingTraceItem> = items.toList()
}

private val traceJson = Json {
    ignoreUnknownKeys = true
    classDiscriminator = "type"
}

fun encodeThinkingTrace(items: List<ThinkingTraceItem>): String =
    traceJson.encodeToString(items)

fun decodeThinkingTrace(raw: String): List<ThinkingTraceItem> =
    runCatching { traceJson.decodeFromString<List<ThinkingTraceItem>>(raw) }
        .getOrDefault(emptyList())

/**
 * Compatibility fallback for historical persisted assistant messages saved before
 * `thinkingTraceJson` existed in `uiMetaJson`.
 */
fun buildFallbackThinkingTrace(
    reasoning: String,
    toolSteps: List<ToolStepRecord>
): List<ThinkingTraceItem> {
    if (reasoning.isBlank() && toolSteps.isEmpty()) return emptyList()
    val builder = ThinkingTraceBuilder()
    if (reasoning.isNotBlank()) {
        builder.appendReasoning(reasoning.trim())
    }
    for (step in toolSteps) {
        if (step.narration.isNotBlank()) {
            builder.appendNarration(step.narration)
        }
        builder.onToolFinished(step)
    }
    return builder.snapshot()
}
