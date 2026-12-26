package com.pocketagent.core.llm

import kotlinx.coroutines.flow.Flow

interface LlmProvider {
    val profile: ModelProfile

    fun streamChat(
        messages: List<AgentMessage>,
        tools: List<ToolDefinition>,
        reasoningEffort: String? = null
    ): Flow<LlmStreamEvent>

    suspend fun testConnection(): ConnectionTestResult

    suspend fun fetchAvailableModels(): Result<List<String>> =
        Result.failure(UnsupportedOperationException("当前模型类型不支持在线拉取模型列表"))

    suspend fun fetchAvailableModelsWithMetadata(): Result<List<RemoteModelMetadata>> =
        fetchAvailableModels().map { ids -> ids.map { RemoteModelMetadata(id = it) } }

    suspend fun describeImage(imageBase64Jpeg: String, prompt: String): Result<String> =
        Result.failure(UnsupportedOperationException("当前模型不支持多模态图像识别"))
}
