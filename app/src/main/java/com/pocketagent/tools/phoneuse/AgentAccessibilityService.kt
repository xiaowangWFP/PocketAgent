package com.pocketagent.tools.phoneuse

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.util.Base64
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import kotlin.coroutines.resume
import kotlin.math.max

/**
 * Native AccessibilityService engine backing M3 Phone Use.
 * Extracts pruned UI node trees, executes clicks/gestures/text input, and provides Android 11+
 * built-in takeScreenshot() fallback when nodes are empty (Canvas/H5/games).
 */
class AgentAccessibilityService : AccessibilityService() {

    @Volatile
    private var lastSnapshot: CompressedScreenSnapshot? = null

    @Volatile
    private var lastNodeMap: Map<Int, CompressedUiNode> = emptyMap()

    @Volatile
    private var activePackage: String = ""

    override fun onServiceConnected() {
        super.onServiceConnected()
        currentInstance = this
        _serviceState.value = true
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val pkg = event?.packageName?.toString()
        if (!pkg.isNullOrBlank()) {
            activePackage = pkg
        }
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        if (currentInstance === this) {
            currentInstance = null
        }
        _serviceState.value = false
        super.onDestroy()
    }

    fun getCurrentPackage(): String =
        resolveActiveAppRoot()?.packageName?.toString()?.takeIf { it.isNotBlank() } ?: activePackage

    fun getCachedNode(nodeId: Int): CompressedUiNode? = lastNodeMap[nodeId]

    fun getLastSnapshot(): CompressedScreenSnapshot? = lastSnapshot

    private fun resolveActiveAppRoot(): AccessibilityNodeInfo? {
        val primaryRoot = rootInActiveWindow
        val primaryPkg = primaryRoot?.packageName?.toString()
        if (primaryRoot != null && !primaryPkg.isNullOrBlank() && primaryPkg != packageName) {
            return primaryRoot
        }
        val windowList = runCatching { windows }.getOrNull()
        if (!windowList.isNullOrEmpty()) {
            val activeOther = windowList.firstOrNull { win ->
                win.type == AccessibilityWindowInfo.TYPE_APPLICATION &&
                    win.isActive &&
                    win.root != null &&
                    win.root.packageName?.toString() != packageName
            } ?: windowList.firstOrNull { win ->
                win.type == AccessibilityWindowInfo.TYPE_APPLICATION &&
                    win.root != null &&
                    win.root.packageName?.toString() != packageName
            }
            if (activeOther != null) {
                return activeOther.root
            }
        }
        return primaryRoot
    }

    fun captureScreenSnapshot(): CompressedScreenSnapshot {
        val metrics = resources.displayMetrics
        val root = resolveActiveAppRoot()
        val pkg = root?.packageName?.toString()?.takeIf { it.isNotBlank() } ?: activePackage
        val rawRoot = root?.let { convertNode(it, depth = 0) }
        val snapshot = UiTreeCompressor.compress(
            packageName = pkg,
            root = rawRoot,
            screenWidth = metrics.widthPixels,
            screenHeight = metrics.heightPixels
        )
        lastSnapshot = snapshot
        lastNodeMap = snapshot.nodes.associateBy { it.id }
        return snapshot
    }

    private fun convertNode(node: AccessibilityNodeInfo, depth: Int): RawUiNode {
        val rect = Rect()
        node.getBoundsInScreen(rect)
        val children = if (depth < MAX_TREE_DEPTH) {
            buildList {
                for (i in 0 until node.childCount) {
                    val child = node.getChild(i) ?: continue
                    add(convertNode(child, depth + 1))
                }
            }
        } else {
            emptyList()
        }
        val hint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            node.hintText?.toString()
        } else null

        return RawUiNode(
            className = node.className?.toString().orEmpty(),
            viewId = node.viewIdResourceName,
            text = node.text?.toString(),
            contentDescription = node.contentDescription?.toString(),
            hintText = hint,
            bounds = UiBounds(rect.left, rect.top, rect.right, rect.bottom),
            isVisible = node.isVisibleToUser,
            isEnabled = node.isEnabled,
            isClickable = node.isClickable,
            isLongClickable = node.isLongClickable,
            isEditable = node.isEditable,
            isScrollable = node.isScrollable,
            isCheckable = node.isCheckable,
            isChecked = node.isChecked,
            isPassword = node.isPassword,
            children = children
        )
    }

    suspend fun clickNode(nodeId: Int): Result<String> {
        val target = lastNodeMap[nodeId]
            ?: return Result.failure(IllegalArgumentException("未找到节点 [$nodeId]，请先调用 phone_get_screen 刷新界面。"))
        val root = resolveActiveAppRoot()
        val liveNode = root?.let { findMatchingNode(it, target) }
        if (liveNode != null) {
            // Walk up to clickable parent if needed
            var cur: AccessibilityNodeInfo? = liveNode
            var depth = 0
            while (cur != null && depth < 4) {
                if (cur.isClickable && cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                    return Result.success("已点击 [${target.id}] ${target.label.ifBlank { target.role }}")
                }
                cur = cur.parent
                depth++
            }
        }
        // Gesture tap fallback on exact bounds center
        val tapOk = performTap(target.bounds.centerX.toFloat(), target.bounds.centerY.toFloat())
        return if (tapOk) {
            Result.success("已通过手势点击 [${target.id}] (${target.bounds.centerX},${target.bounds.centerY})")
        } else {
            Result.failure(IllegalStateException("点击失败：节点 [${target.id}] 无响应"))
        }
    }

    suspend fun inputText(
        nodeId: Int,
        text: String,
        submit: Boolean = false,
        allowPassword: Boolean = false
    ): Result<String> {
        val target = lastNodeMap[nodeId]
            ?: return Result.failure(IllegalArgumentException("未找到节点 [$nodeId]，请先调用 phone_get_screen 刷新界面。"))
        if (target.isPassword && !allowPassword) {
            return Result.failure(SecurityException("隐私护盾已屏蔽密码框：请在 4 档无限制模式提示词中明确提及「密码」"))
        }
        val root = resolveActiveAppRoot()
            ?: return Result.failure(IllegalStateException("无法获取当前窗口根节点"))
        val liveNode = findMatchingNode(root, target)
            ?: return Result.failure(IllegalStateException("界面已变化，未能定位节点 [$nodeId]，请重新调用 phone_get_screen"))
        if (liveNode.isPassword && !allowPassword) {
            return Result.failure(SecurityException("隐私护盾已屏蔽密码框：请在 4 档无限制模式提示词中明确提及「密码」"))
        }

        // Ensure focus before text injection
        liveNode.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        if (!liveNode.isFocused) {
            val clicked = liveNode.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            if (!clicked) {
                performTap(target.bounds.centerX.toFloat(), target.bounds.centerY.toFloat())
            }
            delay(150L)
        }

        val focusedNode = resolveActiveAppRoot()?.let { findMatchingNode(it, target) } ?: liveNode
        if (focusedNode.isPassword && !allowPassword) {
            return Result.failure(SecurityException("隐私护盾已屏蔽密码框：请在 4 档无限制模式提示词中明确提及「密码」"))
        }

        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        var method = "SET_TEXT"
        var ok = focusedNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)

        // Clipboard paste fallback for custom EditText / WebView / WeChat inputs
        if (!ok) {
            ok = pasteViaClipboard(target, text, allowPassword)
            if (ok) {
                method = "剪贴板粘贴"
            }
        }

        if (!ok) {
            return Result.failure(IllegalStateException("该控件不支持直接 SET_TEXT 或剪贴板粘贴，请尝试先点击聚焦后再重试"))
        }

        val submitSuffix = if (submit) {
            delay(150L)
            val imeOk = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val refreshed = resolveActiveAppRoot()?.let { findMatchingNode(it, target) } ?: focusedNode
                refreshed.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
            } else {
                false
            }
            if (imeOk) "，并已触发回车/搜索" else "（未触发回车/搜索，请手动点击搜索按钮）"
        } else {
            ""
        }

        return Result.success("已通过 $method 向 [${target.id}] 输入文本（${text.length} 字符）$submitSuffix")
    }

    private suspend fun pasteViaClipboard(
        target: CompressedUiNode,
        text: String,
        allowPassword: Boolean = false
    ): Boolean {
        return withContext(Dispatchers.Main) {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                ?: return@withContext false
            val previousClip = runCatching { cm.primaryClip }.getOrNull()
            try {
                cm.setPrimaryClip(ClipData.newPlainText("pocketagent_input", text))
                val node = resolveActiveAppRoot()?.let { findMatchingNode(it, target) } ?: return@withContext false
                if (node.isPassword && !allowPassword) return@withContext false
                node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                val pasted = node.performAction(AccessibilityNodeInfo.ACTION_PASTE)
                delay(120L)
                pasted
            } finally {
                runCatching {
                    if (previousClip != null) {
                        cm.setPrimaryClip(previousClip)
                    } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                        cm.clearPrimaryClip()
                    }
                }
            }
        }
    }

    suspend fun performTap(x: Float, y: Float): Boolean {
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 60L)
        return dispatchGestureAsync(GestureDescription.Builder().addStroke(stroke).build())
    }

    suspend fun performSwipe(
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        durationMs: Long = 350L
    ): Boolean {
        val path = Path().apply {
            moveTo(x1, y1)
            lineTo(x2, y2)
        }
        val safeDuration = durationMs.coerceIn(100L, 2_000L)
        val stroke = GestureDescription.StrokeDescription(path, 0L, safeDuration)
        return dispatchGestureAsync(GestureDescription.Builder().addStroke(stroke).build())
    }

    fun performGlobal(globalAction: Int): Boolean = performGlobalAction(globalAction)

    suspend fun takeScreenshotBase64Jpeg(maxLongEdge: Int = 1080, quality: Int = 75): Result<String> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return Result.failure(UnsupportedOperationException("无障碍截屏仅支持 Android 11+"))
        }
        val rawBitmap = suspendCancellableCoroutine<Result<Bitmap>> { cont ->
            takeScreenshot(
                Display.DEFAULT_DISPLAY,
                mainExecutor,
                object : TakeScreenshotCallback {
                    override fun onSuccess(screenshot: ScreenshotResult) {
                        val buffer = screenshot.hardwareBuffer
                        val colorSpace = screenshot.colorSpace
                        val softCopy = runCatching {
                            val hw = Bitmap.wrapHardwareBuffer(buffer, colorSpace)
                                ?: error("无法封装截屏硬件缓冲区")
                            hw.copy(Bitmap.Config.ARGB_8888, false)
                                ?.also { hw.recycle() }
                                ?: error("无法复制截屏位图")
                        }
                        buffer.close()
                        if (cont.isActive) cont.resume(softCopy)
                    }

                    override fun onFailure(errorCode: Int) {
                        if (cont.isActive) {
                            val msg = when (errorCode) {
                                6 -> "当前界面开启了防截屏安全保护（FLAG_SECURE），已禁止截屏"
                                3 -> "截屏过于频繁，请稍后重试（code=3）"
                                else -> "无障碍截屏失败（code=$errorCode）"
                            }
                            cont.resume(Result.failure(IllegalStateException(msg)))
                        }
                    }
                }
            )
        }.getOrElse { return Result.failure(it) }

        return withContext(Dispatchers.Default) {
            try {
                val scale = max(rawBitmap.width, rawBitmap.height).let { cur ->
                    if (cur > maxLongEdge) maxLongEdge.toFloat() / cur else 1f
                }
                val finalBmp = if (scale < 1f) {
                    Bitmap.createScaledBitmap(
                        rawBitmap,
                        (rawBitmap.width * scale).toInt().coerceAtLeast(1),
                        (rawBitmap.height * scale).toInt().coerceAtLeast(1),
                        true
                    ).also { if (it !== rawBitmap) rawBitmap.recycle() }
                } else {
                    rawBitmap
                }
                try {
                    ByteArrayOutputStream().use { baos ->
                        finalBmp.compress(Bitmap.CompressFormat.JPEG, quality, baos)
                        Result.success(Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP))
                    }
                } finally {
                    finalBmp.recycle()
                }
            } catch (e: Exception) {
                if (!rawBitmap.isRecycled) rawBitmap.recycle()
                Result.failure(e)
            }
        }
    }

    private suspend fun dispatchGestureAsync(gesture: GestureDescription): Boolean =
        suspendCancellableCoroutine { cont ->
            val dispatched = dispatchGesture(
                gesture,
                object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resume(true)
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resume(false)
                    }
                },
                null
            )
            if (!dispatched && cont.isActive) {
                cont.resume(false)
            }
        }

    private fun findMatchingNode(root: AccessibilityNodeInfo, target: CompressedUiNode): AccessibilityNodeInfo? {
        val rect = Rect()
        root.getBoundsInScreen(rect)
        val exactBounds = rect.left == target.bounds.left &&
            rect.top == target.bounds.top &&
            rect.right == target.bounds.right &&
            rect.bottom == target.bounds.bottom
        if (exactBounds) {
            val viewId = root.viewIdResourceName?.substringAfterLast("/")
            if (target.viewId == null || viewId == target.viewId) {
                return root
            }
        }
        for (i in 0 until root.childCount) {
            val child = root.getChild(i) ?: continue
            val hit = findMatchingNode(child, target)
            if (hit != null) return hit
        }
        return null
    }

    companion object {
        private const val MAX_TREE_DEPTH = 32

        private val _serviceState = MutableStateFlow(false)
        val serviceState: StateFlow<Boolean> = _serviceState.asStateFlow()

        @Volatile
        var currentInstance: AgentAccessibilityService? = null
            private set

        fun isRunning(): Boolean = currentInstance != null
    }
}
