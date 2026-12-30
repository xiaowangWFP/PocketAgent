package com.pocketagent.service

import android.Manifest
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.ComponentCallbacks
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Outline
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.util.TypedValue
import android.view.ActionMode
import android.view.ContextThemeWrapper
import android.view.Display
import android.view.Gravity
import android.view.KeyEvent
import android.view.Menu
import android.view.MenuInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewOutlineProvider
import android.view.WindowInsets
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.pocketagent.R
import com.pocketagent.core.agent.ApprovalDecision
import com.pocketagent.core.agent.PendingApproval
import com.pocketagent.ui.chat.VoiceInputPolicy
import java.io.File
import java.util.Locale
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
    private val onSubmitPrompt: (String) -> Unit = {},
    private val onSelectSession: (String) -> Unit = {},
    private val onCreateNewSession: () -> Unit = {}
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
    private val displayManager: DisplayManager? =
        context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
    private val positionPrefs =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private var isDisplayObserversRegistered: Boolean = false
    private var lastScreenMetrics: ScreenMetrics? = null
    private var isDraggingMascot: Boolean = false
    private var pendingReconcileRunnable: Runnable? = null

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) {
            if (displayId == Display.DEFAULT_DISPLAY) {
                scheduleOverlayBoundsReconcile()
            }
        }
    }

    private val componentCallbacks = object : ComponentCallbacks {
        override fun onConfigurationChanged(newConfig: Configuration) {
            scheduleOverlayBoundsReconcile()
        }

        @Deprecated("Deprecated in Java")
        override fun onLowMemory() = Unit
    }

    private var mascotView: PixelMascotAvatarView? = null
    private var mascotParams: WindowManager.LayoutParams? = null
    private var isMascotAttached: Boolean = false

    private var bubbleContainer: FrameLayout? = null
    private var bubbleContentView: LinearLayout? = null
    private var resizeHandleView: ResizeHandleView? = null
    private var bubbleDrawable: SpeechBubbleDrawable? = null
    private var bubbleParams: WindowManager.LayoutParams? = null
    private var isBubbleWindowAdded: Boolean = false
    private var isBubbleAttached: Boolean = false

    private var headerDotView: View? = null
    private var headerLabelView: TextView? = null
    private var headerChevronView: OverlayChevronIconView? = null
    private var sessionDropdownView: LinearLayout? = null
    private var sessionDropdownListContainer: LinearLayout? = null
    private var isSessionDropdownOpen: Boolean = false
    private var stopBtnView: TextView? = null
    private var statusView: TextView? = null
    private var outputScrollView: MaxHeightScrollView? = null
    private var flexSpacerView: View? = null
    private var messagesContainer: LinearLayout? = null
    private var renderedMessages: List<OverlayDisplayMessage> = emptyList()
    private val renderedMessageTextViews: MutableList<TextView?> = mutableListOf()
    private var activeSelectedTextView: TextView? = null
    private var cachedAppAvatarDrawable: Drawable? = null
    private var activeActionMode: ActionMode? = null
    private var selectionPopupWindow: PopupWindow? = null
    private var selectionPopupReshowRunnable: Runnable? = null
    private var inputEditView: EditText? = null
    private var voiceBtnView: OverlayMicButtonView? = null
    private var sendBtnView: OverlaySendButtonView? = null
    private var approvalContainer: LinearLayout? = null
    private var approvalTitleView: TextView? = null
    private var approvalSummaryView: TextView? = null

    private var syncedCurrentSessionId: String? = null
    private var syncedSessions: List<OverlaySessionSummary> = emptyList()

    private var activeApprovalId: String? = null
    private var previewHideRunnable: Runnable? = null
    private val previewPhaseRunnables = mutableListOf<Runnable>()
    private var dockAnimator: ValueAnimator? = null
    private var speechRecognizer: SpeechRecognizer? = null
    private var voiceReadyOrActive: Boolean = false
    private var voiceStopRequested: Boolean = false
    private var lastPartialVoiceText: String = ""

    private val voiceStartupWatchdog = Runnable {
        if (!isListeningVoice || voiceStopRequested || voiceReadyOrActive || lastPartialVoiceText.isNotBlank()) {
            return@Runnable
        }
        isListeningVoice = false
        voiceReadyOrActive = false
        lastPartialVoiceText = ""
        destroySpeechRecognizer()
        updateVoiceButtonStyle(listening = false)
        applyStatusText("系统语音服务无响应，请打开主界面使用语音输入")
    }

    private val voiceStopFinalizeRunnable = Runnable {
        if (!isListeningVoice && lastPartialVoiceText.isBlank()) return@Runnable
        val committed = lastPartialVoiceText
        cancelVoiceWatchdogs()
        isListeningVoice = false
        voiceReadyOrActive = false
        voiceStopRequested = false
        lastPartialVoiceText = ""
        destroySpeechRecognizer()
        updateVoiceButtonStyle(listening = false)
        if (committed.isNotBlank()) {
            inputEditView?.setText(committed)
            inputEditView?.setSelection(committed.length)
            submitCurrentInput()
        } else {
            applyStatusText("未识别到语音内容")
        }
    }

    private var persistentMode: Boolean = false
    private var isAgentRunning: Boolean = false
    private var isAppInForeground: Boolean = false
    private var isDocked: Boolean = false
    private var isListeningVoice: Boolean = false
    private var pendingStatusText: String = "思考中…"
    private var pendingOutputText: String = ""
    private var lastOutputAppliedAtMs: Long = 0L
    private var pendingOutputFlushRunnable: Runnable? = null
    private var pendingApproval: PendingApproval? = null
    private var syncedConversationTitle: String? = null
    private var syncedConversationEntries: List<OverlayChatEntry> = emptyList()
    private var syncedConversationText: String = ""

    private var savedMascotX: Int = -1
    private var savedMascotY: Int = -1
    private var savedBubbleWidthDp: Int = 0
    private var savedBubbleHeightDp: Int = 0
    private var isResizingBubble: Boolean = false

    init {
        if (positionPrefs.contains(KEY_MASCOT_START_X)) {
            savedMascotX = positionPrefs.getInt(KEY_MASCOT_START_X, -1)
        }
        if (positionPrefs.contains(KEY_MASCOT_START_Y)) {
            savedMascotY = positionPrefs.getInt(KEY_MASCOT_START_Y, -1)
        }
        if (positionPrefs.contains(KEY_BUBBLE_WIDTH_DP)) {
            savedBubbleWidthDp = positionPrefs.getInt(KEY_BUBBLE_WIDTH_DP, 0)
        }
        if (positionPrefs.contains(KEY_BUBBLE_HEIGHT_DP)) {
            savedBubbleHeightDp = positionPrefs.getInt(KEY_BUBBLE_HEIGHT_DP, 0)
        }
    }

    fun canDrawOverlays(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(context)

    fun syncSessions(currentSessionId: String?, sessions: List<OverlaySessionSummary>) {
        mainHandler.post {
            syncedCurrentSessionId = currentSessionId
            syncedSessions = sessions
            refreshHeaderTitle()
            if (isSessionDropdownOpen) {
                populateSessionDropdownItems()
            }
        }
    }

    fun syncConversationSnapshot(sessionTitle: String?, entries: List<OverlayChatEntry>) {
        mainHandler.post {
            syncedConversationTitle = sessionTitle?.trim()?.takeIf { it.isNotEmpty() }
            syncedConversationEntries = entries.toList()
            syncedConversationText = OverlayConversationFormatter.formatTranscript(entries)
            refreshHeaderTitle()
            if (previewHideRunnable != null) return@post
            if (!isAgentRunning) {
                val idleStatus = OverlayConversationFormatter.formatIdleStatus(
                    syncedConversationTitle,
                    syncedConversationText.isNotEmpty()
                )
                pendingStatusText = idleStatus
                pendingOutputText = ""
                if (statusView != null) {
                    applyStatusText(if (syncedConversationEntries.isEmpty()) "新对话 · 直接发消息开始" else "")
                }
                if (outputScrollView != null && messagesContainer != null) {
                    applyConversationMessages("", scrollToBottom = true)
                }
            } else {
                if (outputScrollView != null && messagesContainer != null) {
                    applyConversationMessages(pendingOutputText, scrollToBottom = true)
                }
            }
        }
    }

    private fun resolveHeaderTitle(): String = when {
        activeApprovalId != null -> "待你确认"
        !syncedConversationTitle.isNullOrBlank() -> syncedConversationTitle!!
        syncedCurrentSessionId != null -> syncedSessions.firstOrNull { it.id == syncedCurrentSessionId }?.title
            ?.takeIf { it.isNotBlank() } ?: "新对话"
        else -> "PocketAgent"
    }

    private fun refreshHeaderTitle() {
        val tv = headerLabelView ?: return
        tv.text = resolveHeaderTitle()
        if (activeApprovalId != null) {
            tv.setTextColor(Color.parseColor("#FCD34D"))
        } else {
            tv.setTextColor(Color.parseColor("#F5F3EC"))
        }
    }

    fun setAppInForeground(inForeground: Boolean) {
        mainHandler.post {
            if (isAppInForeground == inForeground) return@post
            isAppInForeground = inForeground
            if (inForeground) {
                if (isAgentRunning) {
                    mascotView?.setMascotState(MascotState.WORKING)
                } else if (mascotView?.getMascotState() != MascotState.COMPLETED) {
                    mascotView?.setMascotState(MascotState.IDLE)
                }
                if (previewHideRunnable == null) {
                    collapseBubble()
                }
                if (!persistentMode && previewHideRunnable == null) {
                    hideInternal()
                }
            } else if (isAgentRunning && canDrawOverlays() && windowManager != null) {
                val approval = pendingApproval
                ensureViewsCreated(
                    initialStatus = pendingStatusText,
                    headerLabel = if (approval != null) "待你确认" else "正在执行"
                )
                ensureMascotAttached()
                stopBtnView?.visibility = View.VISIBLE
                applyStatusText(pendingStatusText)
                applyConversationMessages(pendingOutputText, scrollToBottom = true)
                if (approval != null) {
                    applyApprovalUi(approval)
                } else {
                    clearApprovalUi()
                }
                mascotView?.setMascotState(MascotState.WORKING)
                expandBubble(undock = true)
            } else if (persistentMode && canDrawOverlays() && windowManager != null) {
                val idleStatus = OverlayConversationFormatter.formatIdleStatus(
                    syncedConversationTitle,
                    syncedConversationText.isNotEmpty()
                )
                ensureViewsCreated(
                    initialStatus = idleStatus,
                    headerLabel = "PocketAgent"
                )
                ensureMascotAttached()
                stopBtnView?.visibility = View.GONE
                applyStatusText(idleStatus)
                applyConversationMessages("", scrollToBottom = true)
                if (mascotView?.getMascotState() != MascotState.COMPLETED) {
                    mascotView?.setMascotState(MascotState.IDLE)
                }
            }
        }
    }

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
                mascotView?.setMascotState(if (isAgentRunning) MascotState.WORKING else MascotState.IDLE)
            } else if (!isAgentRunning) {
                hideInternal()
            }
        }
    }

    fun onAgentRunStarted(initialStatus: String = "思考中…") {
        mainHandler.post {
            cancelPreviewTimer()
            cancelPendingOutputFlush()
            isAgentRunning = true
            pendingStatusText = initialStatus
            pendingOutputText = ""
            lastOutputAppliedAtMs = 0L
            pendingApproval = null
            activeApprovalId = null
            if (isAppInForeground) {
                refreshHeaderTitle()
                (headerDotView?.background as? GradientDrawable)?.setColor(Color.parseColor("#D97757"))
                approvalContainer?.visibility = View.GONE
                bubbleDrawable?.setApprovalMode(false)
                mascotView?.setApprovalAlert(false)
                applyStatusText(initialStatus)
                stopBtnView?.visibility = View.VISIBLE
                applyConversationMessages("", scrollToBottom = true)
                mascotView?.setMascotState(MascotState.WORKING)
                return@post
            }
            if (!canDrawOverlays() || windowManager == null) return@post
            ensureViewsCreated(initialStatus, headerLabel = "正在执行")
            ensureMascotAttached()
            clearApprovalUi()
            applyStatusText(initialStatus)
            stopBtnView?.visibility = View.VISIBLE
            applyConversationMessages("", scrollToBottom = true)
            mascotView?.setMascotState(MascotState.WORKING)
            expandBubble(undock = true)
        }
    }

    private fun cancelPendingOutputFlush() {
        pendingOutputFlushRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingOutputFlushRunnable = null
    }

    fun updateOutput(text: String, immediate: Boolean = false) {
        mainHandler.post {
            pendingOutputText = text
            val now = SystemClock.uptimeMillis()
            val elapsed = now - lastOutputAppliedAtMs
            val isFirstChunk = renderedMessages.lastOrNull()?.isLive != true
            if (immediate || isFirstChunk || elapsed >= OUTPUT_THROTTLE_MS) {
                cancelPendingOutputFlush()
                lastOutputAppliedAtMs = now
                applyConversationMessages(text, scrollToBottom = true)
            } else if (pendingOutputFlushRunnable == null) {
                val delayMs = (OUTPUT_THROTTLE_MS - elapsed).coerceAtLeast(16L)
                val flushRunnable = Runnable {
                    pendingOutputFlushRunnable = null
                    lastOutputAppliedAtMs = SystemClock.uptimeMillis()
                    applyConversationMessages(pendingOutputText, scrollToBottom = true)
                }
                pendingOutputFlushRunnable = flushRunnable
                mainHandler.postDelayed(flushRunnable, delayMs)
            }
        }
    }

    private fun newAppAvatarDrawable(): Drawable? {
        val base = cachedAppAvatarDrawable ?: run {
            val loaded = ContextCompat.getDrawable(context, R.mipmap.ic_launcher_round)
                ?: ContextCompat.getDrawable(context, R.mipmap.ic_launcher)
                ?: runCatching { context.packageManager.getApplicationIcon(context.packageName) }.getOrNull()
            cachedAppAvatarDrawable = loaded
            loaded
        } ?: return null
        return base.constantState?.newDrawable(context.resources)?.mutate() ?: base
    }

    private fun buildRichSpannable(runs: List<OverlayInlineRun>): CharSequence {
        val sb = SpannableStringBuilder()
        for (run in runs) {
            val start = sb.length
            when (run) {
                is OverlayInlineRun.Plain -> sb.append(run.text)
                is OverlayInlineRun.Bold -> {
                    sb.append(run.text)
                    sb.setSpan(StyleSpan(Typeface.BOLD), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    sb.setSpan(ForegroundColorSpan(Color.WHITE), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                is OverlayInlineRun.Code -> {
                    sb.append(" ")
                    sb.append(run.text)
                    sb.append(" ")
                    sb.setSpan(ForegroundColorSpan(Color.parseColor("#F0A384")), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    sb.setSpan(BackgroundColorSpan(Color.parseColor("#FF2D2A26")), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    sb.setSpan(TypefaceSpan("monospace"), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            }
        }
        return sb
    }

    private fun openMediaRef(ref: OverlayMediaRef) {
        val target = ref.target?.trim().orEmpty()
        if (target.startsWith("http://", ignoreCase = true) || target.startsWith("https://", ignoreCase = true)) {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(target)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            runCatching { context.startActivity(intent) }
                .onFailure { openMainApp() }
            return
        }
        val candidateFile = when {
            target.isNotEmpty() && File(target).exists() -> File(target)
            else -> findMediaFileByTitle(ref.title)
        }
        if (candidateFile != null && candidateFile.exists()) {
            val opened = runCatching {
                val uri = FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.fileprovider",
                    candidateFile
                )
                val mime = when (candidateFile.extension.lowercase(Locale.ROOT)) {
                    "mp4", "mkv", "mov", "webm", "avi" -> "video/*"
                    "mp3", "m4a", "wav", "ogg", "flac", "aac" -> "audio/*"
                    "jpg", "jpeg", "png", "webp", "gif" -> "image/*"
                    "pdf" -> "application/pdf"
                    else -> "*/*"
                }
                val intent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, mime)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
            }.isSuccess
            if (opened) {
                collapseBubble()
                return
            }
        }
        openMainApp()
    }

    private fun findMediaFileByTitle(title: String): File? {
        val clean = title.trim()
        if (clean.isEmpty()) return null
        val dirs = listOfNotNull(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES),
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES),
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS)
        )
        for (dir in dirs) {
            val files = runCatching { dir.listFiles() }.getOrNull() ?: continue
            val match = files.firstOrNull { f ->
                f.isFile && (f.name.equals(clean, ignoreCase = true) || f.nameWithoutExtension.equals(clean, ignoreCase = true))
            }
            if (match != null) return match
        }
        return null
    }

    private fun openMainApp() {
        collapseBubble()
        val intent = Intent().apply {
            setClassName(context.packageName, "com.pocketagent.MainActivity")
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
            )
        }
        runCatching { context.startActivity(intent) }
    }

    private fun createSelectableProseTextView(text: CharSequence, isUser: Boolean): TextView {
        return TextView(ContextThemeWrapper(context, android.R.style.Theme_Material)).apply {
            this.text = text
            setTextColor(if (isUser) Color.parseColor("#FFFAF8F2") else Color.parseColor("#FFF2EFE9"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (isUser) 12.5f else 13f)
            setLineSpacing(dp(2).toFloat(), 1.08f)
            setTextIsSelectable(true)
            highlightColor = Color.parseColor("#66D97757")
            if (isUser) {
                setPadding(dp(12), dp(7), dp(12), dp(7))
                val rLarge = dp(15).toFloat()
                val rSmall = dp(4).toFloat()
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#FF362C27"))
                    cornerRadii = floatArrayOf(rLarge, rLarge, rLarge, rLarge, rSmall, rSmall, rLarge, rLarge)
                    setStroke(1, Color.parseColor("#4AD97757"))
                }
            } else {
                setPadding(0, dp(1), 0, dp(1))
                background = null
            }
            layoutParams = LinearLayout.LayoutParams(
                if (isUser) LinearLayout.LayoutParams.WRAP_CONTENT else LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            setOnLongClickListener {
                activeSelectedTextView = this
                setWindowFocusable(focusable = true, focusInput = false)
                false
            }
        }
    }

    private fun createMediaCardView(ref: OverlayMediaRef): View {
        val glyph = when (ref.kind) {
            "视频", "视频链接" -> "▶"
            "音频" -> "♪"
            "图片" -> "▣"
            else -> "↗"
        }
        val subtitle = when (ref.kind) {
            "视频" -> "视频文件 · 点击打开"
            "视频链接" -> "视频链接 · 点击跳转"
            "音频" -> "音频文件 · 点击播放"
            "图片" -> "图片文件 · 点击查看"
            else -> "链接 · 点击打开"
        }
        return LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(9), dp(7), dp(9), dp(7))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#FF262421"))
                cornerRadius = dp(11).toFloat()
                setStroke(1, Color.parseColor("#1EFFFFFF"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(5)
                bottomMargin = dp(5)
            }
            setOnClickListener { openMediaRef(ref) }

            val iconBox = TextView(context).apply {
                text = glyph
                gravity = Gravity.CENTER
                setTextColor(Color.parseColor("#EB8B6B"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#2CD97757"))
                    cornerRadius = dp(8).toFloat()
                }
                layoutParams = LinearLayout.LayoutParams(dp(28), dp(28)).apply {
                    marginEnd = dp(9)
                }
            }
            val metaCol = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(8)
                }
            }
            val titleTv = TextView(context).apply {
                text = ref.title
                setTextColor(Color.parseColor("#F5F3EC"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                typeface = Typeface.DEFAULT_BOLD
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            val subTv = TextView(context).apply {
                text = subtitle
                setTextColor(Color.parseColor("#9A958B"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            metaCol.addView(titleTv)
            metaCol.addView(subTv)

            val openBtn = TextView(context).apply {
                text = "打开"
                setTextColor(Color.parseColor("#F2EFE9"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                typeface = Typeface.DEFAULT_BOLD
                setPadding(dp(9), dp(4), dp(9), dp(4))
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#18FFFFFF"))
                    cornerRadius = dp(8).toFloat()
                    setStroke(1, Color.parseColor("#1EFFFFFF"))
                }
            }
            addView(iconBox)
            addView(metaCol)
            addView(openBtn)
        }
    }

    private fun createMessageRowView(msg: OverlayDisplayMessage, isLast: Boolean): Pair<View, TextView?> {
        val isUser = msg.role == "user"
        val bottomGap = if (isLast) 0 else dp(11)

        if (isUser) {
            val messageTv = createSelectableProseTextView(msg.text, isUser = true)
            val rowView = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.END
                setPadding(dp(26), 0, 0, 0)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = bottomGap }
                addView(messageTv)
            }
            return rowView to messageTv
        }

        // Bubble-less Claude-style assistant block with rich markdown + inline media cards
        val segments = msg.segments.ifEmpty { OverlayConversationFormatter.parseRichSegments(msg.text) }
        var singleTextTv: TextView? = null
        val rowView = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.START
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = bottomGap }

            val aiHeader = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(4) }
            }
            val avatarSize = dp(18)
            val avatarView = ImageView(context).apply {
                contentDescription = "PocketAgent"
                scaleType = ImageView.ScaleType.CENTER_CROP
                setImageDrawable(newAppAvatarDrawable())
                outlineProvider = object : ViewOutlineProvider() {
                    override fun getOutline(view: View, outline: Outline) {
                        outline.setRoundRect(0, 0, view.width, view.height, dp(5).toFloat())
                    }
                }
                clipToOutline = true
                layoutParams = LinearLayout.LayoutParams(avatarSize, avatarSize).apply {
                    marginEnd = dp(6)
                }
            }
            val nameTv = TextView(context).apply {
                text = "PocketAgent"
                setTextColor(Color.parseColor("#ABA69C"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                typeface = Typeface.DEFAULT_BOLD
            }
            aiHeader.addView(avatarView)
            aiHeader.addView(nameTv)
            addView(aiHeader)

            val textViews = ArrayList<TextView>()
            segments.forEachIndexed { idx, seg ->
                when (seg) {
                    is OverlayContentSegment.TextSegment -> {
                        val tv = createSelectableProseTextView(buildRichSpannable(seg.runs), isUser = false)
                        if (idx > 0) {
                            (tv.layoutParams as? LinearLayout.LayoutParams)?.topMargin = dp(3)
                        }
                        addView(tv)
                        textViews.add(tv)
                    }
                    is OverlayContentSegment.MediaCardSegment -> {
                        addView(createMediaCardView(seg.media))
                    }
                }
            }
            if (segments.size == 1 && textViews.size == 1) {
                singleTextTv = textViews.first()
            }
        }
        return rowView to singleTextTv
    }

    private fun applyConversationMessages(liveOutput: String, scrollToBottom: Boolean) {
        val messages = OverlayConversationFormatter.buildDisplayMessages(
            entries = syncedConversationEntries,
            liveAssistantOutput = liveOutput
        )
        applyMessages(messages, scrollToBottom)
    }

    private fun applyMessages(messages: List<OverlayDisplayMessage>, scrollToBottom: Boolean) {
        val scroll = outputScrollView ?: return
        val container = messagesContainer ?: return
        val prevVisibility = scroll.visibility
        val wasAtBottom = isScrollNearBottom(scroll)
        var changed = false

        if (messages.isEmpty()) {
            if (renderedMessages.isNotEmpty() || container.childCount > 0) {
                activeActionMode?.finish()
                activeSelectedTextView = null
                container.removeAllViews()
                renderedMessageTextViews.clear()
                renderedMessages = emptyList()
                changed = true
            }
            scroll.visibility = View.GONE
        } else {
            scroll.visibility = View.VISIBLE
            val canUpdateLastInPlace = renderedMessages.size == messages.size &&
                renderedMessageTextViews.size == messages.size &&
                renderedMessageTextViews.lastOrNull() != null &&
                (0 until messages.lastIndex).all { renderedMessages[it] == messages[it] } &&
                renderedMessages.last().role == messages.last().role &&
                (messages.last().role == "user" || messages.last().segments.size == 1 && messages.last().segments.first() is OverlayContentSegment.TextSegment)
            val canAppendSingle = messages.size == renderedMessages.size + 1 &&
                renderedMessages.isNotEmpty() &&
                renderedMessageTextViews.size == renderedMessages.size &&
                container.childCount == renderedMessages.size &&
                (0 until renderedMessages.size).all { renderedMessages[it] == messages[it] }

            when {
                renderedMessages == messages && container.childCount == messages.size -> Unit
                canUpdateLastInPlace -> {
                    val lastMsg = messages.last()
                    val lastTv = renderedMessageTextViews.last()
                    if (lastTv != null) {
                        val renderedText = if (lastMsg.role == "user") {
                            lastMsg.text
                        } else {
                            val seg = lastMsg.segments.firstOrNull() as? OverlayContentSegment.TextSegment
                            if (seg != null) buildRichSpannable(seg.runs) else lastMsg.text
                        }
                        if (lastTv.text?.toString() != renderedText.toString()) {
                            lastTv.text = renderedText
                            changed = true
                        }
                    }
                    renderedMessages = messages
                }
                canAppendSingle -> {
                    val prevLastView = container.getChildAt(container.childCount - 1)
                    (prevLastView?.layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
                        if (lp.bottomMargin != dp(11)) {
                            lp.bottomMargin = dp(11)
                            prevLastView.layoutParams = lp
                        }
                    }
                    val (row, tv) = createMessageRowView(messages.last(), isLast = true)
                    container.addView(row)
                    renderedMessageTextViews.add(tv)
                    renderedMessages = messages
                    changed = true
                }
                else -> {
                    activeActionMode?.finish()
                    activeSelectedTextView = null
                    container.removeAllViews()
                    renderedMessageTextViews.clear()
                    messages.forEachIndexed { idx, msg ->
                        val (row, tv) = createMessageRowView(msg, isLast = idx == messages.lastIndex)
                        container.addView(row)
                        renderedMessageTextViews.add(tv)
                    }
                    renderedMessages = messages
                    changed = true
                }
            }
            if (scrollToBottom && changed && activeActionMode == null && (wasAtBottom || prevVisibility != View.VISIBLE)) {
                scroll.post { scrollOutputToBottomImmediate(scroll) }
            }
        }
        if (scroll.visibility != prevVisibility) {
            syncBubbleHeightLayout()
        }
    }

    private fun isScrollNearBottom(scroll: ScrollView): Boolean {
        val child = scroll.getChildAt(0) ?: return true
        val visibleHeight = (scroll.height - scroll.paddingTop - scroll.paddingBottom).coerceAtLeast(0)
        return child.bottom - (scroll.scrollY + visibleHeight) <= dp(28)
    }

    private fun scrollOutputToBottomImmediate(scroll: ScrollView) {
        val child = scroll.getChildAt(0) ?: return
        val visibleHeight = (scroll.height - scroll.paddingTop - scroll.paddingBottom).coerceAtLeast(0)
        val targetY = (child.bottom - visibleHeight).coerceAtLeast(0)
        if (scroll.scrollY != targetY) {
            scroll.scrollTo(0, targetY)
        }
    }

    private fun syncBubbleHeightLayout() {
        val scroll = outputScrollView ?: return
        val spacer = flexSpacerView
        val content = bubbleContentView
        val customHeight = savedBubbleHeightDp > 0
        val prevMaxHeight = scroll.maxHeightPx
        val desiredContentH = if (customHeight) {
            FrameLayout.LayoutParams.MATCH_PARENT
        } else {
            FrameLayout.LayoutParams.WRAP_CONTENT
        }
        val contentLp = content?.layoutParams as? FrameLayout.LayoutParams
        if (content != null && (contentLp == null || contentLp.height != desiredContentH)) {
            content.layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                desiredContentH
            )
        }
        if (customHeight) {
            scroll.maxHeightPx = Int.MAX_VALUE
            val lp = scroll.layoutParams as? LinearLayout.LayoutParams
            if (lp == null || lp.height != 0 || lp.weight != 1f || lp.topMargin != dp(3)) {
                scroll.layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    0,
                    1f
                ).apply { topMargin = dp(3) }
            }
            spacer?.visibility = if (scroll.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        } else {
            scroll.maxHeightPx = dp(210)
            val lp = scroll.layoutParams as? LinearLayout.LayoutParams
            if (lp == null || lp.height != LinearLayout.LayoutParams.WRAP_CONTENT || lp.weight != 0f || lp.topMargin != dp(3)) {
                scroll.layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(3) }
            }
            spacer?.visibility = View.GONE
        }
        if (scroll.maxHeightPx != prevMaxHeight) {
            scroll.requestLayout()
        }
    }

    fun onAgentRunFinished(summaryStatus: String = "已完成", celebrate: Boolean = true) {
        mainHandler.post {
            cancelPendingOutputFlush()
            isAgentRunning = false
            pendingStatusText = summaryStatus
            pendingApproval = null
            stopBtnView?.visibility = View.GONE
            if (persistentMode || isBubbleAttached || isMascotAttached) {
                refreshHeaderTitle()
                if (activeApprovalId == null) {
                    (headerDotView?.background as? GradientDrawable)?.setColor(Color.parseColor("#D97757"))
                }
                applyStatusText(if (summaryStatus == "已完成" && syncedConversationEntries.isNotEmpty()) "" else summaryStatus)
                if (pendingOutputText.isBlank()) {
                    applyConversationMessages("", scrollToBottom = true)
                } else {
                    lastOutputAppliedAtMs = SystemClock.uptimeMillis()
                    applyConversationMessages(pendingOutputText, scrollToBottom = true)
                }
                if (celebrate && isMascotAttached) {
                    mascotView?.triggerCompletedCelebration(MascotAnimationMath.DEFAULT_CELEBRATION_DURATION_MS)
                } else {
                    mascotView?.setMascotState(MascotState.IDLE)
                }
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
            pendingStatusText = status
            refreshHeaderTitle()
            applyStatusText(status)
            if (isAgentRunning) {
                mascotView?.setMascotState(MascotState.WORKING)
            }
        }
    }

    fun showApproval(approval: PendingApproval) {
        mainHandler.post {
            pendingApproval = approval
            activeApprovalId = approval.approvalId
            if (isAppInForeground) return@post
            if (!canDrawOverlays() || windowManager == null) return@post
            ensureViewsCreated("等待你的确认…", headerLabel = "待你确认")
            ensureMascotAttached()
            applyApprovalUi(approval)
            expandBubble(undock = true)
        }
    }

    private fun applyApprovalUi(approval: PendingApproval) {
        activeApprovalId = approval.approvalId
        headerLabelView?.text = "待你确认"
        headerLabelView?.setTextColor(Color.parseColor("#FCD34D"))
        (headerDotView?.background as? GradientDrawable)?.setColor(Color.parseColor("#F59E0B"))
        bubbleDrawable?.setApprovalMode(true)
        mascotView?.setApprovalAlert(true)
        approvalTitleView?.text = "⚠ ${approval.title}"
        approvalSummaryView?.text = approval.summary
        approvalContainer?.visibility = View.VISIBLE
    }

    private fun clearApprovalUi() {
        activeApprovalId = null
        approvalContainer?.visibility = View.GONE
        refreshHeaderTitle()
        (headerDotView?.background as? GradientDrawable)?.setColor(Color.parseColor("#D97757"))
        bubbleDrawable?.setApprovalMode(false)
        mascotView?.setApprovalAlert(false)
    }

    fun clearApproval() {
        mainHandler.post {
            pendingApproval = null
            clearApprovalUi()
        }
    }

    fun showPreview(durationMs: Long = 8_000L) {
        mainHandler.post {
            if (!canDrawOverlays() || windowManager == null) return@post
            cancelPreviewTimer()
            val totalDurationMs = maxOf(durationMs, 8_200L)
            val previewMsg = "差分预览：待机眨眼 → 翻书记录 → 完成笑脸"
            ensureViewsCreated(previewMsg, headerLabel = "PocketAgent")
            ensureMascotAttached()
            refreshHeaderTitle()
            applyStatusText("① 常态挂机：自然眨眼中…")
            stopBtnView?.visibility = if (isAgentRunning) View.VISIBLE else View.GONE
            applyMessages(
                listOf(
                    OverlayDisplayMessage(role = "user", text = "悬浮窗样式预览"),
                    OverlayDisplayMessage(
                        role = "assistant",
                        text = "空闲时小猫会自然眨眼；执行任务时左下角出现书本与小笔持续书写；任务完成会切到笑眼上下晃动约 2 秒后恢复常态。"
                    )
                ),
                scrollToBottom = true
            )
            mascotView?.setMascotState(MascotState.IDLE)
            expandBubble(undock = true)

            val workingPhase = Runnable {
                if (previewHideRunnable == null || isAgentRunning) return@Runnable
                applyStatusText("② 任务执行中：左下角书本 + 小笔书写")
                mascotView?.setMascotState(MascotState.WORKING)
            }
            val celebratePhase = Runnable {
                if (previewHideRunnable == null || isAgentRunning) return@Runnable
                applyStatusText("③ 任务完成！开心上下晃笑一笑（~2 秒）")
                mascotView?.triggerCompletedCelebration(MascotAnimationMath.DEFAULT_CELEBRATION_DURATION_MS)
            }
            previewPhaseRunnables.add(workingPhase)
            previewPhaseRunnables.add(celebratePhase)
            mainHandler.postDelayed(workingPhase, 1_800L)
            mainHandler.postDelayed(celebratePhase, 5_000L)

            val runnable = Runnable {
                previewHideRunnable = null
                previewPhaseRunnables.clear()
                if (persistentMode || isAgentRunning) {
                    mascotView?.setMascotState(if (isAgentRunning) MascotState.WORKING else MascotState.IDLE)
                    if (!isAgentRunning) {
                        val idleStatus = OverlayConversationFormatter.formatIdleStatus(
                            syncedConversationTitle,
                            syncedConversationText.isNotEmpty()
                        )
                        applyStatusText(idleStatus)
                        applyConversationMessages("", scrollToBottom = true)
                        collapseBubble()
                    } else if (isAppInForeground) {
                        collapseBubble()
                    }
                } else {
                    hideInternal()
                }
            }
            previewHideRunnable = runnable
            mainHandler.postDelayed(runnable, totalDurationMs)
        }
    }

    fun hide() {
        mainHandler.post {
            cancelPreviewTimer()
            cancelPendingOutputFlush()
            isAgentRunning = false
            pendingOutputText = ""
            pendingApproval = null
            hideInternal()
        }
    }

    private fun dp(v: Int): Int = (v * context.resources.displayMetrics.density).toInt()

    private fun bubbleEdgePadPx(): Int = dp(12)

    private fun bubbleTailWidthPx(): Int = dp(6)

    private fun readScreenMetrics(): ScreenMetrics {
        val edgePad = 5
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && windowManager != null) {
            val metrics = windowManager.maximumWindowMetrics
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

    private fun saveBubbleSize(widthDp: Int, heightDp: Int) {
        savedBubbleWidthDp = widthDp
        savedBubbleHeightDp = heightDp
        positionPrefs.edit()
            .putInt(KEY_BUBBLE_WIDTH_DP, widthDp)
            .putInt(KEY_BUBBLE_HEIGHT_DP, heightDp)
            .apply()
    }

    private fun resolveBubbleWidthPx(m: ScreenMetrics): Int {
        val desiredDp = savedBubbleWidthDp.takeIf { it > 0 } ?: BUBBLE_WIDTH_DP
        val minW = dp(MIN_BUBBLE_WIDTH_DP)
        val maxW = minOf(
            dp(MAX_BUBBLE_WIDTH_DP),
            (m.screenW - m.safeLeft - m.safeRight).coerceAtLeast(minW)
        )
        return dp(desiredDp).coerceIn(minW, maxW)
    }

    private fun resolveBubbleHeightPx(m: ScreenMetrics): Int {
        if (savedBubbleHeightDp <= 0) return WindowManager.LayoutParams.WRAP_CONTENT
        val minH = dp(MIN_BUBBLE_HEIGHT_DP)
        val maxH = (m.screenH - m.safeTop - m.safeBottom).coerceAtLeast(minH)
        return dp(savedBubbleHeightDp).coerceIn(minH, maxH)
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

    private fun registerDisplayObservers() {
        if (isDisplayObserversRegistered) return
        isDisplayObserversRegistered = true
        runCatching { displayManager?.registerDisplayListener(displayListener, mainHandler) }
        runCatching { context.registerComponentCallbacks(componentCallbacks) }
    }

    private fun unregisterDisplayObservers() {
        if (!isDisplayObserversRegistered) return
        isDisplayObserversRegistered = false
        runCatching { displayManager?.unregisterDisplayListener(displayListener) }
        runCatching { context.unregisterComponentCallbacks(componentCallbacks) }
    }

    private fun scheduleOverlayBoundsReconcile() {
        mainHandler.post { reconcileOverlayBounds() }
        pendingReconcileRunnable?.let { mainHandler.removeCallbacks(it) }
        val runnable = Runnable {
            pendingReconcileRunnable = null
            reconcileOverlayBounds()
        }
        pendingReconcileRunnable = runnable
        mainHandler.postDelayed(runnable, 180L)
    }

    private fun reconcileOverlayBounds() {
        val mascot = mascotView ?: return
        val mLp = mascotParams ?: return
        if (!isMascotAttached || isDraggingMascot || isResizingBubble) return
        val newMetrics = readScreenMetrics()
        val prevMetrics = lastScreenMetrics
        val metricsChanged = prevMetrics != null && prevMetrics != newMetrics
        if (!metricsChanged && dockAnimator?.isRunning == true) return
        val oldMetrics = prevMetrics ?: newMetrics
        val mascotSize = dp(MASCOT_SIZE_DP)
        val (targetX, targetY) = OverlayPositionCalculator.repositionMascotForScreenChange(
            currentX = mLp.x,
            currentY = mLp.y,
            isDocked = isDocked,
            mascotSize = mascotSize,
            oldScreenW = oldMetrics.screenW,
            oldScreenH = oldMetrics.screenH,
            oldSafeLeft = oldMetrics.safeLeft,
            oldSafeTop = oldMetrics.safeTop,
            oldSafeRight = oldMetrics.safeRight,
            oldSafeBottom = oldMetrics.safeBottom,
            newScreenW = newMetrics.screenW,
            newScreenH = newMetrics.screenH,
            newSafeLeft = newMetrics.safeLeft,
            newSafeTop = newMetrics.safeTop,
            newSafeRight = newMetrics.safeRight,
            newSafeBottom = newMetrics.safeBottom
        )
        lastScreenMetrics = newMetrics
        if (metricsChanged) {
            dockAnimator?.cancel()
            dismissSelectionPopup()
        }
        val mascotMoved = mLp.x != targetX || mLp.y != targetY
        if (mascotMoved) {
            mLp.x = targetX
            mLp.y = targetY
            runCatching { windowManager?.updateViewLayout(mascot, mLp) }
        }
        savedMascotX = if (isDocked) {
            (newMetrics.screenW - newMetrics.safeRight - mascotSize).coerceAtLeast(newMetrics.safeLeft)
        } else {
            targetX
        }
        savedMascotY = targetY
        if (isBubbleAttached && (metricsChanged || mascotMoved)) {
            repositionBubble(keepCurrentTop = false)
        }
    }

    private fun ensureMascotAttached() {
        val mascot = mascotView ?: return
        val lp = mascotParams ?: return
        if (isMascotAttached) return
        val bubble = bubbleContainer
        val bLp = bubbleParams
        if (bubble != null && bLp != null && !isBubbleWindowAdded) {
            bubble.visibility = View.GONE
            bLp.x = 0
            bLp.y = 0
            bLp.width = 1
            bLp.height = 1
            bLp.flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
            runCatching {
                windowManager?.addView(bubble, bLp)
                isBubbleWindowAdded = true
                isBubbleAttached = false
            }
        }
        val m = readScreenMetrics()
        val (x, y) = resolveInitialMascotPosition(m, dp(MASCOT_SIZE_DP))
        lp.x = x
        lp.y = y
        savedMascotX = x
        savedMascotY = y
        lastScreenMetrics = m
        isDocked = false
        mascot.setDocked(false)
        mascot.setBubbleOpen(false)
        mascot.alpha = 1f
        runCatching {
            windowManager?.addView(mascot, lp)
            isMascotAttached = true
            registerDisplayObservers()
        }
    }

    private fun computeBubblePlacementForCurrentState(keepCurrentTop: Boolean): BubblePlacement? {
        val bubble = bubbleContainer ?: return null
        val mLp = mascotParams ?: return null
        val bLp = bubbleParams ?: return null
        val m = readScreenMetrics()
        val mascotSize = dp(MASCOT_SIZE_DP)
        val bubbleW = resolveBubbleWidthPx(m)
        val targetH = resolveBubbleHeightPx(m)
        val gapW = dp(BUBBLE_GAP_DP)
        val maxBubbleH = (m.screenH - m.safeTop - m.safeBottom).coerceAtLeast(dp(120))

        val bubbleH = if (targetH > 0) {
            targetH
        } else {
            // Total horizontal padding is identical for both tail sides (12dp + 20dp), so height measurement
            // stays accurate even if tail direction flips.
            bubble.measure(
                View.MeasureSpec.makeMeasureSpec(bubbleW, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(maxBubbleH, View.MeasureSpec.AT_MOST)
            )
            bubble.measuredHeight.coerceIn(mascotSize, maxBubbleH)
        }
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
        val content = bubbleContentView ?: return
        val drawable = bubbleDrawable ?: return
        drawable.setTailSide(placement.tailOnRight)
        drawable.setTailCenterY(placement.tailCenterYInBubble)
        val edgePad = bubbleEdgePadPx()
        val tailPad = bubbleTailWidthPx() + edgePad
        val leftPad = if (placement.tailOnRight) edgePad else tailPad
        val rightPad = if (placement.tailOnRight) tailPad else edgePad
        if (content.paddingLeft != leftPad ||
            content.paddingTop != edgePad ||
            content.paddingRight != rightPad ||
            content.paddingBottom != edgePad
        ) {
            content.setPadding(leftPad, edgePad, rightPad, edgePad)
        }
        val dd = sessionDropdownView
        val ddLp = dd?.layoutParams as? FrameLayout.LayoutParams
        val desiredDdLeft = if (placement.tailOnRight) edgePad else tailPad
        if (dd != null && ddLp != null && ddLp.leftMargin != desiredDdLeft) {
            ddLp.leftMargin = desiredDdLeft
            dd.layoutParams = ddLp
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
            mascot.setDocked(false)
            mascot.alpha = 1f
            val m = readScreenMetrics()
            lastScreenMetrics = m
            val (ux, uy) = resolveInitialMascotPosition(m, dp(MASCOT_SIZE_DP))
            mLp.x = ux
            mLp.y = uy
            runCatching { windowManager?.updateViewLayout(mascot, mLp) }
        }

        if (previewHideRunnable == null) {
            if (!isAgentRunning) {
                refreshHeaderTitle()
                stopBtnView?.visibility = View.GONE
                applyStatusText(if (syncedConversationEntries.isEmpty()) "新对话 · 直接发消息开始" else "")
                applyConversationMessages("", scrollToBottom = true)
            } else {
                refreshHeaderTitle()
                applyStatusText(pendingStatusText)
                applyConversationMessages(pendingOutputText, scrollToBottom = true)
            }
        }

        if (!isBubbleAttached) {
            val m = readScreenMetrics()
            bLp.width = resolveBubbleWidthPx(m)
            bLp.height = resolveBubbleHeightPx(m)
            syncBubbleHeightLayout()
            val placement = computeBubblePlacementForCurrentState(keepCurrentTop = false) ?: return
            applyBubbleTailAppearance(placement)
            bLp.x = placement.windowX
            bLp.y = placement.windowY
            bLp.flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
            runCatching {
                bubble.visibility = View.VISIBLE
                if (isBubbleWindowAdded) {
                    windowManager?.updateViewLayout(bubble, bLp)
                } else {
                    windowManager?.addView(bubble, bLp)
                    isBubbleWindowAdded = true
                }
                isBubbleAttached = true
                mascot.setBubbleOpen(true, glanceRight = !placement.tailOnRight)
                if (outputScrollView?.visibility == View.VISIBLE) {
                    outputScrollView?.let { scroll -> scroll.post { scrollOutputToBottomImmediate(scroll) } }
                }
            }
        } else {
            repositionBubble(keepCurrentTop = true)
        }
    }

    private fun repositionBubble(keepCurrentTop: Boolean) {
        val bubble = bubbleContainer ?: return
        val bLp = bubbleParams ?: return
        if (!isBubbleAttached) return
        val m = readScreenMetrics()
        val targetW = resolveBubbleWidthPx(m)
        val targetH = resolveBubbleHeightPx(m)
        val placement = computeBubblePlacementForCurrentState(keepCurrentTop = keepCurrentTop) ?: return
        applyBubbleTailAppearance(placement)
        mascotView?.setBubbleOpen(true, glanceRight = !placement.tailOnRight)
        if (bLp.x != placement.windowX || bLp.y != placement.windowY || bLp.width != targetW || bLp.height != targetH) {
            bLp.x = placement.windowX
            bLp.y = placement.windowY
            bLp.width = targetW
            bLp.height = targetH
            runCatching { windowManager?.updateViewLayout(bubble, bLp) }
        }
    }

    private fun collapseBubble() {
        dismissSessionDropdown()
        setWindowFocusable(false)
        stopVoiceRecognition(resetLabel = true)
        mascotView?.setBubbleOpen(false)
        val bubble = bubbleContainer ?: return
        if (!isBubbleAttached) return
        isBubbleAttached = false
        bubble.visibility = View.GONE
        val bLp = bubbleParams
        if (bLp != null && isBubbleWindowAdded) {
            bLp.width = 1
            bLp.height = 1
            bLp.flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
            runCatching { windowManager?.updateViewLayout(bubble, bLp) }
        }
    }

    private fun toggleSessionDropdown() {
        if (isSessionDropdownOpen) {
            dismissSessionDropdown()
        } else {
            showSessionDropdown()
        }
    }

    private fun showSessionDropdown() {
        val dd = sessionDropdownView ?: return
        populateSessionDropdownItems()
        dd.visibility = View.VISIBLE
        dd.alpha = 0f
        dd.animate().alpha(1f).setDuration(140L).start()
        isSessionDropdownOpen = true
        headerChevronView?.setExpanded(true)
    }

    private fun dismissSessionDropdown() {
        if (!isSessionDropdownOpen && sessionDropdownView?.visibility != View.VISIBLE) return
        isSessionDropdownOpen = false
        headerChevronView?.setExpanded(false)
        sessionDropdownView?.animate()?.cancel()
        sessionDropdownView?.visibility = View.GONE
    }

    private fun populateSessionDropdownItems() {
        val list = sessionDropdownListContainer ?: return
        list.removeAllViews()
        if (syncedSessions.isEmpty()) {
            val emptyTv = TextView(context).apply {
                text = "暂无历史对话"
                setTextColor(Color.parseColor("#8C877D"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                setPadding(dp(10), dp(8), dp(10), dp(8))
            }
            list.addView(emptyTv)
            return
        }
        syncedSessions.forEach { sess ->
            val isActive = sess.id == syncedCurrentSessionId
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10), dp(7), dp(10), dp(7))
                background = GradientDrawable().apply {
                    setColor(if (isActive) Color.parseColor("#18FFFFFF") else Color.TRANSPARENT)
                    cornerRadius = dp(8).toFloat()
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(2) }
                setOnClickListener {
                    dismissSessionDropdown()
                    if (!isActive) {
                        onSelectSession(sess.id)
                    }
                }
            }
            val titleTv = TextView(context).apply {
                text = sess.title.ifBlank { "未命名对话" }
                setTextColor(if (isActive) Color.parseColor("#FAF8F2") else Color.parseColor("#B8B4AA"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                if (isActive) typeface = Typeface.DEFAULT_BOLD
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(6)
                }
            }
            row.addView(titleTv)
            if (isActive) {
                val checkTv = TextView(context).apply {
                    text = "✓"
                    setTextColor(Color.parseColor("#EB8B6B"))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    typeface = Typeface.DEFAULT_BOLD
                }
                row.addView(checkTv)
            }
            list.addView(row)
        }
    }

    private fun applyStatusText(newText: String) {
        val tv = statusView ?: return
        val trimmed = newText.trim()
        if (trimmed.isEmpty()) {
            tv.animate().cancel()
            tv.text = ""
            tv.visibility = View.GONE
            return
        }
        tv.visibility = View.VISIBLE
        if (tv.text?.toString() == trimmed) return
        tv.animate().cancel()
        tv.alpha = 0.55f
        tv.text = trimmed
        tv.animate().alpha(1f).setDuration(160L).start()
    }

    private fun cancelPreviewTimer() {
        previewHideRunnable?.let { mainHandler.removeCallbacks(it) }
        previewHideRunnable = null
        previewPhaseRunnables.forEach { mainHandler.removeCallbacks(it) }
        previewPhaseRunnables.clear()
    }

    private fun setWindowFocusable(focusable: Boolean, focusInput: Boolean = focusable) {
        val bubble = bubbleContainer ?: return
        val lp = bubbleParams ?: return
        val alwaysOnFlags =
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
        val currentlyFocusable = (lp.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) == 0
        val hasAlwaysOn = (lp.flags and alwaysOnFlags) == alwaysOnFlags
        if (!focusable) {
            activeActionMode?.finish()
            dismissSelectionPopup()
        } else if (focusInput) {
            activeActionMode?.finish()
        }

        val needsLayoutUpdate = (currentlyFocusable != focusable) || !hasAlwaysOn
        if (needsLayoutUpdate) {
            lp.flags = if (focusable) {
                (lp.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()) or alwaysOnFlags
            } else {
                lp.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or alwaysOnFlags
            }
            if (isBubbleAttached) {
                runCatching { windowManager?.updateViewLayout(bubble, lp) }
            }
        }

        if (focusable && isBubbleAttached) {
            if (focusInput) {
                inputEditView?.requestFocus()
                if (needsLayoutUpdate) {
                    inputEditView?.postDelayed({ showSoftKeyboard() }, 60L)
                } else {
                    showSoftKeyboard()
                }
            } else {
                hideSoftKeyboard()
                inputEditView?.clearFocus()
            }
        } else {
            hideSoftKeyboard()
            inputEditView?.clearFocus()
            activeSelectedTextView?.clearFocus()
        }
    }

    private fun dismissSelectionPopup() {
        selectionPopupReshowRunnable?.let { mainHandler.removeCallbacks(it) }
        selectionPopupReshowRunnable = null
        selectionPopupWindow?.let { popup ->
            runCatching { popup.dismiss() }
        }
        selectionPopupWindow = null
    }

    private fun startOverlayActionMode(
        targetView: View,
        callback: ActionMode.Callback,
        type: Int
    ): ActionMode? {
        activeActionMode?.finish()
        dismissSelectionPopup()
        if (targetView is TextView) {
            activeSelectedTextView = targetView
        }
        if (targetView !== inputEditView) {
            setWindowFocusable(focusable = true, focusInput = false)
        }
        val themedCtx = ContextThemeWrapper(context, android.R.style.Theme_Material)
        val menu = PopupMenu(themedCtx, targetView).menu
        val inflater = MenuInflater(themedCtx)

        val mode = object : ActionMode() {
            private var modeTitle: CharSequence? = null
            private var modeSubtitle: CharSequence? = null
            private var modeCustomView: View? = null
            private var finished: Boolean = false

            init {
                this.type = type
            }

            override fun setTitle(title: CharSequence?) {
                modeTitle = title
            }

            override fun setTitle(resId: Int) {
                modeTitle = context.getString(resId)
            }

            override fun setSubtitle(subtitle: CharSequence?) {
                modeSubtitle = subtitle
            }

            override fun setSubtitle(resId: Int) {
                modeSubtitle = context.getString(resId)
            }

            override fun setCustomView(view: View?) {
                modeCustomView = view
            }

            override fun invalidate() {
                callback.onPrepareActionMode(this, menu)
                showOrUpdateSelectionPopup(targetView, this, callback, menu)
            }

            override fun invalidateContentRect() {
                repositionSelectionPopup(targetView, this, callback)
            }

            override fun hide(duration: Long) {
                selectionPopupReshowRunnable?.let { mainHandler.removeCallbacks(it) }
                selectionPopupReshowRunnable = null
                val popup = selectionPopupWindow ?: return
                if (duration == 0L) {
                    popup.contentView?.visibility = View.VISIBLE
                    repositionSelectionPopup(targetView, this, callback)
                } else {
                    popup.contentView?.visibility = View.INVISIBLE
                    val delayMs = if (duration == ActionMode.DEFAULT_HIDE_DURATION.toLong()) {
                        ViewConfiguration.getDefaultActionModeHideDuration()
                    } else {
                        duration.coerceIn(100L, 2_000L)
                    }
                    val runnable = Runnable {
                        selectionPopupReshowRunnable = null
                        if (activeActionMode === this) {
                            selectionPopupWindow?.contentView?.visibility = View.VISIBLE
                            repositionSelectionPopup(targetView, this, callback)
                        }
                    }
                    selectionPopupReshowRunnable = runnable
                    mainHandler.postDelayed(runnable, delayMs)
                }
            }

            override fun finish() {
                if (finished) return
                finished = true
                if (activeActionMode === this) {
                    activeActionMode = null
                    dismissSelectionPopup()
                }
                callback.onDestroyActionMode(this)
            }

            override fun getMenu(): Menu = menu
            override fun getTitle(): CharSequence? = modeTitle
            override fun getSubtitle(): CharSequence? = modeSubtitle
            override fun getCustomView(): View? = modeCustomView
            override fun getMenuInflater(): MenuInflater = inflater
        }

        if (!callback.onCreateActionMode(mode, menu)) {
            return null
        }
        callback.onPrepareActionMode(mode, menu)
        activeActionMode = mode
        showOrUpdateSelectionPopup(targetView, mode, callback, menu)
        return mode
    }

    private fun buildSelectionPopupBar(
        mode: ActionMode,
        callback: ActionMode.Callback,
        menu: Menu
    ): LinearLayout? {
        val orderedItems = listOf(
            android.R.id.copy to "复制",
            android.R.id.cut to "剪切",
            android.R.id.paste to "粘贴",
            android.R.id.selectAll to "全选"
        )
        val visibleItems = orderedItems.mapNotNull { (itemId, label) ->
            val item = menu.findItem(itemId)
            if (item != null && item.isVisible) Triple(itemId, label, item) else null
        }
        if (visibleItems.isEmpty()) return null

        val bar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            elevation = dp(8).toFloat()
            setPadding(dp(4), dp(2), dp(4), dp(2))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#FF2B2A26"))
                cornerRadius = dp(20).toFloat()
                setStroke(dp(1), Color.parseColor("#38FFFFFF"))
            }
        }
        visibleItems.forEachIndexed { index, (itemId, label, item) ->
            if (index > 0) {
                val divider = View(context).apply {
                    setBackgroundColor(Color.parseColor("#26FFFFFF"))
                    layoutParams = LinearLayout.LayoutParams(dp(1), dp(14))
                }
                bar.addView(divider)
            }
            val btn = TextView(context).apply {
                text = label
                maxLines = 1
                isSingleLine = true
                setTextColor(Color.parseColor("#F7F5F0"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                typeface = if (itemId == android.R.id.copy) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                setPadding(dp(11), dp(7), dp(11), dp(7))
                setOnClickListener {
                    callback.onActionItemClicked(mode, item)
                    if (itemId == android.R.id.copy) {
                        applyStatusText("已复制选中内容")
                    }
                }
            }
            bar.addView(btn)
        }
        return bar
    }

    private fun computeSelectionPopupPosition(
        targetView: View,
        mode: ActionMode,
        callback: ActionMode.Callback,
        popupW: Int,
        popupH: Int
    ): Pair<Int, Int> {
        val m = readScreenMetrics()
        val loc = IntArray(2)
        targetView.getLocationOnScreen(loc)
        val contentRect = Rect()
        if (callback is ActionMode.Callback2) {
            callback.onGetContentRect(mode, targetView, contentRect)
        }
        val selLeft: Int
        val selTop: Int
        val selRight: Int
        val selBottom: Int
        if (!contentRect.isEmpty) {
            selLeft = loc[0] + contentRect.left
            selTop = loc[1] + contentRect.top
            selRight = loc[0] + contentRect.right
            selBottom = loc[1] + contentRect.bottom
        } else {
            selLeft = loc[0]
            selTop = loc[1]
            selRight = loc[0] + targetView.width
            selBottom = loc[1] + targetView.height
        }
        return OverlayPositionCalculator.computeFloatingToolbarPosition(
            selLeft = selLeft,
            selTop = selTop,
            selRight = selRight,
            selBottom = selBottom,
            popupW = popupW,
            popupH = popupH,
            marginPx = dp(10),
            screenW = m.screenW,
            screenH = m.screenH,
            safeLeft = m.safeLeft,
            safeTop = m.safeTop,
            safeRight = m.safeRight,
            safeBottom = m.safeBottom
        )
    }

    private fun showOrUpdateSelectionPopup(
        targetView: View,
        mode: ActionMode,
        callback: ActionMode.Callback,
        menu: Menu
    ) {
        if (!isBubbleAttached || !targetView.isAttachedToWindow) {
            dismissSelectionPopup()
            return
        }
        val bar = buildSelectionPopupBar(mode, callback, menu)
        if (bar == null) {
            dismissSelectionPopup()
            return
        }
        bar.measure(
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        val popupW = bar.measuredWidth
        val popupH = bar.measuredHeight
        val (x, y) = computeSelectionPopupPosition(targetView, mode, callback, popupW, popupH)

        val existing = selectionPopupWindow
        if (existing != null && existing.isShowing) {
            existing.contentView = bar
            runCatching { existing.update(x, y, popupW, popupH) }
            return
        }
        dismissSelectionPopup()
        val popup = PopupWindow(
            bar,
            popupW,
            popupH,
            false
        ).apply {
            isOutsideTouchable = false
            isClippingEnabled = true
            elevation = dp(8).toFloat()
        }
        selectionPopupWindow = popup
        runCatching {
            popup.showAtLocation(targetView, Gravity.NO_GRAVITY, x, y)
        }.onFailure {
            selectionPopupWindow = null
        }
    }

    private fun repositionSelectionPopup(
        targetView: View,
        mode: ActionMode,
        callback: ActionMode.Callback
    ) {
        val popup = selectionPopupWindow ?: return
        if (!popup.isShowing || !isBubbleAttached || !targetView.isAttachedToWindow) return
        val content = popup.contentView ?: return
        val popupW = content.measuredWidth.takeIf { it > 0 } ?: popup.width
        val popupH = content.measuredHeight.takeIf { it > 0 } ?: popup.height
        val (x, y) = computeSelectionPopupPosition(targetView, mode, callback, popupW, popupH)
        runCatching { popup.update(x, y, popupW, popupH) }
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
        mascot.setDocked(true)
        mascot.alpha = 0.78f
        val m = readScreenMetrics()
        lastScreenMetrics = m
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
        cancelVoiceWatchdogs()
        voiceReadyOrActive = false
        voiceStopRequested = false
        lastPartialVoiceText = ""

        val sr = speechRecognizer ?: runCatching {
            SpeechRecognizer.createSpeechRecognizer(context).also { instance ->
                instance.setRecognitionListener(voiceListener)
            }
        }.getOrElse {
            applyStatusText("无法启动语音识别")
            return
        }
        speechRecognizer = sr

        val langTag = Locale.getDefault().toLanguageTag().let { tag ->
            if (tag.startsWith("zh", ignoreCase = true) || tag.startsWith("en", ignoreCase = true)) tag else "zh-CN"
        }
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, langTag)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, langTag)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
        }
        runCatching {
            isListeningVoice = true
            updateVoiceButtonStyle(listening = true)
            applyStatusText("正在聆听…")
            sr.startListening(intent)
            mainHandler.postDelayed(voiceStartupWatchdog, 2_500L)
        }.onFailure {
            cancelVoiceWatchdogs()
            isListeningVoice = false
            destroySpeechRecognizer()
            updateVoiceButtonStyle(listening = false)
            applyStatusText("语音识别启动失败")
        }
    }

    private fun stopVoiceRecognition(resetLabel: Boolean) {
        mainHandler.removeCallbacks(voiceStartupWatchdog)
        if (isListeningVoice) {
            voiceStopRequested = true
            runCatching { speechRecognizer?.stopListening() }
            mainHandler.removeCallbacks(voiceStopFinalizeRunnable)
            mainHandler.postDelayed(voiceStopFinalizeRunnable, 1_500L)
        }
        if (resetLabel) {
            updateVoiceButtonStyle(listening = false)
        }
    }

    private fun cancelVoiceWatchdogs() {
        mainHandler.removeCallbacks(voiceStartupWatchdog)
        mainHandler.removeCallbacks(voiceStopFinalizeRunnable)
    }

    private fun destroySpeechRecognizer() {
        val sr = speechRecognizer
        speechRecognizer = null
        if (sr != null) {
            runCatching { sr.cancel() }
            runCatching { sr.destroy() }
        }
    }

    private fun updateVoiceButtonStyle(listening: Boolean) {
        val btn = voiceBtnView ?: return
        btn.setListening(listening)
        btn.contentDescription = if (listening) "停止录音" else "语音输入"
    }

    private val voiceListener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {
            voiceReadyOrActive = true
            mainHandler.removeCallbacks(voiceStartupWatchdog)
            isListeningVoice = true
            updateVoiceButtonStyle(listening = true)
        }

        override fun onBeginningOfSpeech() {
            voiceReadyOrActive = true
            mainHandler.removeCallbacks(voiceStartupWatchdog)
        }

        override fun onRmsChanged(rmsdB: Float) = Unit
        override fun onBufferReceived(buffer: ByteArray?) = Unit

        override fun onEndOfSpeech() {
            mainHandler.removeCallbacks(voiceStartupWatchdog)
            if (isListeningVoice) {
                mainHandler.removeCallbacks(voiceStopFinalizeRunnable)
                mainHandler.postDelayed(voiceStopFinalizeRunnable, 1_500L)
            }
        }

        override fun onError(error: Int) {
            cancelVoiceWatchdogs()
            val captured = lastPartialVoiceText
            val wasStopped = voiceStopRequested
            isListeningVoice = false
            voiceReadyOrActive = false
            voiceStopRequested = false
            lastPartialVoiceText = ""
            destroySpeechRecognizer()
            updateVoiceButtonStyle(listening = false)

            if (captured.isNotBlank() &&
                (wasStopped || VoiceInputPolicy.shouldCommitPartialOnError(error))
            ) {
                inputEditView?.setText(captured)
                inputEditView?.setSelection(captured.length)
                submitCurrentInput()
                return
            }
            applyStatusText(VoiceInputPolicy.formatErrorMessage(error))
        }

        override fun onResults(results: Bundle?) {
            cancelVoiceWatchdogs()
            val captured = lastPartialVoiceText
            isListeningVoice = false
            voiceReadyOrActive = false
            voiceStopRequested = false
            lastPartialVoiceText = ""
            updateVoiceButtonStyle(listening = false)
            val text = VoiceInputPolicy.extractBestTranscript(
                primary = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION),
                unstable = results?.getStringArrayList("android.speech.extra.UNSTABLE_TEXT")
            ) ?: captured
            if (text.isNotEmpty()) {
                inputEditView?.setText(text)
                inputEditView?.setSelection(text.length)
                submitCurrentInput()
            } else {
                applyStatusText("未识别到语音内容")
            }
        }

        override fun onPartialResults(partialResults: Bundle?) {
            voiceReadyOrActive = true
            mainHandler.removeCallbacks(voiceStartupWatchdog)
            val partial = VoiceInputPolicy.extractBestTranscript(
                primary = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION),
                unstable = partialResults?.getStringArrayList("android.speech.extra.UNSTABLE_TEXT")
            ).orEmpty()
            if (partial.isNotEmpty()) {
                lastPartialVoiceText = partial
                inputEditView?.setText(partial)
                inputEditView?.setSelection(partial.length)
            }
        }

        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }

    private fun hideInternal() {
        cancelPendingOutputFlush()
        pendingReconcileRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingReconcileRunnable = null
        unregisterDisplayObservers()
        activeActionMode?.finish()
        activeActionMode = null
        dismissSelectionPopup()
        dockAnimator?.cancel()
        dockAnimator = null
        cancelVoiceWatchdogs()
        isListeningVoice = false
        voiceReadyOrActive = false
        voiceStopRequested = false
        lastPartialVoiceText = ""
        destroySpeechRecognizer()
        mascotView?.onConfigChangedCallback = null
        mascotView?.stopAnimation()

        bubbleContainer?.let { bubble ->
            if (isBubbleWindowAdded || isBubbleAttached) {
                isBubbleAttached = false
                isBubbleWindowAdded = false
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
        bubbleContentView = null
        resizeHandleView = null
        bubbleDrawable = null
        bubbleParams = null
        headerDotView = null
        headerLabelView = null
        headerChevronView = null
        sessionDropdownView = null
        sessionDropdownListContainer = null
        isSessionDropdownOpen = false
        stopBtnView = null
        statusView = null
        outputScrollView = null
        flexSpacerView = null
        messagesContainer = null
        renderedMessages = emptyList()
        renderedMessageTextViews.clear()
        activeSelectedTextView = null
        cachedAppAvatarDrawable = null
        inputEditView = null
        voiceBtnView = null
        sendBtnView = null
        approvalContainer = null
        approvalTitleView = null
        approvalSummaryView = null
        activeApprovalId = null
        isDocked = false
        isResizingBubble = false
        isDraggingMascot = false
        lastScreenMetrics = null
    }

    private class OverlayBubbleFrameLayout(
        context: Context,
        private val onOutsideTouch: () -> Unit,
        private val isWindowFocusable: () -> Boolean,
        private val onBackPressed: () -> Unit,
        private val onStartActionMode: (View, ActionMode.Callback, Int) -> ActionMode?
    ) : FrameLayout(context) {
        override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
            if (ev.action == MotionEvent.ACTION_OUTSIDE) {
                if (isWindowFocusable()) {
                    onOutsideTouch()
                }
                return false
            }
            return super.dispatchTouchEvent(ev)
        }

        override fun dispatchKeyEvent(event: KeyEvent): Boolean {
            if (event.keyCode == KeyEvent.KEYCODE_BACK &&
                event.action == KeyEvent.ACTION_UP &&
                isWindowFocusable()
            ) {
                onBackPressed()
                return true
            }
            return super.dispatchKeyEvent(event)
        }

        override fun startActionModeForChild(
            originalView: View,
            callback: ActionMode.Callback
        ): ActionMode? = onStartActionMode(originalView, callback, ActionMode.TYPE_PRIMARY)

        override fun startActionModeForChild(
            originalView: View,
            callback: ActionMode.Callback,
            type: Int
        ): ActionMode? = onStartActionMode(originalView, callback, type)
    }

    private class MaxHeightScrollView(
        context: Context,
        var maxHeightPx: Int
    ) : ScrollView(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val (effectiveMode, effectiveSize) = OverlayPositionCalculator.resolveConstrainedHeight(
                specMode = MeasureSpec.getMode(heightMeasureSpec),
                specSize = MeasureSpec.getSize(heightMeasureSpec),
                maxHeightPx = maxHeightPx,
                modeExactly = MeasureSpec.EXACTLY,
                modeAtMost = MeasureSpec.AT_MOST
            )
            val effectiveSpec = MeasureSpec.makeMeasureSpec(effectiveSize, effectiveMode)
            super.onMeasure(widthMeasureSpec, effectiveSpec)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun ensureViewsCreated(initialStatus: String, headerLabel: String) {
        if (mascotView != null && bubbleContainer != null) return
        val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
        val density = context.resources.displayMetrics.density
        val mascotSize = dp(MASCOT_SIZE_DP)
        val bubbleW = dp(BUBBLE_WIDTH_DP)

        val themedContext = ContextThemeWrapper(context, android.R.style.Theme_Material)
        val bubbleBg = SpeechBubbleDrawable(density)
        val bubble = OverlayBubbleFrameLayout(
            context = themedContext,
            onOutsideTouch = {
                dismissSessionDropdown()
                setWindowFocusable(false)
            },
            isWindowFocusable = {
                val flags = bubbleParams?.flags ?: WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                (flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) == 0
            },
            onBackPressed = { setWindowFocusable(false) },
            onStartActionMode = { targetView, callback, type ->
                startOverlayActionMode(targetView, callback, type)
            }
        ).apply {
            background = bubbleBg
            setPadding(0, 0, 0, 0)
            elevation = dp(6).toFloat()
            clipChildren = false
            clipToPadding = false
        }
        val edgePad = bubbleEdgePadPx()
        val bubbleContent = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(edgePad, edgePad, bubbleTailWidthPx() + edgePad, edgePad)
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                if (savedBubbleHeightDp > 0) {
                    FrameLayout.LayoutParams.MATCH_PARENT
                } else {
                    FrameLayout.LayoutParams.WRAP_CONTENT
                }
            )
        }

        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(8))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        val sessionPill = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(5), dp(8), dp(5))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#12FFFFFF"))
                cornerRadius = dp(10).toFloat()
                setStroke(1, Color.parseColor("#1AFFFFFF"))
            }
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(8)
            }
            setOnClickListener { toggleSessionDropdown() }
        }

        val dot = View(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#D97757"))
            }
            layoutParams = LinearLayout.LayoutParams(dp(7), dp(7)).apply {
                marginEnd = dp(7)
            }
        }

        val headerTv = TextView(context).apply {
            text = resolveHeaderTitle().ifBlank { headerLabel }
            setTextColor(Color.parseColor("#F5F3EC"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(4)
            }
        }

        val headerChevron = OverlayChevronIconView(context).apply {
            layoutParams = LinearLayout.LayoutParams(dp(13), dp(13))
        }

        sessionPill.addView(dot)
        sessionPill.addView(headerTv)
        sessionPill.addView(headerChevron)

        val stopBtn = TextView(context).apply {
            text = "停止"
            setTextColor(Color.parseColor("#FCA5A5"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.DEFAULT_BOLD
            visibility = if (isAgentRunning) View.VISIBLE else View.GONE
            setPadding(dp(9), dp(4), dp(9), dp(4))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#FF462323"))
                cornerRadius = dp(999).toFloat()
                setStroke(dp(1), Color.parseColor("#CCEF4444"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = dp(6)
            }
            setOnClickListener {
                onEmergencyStop()
                isAgentRunning = false
                visibility = View.GONE
                applyStatusText("已停止")
            }
        }

        val openAppBtn = TextView(context).apply {
            text = "↗ 全屏"
            contentDescription = "在主应用全屏打开"
            setTextColor(Color.parseColor("#DDD9D0"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(9), dp(4), dp(9), dp(4))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#14FFFFFF"))
                cornerRadius = dp(999).toFloat()
                setStroke(1, Color.parseColor("#1CFFFFFF"))
            }
            setOnClickListener { openMainApp() }
        }

        headerRow.addView(sessionPill)
        headerRow.addView(stopBtn)
        headerRow.addView(openAppBtn)
        bubbleContent.addView(headerRow)

        val headerDivider = View(context).apply {
            setBackgroundColor(Color.parseColor("#14FFFFFF"))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1)
        }
        bubbleContent.addView(headerDivider)

        val status = TextView(context).apply {
            val showInitial = initialStatus.isNotBlank() && !initialStatus.startsWith("当前对话")
            text = if (showInitial) initialStatus else ""
            visibility = if (showInitial) View.VISIBLE else View.GONE
            setTextColor(Color.parseColor("#ABA69C"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setLineSpacing(dp(1).toFloat(), 1f)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(6)
            }
        }
        bubbleContent.addView(status)

        val outputScroll = MaxHeightScrollView(themedContext, dp(224)).apply {
            visibility = View.GONE
            isVerticalScrollBarEnabled = true
            isVerticalFadingEdgeEnabled = true
            setFadingEdgeLength(dp(18))
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(4)
            }
            background = null
            setPadding(dp(2), dp(8), dp(2), dp(6))
        }
        val msgContainer = LinearLayout(themedContext).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            )
        }
        outputScroll.addView(msgContainer)
        bubbleContent.addView(outputScroll)

        val flexSpacer = View(context).apply {
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }
        bubbleContent.addView(flexSpacer)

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
        bubbleContent.addView(aprContainer)

        val footerDivider = View(context).apply {
            setBackgroundColor(Color.parseColor("#12FFFFFF"))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1).apply {
                topMargin = dp(6)
            }
        }
        bubbleContent.addView(footerDivider)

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

        val resizeHandle = ResizeHandleView(context).apply {
            contentDescription = "拖动调整对话框大小"
            layoutParams = LinearLayout.LayoutParams(dp(34), dp(34)).apply {
                marginEnd = dp(8)
            }
        }

        val inputPill = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(3), dp(4), dp(3))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#FF2A2825"))
                cornerRadius = dp(18).toFloat()
                setStroke(1, Color.parseColor("#22FFFFFF"))
            }
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val inputEdit = EditText(themedContext).apply {
            hint = "发消息…"
            setHintTextColor(Color.parseColor("#8E897F"))
            setTextColor(Color.parseColor("#F7F5F0"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            maxLines = 3
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            imeOptions = EditorInfo.IME_ACTION_SEND
            setPadding(0, dp(4), dp(6), dp(4))
            background = null
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnTouchListener { _, event ->
                if (event.action == MotionEvent.ACTION_DOWN) {
                    dismissSessionDropdown()
                    setWindowFocusable(true)
                }
                false
            }
            setOnClickListener {
                dismissSessionDropdown()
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

        val voiceBtn = OverlayMicButtonView(context).apply {
            contentDescription = "语音输入"
            layoutParams = LinearLayout.LayoutParams(dp(28), dp(28)).apply {
                marginEnd = dp(4)
            }
            setOnClickListener {
                dismissSessionDropdown()
                toggleVoiceInput()
            }
        }

        val sendBtn = OverlaySendButtonView(context).apply {
            contentDescription = "发送"
            layoutParams = LinearLayout.LayoutParams(dp(28), dp(28))
            setOnClickListener {
                dismissSessionDropdown()
                submitCurrentInput()
            }
        }

        inputPill.addView(inputEdit)
        inputPill.addView(voiceBtn)
        inputPill.addView(sendBtn)
        inputRow.addView(resizeHandle)
        inputRow.addView(inputPill)
        bubbleContent.addView(inputRow)
        bubble.addView(bubbleContent)

        // In-window session switcher dropdown (anchored right below header pill)
        val dropdownCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            elevation = dp(10).toFloat()
            setPadding(dp(6), dp(6), dp(6), dp(6))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#FA272522"))
                cornerRadius = dp(14).toFloat()
                setStroke(1, Color.parseColor("#29FFFFFF"))
            }
            layoutParams = FrameLayout.LayoutParams(
                dp(224),
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.START
            ).apply {
                topMargin = dp(46)
                leftMargin = edgePad
            }
        }
        val newChatBtn = TextView(context).apply {
            text = "+  开启新对话"
            setTextColor(Color.parseColor("#EB8B6B"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(10), dp(7), dp(10), dp(7))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#22D97757"))
                cornerRadius = dp(9).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            setOnClickListener {
                dismissSessionDropdown()
                onCreateNewSession()
            }
        }
        val ddDivider = View(context).apply {
            setBackgroundColor(Color.parseColor("#16FFFFFF"))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1).apply {
                topMargin = dp(5)
                bottomMargin = dp(3)
            }
        }
        val ddScroll = MaxHeightScrollView(themedContext, dp(180)).apply {
            isVerticalScrollBarEnabled = true
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        val ddListContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            )
        }
        ddScroll.addView(ddListContainer)
        dropdownCard.addView(newChatBtn)
        dropdownCard.addView(ddDivider)
        dropdownCard.addView(ddScroll)
        bubble.addView(dropdownCard)

        val mascot = PixelMascotAvatarView(context).apply {
            setMascotState(if (isAgentRunning) MascotState.WORKING else MascotState.IDLE)
            onConfigChangedCallback = { scheduleOverlayBoundsReconcile() }
            setOnApplyWindowInsetsListener { v, insets ->
                scheduleOverlayBoundsReconcile()
                v.onApplyWindowInsets(insets)
            }
        }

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
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
            PixelFormat.TRANSLUCENT
        ).also {
            it.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
            applyCommonWindowAttrs(it)
        }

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
                        isDraggingMascot = true
                        setWindowFocusable(false)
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
                        isDraggingMascot = false
                        lastScreenMetrics = m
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
                                mascot.setDocked(false)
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
                    MotionEvent.ACTION_CANCEL -> {
                        isDraggingMascot = false
                        reconcileOverlayBounds()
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
                            lastScreenMetrics = m
                            saveMascotPosition(mLpRef.x, mLpRef.y)
                        }
                        return true
                    }
                    else -> return false
                }
            }
        })

        resizeHandle.setOnTouchListener(object : View.OnTouchListener {
            var startX = 0
            var startY = 0
            var startW = 0
            var startH = 0
            var touchStartX = 0f
            var touchStartY = 0f

            override fun onTouch(v: View?, event: MotionEvent): Boolean {
                val m = readScreenMetrics()
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        setWindowFocusable(false)
                        v?.parent?.requestDisallowInterceptTouchEvent(true)
                        isResizingBubble = true
                        resizeHandle.setDragging(true)
                        startX = bLp.x
                        startY = bLp.y
                        startW = bubble.width.takeIf { it > 0 } ?: bLp.width
                        startH = bubble.height.takeIf { it > 0 } ?: dp(MIN_BUBBLE_HEIGHT_DP)
                        touchStartX = event.rawX
                        touchStartY = event.rawY
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = (event.rawX - touchStartX).toInt()
                        val dy = (event.rawY - touchStartY).toInt()
                        val minW = dp(MIN_BUBBLE_WIDTH_DP)
                        val maxW = dp(MAX_BUBBLE_WIDTH_DP)
                        val minH = dp(MIN_BUBBLE_HEIGHT_DP)
                        val maxH = (m.screenH - m.safeTop - m.safeBottom).coerceAtLeast(dp(180))
                        val resized = OverlayPositionCalculator.computeResizedBubbleFromBottomLeft(
                            startX = startX,
                            startY = startY,
                            startW = startW,
                            startH = startH,
                            dx = dx,
                            dy = dy,
                            minW = minW,
                            maxW = maxW,
                            minH = minH,
                            maxH = maxH,
                            screenW = m.screenW,
                            screenH = m.screenH,
                            safeLeft = m.safeLeft,
                            safeTop = m.safeTop,
                            safeRight = m.safeRight,
                            safeBottom = m.safeBottom
                        )
                        bLp.x = resized.windowX
                        bLp.y = resized.windowY
                        bLp.width = resized.width
                        bLp.height = resized.height
                        savedBubbleWidthDp = (resized.width / density).toInt()
                        savedBubbleHeightDp = (resized.height / density).toInt()
                        syncBubbleHeightLayout()
                        bubbleBg.setTailCenterY((mLp.y + dp(MASCOT_SIZE_DP) / 2 - bLp.y).toFloat())
                        if (isBubbleAttached) {
                            runCatching { windowManager?.updateViewLayout(bubble, bLp) }
                        }
                        return true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        isResizingBubble = false
                        resizeHandle.setDragging(false)
                        if (savedBubbleWidthDp > 0 && savedBubbleHeightDp > 0) {
                            saveBubbleSize(savedBubbleWidthDp, savedBubbleHeightDp)
                        }
                        return true
                    }
                    else -> return false
                }
            }
        })

        bubble.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
            if (!isResizingBubble && isBubbleAttached && (bottom - top) != (oldBottom - oldTop)) {
                bubble.post {
                    if (!isResizingBubble && isBubbleAttached) {
                        repositionBubble(keepCurrentTop = true)
                    }
                }
            }
        }

        mascotView = mascot
        mascotParams = mLp
        bubbleContainer = bubble
        bubbleContentView = bubbleContent
        resizeHandleView = resizeHandle
        bubbleDrawable = bubbleBg
        bubbleParams = bLp
        headerDotView = dot
        headerLabelView = headerTv
        headerChevronView = headerChevron
        sessionDropdownView = dropdownCard
        sessionDropdownListContainer = ddListContainer
        stopBtnView = stopBtn
        statusView = status
        outputScrollView = outputScroll
        flexSpacerView = flexSpacer
        messagesContainer = msgContainer
        renderedMessages = emptyList()
        renderedMessageTextViews.clear()
        inputEditView = inputEdit
        voiceBtnView = voiceBtn
        sendBtnView = sendBtn
        approvalContainer = aprContainer
        approvalTitleView = aprTitle
        approvalSummaryView = aprSummary
        isDocked = false
        syncBubbleHeightLayout()
    }

    companion object {
        private const val PREFS_NAME = "pocket_agent_overlay_pos"
        private const val KEY_MASCOT_START_X = "mascot_start_x"
        private const val KEY_MASCOT_START_Y = "mascot_start_y"
        private const val KEY_BUBBLE_WIDTH_DP = "bubble_width_dp"
        private const val KEY_BUBBLE_HEIGHT_DP = "bubble_height_dp"
        private const val MASCOT_SIZE_DP = 56
        private const val BUBBLE_WIDTH_DP = 256
        private const val MIN_BUBBLE_WIDTH_DP = 210
        private const val MAX_BUBBLE_WIDTH_DP = 380
        private const val MIN_BUBBLE_HEIGHT_DP = 156
        private const val BUBBLE_GAP_DP = 4
        private const val OUTPUT_THROTTLE_MS = 60L
    }
}
