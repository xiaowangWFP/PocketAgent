package com.pocketagent.tools.phoneuse

import org.junit.Assert.assertEquals
import org.junit.Test

class SensitiveScreenGuardTest {

    private val guard = SensitiveScreenGuard()

    private fun node(label: String, isPassword: Boolean = false) = CompressedUiNode(
        id = 1,
        role = "Button",
        label = label,
        viewId = null,
        bounds = UiBounds(0, 0, 100, 100),
        isClickable = true,
        isEditable = isPassword,
        isScrollable = false,
        isCheckable = false,
        isChecked = false,
        isPassword = isPassword
    )

    @Test
    fun assessAction_hardBlocksPasswordInputs() {
        val res = guard.assessAction("input_text", node("密码", isPassword = true), "com.example.app", "123456")
        assertEquals(ActionRiskLevel.HARD_BLOCK, res.level)
    }

    @Test
    fun assessAction_confirmsProtectedAppsAndSensitiveKeywords() {
        val payApp = guard.assessAction("click_node", node("下一步"), "com.eg.android.AlipayGphone")
        assertEquals(ActionRiskLevel.CONFIRM, payApp.level)

        val customApp = guard.assessAction(
            action = "tap",
            targetNode = null,
            currentPackage = "com.my.secretbank",
            customBlockedPackages = setOf("com.my.secretbank")
        )
        assertEquals(ActionRiskLevel.CONFIRM, customApp.level)

        val payBtn = guard.assessAction("click_node", node("立即支付 ￥99"), "com.shopping.demo")
        assertEquals(ActionRiskLevel.CONFIRM, payBtn.level)

        val deleteBtn = guard.assessAction("click_node", node("删除照片"), "com.miui.gallery")
        assertEquals(ActionRiskLevel.CONFIRM, deleteBtn.level)

        val redPacket = guard.assessAction("click_node", node("发红包"), "com.tencent.mm")
        assertEquals(ActionRiskLevel.CONFIRM, redPacket.level)

        val confirmTransfer = guard.assessAction("click_node", node("确认转账"), "com.example.wallet")
        assertEquals(ActionRiskLevel.CONFIRM, confirmTransfer.level)

        val payByViewId = CompressedUiNode(
            id = 2,
            role = "Button",
            label = "继续",
            viewId = "btn_pay",
            bounds = UiBounds(0, 0, 100, 100),
            isClickable = true,
            isEditable = false,
            isScrollable = false,
            isCheckable = false,
            isChecked = false,
            isPassword = false
        )
        assertEquals(
            ActionRiskLevel.CONFIRM,
            guard.assessAction("click_node", payByViewId, "com.shopping.demo").level
        )
    }

    @Test
    fun assessAction_allowsBenignNavigationAndNormalClicks() {
        assertEquals(
            ActionRiskLevel.ALLOW,
            guard.assessAction("click_node", node("蓝牙"), "com.android.settings").level
        )
        assertEquals(
            ActionRiskLevel.ALLOW,
            guard.assessAction("back", null, "com.eg.android.AlipayGphone").level
        )
        assertEquals(
            ActionRiskLevel.ALLOW,
            guard.assessAction("swipe", null, "com.android.chrome").level
        )
    }
}
