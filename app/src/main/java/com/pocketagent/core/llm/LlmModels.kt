package com.pocketagent.core.llm

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

enum class ProviderType {
    OPENAI_COMPATIBLE,
    LOCAL_ON_DEVICE
}

@Serializable
data class ModelCapabilities(
    val supportsToolCalling: Boolean = true,
    val supportsVision: Boolean = false,
    val maxContextTokens: Int = 32_000
)

@Serializable
data class RemoteModelMetadata(
    val id: String,
    val contextLength: Int? = null,
    val supportsReasoning: Boolean? = null,
    val supportedReasoningEfforts: List<String>? = null,
    val supportsVision: Boolean? = null,
    val supportsImageGeneration: Boolean? = null,
    val supportsToolCalling: Boolean? = null,
    val fetchedAt: Long = 0L
)

data class ResolvedModelCapabilities(
    val maxContextTokens: Int,
    val supportedReasoningEfforts: List<String>,
    val supportsVision: Boolean,
    val supportsToolCalling: Boolean,
    val isKnownModel: Boolean,
    val fromRemoteMetadata: Boolean,
    val supportsImageGeneration: Boolean = false
) {
    val supportsReasoning: Boolean
        get() = supportedReasoningEfforts.isNotEmpty()
}

data class ModelProfile(
    val id: String,
    val name: String,
    val type: ProviderType,
    val baseUrl: String? = null,
    val apiKeyRef: String? = null,
    val modelId: String,
    val localModelPath: String? = null,
    val capabilities: ModelCapabilities = ModelCapabilities(),
    val temperature: Float = 0.2f,
    val isActive: Boolean = false
)

@Serializable
data class ToolCallRequest(
    val id: String,
    val name: String,
    val argumentsJson: String
)

data class ToolDefinition(
    val name: String,
    val description: String,
    val parametersSchema: JsonObject
)

@Serializable
data class AgentMessage(
    val role: String, // "system" | "user" | "assistant" | "tool"
    val content: String,
    val toolCalls: List<ToolCallRequest>? = null,
    val toolCallId: String? = null,
    val toolName: String? = null,
    val imageBase64List: List<String>? = null,
    val isToolAttachment: Boolean = false
)

sealed interface LlmStreamEvent {
    data class TextDelta(val text: String) : LlmStreamEvent
    data class ReasoningDelta(val text: String) : LlmStreamEvent
    data object ToolCallStarted : LlmStreamEvent
    data class ToolCallCompleted(val calls: List<ToolCallRequest>) : LlmStreamEvent
    data class Usage(
        val promptTokens: Int,
        val completionTokens: Int,
        val cacheHitTokens: Int = -1,
        val cacheMissTokens: Int = -1
    ) : LlmStreamEvent
    data class Error(val code: String, val message: String, val retryable: Boolean = false) : LlmStreamEvent
    data object Done : LlmStreamEvent
}

data class ConnectionTestResult(
    val success: Boolean,
    val latencyMs: Long,
    val message: String
)

@Serializable
data class ToolStepRecord(
    val callId: String,
    val toolName: String,
    val argumentsJson: String,
    val summary: String,
    val outputPreview: String,
    val success: Boolean,
    val durationMs: Long,
    val narration: String = ""
)

fun ModelProfile.displayModelName(): String =
    if (type == ProviderType.LOCAL_ON_DEVICE) {
        name.ifBlank { modelId }
    } else {
        modelId.ifBlank { name }
    }
