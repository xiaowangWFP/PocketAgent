package com.pocketagent.tools.phoneuse

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UiTreeCompressorTest {

    @Test
    fun compress_prunesInvisibleMergesClickableLabelsAndDetectsPassword() {
        val root = RawUiNode(
            className = "android.widget.FrameLayout",
            viewId = null,
            text = null,
            contentDescription = null,
            hintText = null,
            bounds = UiBounds(0, 0, 1080, 2400),
            isVisible = true,
            isEnabled = true,
            isClickable = false,
            isLongClickable = false,
            isEditable = false,
            isScrollable = false,
            isCheckable = false,
            isChecked = false,
            isPassword = false,
            children = listOf(
                // Invisible node -> pruned
                RawUiNode(
                    className = "android.widget.TextView",
                    viewId = null,
                    text = "隐藏文字",
                    contentDescription = null,
                    hintText = null,
                    bounds = UiBounds(0, 0, 100, 50),
                    isVisible = false,
                    isEnabled = true,
                    isClickable = false,
                    isLongClickable = false,
                    isEditable = false,
                    isScrollable = false,
                    isCheckable = false,
                    isChecked = false,
                    isPassword = false
                ),
                // Clickable wrapper with descendant text -> merged into 1 node
                RawUiNode(
                    className = "android.widget.LinearLayout",
                    viewId = "com.example:id/btn_search",
                    text = null,
                    contentDescription = null,
                    hintText = null,
                    bounds = UiBounds(40, 100, 500, 200),
                    isVisible = true,
                    isEnabled = true,
                    isClickable = true,
                    isLongClickable = false,
                    isEditable = false,
                    isScrollable = false,
                    isCheckable = false,
                    isChecked = false,
                    isPassword = false,
                    children = listOf(
                        RawUiNode(
                            className = "android.widget.TextView",
                            viewId = null,
                            text = "搜索哔哩哔哩",
                            contentDescription = null,
                            hintText = null,
                            bounds = UiBounds(60, 120, 480, 180),
                            isVisible = true,
                            isEnabled = true,
                            isClickable = false,
                            isLongClickable = false,
                            isEditable = false,
                            isScrollable = false,
                            isCheckable = false,
                            isChecked = false,
                            isPassword = false
                        )
                    )
                ),
                // Password input -> flagged
                RawUiNode(
                    className = "android.widget.EditText",
                    viewId = "com.example:id/pwd",
                    text = "",
                    contentDescription = null,
                    hintText = "请输入密码",
                    bounds = UiBounds(40, 260, 1040, 360),
                    isVisible = true,
                    isEnabled = true,
                    isClickable = true,
                    isLongClickable = false,
                    isEditable = true,
                    isScrollable = false,
                    isCheckable = false,
                    isChecked = false,
                    isPassword = true
                )
            )
        )

        val snap = UiTreeCompressor.compress("com.example.app", root, 1080, 2400)
        assertEquals(2, snap.nodes.size)
        assertTrue(snap.hasPasswordField)
        assertEquals(1, snap.nodes[0].id)
        assertEquals("搜索哔哩哔哩", snap.nodes[0].label)
        assertEquals("btn_search", snap.nodes[0].viewId)
        assertTrue(snap.nodes[0].isClickable)
        assertEquals(2, snap.nodes[1].id)
        assertTrue(snap.nodes[1].isPassword)

        val formatted = UiTreeCompressor.formatForLlm(snap)
        assertFalse(formatted.contains("隐藏文字"))
        assertFalse(formatted.contains("LinearLayout"))
        assertFalse(formatted.contains("(40,100,500,200)"))
        assertFalse(formatted.contains("(1080x2400)"))
        assertTrue(formatted.contains("[1] \"搜索哔哩哔哩\" (click)"))
        assertTrue(formatted.contains("[2] Input \"[密码已屏蔽]\" (pwd,edit)"))
        assertTrue(formatted.contains("检测到密码框"))

        val unmasked = UiTreeCompressor.formatForLlm(snap, maskPasswordLabels = false)
        assertTrue(unmasked.contains("[2] Input \"请输入密码\" (pwd,edit)"))

        val withBounds = UiTreeCompressor.formatForLlm(snap, includeBounds = true)
        assertTrue(withBounds.contains("(1080x2400)"))
        assertTrue(withBounds.contains("(40,100,500,200)"))
    }

    @Test
    fun compress_preservesNestedSwitchInsideClickablePreferenceRow() {
        val row = RawUiNode(
            className = "android.widget.LinearLayout",
            viewId = "com.android.settings:id/row_bt",
            text = null,
            contentDescription = null,
            hintText = null,
            bounds = UiBounds(0, 300, 1080, 460),
            isVisible = true,
            isEnabled = true,
            isClickable = true,
            isLongClickable = false,
            isEditable = false,
            isScrollable = false,
            isCheckable = false,
            isChecked = false,
            isPassword = false,
            children = listOf(
                RawUiNode(
                    className = "android.widget.TextView",
                    viewId = null,
                    text = "蓝牙",
                    contentDescription = null,
                    hintText = null,
                    bounds = UiBounds(40, 340, 300, 420),
                    isVisible = true,
                    isEnabled = true,
                    isClickable = false,
                    isLongClickable = false,
                    isEditable = false,
                    isScrollable = false,
                    isCheckable = false,
                    isChecked = false,
                    isPassword = false
                ),
                RawUiNode(
                    className = "android.widget.Switch",
                    viewId = "android:id/switch_widget",
                    text = null,
                    contentDescription = "蓝牙开关",
                    hintText = null,
                    bounds = UiBounds(900, 340, 1040, 420),
                    isVisible = true,
                    isEnabled = true,
                    isClickable = true,
                    isLongClickable = false,
                    isEditable = false,
                    isScrollable = false,
                    isCheckable = true,
                    isChecked = false,
                    isPassword = false
                )
            )
        )
        val snap = UiTreeCompressor.compress("com.android.settings", row, 1080, 2400)
        assertEquals(2, snap.nodes.size)
        assertEquals("蓝牙", snap.nodes[0].label)
        assertEquals("Switch", snap.nodes[1].role)
        assertTrue(snap.nodes[1].isCheckable)
        val compact = UiTreeCompressor.formatForLlm(snap)
        assertTrue(compact.contains("[1] \"蓝牙\" (click)"))
        assertTrue(compact.contains("[2] Switch \"蓝牙开关\" (off,click)"))
    }

    @Test
    fun compress_preservesNestedClickableButtonAndPasswordField() {
        val card = RawUiNode(
            className = "android.widget.FrameLayout",
            viewId = "com.example:id/card",
            text = null,
            contentDescription = null,
            hintText = null,
            bounds = UiBounds(0, 0, 1080, 600),
            isVisible = true,
            isEnabled = true,
            isClickable = true,
            isLongClickable = false,
            isEditable = false,
            isScrollable = false,
            isCheckable = false,
            isChecked = false,
            isPassword = false,
            children = listOf(
                RawUiNode(
                    className = "android.widget.TextView",
                    viewId = null,
                    text = "登录卡片",
                    contentDescription = null,
                    hintText = null,
                    bounds = UiBounds(40, 40, 400, 100),
                    isVisible = true,
                    isEnabled = true,
                    isClickable = false,
                    isLongClickable = false,
                    isEditable = false,
                    isScrollable = false,
                    isCheckable = false,
                    isChecked = false,
                    isPassword = false
                ),
                RawUiNode(
                    className = "android.widget.Button",
                    viewId = "com.example:id/btn_inner",
                    text = "下一步",
                    contentDescription = null,
                    hintText = null,
                    bounds = UiBounds(40, 120, 300, 220),
                    isVisible = true,
                    isEnabled = true,
                    isClickable = true,
                    isLongClickable = false,
                    isEditable = false,
                    isScrollable = false,
                    isCheckable = false,
                    isChecked = false,
                    isPassword = false
                ),
                RawUiNode(
                    className = "android.widget.EditText",
                    viewId = "com.example:id/pwd_nested",
                    text = "",
                    contentDescription = null,
                    hintText = "密码",
                    bounds = UiBounds(40, 260, 900, 360),
                    isVisible = true,
                    isEnabled = true,
                    isClickable = true,
                    isLongClickable = false,
                    isEditable = true,
                    isScrollable = false,
                    isCheckable = false,
                    isChecked = false,
                    isPassword = true
                )
            )
        )
        val snap = UiTreeCompressor.compress("com.example.login", card, 1080, 2400)
        assertTrue(snap.hasPasswordField)
        assertEquals(3, snap.nodes.size)
        assertTrue(snap.nodes.any { it.role == "Button" && it.label == "下一步" })
        assertTrue(snap.nodes.any { it.isPassword && it.viewId == "pwd_nested" })
    }
}
