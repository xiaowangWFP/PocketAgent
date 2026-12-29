package com.pocketagent.tools

import com.pocketagent.core.agent.DiffPreview
import com.pocketagent.core.agent.RiskLevel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.serialization.json.JsonObject
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

class ToolProgressContextElement(
    val onProgress: (String) -> Unit
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<ToolProgressContextElement>
}

suspend fun reportToolProgress(message: String) {
    currentCoroutineContext()[ToolProgressContextElement]?.onProgress?.invoke(message)
}

data class ToolResult(
    val success: Boolean,
    val content: String,
    val uiMetadata: Map<String, String> = emptyMap(),
    val attachedImagesBase64: List<String> = emptyList()
)

interface AgentTool {
    val name: String
    val description: String
    val parametersSchema: JsonObject
    val riskLevel: RiskLevel

    fun evaluateRiskLevel(args: JsonObject): RiskLevel = riskLevel

    fun extractPaths(args: JsonObject): List<String> = emptyList()

    fun buildApprovalPreview(args: JsonObject): List<DiffPreview> = emptyList()

    fun buildApprovalTitle(args: JsonObject, previews: List<DiffPreview>): String =
        "确认执行工具：$name"

    fun buildApprovalSummary(args: JsonObject, previews: List<DiffPreview>): String =
        if (previews.isNotEmpty()) "共 ${previews.size} 项操作，可取消勾选跳过单项。" else "是否允许执行该操作？"

    fun executionTimeoutMs(args: JsonObject, defaultTimeoutMs: Long): Long = defaultTimeoutMs

    suspend fun execute(args: JsonObject, approvedSelection: Set<String>? = null): ToolResult
}
