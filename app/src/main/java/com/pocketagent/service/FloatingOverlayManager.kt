package com.pocketagent.service

import android.Manifest
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.text.InputType
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.pocketagent.core.agent.ApprovalDecision
import com.pocketagent.core.agent.PendingApproval
import kotlin.math.abs

/**
 * Two-window floating companion overlay using `Gravity.TOP | Gravity.START` with identical
 * full-screen coordinates and disabled window animations.
 *
 * The fixed-size 56dp mascot avatar window NEVER resizes or moves when opening or closing the
 * speech bubble window, eliminating frame-desync flashes across OEM compositors.
 */
class FloatingOverlayManager(
    private val context: Context,
    private val onEmergencyStop: () -> Unit,
    private val onApprovalDecision: (String, ApprovalDecision) -> Unit,
    private val onSubmitPrompt: (String) -> Unit = {}
) {
    private data class ScreenMetrics(
        val screenW: Int,
        val screenH: Int,
        val safeLeft: Int,
        val safeTop: Int,
        val safeRight: Int,
        val safeBottom: Int
    )

    private val mainHandler = Handler(Looper.getMainLooper())
    private val windowManager: WindowManager? =
        context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
    private val positionPrefs =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private var mascotView: PixelMascotAvatarView? = null
    private var mascotParams: WindowManager.LayoutParams? = null
    private var isMascotAttached: Boolean = false

    private var bubbleContainer: LinearLayout? = null
    private var bubbleDrawable: SpeechBubbleDrawable? = null
    private var bubbleParams: WindowManager.LayoutParams? = null
    private var isBubbleAttached: Boolean = false

    private var headerDotView: View? = null
    private var headerLabelView: TextView? = null
    private var stopBtnView: TextView? = null
    private var statusView: TextView? = null
    private var outputScrollView: ScrollView? = null
    private var outputTextView: TextView? = null
    private var inputEditView: EditText? = null
    private var voiceBtnView: TextView? = null
    private var sendBtnView: TextView? = null
    private var approvalContainer: LinearLayout? = null
    private var approvalTitleView: TextView? = null
    private var approvalSummaryView: TextView? = null

    private var activeApprovalId: String? = null
    private var previewHideRunnable: Runnable? = null
    private var dockAnimator: ValueAnimator? = null
    private var speechRecognizer: SpeechRecognizer? = null

    private var persistentMode: Boolean = false
    private var isAgentRunning: Boolean = false
    private var isDocked: Boolean = false
    private var isListeningVoice: Boolean = false

    private var savedMascotX: Int = -1
    private var savedMascotY: Int = -1

    init {
        if (positionPrefs.contains(KEY_MASCOT_START_X)) {
            savedMascotX = positionPrefs.getInt(KEY_MASCOT_START_X, -1)
        }
        if (positionPrefs.contains(KEY_MASCOT_START_Y)) {
            savedMascotY = positionPrefs.getInt(KEY_MASCOT_START_Y, -1)
        }
    }

    fun canDrawOverlays(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(context)

    fun setPersistentMode(enabled: Boolean) {
        mainHandler.post {
            persistentMode = enabled
            if (enabled) {
                if (!canDrawOverlays() || windowManager == null) return@post
                ensureViewsCreated(
                    initialStatus = "点我展开对话…",
                    headerLabel = "PocketAgent"
                )
                ensureMascotAttached()
            } else if (!isAgentRunning) {
                hideInternal()
            }
        }
    }

    fun onAgentRunStarted(initialStatus: String = "思考中…") {
        mainHandler.post {
            cancelPreviewTimer()
            isAgentRunning = true
            if (!canDrawOverlays() || windowManager == null) return@post
            ensureViewsCreated(initialStatus, headerLabel = "正在执行")
            ensureMascotAttached()
            headerLabelView?.text = "正在执行"
            headerLabelView?.setTextColor(Color.parseColor("#B8B3A8"))
            (headerDotView?.background as? GradientDrawable)?.setColor(Color.parseColor("#D97757"))
            applyStatusText(initialStatus)
            stopBtnView?.visibility = View.VISIBLE
            outputTextView?.text = ""
            outputScrollView?.visibility = View.GONE
            mascotView?.setSpeaking(true)
            expandBubble(undock = true)
        }
    }

    fun updateOutput(text: String) {
        mainHandler.post {
            val scroll = outputScrollView ?: return@post
            val tv = outputTextView ?: return@post
            if (text.isBlank()) {
                tv.text = ""
                scroll.visibility = View.GONE
            } else {
                scroll.visibility = View.VISIBLE
                tv.text = text
                scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
            }
        }
    }

    fun onAgentRunFinished(summaryStatus: String = "已完成") {
        mainHandler.post {
            isAgentRunning = false
            mascotView?.setSpeaking(false)
            stopBtnView?.visibility = View.GONE
            if (persistentMode || isBubbleAttached) {
                headerLabelView?.text = "PocketAgent"
                if (activeApprovalId == null) {
                    headerLabelView?.setTextColor(Color.parseColor("#B8B3A8"))
                    (headerDotView?.background as? GradientDrawable)?.setColor(Color.parseColor("#D97757"))
                }
                applyStatusText(summaryStatus)
            } else {
                hideInternal()
            }
        }
    }

    fun show(status: String) {
        onAgentRunStarted(status)
    }

    fun updateStatus(status: String) {
        mainHandler.post {
            if (activeApprovalId == null && isAgentRunning) {
                headerLabelView?.text = "正在执行"
            }
            applyStatusText(status)
            if (isAgentRunning) {
                mascotView?.setSpeaking(true)
            }
        }
    }

    fun showApproval(approval: PendingApproval) {
        mainHandler.post {
            if (!canDrawOverlays() || windowManager == null) return@post
            ensureViewsCreated("等待你的确认…", headerLabel = "待你确认")
            ensureMascotAttached()
            activeApprovalId = approval.approvalId
            headerLabelView?.text = "待你确认"
            headerLabelView?.setTextColor(Color.parseColor("#FCD34D"))
            (headerDotView?.background as? GradientDrawable)?.setColor(Color.parseColor("#F59E0B"))
            bubbleDrawable?.setApprovalMode(true)
            mascotView?.setApprovalAlert(true)
            approvalTitleView?.text = "⚠ ${approval.title}"
            approvalSummaryView?.text = approval.summary
            approvalContainer?.visibility = View.VISIBLE
            expandBubble(undock = true)
        }
    }

    fun clearApproval() {
        mainHandler.post {
            activeApprovalId = null
            approvalContainer?.visibility = View.GONE
            headerLabelView?.text = if (isAgentRunning) "正在执行" else "PocketAgent"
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
            val previewMsg = "悬浮助手预览中"
            ensureViewsCreated(previewMsg, headerLabel = "PocketAgent")
            ensureMascotAttached()
            headerLabelView?.text = "PocketAgent"
            applyStatusText(previewMsg)
            stopBtnView?.visibility = if (isAgentRunning) View.VISIBLE else View.GONE
            outputTextView?.text = "侧拉图标贴边可露出半个头像，轻点恢复；支持直接打字或语音发送指令，并在此实时查看输出。"
            outputScrollView?.visibility = View.VISIBLE
            mascotView?.setSpeaking(true)
            expandBubble(undock = true)
            val runnable = Runnable {
                if (persistentMode || isAgentRunning) {
                    mascotView?.setSpeaking(isAgentRunning)
                    if (!isAgentRunning) {
                        outputTextView?.text = ""
                        outputScrollView?.visibility = View.GONE
                        collapseBubble()
                    }
                } else {
                    hideInternal()
                }
            }
            previewHideRunnable = runnable
            mainHandler.postDelayed(runnable, durationMs)
        }
    }

    fun hide() {
        mainHandler.post {
            cancelPreviewTimer()
            isAgentRunning = false
            hideInternal()
        }
    }

    private fun dp(v: Int): Int = (v * context.resources.displayMetrics.density).toInt()

    private fun readScreenMetrics(): ScreenMetrics {
        val edgePad = dp(8)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && windowManager != null) {
            val metrics = windowManager.currentWindowMetrics
            val bounds = metrics.bounds
            val insets = metrics.windowInsets.getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
            )
            return ScreenMetrics(
                screenW = bounds.width(),
                screenH = bounds.height(),
                safeLeft = insets.left + edgePad,
                safeTop = insets.top + edgePad,
                safeRight = insets.right + edgePad,
                safeBottom = insets.bottom + edgePad
            )
        }
        val dm = context.resources.displayMetrics
        val statusBarResId = context.resources.getIdentifier("status_bar_height", "dimen", "android")
        val statusBarHeight = if (statusBarResId > 0) {
            context.resources.getDimensionPixelSize(statusBarResId)
        } else {
            dp(28)
        }
        return ScreenMetrics(
            screenW = dm.widthPixels,
            screenH = dm.heightPixels,
            safeLeft = edgePad,
            safeTop = statusBarHeight + edgePad,
            safeRight = edgePad,
            safeBottom = dp(48)
        )
    }

    private fun saveMascotPosition(x: Int, y: Int) {
        savedMascotX = x
        savedMascotY = y
        positionPrefs.edit()
            .putInt(KEY_MASCOT_START_X, x)
            .putInt(KEY_MASCOT_START_Y, y)
            .apply()
    }

    private fun resolveInitialMascotPosition(m: ScreenMetrics, mascotSize: Int): Pair<Int, Int> {
        val rawX = if (savedMascotX >= 0) savedMascotX else m.screenW - m.safeRight - mascotSize
        val rawY = if (savedMascotY >= 0) savedMascotY else maxOf(m.safeTop, dp(160))
        return OverlayPositionCalculator.clampMascotPosition(
            x = rawX,
            y = rawY,
            mascotSize = mascotSize,
            screenW = m.screenW,
            screenH = m.screenH,
            safeLeft = m.safeLeft,
            safeTop = m.safeTop,
            safeRight = m.safeRight,
            safeBottom = m.safeBottom
        )
    }

    private fun overlayWindowType(): Int = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
    } else {
        @Suppress("DEPRECATION")
        WindowManager.LayoutParams.TYPE_PHONE
    }

    private fun applyCommonWindowAttrs(lp: WindowManager.LayoutParams) {
        lp.gravity = Gravity.TOP or Gravity.START
        lp.windowAnimations = 0
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            lp.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
    }

    private fun ensureMascotAttached() {
        val mascot = mascotView ?: return
        val lp = mascotParams ?: return
        if (isMascotAttached) return
        val m = readScreenMetrics()
        val (x, y) = resolveInitialMascotPosition(m, dp(MASCOT_SIZE_DP))
        lp.x = x
        lp.y = y
        savedMascotX = x
        savedMascotY = y
        isDocked = false
        mascot.alpha = 1f
        runCatching {
            windowManager?.addView(mascot, lp)
            isMascotAttached = true
        }
    }

    private fun computeBubblePlacementForCurrentState(keepCurrentTop: Boolean): BubblePlacement? {
        val bubble = bubbleContainer ?: return null
        val mLp = mascotParams ?: return null
        val bLp = bubbleParams ?: return null
        val m = readScreenMetrics()
        val mascotSize = dp(MASCOT_SIZE_DP)
        val bubbleW = dp(BUBBLE_WIDTH_DP)
        val gapW = dp(BUBBLE_GAP_DP)
        val maxBubbleH = (m.screenH - m.safeTop - m.safeBottom).coerceAtLeast(dp(120))

        // Total horizontal padding is identical for both tail sides (12dp + 20dp), so height measurement
        // stays accurate even if tail direction flips.
        bubble.measure(
            View.MeasureSpec.makeMeasureSpec(bubbleW, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(maxBubbleH, View.MeasureSpec.AT_MOST)
        )
        val bubbleH = bubble.measuredHeight.coerceIn(mascotSize, maxBubbleH)
        return OverlayPositionCalculator.computeBubblePlacement(
            mascotX = mLp.x,
            mascotY = mLp.y,
            mascotSize = mascotSize,
            bubbleW = bubbleW,
            bubbleH = bubbleH,
            gapW = gapW,
            screenW = m.screenW,
            screenH = m.screenH,
            safeLeft = m.safeLeft,
            safeTop = m.safeTop,
            safeRight = m.safeRight,
            safeBottom = m.safeBottom,
            preferredBubbleY = if (keepCurrentTop && isBubbleAttached) bLp.y else null
        )
    }

    private fun applyBubbleTailAppearance(placement: BubblePlacement) {
        val bubble = bubbleContainer ?: return
        val drawable = bubbleDrawable ?: return
        drawable.setTailSide(placement.tailOnRight)
        drawable.setTailCenterY(placement.tailCenterYInBubble)
        val leftPad = if (placement.tailOnRight) dp(12) else dp(20)
        val rightPad = if (placement.tailOnRight) dp(20) else dp(12)
        if (bubble.paddingLeft != leftPad || bubble.paddingRight != rightPad) {
            bubble.setPadding(leftPad, dp(9), rightPad, dp(9))
        }
    }

    private fun expandBubble(undock: Boolean = true) {
        val mascot = mascotView ?: return
        val mLp = mascotParams ?: return
        val bubble = bubbleContainer ?: return
        val bLp = bubbleParams ?: return
        ensureMascotAttached()

        if (isDocked && undock) {
            dockAnimator?.cancel()
            isDocked = false
            mascot.alpha = 1f
            val m = readScreenMetrics()
            val (ux, uy) = resolveInitialMascotPosition(m, dp(MASCOT_SIZE_DP))
            mLp.x = ux
            mLp.y = uy
            runCatching { windowManager?.updateViewLayout(mascot, mLp) }
        }

        if (!isBubbleAttached) {
            val placement = computeBubblePlacementForCurrentState(keepCurrentTop = false) ?: return
            applyBubbleTailAppearance(placement)
            bLp.x = placement.windowX
            bLp.y = placement.windowY
            bLp.flags = bLp.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
            runCatching {
                windowManager?.addView(bubble, bLp)
                isBubbleAttached = true
            }
        } else {
            repositionBubble(keepCurrentTop = true)
        }
    }

    private fun repositionBubble(keepCurrentTop: Boolean) {
        val bubble = bubbleContainer ?: return
        val bLp = bubbleParams ?: return
        if (!isBubbleAttached) return
        val placement = computeBubblePlacementForCurrentState(keepCurrentTop = keepCurrentTop) ?: return
        applyBubbleTailAppearance(placement)
        if (bLp.x != placement.windowX || bLp.y != placement.windowY) {
            bLp.x = placement.windowX
            bLp.y = placement.windowY
            runCatching { windowManager?.updateViewLayout(bubble, bLp) }
        }
    }

    private fun collapseBubble() {
        setWindowFocusable(false)
        stopVoiceRecognition(resetLabel = true)
        val bubble = bubbleContainer ?: return
        if (!isBubbleAttached) return
        isBubbleAttached = false
        runCatching { windowManager?.removeViewImmediate(bubble) }
            .onFailure { runCatching { windowManager?.removeView(bubble) } }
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

    private fun setWindowFocusable(focusable: Boolean) {
        val bubble = bubbleContainer ?: return
        val lp = bubbleParams ?: return
        val currentlyFocusable = (lp.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) == 0
        if (currentlyFocusable == focusable) {
            if (focusable && isBubbleAttached) {
                inputEditView?.requestFocus()
                showSoftKeyboard()
            }
            return
        }
        lp.flags = if (focusable) {
            lp.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
        } else {
            lp.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        }
        if (isBubbleAttached) {
            runCatching { windowManager?.updateViewLayout(bubble, lp) }
        }
        if (focusable && isBubbleAttached) {
            inputEditView?.requestFocus()
            inputEditView?.postDelayed({ showSoftKeyboard() }, 60L)
        } else {
            hideSoftKeyboard()
            inputEditView?.clearFocus()
        }
    }

    private fun showSoftKeyboard() {
        val edit = inputEditView ?: return
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager ?: return
        imm.showSoftInput(edit, InputMethodManager.SHOW_IMPLICIT)
    }

    private fun hideSoftKeyboard() {
        val edit = inputEditView ?: return
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager ?: return
        imm.hideSoftInputFromWindow(edit.windowToken, 0)
    }

    private fun animateMascotXTo(targetX: Int, onEnd: (() -> Unit)? = null) {
        val mascot = mascotView ?: return
        val lp = mascotParams ?: return
        if (!isMascotAttached) {
            lp.x = targetX
            onEnd?.invoke()
            return
        }
        dockAnimator?.cancel()
        val startX = lp.x
        if (startX == targetX) {
            onEnd?.invoke()
            return
        }
        dockAnimator = ValueAnimator.ofInt(startX, targetX).apply {
            duration = 180L
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                lp.x = anim.animatedValue as Int
                if (isMascotAttached) {
                    runCatching { windowManager?.updateViewLayout(mascot, lp) }
                }
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    onEnd?.invoke()
                }
            })
            start()
        }
    }

    private fun dockToEdge() {
        val mascot = mascotView ?: return
        val mLp = mascotParams ?: return
        collapseBubble()
        isDocked = true
        mascot.alpha = 0.78f
        val m = readScreenMetrics()
        val mascotSize = dp(MASCOT_SIZE_DP)
        val (safeX, safeY) = OverlayPositionCalculator.clampMascotPosition(
            x = mLp.x,
            y = mLp.y,
            mascotSize = mascotSize,
            screenW = m.screenW,
            screenH = m.screenH,
            safeLeft = m.safeLeft,
            safeTop = m.safeTop,
            safeRight = m.safeRight,
            safeBottom = m.safeBottom
        )
        saveMascotPosition(safeX, safeY)
        mLp.y = safeY
        if (isMascotAttached) {
            runCatching { windowManager?.updateViewLayout(mascot, mLp) }
        }
        animateMascotXTo(OverlayPositionCalculator.dockedMascotX(m.screenW, mascotSize))
    }

    private fun submitCurrentInput() {
        val edit = inputEditView ?: return
        val prompt = edit.text?.toString()?.trim().orEmpty()
        if (prompt.isEmpty()) return
        edit.setText("")
        stopVoiceRecognition(resetLabel = true)
        setWindowFocusable(false)
        onAgentRunStarted("思考中…")
        onSubmitPrompt(prompt)
    }

    private fun toggleVoiceInput() {
        if (isListeningVoice) {
            stopVoiceRecognition(resetLabel = true)
            return
        }
        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) {
            applyStatusText("请先在应用内授予麦克风权限")
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            applyStatusText("当前设备不支持应用内语音识别")
            return
        }
        val sr = speechRecognizer ?: runCatching {
            SpeechRecognizer.createSpeechRecognizer(context).also { instance ->
                instance.setRecognitionListener(voiceListener)
            }
        }.getOrElse {
            applyStatusText("无法启动语音识别")
            return
        }
        speechRecognizer = sr

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "zh-CN")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        }
        runCatching {
            isListeningVoice = true
            updateVoiceButtonStyle(listening = true)
            applyStatusText("正在聆听…")
            sr.startListening(intent)
        }.onFailure {
            isListeningVoice = false
            updateVoiceButtonStyle(listening = false)
            applyStatusText("语音识别启动失败")
        }
    }

    private fun stopVoiceRecognition(resetLabel: Boolean) {
        if (isListeningVoice) {
            isListeningVoice = false
            runCatching { speechRecognizer?.stopListening() }
        }
        if (resetLabel) {
            updateVoiceButtonStyle(listening = false)
        }
    }

    private fun updateVoiceButtonStyle(listening: Boolean) {
        val btn = voiceBtnView ?: return
        btn.text = if (listening) "停止" else "语音"
        btn.setTextColor(if (listening) Color.parseColor("#FCA5A5") else Color.parseColor("#E5E0D6"))
        btn.background = GradientDrawable().apply {
            setColor(if (listening) Color.parseColor("#FF4A2525") else Color.parseColor("#FF32312C"))
            cornerRadius = dp(10).toFloat()
            setStroke(
                dp(1),
                if (listening) Color.parseColor("#CCEF4444") else Color.parseColor("#33FFFFFF")
            )
        }
    }

    private val voiceListener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {
            isListeningVoice = true
            updateVoiceButtonStyle(listening = true)
        }

        override fun onBeginningOfSpeech() = Unit
        override fun onRmsChanged(rmsdB: Float) = Unit
        override fun onBufferReceived(buffer: ByteArray?) = Unit

        override fun onEndOfSpeech() {
            isListeningVoice = false
            updateVoiceButtonStyle(listening = false)
        }

        override fun onError(error: Int) {
            isListeningVoice = false
            updateVoiceButtonStyle(listening = false)
            val msg = when (error) {
                SpeechRecognizer.ERROR_NO_MATCH -> "未识别到语音内容"
                SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "未检测到说话"
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "请先在应用内授予麦克风权限"
                SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "语音识别网络异常"
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "语音服务繁忙，请稍后再试"
                else -> "语音识别失败（$error）"
            }
            applyStatusText(msg)
        }

        override fun onResults(results: Bundle?) {
            isListeningVoice = false
            updateVoiceButtonStyle(listening = false)
            val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull()
                ?.trim()
                .orEmpty()
            if (text.isNotEmpty()) {
                inputEditView?.setText(text)
                inputEditView?.setSelection(text.length)
                submitCurrentInput()
            } else {
                applyStatusText("未识别到语音内容")
            }
        }

        override fun onPartialResults(partialResults: Bundle?) {
            val partial = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull()
                ?.trim()
                .orEmpty()
            if (partial.isNotEmpty()) {
                inputEditView?.setText(partial)
                inputEditView?.setSelection(partial.length)
            }
        }

        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }

    private fun hideInternal() {
        dockAnimator?.cancel()
        dockAnimator = null
        stopVoiceRecognition(resetLabel = false)
        runCatching { speechRecognizer?.cancel() }
        runCatching { speechRecognizer?.destroy() }
        speechRecognizer = null
        mascotView?.stopAnimation()

        bubbleContainer?.let { bubble ->
            if (isBubbleAttached) {
                isBubbleAttached = false
                runCatching { windowManager?.removeViewImmediate(bubble) }
                    .onFailure { runCatching { windowManager?.removeView(bubble) } }
            }
        }
        mascotView?.let { mascot ->
            if (isMascotAttached) {
                isMascotAttached = false
                runCatching { windowManager?.removeViewImmediate(mascot) }
                    .onFailure { runCatching { windowManager?.removeView(mascot) } }
            }
        }

        mascotView = null
        mascotParams = null
        bubbleContainer = null
        bubbleDrawable = null
        bubbleParams = null
        headerDotView = null
        headerLabelView = null
        stopBtnView = null
        statusView = null
        outputScrollView = null
        outputTextView = null
        inputEditView = null
        voiceBtnView = null
        sendBtnView = null
        approvalContainer = null
        approvalTitleView = null
        approvalSummaryView = null
        activeApprovalId = null
        isDocked = false
    }

    private class MaxHeightScrollView(
        context: Context,
        private val maxHeightPx: Int
    ) : ScrollView(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val constrained = MeasureSpec.makeMeasureSpec(maxHeightPx, MeasureSpec.AT_MOST)
            super.onMeasure(widthMeasureSpec, constrained)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun ensureViewsCreated(initialStatus: String, headerLabel: String) {
        if (mascotView != null && bubbleContainer != null) return
        val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
        val density = context.resources.displayMetrics.density
        val mascotSize = dp(MASCOT_SIZE_DP)
        val bubbleW = dp(BUBBLE_WIDTH_DP)

        val bubbleBg = SpeechBubbleDrawable(density)
        val bubble = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = bubbleBg
            elevation = dp(6).toFloat()
            setPadding(dp(12), dp(9), dp(20), dp(9))
        }

        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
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
            visibility = if (isAgentRunning) View.VISIBLE else View.GONE
            setPadding(dp(8), dp(2), dp(8), dp(2))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#FF462323"))
                cornerRadius = dp(10).toFloat()
                setStroke(dp(1), Color.parseColor("#CCEF4444"))
            }
            setOnClickListener {
                onEmergencyStop()
                isAgentRunning = false
                visibility = View.GONE
                applyStatusText("已停止")
            }
        }

        headerRow.addView(dot)
        headerRow.addView(headerTv)
        headerRow.addView(stopBtn)
        bubble.addView(headerRow)

        val status = TextView(context).apply {
            text = initialStatus
            setTextColor(Color.parseColor("#D6D3CD"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setLineSpacing(dp(1).toFloat(), 1f)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(4)
            }
        }
        bubble.addView(status)

        val outputScroll = MaxHeightScrollView(context, dp(168)).apply {
            visibility = View.GONE
            isVerticalScrollBarEnabled = true
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(6)
            }
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#FF191816"))
                cornerRadius = dp(10).toFloat()
                setStroke(dp(1), Color.parseColor("#24FFFFFF"))
            }
            setPadding(dp(8), dp(6), dp(8), dp(6))
        }
        val outputTv = TextView(context).apply {
            setTextColor(Color.parseColor("#F7F5F0"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setLineSpacing(dp(2).toFloat(), 1f)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        outputScroll.addView(outputTv)
        bubble.addView(outputScroll)

        val aprContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(0, dp(7), 0, 0)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        val divider = View(context).apply {
            setBackgroundColor(Color.parseColor("#2AFFFFFF"))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1)).apply {
                this.bottomMargin = dp(6)
            }
        }
        val aprTitle = TextView(context).apply {
            setTextColor(Color.parseColor("#FDE68A"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        val aprSummary = TextView(context).apply {
            setTextColor(Color.parseColor("#D6D3CD"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setPadding(0, dp(2), 0, dp(6))
            maxLines = 3
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        val btnRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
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

        val inputRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(8)
            }
        }
        val inputEdit = EditText(context).apply {
            hint = "发消息…"
            setHintTextColor(Color.parseColor("#8C877D"))
            setTextColor(Color.parseColor("#F7F5F0"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            maxLines = 3
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            imeOptions = EditorInfo.IME_ACTION_SEND
            setPadding(dp(10), dp(6), dp(10), dp(6))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#FF2B2A26"))
                cornerRadius = dp(12).toFloat()
                setStroke(dp(1), Color.parseColor("#38FFFFFF"))
            }
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(5)
            }
            setOnTouchListener { _, event ->
                if (event.action == MotionEvent.ACTION_DOWN || event.action == MotionEvent.ACTION_UP) {
                    setWindowFocusable(true)
                }
                false
            }
            setOnClickListener {
                setWindowFocusable(true)
            }
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEND) {
                    submitCurrentInput()
                    true
                } else {
                    false
                }
            }
        }
        val voiceBtn = TextView(context).apply {
            text = "语音"
            setTextColor(Color.parseColor("#E5E0D6"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(8), dp(6), dp(8), dp(6))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#FF32312C"))
                cornerRadius = dp(10).toFloat()
                setStroke(dp(1), Color.parseColor("#33FFFFFF"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = dp(5)
            }
            setOnClickListener { toggleVoiceInput() }
        }
        val sendBtn = TextView(context).apply {
            text = "发送"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(9), dp(6), dp(9), dp(6))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#D97757"))
                cornerRadius = dp(10).toFloat()
            }
            setOnClickListener { submitCurrentInput() }
        }
        inputRow.addView(inputEdit)
        inputRow.addView(voiceBtn)
        inputRow.addView(sendBtn)
        bubble.addView(inputRow)

        val mascot = PixelMascotAvatarView(context)

        val winType = overlayWindowType()
        val mLp = WindowManager.LayoutParams(
            mascotSize,
            mascotSize,
            winType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).also { applyCommonWindowAttrs(it) }

        val bLp = WindowManager.LayoutParams(
            bubbleW,
            WindowManager.LayoutParams.WRAP_CONTENT,
            winType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
            PixelFormat.TRANSLUCENT
        ).also { applyCommonWindowAttrs(it) }

        mascot.setOnTouchListener(object : View.OnTouchListener {
            var initialX = 0
            var initialY = 0
            var touchStartX = 0f
            var touchStartY = 0f
            var moved = false

            override fun onTouch(v: View?, event: MotionEvent): Boolean {
                val lp = mascotParams ?: return false
                val m = readScreenMetrics()
                val dockedX = OverlayPositionCalculator.dockedMascotX(m.screenW, mascotSize)
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        dockAnimator?.cancel()
                        initialX = lp.x
                        initialY = lp.y
                        touchStartX = event.rawX
                        touchStartY = event.rawY
                        moved = false
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = (event.rawX - touchStartX).toInt()
                        val dy = (event.rawY - touchStartY).toInt()
                        if (abs(dx) > touchSlop || abs(dy) > touchSlop) {
                            moved = true
                        }
                        val (_, clampedY) = OverlayPositionCalculator.clampMascotPosition(
                            x = initialX + dx,
                            y = initialY + dy,
                            mascotSize = mascotSize,
                            screenW = m.screenW,
                            screenH = m.screenH,
                            safeLeft = m.safeLeft,
                            safeTop = m.safeTop,
                            safeRight = m.safeRight,
                            safeBottom = m.safeBottom
                        )
                        lp.x = (initialX + dx).coerceIn(m.safeLeft, dockedX)
                        lp.y = clampedY
                        if (isMascotAttached) {
                            runCatching { windowManager?.updateViewLayout(mascot, lp) }
                        }
                        if (isBubbleAttached) {
                            repositionBubble(keepCurrentTop = false)
                        }
                        return true
                    }
                    MotionEvent.ACTION_UP -> {
                        if (!moved) {
                            if (isDocked) {
                                expandBubble(undock = true)
                            } else if (isBubbleAttached) {
                                collapseBubble()
                            } else {
                                expandBubble(undock = false)
                            }
                        } else {
                            val totalDx = (event.rawX - touchStartX).toInt()
                            val dockThreshold = m.screenW - (mascotSize * 0.72f).toInt()
                            val nearRightEdge = lp.x >= m.screenW - m.safeRight - mascotSize - dp(8)
                            if (lp.x > dockThreshold || (nearRightEdge && totalDx > dp(16))) {
                                dockToEdge()
                            } else {
                                isDocked = false
                                mascot.alpha = 1f
                                val (clampedX, clampedY) = OverlayPositionCalculator.clampMascotPosition(
                                    x = lp.x,
                                    y = lp.y,
                                    mascotSize = mascotSize,
                                    screenW = m.screenW,
                                    screenH = m.screenH,
                                    safeLeft = m.safeLeft,
                                    safeTop = m.safeTop,
                                    safeRight = m.safeRight,
                                    safeBottom = m.safeBottom
                                )
                                lp.y = clampedY
                                saveMascotPosition(clampedX, clampedY)
                                if (lp.x != clampedX) {
                                    animateMascotXTo(clampedX) {
                                        if (isBubbleAttached) repositionBubble(keepCurrentTop = false)
                                    }
                                } else if (isMascotAttached) {
                                    runCatching { windowManager?.updateViewLayout(mascot, lp) }
                                    if (isBubbleAttached) repositionBubble(keepCurrentTop = false)
                                }
                            }
                        }
                        return true
                    }
                    else -> return false
                }
            }
        })

        bubble.setOnTouchListener(object : View.OnTouchListener {
            var startMascotX = 0
            var startMascotY = 0
            var touchStartX = 0f
            var touchStartY = 0f
            var moved = false

            override fun onTouch(v: View?, event: MotionEvent): Boolean {
                if (event.action == MotionEvent.ACTION_OUTSIDE) {
                    setWindowFocusable(false)
                    return false
                }
                val mLpRef = mascotParams ?: return false
                val m = readScreenMetrics()
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        dockAnimator?.cancel()
                        startMascotX = mLpRef.x
                        startMascotY = mLpRef.y
                        touchStartX = event.rawX
                        touchStartY = event.rawY
                        moved = false
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = (event.rawX - touchStartX).toInt()
                        val dy = (event.rawY - touchStartY).toInt()
                        if (abs(dx) > touchSlop || abs(dy) > touchSlop) {
                            moved = true
                        }
                        val (nx, ny) = OverlayPositionCalculator.clampMascotPosition(
                            x = startMascotX + dx,
                            y = startMascotY + dy,
                            mascotSize = mascotSize,
                            screenW = m.screenW,
                            screenH = m.screenH,
                            safeLeft = m.safeLeft,
                            safeTop = m.safeTop,
                            safeRight = m.safeRight,
                            safeBottom = m.safeBottom
                        )
                        if (mLpRef.x != nx || mLpRef.y != ny) {
                            mLpRef.x = nx
                            mLpRef.y = ny
                            if (isMascotAttached) {
                                runCatching { windowManager?.updateViewLayout(mascot, mLpRef) }
                            }
                            repositionBubble(keepCurrentTop = false)
                        }
                        return true
                    }
                    MotionEvent.ACTION_UP -> {
                        if (moved) {
                            saveMascotPosition(mLpRef.x, mLpRef.y)
                        }
                        return true
                    }
                    else -> return false
                }
            }
        })

        bubble.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
            if (isBubbleAttached && (bottom - top) != (oldBottom - oldTop)) {
                bubble.post {
                    if (isBubbleAttached) {
                        repositionBubble(keepCurrentTop = true)
                    }
                }
            }
        }

        mascotView = mascot
        mascotParams = mLp
        bubbleContainer = bubble
        bubbleDrawable = bubbleBg
        bubbleParams = bLp
        headerDotView = dot
        headerLabelView = headerTv
        stopBtnView = stopBtn
        statusView = status
        outputScrollView = outputScroll
        outputTextView = outputTv
        inputEditView = inputEdit
        voiceBtnView = voiceBtn
        sendBtnView = sendBtn
        approvalContainer = aprContainer
        approvalTitleView = aprTitle
        approvalSummaryView = aprSummary
        isDocked = false
    }

    companion object {
        private const val PREFS_NAME = "pocket_agent_overlay_pos"
        private const val KEY_MASCOT_START_X = "mascot_start_x"
        private const val KEY_MASCOT_START_Y = "mascot_start_y"
        private const val MASCOT_SIZE_DP = 56
        private const val BUBBLE_WIDTH_DP = 256
        private const val BUBBLE_GAP_DP = 4
    }
}
