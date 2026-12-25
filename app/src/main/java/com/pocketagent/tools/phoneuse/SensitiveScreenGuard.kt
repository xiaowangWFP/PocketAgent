package com.pocketagent.tools.phoneuse

/**
 * Hardcoded safety circuit-breaker for Phone Use.
 * - Password inputs are HARD_BLOCKed.
 * - Financial/payment/system-installer apps and sensitive button keywords dynamically escalate to CONFIRM.
 */
class SensitiveScreenGuard {

    val builtInProtectedPackages: Set<String> = setOf(
        "com.eg.android.AlipayGphone",
        "com.unionpay",
        "com.mipay.wallet",
        "com.icbc",
        "com.chinamworld.main",
        "com.android.bankabc",
        "com.chinamworld.bocmbci",
        "cmb.pb",
        "com.bankcomm",
        "com.pingan.paces.ccms",
        "com.tencent.mm.plugin.wallet",
        "com.android.packageinstaller",
        "com.miui.packageinstaller"
    )

    private val sensitiveKeywords: List<String> = listOf(
        "支付", "付款", "转账", "确认下单", "立即购买", "提交订单", "立即支付", "确认支付", "免密",
        "发红包", "确认转账", "确认删除", "清空聊天", "授权",
        "发送", "删除", "卸载", "清空", "密码", "验证码", "授权登录",
        "pay", "transfer", "checkout", "purchase", "delete", "uninstall", "send",
        "submit", "confirm payment"
    )

    fun assessAction(
        action: String,
        targetNode: CompressedUiNode?,
        currentPackage: String?,
        inputText: String? = null,
        customBlockedPackages: Set<String> = emptySet(),
        allowPasswordInput: Boolean = false
    ): ActionRiskAssessment {
        val normalizedAction = action.trim().lowercase()

        // 1. Password inputs are blocked unless user explicitly unlocked PASSWORD_AUTH in mode 4
        if (targetNode?.isPassword == true && !allowPasswordInput) {
            return ActionRiskAssessment(
                ActionRiskLevel.HARD_BLOCK,
                "隐私护盾已屏蔽密码框：如需填写密码，请切换到「4 档 · 无限制执行」并在提示词中明确提及「密码」。"
            )
        }

        // Benign navigation / observation actions
        if (normalizedAction in setOf("back", "home", "recents", "wait", "swipe")) {
            return ActionRiskAssessment(ActionRiskLevel.ALLOW, "常规导航操作")
        }

        val pkg = currentPackage?.trim().orEmpty()
        val isProtectedPkg = pkg.isNotEmpty() && (pkg in builtInProtectedPackages || pkg in customBlockedPackages)

        // 2. Protected financial / security package check on interactive mutations
        if (isProtectedPkg && normalizedAction in setOf("click_node", "tap", "input_text")) {
            return ActionRiskAssessment(
                ActionRiskLevel.CONFIRM,
                "当前处于受保护应用（$pkg），执行「$normalizedAction」前需人工确认。"
            )
        }

        // 3. Sensitive keyword check on target node text / label
        if (normalizedAction in setOf("click_node", "input_text") && targetNode != null) {
            val haystack = "${targetNode.label} ${targetNode.viewId.orEmpty()}".lowercase()
            val hit = sensitiveKeywords.firstOrNull { kw -> haystack.contains(kw.lowercase()) }
            if (hit != null) {
                return ActionRiskAssessment(
                    ActionRiskLevel.CONFIRM,
                    "目标控件包含敏感关键词「$hit」（${targetNode.label.ifBlank { targetNode.role }}），需人工确认。"
                )
            }
        }

        // 4. Warn if launching a protected app? Launching is non-destructive, allow so user can open it,
        // and any interaction inside will trigger CONFIRM above.
        return ActionRiskAssessment(ActionRiskLevel.ALLOW, "普通操作")
    }
}
