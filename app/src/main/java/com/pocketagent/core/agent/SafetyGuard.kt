package com.pocketagent.core.agent

import com.pocketagent.tools.AgentTool
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.JsonObject
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

enum class RiskLevel {
    READ_ONLY,
    SAFE_WRITE,
    CONFIRM_REQUIRED
}

enum class ApprovalCategory {
    GENERAL,
    EXTERNAL_JUMP
}

enum class SessionApprovalPolicy {
    ASK,
    ALLOW_FOR_SESSION,
    DENY_FOR_SESSION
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
    val deferred: CompletableDeferred<ApprovalDecision>,
    val category: ApprovalCategory = ApprovalCategory.GENERAL,
    val sessionKey: String? = null
)

sealed interface ApprovalDecision {
    val rememberForSession: Boolean
    data class Approved(
        val selectedIds: Set<String>? = null,
        override val rememberForSession: Boolean = false
    ) : ApprovalDecision
    data class Rejected(
        val reason: String = "用户取消",
        override val rememberForSession: Boolean = false
    ) : ApprovalDecision
}

class SafetyGuard(
    private val rejectInteractiveInBackground: Boolean = false
) {
    private val _pendingApproval = MutableStateFlow<PendingApproval?>(null)
    val pendingApproval: StateFlow<PendingApproval?> = _pendingApproval.asStateFlow()
    private val sessionPolicies = ConcurrentHashMap<Pair<String, ApprovalCategory>, SessionApprovalPolicy>()

    fun getSessionPolicy(sessionKey: String?, category: ApprovalCategory): SessionApprovalPolicy {
        if (sessionKey.isNullOrBlank()) return SessionApprovalPolicy.ASK
        return sessionPolicies[sessionKey to category] ?: SessionApprovalPolicy.ASK
    }

    fun setSessionPolicy(sessionKey: String?, category: ApprovalCategory, policy: SessionApprovalPolicy) {
        if (sessionKey.isNullOrBlank()) return
        if (policy == SessionApprovalPolicy.ASK) {
            sessionPolicies.remove(sessionKey to category)
        } else {
            sessionPolicies[sessionKey to category] = policy
        }
    }

    fun clearSessionPolicies(sessionKey: String) {
        if (sessionKey.isBlank()) return
        sessionPolicies.keys.removeIf { it.first == sessionKey }
    }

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
        isSandboxAction: Boolean = false,
        sessionKey: String? = null
    ): ApprovalDecision {
        val effectiveRisk = tool.evaluateRiskLevel(args)
        if (mode == ExecutionMode.CHAT_READ_ONLY) {
            return if (PrivacyShield.isToolActionAllowedInChatReadOnly(tool, args)) {
                ApprovalDecision.Approved(null)
            } else {
                ApprovalDecision.Rejected(
                    "当前为「1 档 · 仅聊天（只读）」，仅支持读取文件与查询信息，禁止执行写入或操作动作。请切换到 2~4 档后重试。"
                )
            }
        }
        if (PrivacyShield.isExternalJumpAction(tool, args)) {
            when (getSessionPolicy(sessionKey, ApprovalCategory.EXTERNAL_JUMP)) {
                SessionApprovalPolicy.DENY_FOR_SESSION -> {
                    return ApprovalDecision.Rejected(
                        "用户已设置本对话拒绝跳转外部应用，请不要再尝试跳转，直接在应用内完成或直接文字回复用户。"
                    )
                }
                SessionApprovalPolicy.ASK -> {
                    return awaitUserDecision(
                        tool = tool,
                        args = args,
                        effectiveRisk = RiskLevel.CONFIRM_REQUIRED,
                        category = ApprovalCategory.EXTERNAL_JUMP,
                        sessionKey = sessionKey
                    )
                }
                SessionApprovalPolicy.ALLOW_FOR_SESSION -> {
                    if (mode == ExecutionMode.UNRESTRICTED) {
                        return ApprovalDecision.Approved(null)
                    }
                    val needsHighRiskConfirm = effectiveRisk == RiskLevel.CONFIRM_REQUIRED ||
                        (grant.taintedByUntrustedSource && PrivacyShield.isSensitiveMutationWhenTainted(tool, args))
                    if (!needsHighRiskConfirm) {
                        return ApprovalDecision.Approved(null)
                    }
                }
            }
        }
        return when (mode) {
            ExecutionMode.CHAT_READ_ONLY -> ApprovalDecision.Rejected("只读模式禁止执行")
            ExecutionMode.SANDBOX_ASK_OUTSIDE -> {
                when {
                    effectiveRisk == RiskLevel.READ_ONLY -> ApprovalDecision.Approved(null)
                    isSandboxAction && effectiveRisk != RiskLevel.CONFIRM_REQUIRED -> ApprovalDecision.Approved(null)
                    else -> awaitUserDecision(tool, args, effectiveRisk, sessionKey = sessionKey)
                }
            }
            ExecutionMode.AUTO_DECIDE -> {
                when {
                    effectiveRisk == RiskLevel.READ_ONLY -> ApprovalDecision.Approved(null)
                    grant.taintedByUntrustedSource && PrivacyShield.isSensitiveMutationWhenTainted(tool, args) -> {
                        awaitUserDecision(tool, args, RiskLevel.CONFIRM_REQUIRED, sessionKey = sessionKey)
                    }
                    effectiveRisk == RiskLevel.SAFE_WRITE -> ApprovalDecision.Approved(null)
                    else -> awaitUserDecision(tool, args, effectiveRisk, sessionKey = sessionKey)
                }
            }
            ExecutionMode.UNRESTRICTED -> ApprovalDecision.Approved(null)
        }
    }

    private suspend fun awaitUserDecision(
        tool: AgentTool,
        args: JsonObject,
        effectiveRisk: RiskLevel,
        category: ApprovalCategory = ApprovalCategory.GENERAL,
        sessionKey: String? = null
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
            deferred = deferred,
            category = category,
            sessionKey = sessionKey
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
            if (!current.sessionKey.isNullOrBlank() && decision.rememberForSession) {
                val policy = when (decision) {
                    is ApprovalDecision.Approved -> SessionApprovalPolicy.ALLOW_FOR_SESSION
                    is ApprovalDecision.Rejected -> SessionApprovalPolicy.DENY_FOR_SESSION
                }
                setSessionPolicy(current.sessionKey, current.category, policy)
            }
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
