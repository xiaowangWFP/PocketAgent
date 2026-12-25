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

class SafetyGuard(
    private val rejectInteractiveInBackground: Boolean = false
) {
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

    suspend fun checkAndAwaitApproval(
        tool: AgentTool,
        args: JsonObject,
        autoApproveSafeWrite: Boolean,
        mode: ExecutionMode,
        grant: TurnPrivacyGrant,
        isSandboxAction: Boolean = false
    ): ApprovalDecision {
        val effectiveRisk = tool.evaluateRiskLevel(args)
        return when (mode) {
            ExecutionMode.CHAT_READ_ONLY -> {
                if (PrivacyShield.isToolActionAllowedInChatReadOnly(tool, args)) {
                    ApprovalDecision.Approved(null)
                } else {
                    ApprovalDecision.Rejected(
                        "当前为「1 档 · 仅聊天（只读）」，仅支持读取文件与查询信息，禁止执行写入或操作动作。请切换到 2~4 档后重试。"
                    )
                }
            }
            ExecutionMode.SANDBOX_ASK_OUTSIDE -> {
                when {
                    effectiveRisk == RiskLevel.READ_ONLY -> ApprovalDecision.Approved(null)
                    isSandboxAction && effectiveRisk != RiskLevel.CONFIRM_REQUIRED -> ApprovalDecision.Approved(null)
                    else -> awaitUserDecision(tool, args, effectiveRisk)
                }
            }
            ExecutionMode.AUTO_DECIDE -> {
                when {
                    effectiveRisk == RiskLevel.READ_ONLY -> ApprovalDecision.Approved(null)
                    grant.taintedByUntrustedSource && PrivacyShield.isSensitiveMutationWhenTainted(tool, args) -> {
                        awaitUserDecision(tool, args, RiskLevel.CONFIRM_REQUIRED)
                    }
                    effectiveRisk == RiskLevel.SAFE_WRITE -> ApprovalDecision.Approved(null)
                    else -> awaitUserDecision(tool, args, effectiveRisk)
                }
            }
            ExecutionMode.UNRESTRICTED -> ApprovalDecision.Approved(null)
        }
    }

    private suspend fun awaitUserDecision(
        tool: AgentTool,
        args: JsonObject,
        effectiveRisk: RiskLevel
    ): ApprovalDecision {
        if (rejectInteractiveInBackground) {
            return ApprovalDecision.Rejected("后台定时任务不允许弹出交互确认，请改用只读工具或改为人工触发")
        }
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
