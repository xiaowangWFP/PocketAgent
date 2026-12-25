package com.pocketagent.service

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import com.pocketagent.core.agent.ApprovalDecision
import com.pocketagent.core.agent.PendingApproval
import kotlin.math.abs

/**
 * Floating companion overlay with an animated pixel-art mascot avatar on the right
 * speaking into a warm-dark speech bubble on the left displaying live Agent actions,
 * inline approval controls, and an emergency stop button.
 * Pure Android Views/Canvas to avoid Compose lifecycle overhead in WindowManager.
 */
class FloatingOverlayManager(
    private val context: Context,
    private val onEmergencyStop: () -> Unit,
    private val onApprovalDecision: (String, ApprovalDecision) -> Unit
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val windowManager: WindowManager? =
        context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager

    private var rootView: LinearLayout? = null
    private var bubbleContainer: LinearLayout? = null
    private var bubbleDrawable: SpeechBubbleDrawable? = null
    private var headerDotView: View? = null
    private var headerLabelView: TextView? = null
    private var statusView: TextView? = null
    private var mascotView: PixelMascotAvatarView? = null
    private var approvalContainer: LinearLayout? = null
    private var approvalTitleView: TextView? = null
    private var approvalSummaryView: TextView? = null
    private var activeApprovalId: String? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var previewHideRunnable: Runnable? = null

    fun canDrawOverlays(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(context)

    fun show(status: String) {
        mainHandler.post {
            cancelPreviewTimer()
            if (!canDrawOverlays() || windowManager == null) return@post
            if (rootView == null) {
                createAndAttach(status, headerLabel = "正在执行")
            } else {
                headerLabelView?.text = "正在执行"
                bubbleContainer?.visibility = View.VISIBLE
                applyStatusText(status)
                mascotView?.setSpeaking(true)
            }
        }
    }

    fun updateStatus(status: String) {
        mainHandler.post {
            if (activeApprovalId == null) {
                headerLabelView?.text = "正在执行"
            }
            applyStatusText(status)
            mascotView?.setSpeaking(true)
        }
    }

    fun showApproval(approval: PendingApproval) {
        mainHandler.post {
            if (!canDrawOverlays() || windowManager == null) return@post
            if (rootView == null) {
                createAndAttach("等待你的确认…", headerLabel = "待你确认")
            }
            activeApprovalId = approval.approvalId
            bubbleContainer?.visibility = View.VISIBLE
            headerLabelView?.text = "待你确认"
            headerLabelView?.setTextColor(Color.parseColor("#FCD34D"))
            (headerDotView?.background as? GradientDrawable)?.setColor(Color.parseColor("#F59E0B"))
            bubbleDrawable?.setApprovalMode(true)
            mascotView?.setApprovalAlert(true)
            approvalTitleView?.text = "⚠ ${approval.title}"
            approvalSummaryView?.text = approval.summary
            approvalContainer?.visibility = View.VISIBLE
        }
    }

    fun clearApproval() {
        mainHandler.post {
            activeApprovalId = null
            approvalContainer?.visibility = View.GONE
            headerLabelView?.text = "正在执行"
            headerLabelView?.setTextColor(Color.parseColor("#B8B3A8"))
            (headerDotView?.background as? GradientDrawable)?.setColor(Color.parseColor("#D97757"))
            bubbleDrawable?.setApprovalMode(false)
            mascotView?.setApprovalAlert(false)
        }
    }

    fun showPreview(durationMs: Long = 8_000L) {
        mainHandler.post {
            if (!canDrawOverlays() || windowManager == null) return@post
            cancelPreviewTimer()
            val previewMsg = "正在帮你在后台查资料，拖动可移动，点我头像可收起对话框～"
            if (rootView == null) {
                createAndAttach(previewMsg, headerLabel = "PocketAgent")
            } else {
                bubbleContainer?.visibility = View.VISIBLE
                headerLabelView?.text = "PocketAgent"
                applyStatusText(previewMsg)
                mascotView?.setSpeaking(true)
            }
            val runnable = Runnable { hideInternal() }
            previewHideRunnable = runnable
            mainHandler.postDelayed(runnable, durationMs)
        }
    }

    fun hide() {
        mainHandler.post {
            cancelPreviewTimer()
            hideInternal()
        }
    }

    private fun applyStatusText(newText: String) {
        val tv = statusView ?: return
        if (tv.text?.toString() == newText) return
        tv.animate().cancel()
        tv.alpha = 0.55f
        tv.text = newText
        tv.animate().alpha(1f).setDuration(160L).start()
    }

    private fun cancelPreviewTimer() {
        previewHideRunnable?.let { mainHandler.removeCallbacks(it) }
        previewHideRunnable = null
    }

    private fun hideInternal() {
        mascotView?.stopAnimation()
        val view = rootView ?: return
        runCatching { windowManager?.removeView(view) }
        rootView = null
        bubbleContainer = null
        bubbleDrawable = null
        headerDotView = null
        headerLabelView = null
        statusView = null
        mascotView = null
        approvalContainer = null
        approvalTitleView = null
        approvalSummaryView = null
        activeApprovalId = null
        layoutParams = null
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun createAndAttach(initialStatus: String, headerLabel: String) {
        val density = context.resources.displayMetrics.density
        val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
        fun dp(v: Int): Int = (v * density).toInt()

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.TRANSPARENT)
            clipChildren = false
            clipToPadding = false
        }

        // Left child: speech bubble pointing right toward mascot avatar
        val bubbleBg = SpeechBubbleDrawable(density)
        val bubble = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            minimumWidth = dp(152)
            background = bubbleBg
            elevation = dp(6).toFloat()
            setPadding(dp(12), dp(9), dp(20), dp(9))
        }

        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val dot = View(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#D97757"))
            }
            layoutParams = LinearLayout.LayoutParams(dp(6), dp(6)).apply {
                marginEnd = dp(6)
            }
        }

        val headerTv = TextView(context).apply {
            text = headerLabel
            setTextColor(Color.parseColor("#B8B3A8"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(8)
            }
        }

        val stopBtn = TextView(context).apply {
            text = "停止"
            setTextColor(Color.parseColor("#FCA5A5"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(8), dp(2), dp(8), dp(2))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#FF462323"))
                cornerRadius = dp(10).toFloat()
                setStroke(dp(1), Color.parseColor("#CCEF4444"))
            }
            setOnClickListener {
                onEmergencyStop()
                hideInternal()
            }
        }

        headerRow.addView(dot)
        headerRow.addView(headerTv)
        headerRow.addView(stopBtn)
        bubble.addView(headerRow)

        val status = TextView(context).apply {
            text = initialStatus
            setTextColor(Color.parseColor("#F7F5F0"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            maxLines = 3
            maxWidth = dp(204)
            ellipsize = TextUtils.TruncateAt.END
            setLineSpacing(dp(2).toFloat(), 1f)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(4)
            }
        }
        bubble.addView(status)

        // Inline sensitive action approval panel
        val aprContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(0, dp(7), 0, 0)
        }
        val divider = View(context).apply {
            setBackgroundColor(Color.parseColor("#2AFFFFFF"))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1)).apply {
                bottomMargin = dp(6)
            }
        }
        val aprTitle = TextView(context).apply {
            setTextColor(Color.parseColor("#FDE68A"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            typeface = Typeface.DEFAULT_BOLD
            maxWidth = dp(204)
        }
        val aprSummary = TextView(context).apply {
            setTextColor(Color.parseColor("#D6D3CD"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setPadding(0, dp(2), 0, dp(6))
            maxLines = 3
            maxWidth = dp(204)
            ellipsize = TextUtils.TruncateAt.END
        }
        val btnRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }
        val rejectBtn = TextView(context).apply {
            text = "拒绝"
            setTextColor(Color.parseColor("#E5E7EB"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setPadding(dp(11), dp(4), dp(11), dp(4))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#FF33322E"))
                cornerRadius = dp(9).toFloat()
            }
            setOnClickListener {
                val id = activeApprovalId ?: return@setOnClickListener
                onApprovalDecision(id, ApprovalDecision.Rejected("悬浮助手拒绝"))
                clearApproval()
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dp(8) }
        }
        val allowBtn = TextView(context).apply {
            text = "允许"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(11), dp(4), dp(11), dp(4))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#D97757"))
                cornerRadius = dp(9).toFloat()
            }
            setOnClickListener {
                val id = activeApprovalId ?: return@setOnClickListener
                onApprovalDecision(id, ApprovalDecision.Approved(null))
                clearApproval()
            }
        }
        btnRow.addView(rejectBtn)
        btnRow.addView(allowBtn)
        aprContainer.addView(divider)
        aprContainer.addView(aprTitle)
        aprContainer.addView(aprSummary)
        aprContainer.addView(btnRow)
        bubble.addView(aprContainer)

        // Right child: animated pixel mascot avatar
        val mascot = PixelMascotAvatarView(context).apply {
            layoutParams = LinearLayout.LayoutParams(dp(56), dp(56)).apply {
                marginStart = dp(4)
            }
        }

        root.addView(bubble)
        root.addView(mascot)

        val windowType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            windowType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = dp(10)
            y = dp(96)
        }

        fun makeDragListener(onTap: (() -> Unit)? = null): View.OnTouchListener {
            var initialX = 0
            var initialY = 0
            var touchStartX = 0f
            var touchStartY = 0f
            var moved = false
            return View.OnTouchListener { _, event ->
                val lp = layoutParams ?: return@OnTouchListener false
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        initialX = lp.x
                        initialY = lp.y
                        touchStartX = event.rawX
                        touchStartY = event.rawY
                        moved = false
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = (event.rawX - touchStartX).toInt()
                        val dy = (event.rawY - touchStartY).toInt()
                        if (abs(dx) > touchSlop || abs(dy) > touchSlop) {
                            moved = true
                        }
                        // Gravity is TOP|END, so moving left (dx < 0) increases distance from right edge
                        lp.x = (initialX - dx).coerceAtLeast(0)
                        lp.y = (initialY + dy).coerceAtLeast(0)
                        runCatching { windowManager?.updateViewLayout(root, lp) }
                        true
                    }
                    MotionEvent.ACTION_UP -> {
                        if (!moved) onTap?.invoke()
                        true
                    }
                    else -> false
                }
            }
        }

        bubble.setOnTouchListener(makeDragListener(onTap = null))
        mascot.setOnTouchListener(
            makeDragListener(onTap = {
                bubble.visibility = if (bubble.visibility == View.VISIBLE) View.GONE else View.VISIBLE
            })
        )

        runCatching {
            windowManager?.addView(root, params)
            rootView = root
            bubbleContainer = bubble
            bubbleDrawable = bubbleBg
            headerDotView = dot
            headerLabelView = headerTv
            statusView = status
            mascotView = mascot
            approvalContainer = aprContainer
            approvalTitleView = aprTitle
            approvalSummaryView = aprSummary
            layoutParams = params
        }
    }
}
