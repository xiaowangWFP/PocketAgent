package com.pocketagent.core.agent

import com.pocketagent.core.llm.AgentMessage
import com.pocketagent.core.llm.LlmProvider
import com.pocketagent.core.llm.LlmStreamEvent

data class StoredHistoryItem(
    val id: String,
    val message: AgentMessage,
    val isCompactionSummary: Boolean = false,
    val compactedMessageIds: Set<String> = emptySet()
)

data class CompactionPlan(
    val toSummarize: List<StoredHistoryItem>,
    val keptTail: List<StoredHistoryItem>,
    val estimatedTokensBefore: Int
)

data class CompactionResult(
    val summaryText: String,
    val compactedIds: List<String>,
    val estimatedTokensBefore: Int,
    val estimatedTokensAfter: Int
)

/**
 * Pure JVM conversation history compactor supporting both manual `/compact`
 * and user-threshold automatic compaction while keeping tool-call pairs atomic.
 */
class ContextCompactor(
    private val trimmer: ContextTrimmer = ContextTrimmer()
) {

    fun buildEffectiveHistory(items: List<StoredHistoryItem>): List<AgentMessage> {
        if (items.isEmpty()) return emptyList()
        val compactedIds = mutableSetOf<String>()
        for (item in items) {
            if (item.isCompactionSummary) {
                compactedIds += item.compactedMessageIds
            }
        }
        val active = items.filter { it.id !in compactedIds }
        if (active.isEmpty()) return emptyList()

        val latestSummary = active.lastOrNull { it.isCompactionSummary }
        val nonSummary = active.filter { !it.isCompactionSummary }

        val result = mutableListOf<AgentMessage>()
        if (latestSummary != null) {
            result += AgentMessage(
                role = "user",
                content = "【此前对话已压缩摘要，请基于此继续】\n${latestSummary.message.content}"
            )
            if (nonSummary.firstOrNull()?.message?.role == "user") {
                result += AgentMessage(
                    role = "assistant",
                    content = "好的，我已掌握以上对话摘要。"
                )
            }
        }
        for (item in nonSummary) {
            result += item.message
        }
        while (result.isNotEmpty() && result.first().role == "tool") {
            result.removeAt(0)
        }
        return result
    }

    fun planCompaction(
        items: List<StoredHistoryItem>,
        keepRecentGroups: Int = 2
    ): CompactionPlan? {
        val compactedIds = mutableSetOf<String>()
        for (item in items) {
            if (item.isCompactionSummary) {
                compactedIds += item.compactedMessageIds
            }
        }
        val active = items.filter { it.id !in compactedIds }
        if (active.size < 3) return null

        val groups = mutableListOf<List<StoredHistoryItem>>()
        var i = 0
        while (i < active.size) {
            val cur = active[i]
            if (cur.message.role == "assistant" && !cur.message.toolCalls.isNullOrEmpty()) {
                val group = mutableListOf(cur)
                i++
                while (i < active.size && active[i].message.role == "tool") {
                    group += active[i]
                    i++
                }
                groups += group
            } else {
                groups += listOf(cur)
                i++
            }
        }

        val safeKeep = keepRecentGroups.coerceAtLeast(1)
        if (groups.size <= 1) return null
        val splitIndex = (groups.size - safeKeep).coerceAtLeast(1)
        val toSummarize = groups.take(splitIndex).flatten()
        val keptTail = groups.drop(splitIndex).flatten()
        if (toSummarize.size < 2) return null

        val tokensBefore = active.sumOf { trimmer.estimateMessageTokens(it.message) }
        return CompactionPlan(
            toSummarize = toSummarize,
            keptTail = keptTail,
            estimatedTokensBefore = tokensBefore
        )
    }

    suspend fun compact(
        provider: LlmProvider,
        items: List<StoredHistoryItem>,
        keepRecentGroups: Int = 2
    ): Result<CompactionResult> {
        val plan = planCompaction(items, keepRecentGroups)
            ?: return Result.failure(IllegalStateException("当前有效对话轮次较少，暂无需压缩。"))

        val transcript = formatTranscript(plan.toSummarize)
        val sysPrompt = AgentMessage(
            role = "system",
            content = "你是对话上下文压缩助手。请将用户提供的历史对话提炼为高密度中文工作摘要，严格保留以下四部分（无内容则省略）：\n" +
                "1. 目标与约束：用户真正想达成的目标、明确偏好与限制条件。\n" +
                "2. 关键事实：真实文件路径、URL、模型名、报错信息、数据结论。\n" +
                "3. 已完成操作：已执行的工具动作与结果（文件修改/搜索结论等）。\n" +
                "4. 当前进度与待办：尚未完成的步骤和下一步上下文。\n" +
                "要求：简明扼要、严禁编造、使用 Markdown 列表，控制在 600 字以内。"
        )
        val usrPrompt = AgentMessage(
            role = "user",
            content = "请压缩以下历史对话记录：\n\n$transcript"
        )

        val summaryBuf = StringBuilder()
        var streamError: String? = null
        runCatching {
            provider.streamChat(
                messages = listOf(sysPrompt, usrPrompt),
                tools = emptyList(),
                reasoningEffort = null
            ).collect { ev ->
                when (ev) {
                    is LlmStreamEvent.TextDelta -> summaryBuf.append(ev.text)
                    is LlmStreamEvent.Error -> streamError = ev.message
                    else -> Unit
                }
            }
        }.onFailure { err ->
            return Result.failure(err)
        }

        if (streamError != null) {
            return Result.failure(IllegalStateException("压缩摘要失败：$streamError"))
        }
        val summaryText = summaryBuf.toString().trim()
        if (summaryText.isEmpty()) {
            return Result.failure(IllegalStateException("模型未返回有效摘要内容。"))
        }

        val tokensAfter = trimmer.estimateMessageTokens(
            AgentMessage(role = "user", content = summaryText)
        ) + plan.keptTail.sumOf { trimmer.estimateMessageTokens(it.message) }

        return Result.success(
            CompactionResult(
                summaryText = summaryText,
                compactedIds = plan.toSummarize.map { it.id },
                estimatedTokensBefore = plan.estimatedTokensBefore,
                estimatedTokensAfter = tokensAfter
            )
        )
    }

    private fun formatTranscript(items: List<StoredHistoryItem>): String {
        val sb = StringBuilder()
        for (item in items) {
            val m = item.message
            when {
                item.isCompactionSummary -> {
                    sb.appendLine("[此前摘要] ${m.content.take(1_200)}")
                }
                m.role == "user" -> {
                    sb.appendLine("[用户] ${m.content.take(1_200)}")
                }
                m.role == "assistant" && !m.toolCalls.isNullOrEmpty() -> {
                    val callNames = m.toolCalls.joinToString(", ") { "${it.name}(${it.argumentsJson.take(120)})" }
                    val prefix = if (m.content.isNotBlank()) "${m.content.take(300)} | " else ""
                    sb.appendLine("[助手] ${prefix}调用工具: $callNames")
                }
                m.role == "assistant" -> {
                    sb.appendLine("[助手] ${m.content.take(1_000)}")
                }
                m.role == "tool" -> {
                    sb.appendLine("[工具结果 ${m.toolName.orEmpty()}] ${m.content.take(1_200)}")
                }
            }
        }
        return sb.toString().take(16_000)
    }
}
