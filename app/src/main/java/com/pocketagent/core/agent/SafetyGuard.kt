package com.pocketagent.core.agent

import com.pocketagent.tools.AgentTool
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.JsonObject
import java.util.UUID

enum class RiskLevel {
    READ_ONLY,
    SAFE_WRITE,
    CONFIRM_REQUIRED
}

data class DiffPreview(
    val id: String,
    val actionLabel: String,
    val source: String,
    val target: String? = null,
    val defaultSelected: Boolean = true
)

data class PendingApproval(
    val approvalId: String,
    val toolName: String,
    val title: String,
    val summary: String,
    val previewItems: List<DiffPreview>,
    val riskLevel: RiskLevel,
    val deferred: CompletableDeferred<ApprovalDecision>
)

sealed interface ApprovalDecision {
    data class Approved(val selectedIds: Set<String>? = null) : ApprovalDecision
    data class Rejected(val reason: String = "用户取消") : ApprovalDecision
}

class SafetyGuard {
    private val _pendingApproval = MutableStateFlow<PendingApproval?>(null)
    val pendingApproval: StateFlow<PendingApproval?> = _pendingApproval.asStateFlow()

    suspend fun checkAndAwaitApproval(
        tool: AgentTool,
        args: JsonObject,
        autoApproveSafeWrite: Boolean
    ): ApprovalDecision {
        val effectiveRisk = tool.evaluateRiskLevel(args)
        return when (effectiveRisk) {
            RiskLevel.READ_ONLY -> ApprovalDecision.Approved(null)
            RiskLevel.SAFE_WRITE -> {
                if (autoApproveSafeWrite) {
                    ApprovalDecision.Approved(null)
                } else {
                    awaitUserDecision(tool, args, effectiveRisk)
                }
            }
            RiskLevel.CONFIRM_REQUIRED -> awaitUserDecision(tool, args, effectiveRisk)
        }
    }

    private suspend fun awaitUserDecision(
        tool: AgentTool,
        args: JsonObject,
        effectiveRisk: RiskLevel
    ): ApprovalDecision {
        val previews = runCatching { tool.buildApprovalPreview(args) }.getOrDefault(emptyList())
        val approvalId = "apr_${UUID.randomUUID().toString().take(8)}"
        val deferred = CompletableDeferred<ApprovalDecision>()
        val title = tool.buildApprovalTitle(args, previews)
        val summary = tool.buildApprovalSummary(args, previews)
        val request = PendingApproval(
            approvalId = approvalId,
            toolName = tool.name,
            title = title,
            summary = summary,
            previewItems = previews,
            riskLevel = effectiveRisk,
            deferred = deferred
        )
        _pendingApproval.value = request
        return try {
            deferred.await()
        } finally {
            if (_pendingApproval.value?.approvalId == approvalId) {
                _pendingApproval.value = null
            }
        }
    }

    fun submitDecision(approvalId: String, decision: ApprovalDecision) {
        val current = _pendingApproval.value ?: return
        if (current.approvalId == approvalId) {
            current.deferred.complete(decision)
            _pendingApproval.value = null
        }
    }

    fun clearPending() {
        val current = _pendingApproval.value
        if (current != null && !current.deferred.isCompleted) {
            current.deferred.complete(ApprovalDecision.Rejected("任务已中止"))
        }
        _pendingApproval.value = null
    }
}
