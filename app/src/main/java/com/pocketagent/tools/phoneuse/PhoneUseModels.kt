package com.pocketagent.tools.phoneuse

data class UiBounds(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
) {
    val width: Int get() = (right - left).coerceAtLeast(0)
    val height: Int get() = (bottom - top).coerceAtLeast(0)
    val centerX: Int get() = (left + right) / 2
    val centerY: Int get() = (top + bottom) / 2
    val isEmpty: Boolean get() = width <= 0 || height <= 0
}

data class RawUiNode(
    val className: String,
    val viewId: String?,
    val text: String?,
    val contentDescription: String?,
    val hintText: String?,
    val bounds: UiBounds,
    val isVisible: Boolean,
    val isEnabled: Boolean,
    val isClickable: Boolean,
    val isLongClickable: Boolean,
    val isEditable: Boolean,
    val isScrollable: Boolean,
    val isCheckable: Boolean,
    val isChecked: Boolean,
    val isPassword: Boolean,
    val children: List<RawUiNode> = emptyList()
)

data class CompressedUiNode(
    val id: Int,
    val role: String,
    val label: String,
    val viewId: String?,
    val bounds: UiBounds,
    val isClickable: Boolean,
    val isEditable: Boolean,
    val isScrollable: Boolean,
    val isCheckable: Boolean,
    val isChecked: Boolean,
    val isPassword: Boolean
)

data class CompressedScreenSnapshot(
    val packageName: String,
    val screenWidth: Int,
    val screenHeight: Int,
    val nodes: List<CompressedUiNode>,
    val hasPasswordField: Boolean,
    val timestampMs: Long = System.currentTimeMillis()
)

enum class ActionRiskLevel {
    ALLOW,
    CONFIRM,
    HARD_BLOCK
}

data class ActionRiskAssessment(
    val level: ActionRiskLevel,
    val reason: String
)
