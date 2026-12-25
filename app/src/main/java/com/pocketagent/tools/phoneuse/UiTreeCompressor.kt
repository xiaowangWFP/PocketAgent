package com.pocketagent.tools.phoneuse

/**
 * Prunes invisible/empty layout wrappers and assigns compact 1-based IDs (`[1]`, `[2]`, ...)
 * so LLM tool calls stay crisp (~300-800 tokens instead of raw 50 KB XML trees).
 */
object UiTreeCompressor {

    const val MAX_NODES = 120

    fun compress(
        packageName: String,
        root: RawUiNode?,
        screenWidth: Int,
        screenHeight: Int,
        maxNodes: Int = MAX_NODES
    ): CompressedScreenSnapshot {
        if (root == null) {
            return CompressedScreenSnapshot(
                packageName = packageName.ifBlank { "unknown" },
                screenWidth = screenWidth,
                screenHeight = screenHeight,
                nodes = emptyList(),
                hasPasswordField = false
            )
        }

        val collected = mutableListOf<CompressedUiNode>()
        var hasPassword = false

        fun visit(node: RawUiNode) {
            if (node.isPassword && node.isVisible) hasPassword = true
            if (collected.size >= maxNodes) return
            if (!node.isVisible) return

            val directLabel = firstMeaningful(node.text, node.contentDescription, node.hintText)
            val interactive = node.isClickable ||
                node.isLongClickable ||
                node.isEditable ||
                node.isScrollable ||
                node.isCheckable ||
                node.isPassword

            val isMeaningfulLeaf = directLabel != null && node.children.isEmpty()

            if (!node.bounds.isEmpty && node.isEnabled && (interactive || isMeaningfulLeaf)) {
                val mergedLabel = directLabel ?: if (node.isClickable || node.isLongClickable) {
                    collectDescendantLabel(node, maxLen = 40)
                } else {
                    ""
                }

                // Skip clickable empty wrappers that don't expose any label, edit, scroll, or check state
                val worthKeeping = mergedLabel.isNotBlank() ||
                    node.isEditable ||
                    node.isScrollable ||
                    node.isCheckable ||
                    node.isPassword ||
                    !node.viewId.isNullOrBlank()

                if (worthKeeping) {
                    collected += CompressedUiNode(
                        id = collected.size + 1,
                        role = shortRole(node.className),
                        label = mergedLabel.take(80),
                        viewId = node.viewId?.substringAfterLast("/")?.takeIf { it.isNotBlank() },
                        bounds = node.bounds,
                        isClickable = node.isClickable || node.isLongClickable,
                        isEditable = node.isEditable,
                        isScrollable = node.isScrollable,
                        isCheckable = node.isCheckable,
                        isChecked = node.isChecked,
                        isPassword = node.isPassword
                    )
                }

                // Avoid duplicating pure-text children that were already merged into a clickable parent,
                // while keeping nested interactive controls (Switch/CheckBox/buttons) and password fields.
                if (node.isClickable && !node.isScrollable && !node.isEditable && mergedLabel.isNotBlank()) {
                    for (child in node.children) {
                        if (collected.size >= maxNodes) break
                        if (isInteractiveOrPassword(child) || hasInteractiveOrPasswordDescendant(child)) {
                            visit(child)
                        }
                    }
                    return
                }
            }

            for (child in node.children) {
                if (collected.size >= maxNodes) break
                visit(child)
            }
        }

        visit(root)

        return CompressedScreenSnapshot(
            packageName = packageName.ifBlank { "unknown" },
            screenWidth = screenWidth,
            screenHeight = screenHeight,
            nodes = collected,
            hasPasswordField = hasPassword
        )
    }

    fun formatForLlm(
        snapshot: CompressedScreenSnapshot,
        includeBounds: Boolean = false,
        maskPasswordLabels: Boolean = true
    ): String {
        val sb = StringBuilder()
        sb.append("App: ").append(snapshot.packageName)
        if (includeBounds && snapshot.screenWidth > 0 && snapshot.screenHeight > 0) {
            sb.append(" (").append(snapshot.screenWidth).append("x").append(snapshot.screenHeight).append(")")
        }
        sb.append('\n')
        if (snapshot.hasPasswordField && maskPasswordLabels) {
            sb.append("⚠ 检测到密码框，隐私护盾已屏蔽读取或输入密码。\n")
        }
        if (snapshot.nodes.isEmpty()) {
            sb.append("(未提取到可交互文本节点，可能是图片/Canvas/H5 页面；若当前模型支持 Vision，可使用 useVisionFallback=true 截屏识别)")
            return sb.toString()
        }
        for (n in snapshot.nodes) {
            sb.append('[').append(n.id).append(']')
            val roleLabel = compactRole(n)
            if (roleLabel.isNotEmpty()) {
                sb.append(' ').append(roleLabel)
            }
            if (n.isPassword && maskPasswordLabels) {
                sb.append(" \"[密码已屏蔽]\"")
            } else if (n.label.isNotBlank()) {
                sb.append(" \"").append(n.label.replace('\n', ' ')).append('"')
            }
            val flags = buildList {
                if (n.isPassword) add("pwd")
                if (n.isEditable) add("edit")
                if (n.isCheckable) add(if (n.isChecked) "on" else "off")
                if (n.isClickable && !n.isEditable) add("click")
                if (n.isScrollable) add("scroll")
            }
            if (flags.isNotEmpty()) {
                sb.append(" (").append(flags.joinToString(",")).append(')')
            }
            if (includeBounds) {
                sb.append(" (").append(n.bounds.left).append(',').append(n.bounds.top)
                    .append(',').append(n.bounds.right).append(',').append(n.bounds.bottom).append(')')
            }
            sb.append('\n')
        }
        return sb.toString().trimEnd()
    }

    private fun compactRole(node: CompressedUiNode): String {
        val r = node.role
        return when {
            node.isEditable || r == "EditText" || r == "AutoCompleteTextView" -> "Input"
            r.contains("Switch") -> "Switch"
            r == "CheckBox" || r == "CheckedTextView" || r == "RadioButton" -> "Check"
            r == "Button" || r == "AppCompatButton" || r == "MaterialButton" || r == "ImageButton" -> "Btn"
            r == "ImageView" -> if (node.label.isBlank()) "Img" else ""
            node.isScrollable && node.label.isBlank() -> "List"
            r in omittableRoles -> ""
            else -> r
        }
    }

    private val omittableRoles = setOf(
        "View",
        "ViewGroup",
        "FrameLayout",
        "LinearLayout",
        "RelativeLayout",
        "ConstraintLayout",
        "TextView",
        "AppCompatTextView",
        "RecyclerView",
        "ListView",
        "ScrollView",
        "NestedScrollView"
    )

    private fun collectDescendantLabel(node: RawUiNode, maxLen: Int): String {
        val parts = mutableListOf<String>()
        fun walk(cur: RawUiNode, skipInteractive: Boolean) {
            if (!cur.isVisible) return
            if (skipInteractive && isInteractiveOrPassword(cur)) return
            val label = firstMeaningful(cur.text, cur.contentDescription, cur.hintText)
            if (label != null) {
                parts += label
                if (parts.joinToString(" ").length >= maxLen) return
            }
            for (c in cur.children) {
                if (parts.joinToString(" ").length >= maxLen) return
                walk(c, skipInteractive)
            }
        }
        for (child in node.children) {
            walk(child, skipInteractive = true)
        }
        if (parts.isEmpty()) {
            for (child in node.children) {
                walk(child, skipInteractive = false)
            }
        }
        return parts.distinct().joinToString(" ").trim().take(maxLen)
    }

    private fun isInteractiveOrPassword(node: RawUiNode): Boolean =
        node.isVisible && (
            node.isClickable ||
                node.isLongClickable ||
                node.isEditable ||
                node.isScrollable ||
                node.isCheckable ||
                node.isPassword
            )

    private fun hasInteractiveOrPasswordDescendant(node: RawUiNode): Boolean {
        for (child in node.children) {
            if (!child.isVisible) continue
            if (isInteractiveOrPassword(child)) {
                return true
            }
            if (hasInteractiveOrPasswordDescendant(child)) return true
        }
        return false
    }

    private fun firstMeaningful(vararg candidates: String?): String? {
        return candidates.firstOrNull { !it.isNullOrBlank() }?.trim()
    }

    private fun shortRole(className: String): String {
        val simple = className.substringAfterLast('.')
        return simple.ifBlank { "View" }
    }
}
