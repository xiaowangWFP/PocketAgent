package com.pocketagent.core.llm

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import java.io.File

/**
 * Real on-device LLM provider backed by LiteRT-LM via [LocalInferenceBackend].
 * Uses PromptToolFallback XML blocks (`<tool_call>`) so small quantized models integrate cleanly
 * with the same AgentRuntime ReAct loop as cloud OpenAI-compatible models.
 */
class LocalOnDeviceProvider(
    override val profile: ModelProfile,
    private val backend: LocalInferenceBackend
) : LlmProvider {

    override fun streamChat(
        messages: List<AgentMessage>,
        tools: List<ToolDefinition>,
        reasoningEffort: String?
    ): Flow<LlmStreamEvent> = flow {
        val path = profile.localModelPath?.trim()
        if (path.isNullOrBlank() || !File(path).exists()) {
            emit(
                LlmStreamEvent.Error(
                    code = "LOCAL_MODEL_UNAVAILABLE",
                    message = "尚未下载或导入端侧模型权重。请前往「设置 → 端侧离线小模型」导入或下载 .litertlm 模型文件。",
                    retryable = false
                )
            )
            return@flow
        }

        val systemBase = messages.filter { it.role == "system" }
            .joinToString("\n\n") { it.content }
        val systemPrompt = if (tools.isNotEmpty()) {
            systemBase + PromptToolFallback.buildToolsInstruction(tools)
        } else {
            systemBase
        }
        val conversationPrompt = formatConversationPrompt(messages.filter { it.role != "system" })
        val effectiveMaxTokens = profile.capabilities.maxContextTokens.coerceIn(512, 4_096)

        try {
            val fullBuffer = StringBuilder()
            backend.streamGenerate(
                modelPath = path,
                systemPrompt = systemPrompt,
                userPrompt = conversationPrompt,
                temperature = profile.temperature,
                maxTokens = effectiveMaxTokens
            ).collect { delta ->
                if (delta.isEmpty()) return@collect
                if (tools.isEmpty()) {
                    emit(LlmStreamEvent.TextDelta(delta))
                } else {
                    fullBuffer.append(delta)
                }
            }

            if (tools.isNotEmpty() && fullBuffer.isNotEmpty()) {
                val (cleanedText, calls) = PromptToolFallback.extractToolCalls(fullBuffer.toString())
                if (cleanedText.isNotEmpty()) {
                    emit(LlmStreamEvent.TextDelta(cleanedText))
                }
                if (calls.isNotEmpty()) {
                    emit(LlmStreamEvent.ToolCallCompleted(calls))
                }
            }

            emit(LlmStreamEvent.Done)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Throwable) {
            emit(
                LlmStreamEvent.Error(
                    code = "LOCAL_INFERENCE_ERROR",
                    message = "端侧模型推理失败：${e.message ?: e::class.simpleName}",
                    retryable = false
                )
            )
        }
    }

    override suspend fun testConnection(): ConnectionTestResult {
        val path = profile.localModelPath?.trim()
        if (path.isNullOrBlank() || !File(path).exists()) {
            return ConnectionTestResult(false, 0L, "未找到本地模型权重文件，请先导入或下载 .litertlm 文件")
        }
        return backend.testModel(path)
    }

    private fun formatConversationPrompt(turns: List<AgentMessage>): String {
        if (turns.isEmpty()) return ""
        if (turns.size == 1 && turns.first().role == "user") {
            return turns.first().content
        }
        return buildString {
            for (msg in turns) {
                when (msg.role) {
                    "user" -> append("用户：").append(msg.content).append("\n\n")
                    "assistant" -> {
                        append("助手：")
                        if (msg.content.isNotBlank()) {
                            append(msg.content)
                        }
                        val calls = msg.toolCalls
                        if (!calls.isNullOrEmpty()) {
                            calls.forEach { tc ->
                                append("\n<tool_call>{\"name\":\"")
                                    .append(tc.name)
                                    .append("\",\"arguments\":")
                                    .append(tc.argumentsJson.ifBlank { "{}" })
                                    .append("}</tool_call>")
                            }
                        }
                        append("\n\n")
                    }
                    "tool" -> {
                        append("[工具结果 ")
                            .append(msg.toolName.orEmpty())
                            .append("] ")
                            .append(msg.content)
                            .append("\n\n")
                    }
                }
            }
            append("请继续用中文回复或调用所需工具。")
        }.trim()
    }
}
