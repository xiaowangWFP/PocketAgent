package com.pocketagent.core.llm

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import java.util.UUID

/**
 * Fallback prompt-based tool-calling protocol for models that do not support native OpenAI `tools`.
 */
object PromptToolFallback {
    private val json = Json { ignoreUnknownKeys = true }
    private val blockRegex = Regex("<tool_call>\\s*(.*?)\\s*</tool_call>", setOf(RegexOption.DOT_MATCHES_ALL))

    fun buildToolsInstruction(tools: List<ToolDefinition>): String {
        if (tools.isEmpty()) return ""
        val sb = StringBuilder()
        sb.appendLine("\n\n## 工具调用协议")
        sb.appendLine("当你需要调用工具时，请严格输出如下格式（可输出多个块），不要在 JSON 中添加注释：")
        sb.appendLine("<tool_call>{\"name\": \"工具名\", \"arguments\": {...}}</tool_call>")
        sb.appendLine("可用工具列表：")
        for (tool in tools) {
            sb.append("- ").append(tool.name).append(": ").append(tool.description)
                .append(" 参数Schema: ").append(tool.parametersSchema.toString()).append('\n')
        }
        return sb.toString()
    }

    fun extractToolCalls(fullText: String): Pair<String, List<ToolCallRequest>> {
        val calls = mutableListOf<ToolCallRequest>()
        val cleaned = blockRegex.replace(fullText) { match ->
            val raw = match.groupValues[1].trim()
            val parsed = parseSingleCall(raw)
            if (parsed != null) {
                calls += parsed
                ""
            } else {
                match.value
            }
        }.trim()
        return cleaned to calls
    }

    private fun parseSingleCall(raw: String): ToolCallRequest? {
        return runCatching {
            val obj = json.parseToJsonElement(raw).jsonObject
            val name = (obj["name"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: return null
            val argsElement = obj["arguments"]
            val argsJson = when (argsElement) {
                is JsonObject -> argsElement.toString()
                is JsonPrimitive -> argsElement.contentOrNull?.takeIf { it.startsWith("{") } ?: "{}"
                null -> "{}"
                else -> "{}"
            }
            val callId = (obj["id"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: "fallback_${UUID.randomUUID().toString().take(8)}"
            ToolCallRequest(id = callId, name = name, argumentsJson = argsJson)
        }.getOrNull()
    }
}
