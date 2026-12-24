package com.pocketagent.service

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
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
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import com.pocketagent.core.agent.ApprovalDecision
import com.pocketagent.core.agent.PendingApproval

/**
 * Draggable floating pill displaying Phone Use step status, an emergency stop button,
 * and inline sensitive-action approval controls over other apps.
 * Implemented with pure Android Views to avoid Compose lifecycle issues in WindowManager.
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
    private var statusView: TextView? = null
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
                createAndAttach(status)
            } else {
                statusView?.text = status
            }
        }
    }

    fun updateStatus(status: String) {
        mainHandler.post {
            statusView?.text = status
        }
    }

    fun showApproval(approval: PendingApproval) {
        mainHandler.post {
            if (!canDrawOverlays() || windowManager == null) return@post
            if (rootView == null) {
                createAndAttach("等待确认…")
            }
            activeApprovalId = approval.approvalId
            approvalTitleView?.text = "⚠ ${approval.title}"
            approvalSummaryView?.text = approval.summary
            approvalContainer?.visibility = View.VISIBLE
        }
    }

    fun clearApproval() {
        mainHandler.post {
            activeApprovalId = null
            approvalContainer?.visibility = View.GONE
        }
    }

    fun showPreview(durationMs: Long = 5_000L) {
        mainHandler.post {
            if (!canDrawOverlays() || windowManager == null) return@post
            cancelPreviewTimer()
            if (rootView == null) {
                createAndAttach("悬浮胶囊预览（可拖动）")
            } else {
                statusView?.text = "悬浮胶囊预览（可拖动）"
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

    private fun cancelPreviewTimer() {
        previewHideRunnable?.let { mainHandler.removeCallbacks(it) }
        previewHideRunnable = null
    }

    private fun hideInternal() {
        val view = rootView ?: return
        runCatching { windowManager?.removeView(view) }
        rootView = null
        statusView = null
        approvalContainer = null
        approvalTitleView = null
        approvalSummaryView = null
        activeApprovalId = null
        layoutParams = null
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun createAndAttach(initialStatus: String) {
        val density = context.resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).toInt()

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#E6161C2B"))
                cornerRadius = dp(18).toFloat()
                setStroke(dp(1), Color.parseColor("#556B8EF5"))
            }
            elevation = dp(6).toFloat()
        }

        val pillRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val status = TextView(context).apply {
            text = initialStatus
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(10)
            }
        }

        val stopBtn = TextView(context).apply {
            text = "急停"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(dp(10), dp(4), dp(10), dp(4))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#DC2626"))
                cornerRadius = dp(12).toFloat()
            }
            setOnClickListener {
                onEmergencyStop()
                hideInternal()
            }
        }

        pillRow.addView(status)
        pillRow.addView(stopBtn)
        root.addView(pillRow)

        val aprContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(0, dp(8), 0, 0)
        }
        val aprTitle = TextView(context).apply {
            setTextColor(Color.parseColor("#FDE68A"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        }
        val aprSummary = TextView(context).apply {
            setTextColor(Color.parseColor("#E2E8F0"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setPadding(0, dp(2), 0, dp(6))
            maxLines = 3
            ellipsize = TextUtils.TruncateAt.END
        }
        val btnRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }
        val rejectBtn = TextView(context).apply {
            text = "拒绝"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(dp(12), dp(5), dp(12), dp(5))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#475569"))
                cornerRadius = dp(10).toFloat()
            }
            setOnClickListener {
                val id = activeApprovalId ?: return@setOnClickListener
                onApprovalDecision(id, ApprovalDecision.Rejected("悬浮条拒绝"))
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
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(dp(12), dp(5), dp(12), dp(5))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#2563EB"))
                cornerRadius = dp(10).toFloat()
            }
            setOnClickListener {
                val id = activeApprovalId ?: return@setOnClickListener
                onApprovalDecision(id, ApprovalDecision.Approved(null))
                clearApproval()
            }
        }
        btnRow.addView(rejectBtn)
        btnRow.addView(allowBtn)
        aprContainer.addView(aprTitle)
        aprContainer.addView(aprSummary)
        aprContainer.addView(btnRow)
        root.addView(aprContainer)

        val windowType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
        val params = WindowManager.LayoutParams(
            dp(260),
            WindowManager.LayoutParams.WRAP_CONTENT,
            windowType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(72)
        }

        // Draggable pill
        var initialX = 0
        var initialY = 0
        var touchStartX = 0f
        var touchStartY = 0f
        root.setOnTouchListener { _, event ->
            val lp = layoutParams ?: return@setOnTouchListener false
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = lp.x
                    initialY = lp.y
                    touchStartX = event.rawX
                    touchStartY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    lp.x = initialX + (event.rawX - touchStartX).toInt()
                    lp.y = initialY + (event.rawY - touchStartY).toInt()
                    runCatching { windowManager?.updateViewLayout(root, lp) }
                    true
                }
                else -> false
            }
        }

        runCatching {
            windowManager?.addView(root, params)
            rootView = root
            statusView = status
            approvalContainer = aprContainer
            approvalTitleView = aprTitle
            approvalSummaryView = aprSummary
            layoutParams = params
        }
    }
}
