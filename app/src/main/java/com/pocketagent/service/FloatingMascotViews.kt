package com.pocketagent.service

import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewOutlineProvider
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * Visual expression state of the floating pixel cat-ear robot companion.
 */
enum class MascotState {
    /** Resting idle on screen (undocked 10s/30s/10s loop, docked sun-bask squint, or bubble-open glance). */
    IDLE,
    /** Executing a task: open pixel book in bottom-left + animated writing pen. */
    WORKING,
    /** Task completed: happy `^ ^` smiling face bouncing up & down for ~2.2s before returning to IDLE. */
    COMPLETED
}

/**
 * High-level phase inside the undocked idle loop (`10s 半眯眼 -> 30s 平眯眼 -> 10s 左/右上角看`).
 */
enum class IdlePhase {
    HALF_SQUINT,
    FLAT_SQUINT,
    CORNER_GAZE
}

/**
 * Pure animation frame calculation helpers for [PixelMascotAvatarView] (JVM-testable).
 */
object MascotAnimationMath {
    const val DEFAULT_CELEBRATION_DURATION_MS: Long = 2_200L
    const val IDLE_BLINK_CYCLE_MS: Long = 3_400L
    const val WORKING_BLINK_CYCLE_MS: Long = 4_400L
    const val WRITING_LOOP_MS: Long = 1_800L

    // Undocked idle loop timing: 10s half-squint -> 30s flat-squint -> 10s corner-gaze (50s total)
    const val IDLE_HALF_SQUINT_MS: Long = 10_000L
    const val IDLE_FLAT_SQUINT_MS: Long = 30_000L
    const val IDLE_CORNER_GAZE_MS: Long = 10_000L
    const val IDLE_CYCLE_TOTAL_MS: Long = IDLE_HALF_SQUINT_MS + IDLE_FLAT_SQUINT_MS + IDLE_CORNER_GAZE_MS
    const val IDLE_TRANSITION_MS: Long = 400L

    data class IdleExpressionFrame(
        val phase: IdlePhase,
        /** 0..1 strength of sleepy half-lidded eyelid + subtle glint (`▄ ▄`). */
        val halfFactor: Float,
        /** 0..1 strength of wide `2x2` eyes looking toward upper-left / upper-right corner. */
        val cornerOpenFactor: Float,
        /** Direction when [cornerOpenFactor] > 0 (`false` = upper-left, `true` = upper-right). */
        val cornerGlanceRight: Boolean,
        /** 0..1 quick playful blink curve during half-squint or corner-gaze. */
        val quickBlink: Float,
        /** Subtle head vertical offset in pixel-grid units during transitions. */
        val nuzzleDipUnits: Float
    )

    data class WritingFrame(
        val line1Ratio: Float,
        val line2Ratio: Float,
        val penTipX: Float,
        val penTipY: Float
    )

    fun smoothstep(t: Float): Float {
        val x = t.coerceIn(0f, 1f)
        return x * x * (3f - 2f * x)
    }

    /**
     * Computes the undocked idle expression loop:
     * - `[0s, 10s)`: 半眯眼 (`HALF_SQUINT`) with subtle mid-phase blink + 400ms fade to flat squint.
     * - `[10s, 40s)`: 平眯眼 (`FLAT_SQUINT`) calm resting squint + 400ms perk-up to corner gaze.
     * - `[40s, 50s)`: 往左/右上角看 (`CORNER_GAZE`) alternating left/right each cycle + 400ms ease back to half squint.
     */
    fun computeIdleExpression(elapsedMs: Long): IdleExpressionFrame {
        val safe = elapsedMs.coerceAtLeast(0L)
        val cycleIdx = safe / IDLE_CYCLE_TOTAL_MS
        val mod = safe % IDLE_CYCLE_TOTAL_MS
        val glanceRight = (cycleIdx % 2L) == 1L

        val flatStart = IDLE_HALF_SQUINT_MS
        val cornerStart = IDLE_HALF_SQUINT_MS + IDLE_FLAT_SQUINT_MS

        return when {
            mod < flatStart -> {
                val holdEnd = flatStart - IDLE_TRANSITION_MS
                if (mod < holdEnd) {
                    val blink = if (mod in 4_800L..4_980L) {
                        sin(((mod - 4_800L) / 180.0) * PI).toFloat().coerceIn(0f, 1f)
                    } else {
                        0f
                    }
                    IdleExpressionFrame(
                        phase = IdlePhase.HALF_SQUINT,
                        halfFactor = 1f,
                        cornerOpenFactor = 0f,
                        cornerGlanceRight = glanceRight,
                        quickBlink = blink,
                        nuzzleDipUnits = 0f
                    )
                } else {
                    val t = smoothstep((mod - holdEnd).toFloat() / IDLE_TRANSITION_MS.toFloat())
                    IdleExpressionFrame(
                        phase = IdlePhase.HALF_SQUINT,
                        halfFactor = 1f - t,
                        cornerOpenFactor = 0f,
                        cornerGlanceRight = glanceRight,
                        quickBlink = 0f,
                        nuzzleDipUnits = (sin(t * PI) * 0.24).toFloat()
                    )
                }
            }
            mod < cornerStart -> {
                val holdEnd = cornerStart - IDLE_TRANSITION_MS
                if (mod < holdEnd) {
                    IdleExpressionFrame(
                        phase = IdlePhase.FLAT_SQUINT,
                        halfFactor = 0f,
                        cornerOpenFactor = 0f,
                        cornerGlanceRight = glanceRight,
                        quickBlink = 0f,
                        nuzzleDipUnits = 0f
                    )
                } else {
                    val t = smoothstep((mod - holdEnd).toFloat() / IDLE_TRANSITION_MS.toFloat())
                    IdleExpressionFrame(
                        phase = IdlePhase.FLAT_SQUINT,
                        halfFactor = 0f,
                        cornerOpenFactor = t,
                        cornerGlanceRight = glanceRight,
                        quickBlink = 0f,
                        nuzzleDipUnits = -(sin(t * PI) * 0.30).toFloat()
                    )
                }
            }
            else -> {
                val holdEnd = IDLE_CYCLE_TOTAL_MS - IDLE_TRANSITION_MS
                if (mod < holdEnd) {
                    val inCorner = mod - cornerStart
                    val blink = if (inCorner in 4_800L..4_960L) 1f else 0f
                    IdleExpressionFrame(
                        phase = IdlePhase.CORNER_GAZE,
                        halfFactor = 0f,
                        cornerOpenFactor = 1f,
                        cornerGlanceRight = glanceRight,
                        quickBlink = blink,
                        nuzzleDipUnits = 0f
                    )
                } else {
                    val t = smoothstep((mod - holdEnd).toFloat() / IDLE_TRANSITION_MS.toFloat())
                    IdleExpressionFrame(
                        phase = IdlePhase.CORNER_GAZE,
                        halfFactor = t,
                        cornerOpenFactor = 1f - t,
                        cornerGlanceRight = glanceRight,
                        quickBlink = 0f,
                        nuzzleDipUnits = (sin(t * PI) * 0.24).toFloat()
                    )
                }
            }
        }
    }

    /** Natural idle blink rhythm: single blink normally, cute double-blink every 3rd cycle. */
    fun isIdleBlinking(elapsedMs: Long): Boolean {
        if (elapsedMs < 0L) return false
        val cycleIdx = elapsedMs / IDLE_BLINK_CYCLE_MS
        val mod = elapsedMs % IDLE_BLINK_CYCLE_MS
        return if (cycleIdx % 3L == 2L) {
            (mod in 2_840L..2_960L) || (mod in 3_060L..3_180L)
        } else {
            mod in 2_920L..3_070L
        }
    }

    /** Occasional focused blink while reading/writing during a task. */
    fun isWorkingBlinking(elapsedMs: Long): Boolean {
        if (elapsedMs < 0L) return false
        val mod = elapsedMs % WORKING_BLINK_CYCLE_MS
        return mod in 4_180L..4_300L
    }

    /**
     * Computes progressive line fill on the open right book page plus scribbling pen-tip position
     * in the 24x24 logical pixel grid.
     */
    fun computeWritingFrame(elapsedMs: Long): WritingFrame {
        val safeElapsed = elapsedMs.coerceAtLeast(0L)
        val loopT = (safeElapsed % WRITING_LOOP_MS).toFloat() / WRITING_LOOP_MS.toFloat()
        val scribbleY = (sin(safeElapsed / 1000.0 * 26.0) * 0.36).toFloat()
        val scribbleX = (cos(safeElapsed / 1000.0 * 18.0) * 0.14).toFloat()

        return when {
            loopT < 0.44f -> {
                val p = (loopT / 0.44f).coerceIn(0f, 1f)
                WritingFrame(
                    line1Ratio = p,
                    line2Ratio = 0f,
                    penTipX = 7.3f + p * 2.9f + scribbleX,
                    penTipY = 16.4f + scribbleY
                )
            }
            loopT < 0.88f -> {
                val p = ((loopT - 0.44f) / 0.44f).coerceIn(0f, 1f)
                WritingFrame(
                    line1Ratio = 1f,
                    line2Ratio = p,
                    penTipX = 7.3f + p * 2.7f + scribbleX,
                    penTipY = 17.6f + scribbleY
                )
            }
            else -> {
                val lift = ((loopT - 0.88f) / 0.12f).coerceIn(0f, 1f)
                WritingFrame(
                    line1Ratio = 1f - lift * 0.6f,
                    line2Ratio = 1f - lift * 0.6f,
                    penTipX = 10.0f - lift * 2.6f,
                    penTipY = 17.6f - sin(lift * PI).toFloat() * 1.1f - lift * 1.2f
                )
            }
        }
    }

    /**
     * Upbeat vertical bounce offset (in pixels, negative = upward hop) during the ~2.2s celebration.
     */
    fun celebrationBounceOffsetPx(
        celebrationElapsedMs: Long,
        durationMs: Long = DEFAULT_CELEBRATION_DURATION_MS,
        density: Float
    ): Float {
        if (durationMs <= 0L || celebrationElapsedMs <= 0L) return 0f
        val progress = (celebrationElapsedMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
        val hop = abs(sin(progress * PI * 4.0)).toFloat()
        val damping = if (progress > 0.82f) {
            ((1f - progress) / 0.18f).coerceIn(0f, 1f)
        } else {
            1f
        }
        return -hop * 3.0f * density * damping
    }

    fun shouldFinishCelebration(
        celebrationElapsedMs: Long,
        durationMs: Long = DEFAULT_CELEBRATION_DURATION_MS
    ): Boolean = celebrationElapsedMs >= durationMs
}

/**
 * Rounded speech bubble with a smooth right-pointing pointer tail facing the mascot avatar.
 */
class SpeechBubbleDrawable(
    private val density: Float,
    private var approvalMode: Boolean = false
) : Drawable() {

    private val cornerRadius = 18f * density
    private val tailWidth = 6f * density
    private val tailHalfHeight = 5.5f * density
    private val strokeWidth = 1f * density

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#F71D1C1A")
    }

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = this@SpeechBubbleDrawable.strokeWidth
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
        color = Color.parseColor("#66D97757")
    }

    private val bubblePath = Path()
    private var customTailCenterY: Float? = null
    private var tailOnRight: Boolean = true

    fun setTailCenterY(yPx: Float?) {
        if (customTailCenterY == yPx) return
        customTailCenterY = yPx
        invalidateSelf()
    }

    fun setTailSide(onRight: Boolean) {
        if (tailOnRight == onRight) return
        tailOnRight = onRight
        invalidateSelf()
    }

    fun setApprovalMode(approval: Boolean) {
        if (approvalMode == approval) return
        approvalMode = approval
        strokePaint.color = if (approval) {
            Color.parseColor("#DDF59E0B")
        } else {
            Color.parseColor("#66D97757")
        }
        invalidateSelf()
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.isEmpty) return

        val halfStroke = strokeWidth / 2f
        val left = if (tailOnRight) b.left + halfStroke else b.left + tailWidth + halfStroke
        val right = if (tailOnRight) {
            (b.right - tailWidth - halfStroke).coerceAtLeast(left + cornerRadius * 2f)
        } else {
            (b.right - halfStroke).coerceAtLeast(left + cornerRadius * 2f)
        }
        val top = b.top + halfStroke
        val bottom = (b.bottom - halfStroke).coerceAtLeast(top + cornerRadius * 2f)
        val r = cornerRadius.coerceAtMost((bottom - top) / 2f).coerceAtMost((right - left) / 2f)
        val centerY = (customTailCenterY ?: ((top + bottom) / 2f))
            .coerceIn(top + r + tailHalfHeight, (bottom - r - tailHalfHeight).coerceAtLeast(top + r + tailHalfHeight))

        bubblePath.reset()
        if (tailOnRight) {
            val tailTipX = b.right - halfStroke
            bubblePath.moveTo(left + r, top)
            bubblePath.lineTo(right - r, top)
            bubblePath.quadTo(right, top, right, top + r)
            bubblePath.lineTo(right, (centerY - tailHalfHeight).coerceAtLeast(top + r))
            bubblePath.lineTo(tailTipX, centerY)
            bubblePath.lineTo(right, (centerY + tailHalfHeight).coerceAtMost(bottom - r))
            bubblePath.lineTo(right, bottom - r)
            bubblePath.quadTo(right, bottom, right - r, bottom)
            bubblePath.lineTo(left + r, bottom)
            bubblePath.quadTo(left, bottom, left, bottom - r)
            bubblePath.lineTo(left, top + r)
            bubblePath.quadTo(left, top, left + r, top)
        } else {
            val tailTipX = b.left + halfStroke
            bubblePath.moveTo(left + r, top)
            bubblePath.lineTo(right - r, top)
            bubblePath.quadTo(right, top, right, top + r)
            bubblePath.lineTo(right, bottom - r)
            bubblePath.quadTo(right, bottom, right - r, bottom)
            bubblePath.lineTo(left + r, bottom)
            bubblePath.quadTo(left, bottom, left, bottom - r)
            bubblePath.lineTo(left, (centerY + tailHalfHeight).coerceAtMost(bottom - r))
            bubblePath.lineTo(tailTipX, centerY)
            bubblePath.lineTo(left, (centerY - tailHalfHeight).coerceAtLeast(top + r))
            bubblePath.lineTo(left, top + r)
            bubblePath.quadTo(left, top, left + r, top)
        }
        bubblePath.close()

        canvas.drawPath(bubblePath, fillPaint)
        canvas.drawPath(bubblePath, strokePaint)
    }

    override fun getPadding(padding: Rect): Boolean {
        padding.set(0, 0, 0, 0)
        return false
    }

    override fun setAlpha(alpha: Int) {
        fillPaint.alpha = alpha
        strokePaint.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        fillPaint.colorFilter = colorFilter
        strokePaint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

/**
 * Circular floating badge rendering the cute pixel cat-ear robot companion with 3 animated states:
 * - [MascotState.IDLE]: dark charcoal badge + big glowing coral eyes with natural periodic blinking.
 * - [MascotState.WORKING]: open pixel book in the bottom-left + animated writing pen scribbling continuously.
 * - [MascotState.COMPLETED]: coral badge + happy `^ ^` smiling face bouncing happily for ~2.2s, then returns to IDLE.
 */
class PixelMascotAvatarView(context: Context) : View(context) {

    private val density = context.resources.displayMetrics.density
    private val frameHandler = Handler(Looper.getMainLooper())
    private var animating = false
    private var mascotState: MascotState = MascotState.IDLE
    private var approvalAlert = false
    private var isDockedToEdge = false
    private var isBubbleOpen = false
    private var bubbleGlanceRight = false
    private var dockBlend = 0f
    private var bubbleOpenBlend = 0f
    private var lastFrameMs = 0L
    private var animStartMs = 0L
    private var celebrationStartMs = 0L
    private var celebrationDurationMs = MascotAnimationMath.DEFAULT_CELEBRATION_DURATION_MS

    private val badgeFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#FF1E1D1B")
    }
    private val badgeInnerHighlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
        color = Color.parseColor("#24FFFFFF")
    }
    private val badgeRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.8f * density
        color = Color.parseColor("#CCD97757")
    }
    private val dotBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#F51E1D1B")
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#D97757")
    }
    private val pixelPaint = Paint().apply {
        isAntiAlias = false
        style = Paint.Style.FILL
    }
    private val clipPath = Path()
    private val ovalRect = RectF()

    // Unified PocketAgent pixel cat palette
    private val darkBgColor = Color.parseColor("#FF1E1D1B")
    private val happyBgColor = Color.parseColor("#FFD97757")
    private val happyBandTopColor = Color.parseColor("#FFDF8162")
    private val happyBandBottomColor = Color.parseColor("#FFCC6A4B")
    private val creamColor = Color.parseColor("#FFFAF9F5")
    private val earBudColor = Color.parseColor("#FFEDE8DC")
    private val bevelColor = Color.parseColor("#FFE4DEC9")
    private val visorColor = Color.parseColor("#FF1F1E1D")
    private val coralColor = Color.parseColor("#FFD97757")
    private val coralBrightColor = Color.parseColor("#FFEB8B6B")
    private val blushColor = Color.parseColor("#FFF4A3AE")
    private val sleepyLidColor = Color.parseColor("#FF33312E")

    // Working prop palette (book & pixel pen)
    private val bookOutlineColor = Color.parseColor("#FF4B2418")
    private val bookCoverColor = Color.parseColor("#FFC46243")
    private val pageLeftColor = Color.parseColor("#FFFAF9F5")
    private val pageRightColor = Color.parseColor("#FFF0EBE0")
    private val spineColor = Color.parseColor("#FFC9BFB0")
    private val inkMutedColor = Color.parseColor("#FF8C8375")
    private val penOutlineColor = Color.parseColor("#FF1A1917")
    private val penWoodColor = Color.parseColor("#FFF3CFA4")
    private val penBarrelColor = Color.parseColor("#FFF2A65A")
    private val penHighlightColor = Color.parseColor("#FFFFE0B5")
    private val penFerruleColor = Color.parseColor("#FFE4DEC9")

    private val frameRunnable = object : Runnable {
        override fun run() {
            if (!animating) return
            val now = SystemClock.uptimeMillis()
            if (mascotState == MascotState.COMPLETED &&
                MascotAnimationMath.shouldFinishCelebration(now - celebrationStartMs, celebrationDurationMs)
            ) {
                mascotState = MascotState.IDLE
                updateRingAndDotColors()
            }
            invalidate()
            frameHandler.postDelayed(this, 33L)
        }
    }

    init {
        elevation = 8f * density
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                val inset = (3f * density).toInt()
                outline.setOval(inset, inset, view.width - inset, view.height - inset)
            }
        }
        clipToOutline = false
        updateRingAndDotColors()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val desired = (56f * density).toInt()
        setMeasuredDimension(
            resolveSize(desired, widthMeasureSpec),
            resolveSize(desired, heightMeasureSpec)
        )
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        startAnimation()
    }

    override fun onDetachedFromWindow() {
        stopAnimation()
        super.onDetachedFromWindow()
    }

    var onConfigChangedCallback: (() -> Unit)? = null

    override fun onConfigurationChanged(newConfig: Configuration?) {
        super.onConfigurationChanged(newConfig)
        onConfigChangedCallback?.invoke()
    }

    fun getMascotState(): MascotState = mascotState

    fun setMascotState(state: MascotState) {
        if (state == MascotState.COMPLETED) {
            triggerCompletedCelebration()
            return
        }
        if (mascotState == state) return
        mascotState = state
        updateRingAndDotColors()
        invalidate()
    }

    /**
     * Switches to the joyful `^ ^` smiling face bouncing up & down for [durationMs] (~2.2s),
     * then automatically returns to [MascotState.IDLE].
     */
    fun triggerCompletedCelebration(durationMs: Long = MascotAnimationMath.DEFAULT_CELEBRATION_DURATION_MS) {
        mascotState = MascotState.COMPLETED
        celebrationStartMs = SystemClock.uptimeMillis()
        celebrationDurationMs = durationMs.coerceAtLeast(500L)
        updateRingAndDotColors()
        invalidate()
    }

    /** Legacy compatibility wrapper mapped to [MascotState.WORKING] / [MascotState.IDLE]. */
    fun setSpeaking(speaking: Boolean) {
        if (speaking) {
            setMascotState(MascotState.WORKING)
        } else if (mascotState == MascotState.WORKING) {
            setMascotState(MascotState.IDLE)
        }
    }

    fun setApprovalAlert(alert: Boolean) {
        if (approvalAlert == alert) return
        approvalAlert = alert
        updateRingAndDotColors()
        invalidate()
    }

    /**
     * Marks whether the mascot is tucked against the side screen edge.
     * When docked in [MascotState.IDLE], smoothly displays the cozy sun-basking squint (`︶ ︶`).
     */
    fun setDocked(docked: Boolean) {
        if (isDockedToEdge == docked) return
        isDockedToEdge = docked
        invalidate()
    }

    /**
     * Marks whether the floating speech bubble is currently expanded and which side it sits on.
     * When expanded in [MascotState.IDLE], smoothly opens `2x2` eyes and glances toward the bubble.
     */
    fun setBubbleOpen(open: Boolean, glanceRight: Boolean = bubbleGlanceRight) {
        if (isBubbleOpen == open && (!open || bubbleGlanceRight == glanceRight)) return
        isBubbleOpen = open
        if (open) {
            bubbleGlanceRight = glanceRight
            dockBlend = 0f
        }
        invalidate()
    }

    private fun updateRingAndDotColors() {
        when {
            approvalAlert -> {
                badgeRingPaint.color = Color.parseColor("#FFF59E0B")
                dotPaint.color = Color.parseColor("#FFF59E0B")
            }
            mascotState == MascotState.COMPLETED -> {
                badgeRingPaint.color = Color.parseColor("#FFF6E4DA")
                dotPaint.color = Color.parseColor("#FFFAF9F5")
            }
            mascotState == MascotState.WORKING -> {
                badgeRingPaint.color = Color.parseColor("#E6D97757")
                dotPaint.color = Color.parseColor("#FFD97757")
            }
            else -> {
                badgeRingPaint.color = Color.parseColor("#B8D97757")
                dotPaint.color = Color.parseColor("#FFD97757")
            }
        }
    }

    fun startAnimation() {
        if (animating) return
        animating = true
        val now = SystemClock.uptimeMillis()
        animStartMs = now
        lastFrameMs = now
        frameHandler.removeCallbacks(frameRunnable)
        frameHandler.post(frameRunnable)
    }

    fun stopAnimation() {
        animating = false
        frameHandler.removeCallbacks(frameRunnable)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val now = SystemClock.uptimeMillis()
        val dtMs = if (lastFrameMs > 0L) (now - lastFrameMs).coerceIn(0L, 64L) else 33L
        lastFrameMs = now
        val elapsed = (now - animStartMs).coerceAtLeast(0L)
        val phase = elapsed / 1000.0
        val state = mascotState

        // Advance smooth blend weights for bubble-open glance (180ms) and side-edge docked sun-bask (280ms)
        val targetBubble = if (state == MascotState.IDLE && isBubbleOpen) 1f else 0f
        val bubbleStep = dtMs / 180f
        bubbleOpenBlend = when {
            bubbleOpenBlend < targetBubble -> (bubbleOpenBlend + bubbleStep).coerceAtMost(targetBubble)
            bubbleOpenBlend > targetBubble -> (bubbleOpenBlend - bubbleStep).coerceAtLeast(targetBubble)
            else -> bubbleOpenBlend
        }

        val targetDock = if (state == MascotState.IDLE && isDockedToEdge && !isBubbleOpen) 1f else 0f
        val dockStep = dtMs / 280f
        dockBlend = when {
            dockBlend < targetDock -> (dockBlend + dockStep).coerceAtMost(targetDock)
            dockBlend > targetDock -> (dockBlend - dockStep).coerceAtLeast(targetDock)
            else -> dockBlend
        }

        val cx = w / 2f
        val cy = h / 2f
        val ringPad = 2.8f * density
        val radius = (minOf(w, h) / 2f - ringPad).coerceAtLeast(10f)

        // Badge background
        badgeFillPaint.color = if (state == MascotState.COMPLETED) happyBgColor else darkBgColor
        canvas.drawCircle(cx, cy, radius, badgeFillPaint)

        // Clip pixel scene cleanly inside the circular badge
        canvas.save()
        clipPath.reset()
        ovalRect.set(
            cx - radius + 1.2f * density,
            cy - radius + 1.2f * density,
            cx + radius - 1.2f * density,
            cy + radius - 1.2f * density
        )
        clipPath.addOval(ovalRect, Path.Direction.CW)
        canvas.clipPath(clipPath)

        // Logical 24x24 pixel grid sized generously inside the 56dp circle
        val gridSpan = radius * 1.94f
        val u = gridSpan / 24f
        val baseOx = cx - gridSpan / 2f
        val baseOy = cy - gridSpan / 2f

        // Subtle pixel bands on coral celebration backdrop (matches uploaded reference)
        if (state == MascotState.COMPLETED) {
            pixelPaint.color = happyBandTopColor
            canvas.drawRect(baseOx - 4f, baseOy - 4f, baseOx + gridSpan + 4f, baseOy + 5.5f * u, pixelPaint)
            pixelPaint.color = happyBandBottomColor
            canvas.drawRect(baseOx - 4f, baseOy + 18.5f * u, baseOx + gridSpan + 4f, baseOy + gridSpan + 4f, pixelPaint)
        }

        val idleExpr = if (state == MascotState.IDLE) MascotAnimationMath.computeIdleExpression(elapsed) else null
        val smoothBubble = MascotAnimationMath.smoothstep(bubbleOpenBlend)
        val smoothDock = MascotAnimationMath.smoothstep(dockBlend)

        val headBobY = when (state) {
            MascotState.IDLE -> {
                val breathe = (sin(phase * 2.0) * 0.50 * density).toFloat()
                val nuzzle = (idleExpr?.nuzzleDipUnits ?: 0f) * u * (1f - smoothBubble) * (1f - smoothDock)
                val dockDip = (sin(smoothDock * PI) * 0.35 * u).toFloat()
                val openPop = -(sin(smoothBubble * PI) * 0.42 * u).toFloat()
                breathe + nuzzle + dockDip + openPop
            }
            MascotState.WORKING -> (-1.15f * u) + (sin(phase * 4.2) * 0.45 * density).toFloat()
            MascotState.COMPLETED -> MascotAnimationMath.celebrationBounceOffsetPx(
                celebrationElapsedMs = (now - celebrationStartMs).coerceAtLeast(0L),
                durationMs = celebrationDurationMs,
                density = density
            )
        }
        val headShiftX = if (state == MascotState.WORKING) 0.55f * u else 0f

        fun drawPxAlpha(
            x: Float,
            y: Float,
            spanW: Float,
            spanH: Float,
            color: Int,
            alpha: Float = 1f,
            ox: Float = baseOx + headShiftX,
            oy: Float = baseOy + headBobY
        ) {
            if (alpha <= 0.01f) return
            pixelPaint.color = color
            pixelPaint.alpha = (alpha.coerceIn(0f, 1f) * 255f).toInt()
            canvas.drawRect(
                ox + x * u,
                oy + y * u,
                ox + (x + spanW) * u + 0.4f,
                oy + (y + spanH) * u + 0.4f,
                pixelPaint
            )
            pixelPaint.alpha = 255
        }

        fun drawPx(
            x: Float,
            y: Float,
            spanW: Float,
            spanH: Float,
            color: Int,
            ox: Float = baseOx + headShiftX,
            oy: Float = baseOy + headBobY
        ) = drawPxAlpha(x, y, spanW, spanH, color, 1f, ox, oy)

        when (state) {
            MascotState.COMPLETED -> {
                // Uploaded reference smiling face (`^ ^` eyes, side ear-buds, blush, coral smile)
                drawHappyCatFace(::drawPx, elapsed)
            }
            MascotState.IDLE -> {
                val expr = idleExpr ?: MascotAnimationMath.computeIdleExpression(elapsed)
                val openBlink = MascotAnimationMath.isIdleBlinking(elapsed)
                drawIdleCatHead(
                    drawPx = ::drawPxAlpha,
                    expr = expr,
                    dockSmooth = smoothDock,
                    bubbleOpenSmooth = smoothBubble,
                    bubbleGlanceRight = bubbleGlanceRight,
                    openBlink = openBlink
                )
            }
            MascotState.WORKING -> {
                val blinking = MascotAnimationMath.isWorkingBlinking(elapsed)
                drawWorkingCatHead(::drawPx, blinking = blinking)
                // Draw open pixel book in bottom-left + animated writing pen on unshifted badge frame
                val writeFrame = MascotAnimationMath.computeWritingFrame(elapsed)
                drawWorkingBookAndPen(
                    drawAbsPx = { x, y, sw, sh, c -> drawPx(x, y, sw, sh, c, baseOx, baseOy) },
                    frame = writeFrame
                )
            }
        }

        canvas.restore()

        // Inner highlight & outer badge ring
        canvas.drawCircle(cx, cy, radius - 1.4f * density, badgeInnerHighlightPaint)
        canvas.drawCircle(cx, cy, radius, badgeRingPaint)

        // Pulsing status dot shown only while actively working or awaiting approval
        if (state == MascotState.WORKING || approvalAlert) {
            val dotPulse = 0.84f + 0.16f * sin(phase * 6.5).toFloat()
            val dotAngle = Math.toRadians(42.0)
            val dotCx = cx + (radius * cos(dotAngle)).toFloat()
            val dotCy = cy + (radius * sin(dotAngle)).toFloat()
            val dotRadius = 3.5f * density
            canvas.drawCircle(dotCx, dotCy, dotRadius + 1.5f * density, dotBgPaint)
            canvas.drawCircle(dotCx, dotCy, dotRadius * dotPulse, dotPaint)
        }
    }

    private fun drawBaseCatShell(drawPx: (Float, Float, Float, Float, Int, Float) -> Unit) {
        // Stepped pixel cat ears
        drawPx(6f, 5f, 1f, 1f, creamColor, 1f)
        drawPx(6f, 6f, 2f, 1f, creamColor, 1f)
        drawPx(6f, 7f, 3f, 2f, creamColor, 1f)
        drawPx(17f, 5f, 1f, 1f, creamColor, 1f)
        drawPx(16f, 6f, 2f, 1f, creamColor, 1f)
        drawPx(15f, 7f, 3f, 2f, creamColor, 1f)

        // Main head shell + warm bottom bevel
        drawPx(6f, 8f, 12f, 1f, creamColor, 1f)
        drawPx(5f, 9f, 14f, 9f, creamColor, 1f)
        drawPx(6f, 18f, 12f, 1f, bevelColor, 1f)

        // Coral inner-ear pixels
        drawPx(7f, 7f, 1f, 1f, coralColor, 1f)
        drawPx(16f, 7f, 1f, 1f, coralColor, 1f)

        // Dark charcoal visor screen
        drawPx(7f, 10f, 10f, 7f, visorColor, 1f)
    }

    /**
     * Draws IDLE cat head with smooth transitions between:
     * - Docked side-edge sun-basking squint (`︶ ︶`)
     * - Bubble-open wide eyes glancing toward the bubble (LEFT or RIGHT)
     * - Undocked 50s idle loop: 10s 半眯眼 -> 30s 平眯眼 -> 10s 往左/右上角看
     */
    private fun drawIdleCatHead(
        drawPx: (Float, Float, Float, Float, Int, Float) -> Unit,
        expr: MascotAnimationMath.IdleExpressionFrame,
        dockSmooth: Float,
        bubbleOpenSmooth: Float,
        bubbleGlanceRight: Boolean,
        openBlink: Boolean
    ) {
        drawBaseCatShell(drawPx)

        val effectiveOpen = maxOf(bubbleOpenSmooth, expr.cornerOpenFactor * (1f - dockSmooth))
        val glanceRight = if (bubbleOpenSmooth > 0.05f) bubbleGlanceRight else expr.cornerGlanceRight
        val isBlinkingOpen = if (bubbleOpenSmooth > 0.85f) {
            openBlink
        } else {
            expr.cornerOpenFactor > 0.85f && expr.quickBlink > 0.5f
        }

        when {
            dockSmooth > 0.02f -> {
                // Smoothly morph into cozy sun-basking U-squint (`︶ ︶`) when docked to side edge
                val lCenterX = 8f + dockSmooth
                val lCenterW = 2f - dockSmooth
                val rCenterX = 14f
                val rCenterW = 2f - dockSmooth
                drawPx(lCenterX, 12f, lCenterW, 1f, coralBrightColor, 1f)
                drawPx(rCenterX, 12f, rCenterW, 1f, coralBrightColor, 1f)

                val cornerY = 12f - dockSmooth
                drawPx(8f, cornerY, 1f, 1f, coralColor, dockSmooth)
                drawPx(10f, cornerY, 1f, 1f, coralColor, dockSmooth)
                drawPx(13f, cornerY, 1f, 1f, coralColor, dockSmooth)
                drawPx(15f, cornerY, 1f, 1f, coralColor, dockSmooth)
            }
            effectiveOpen > 0.02f -> {
                // Smoothly open eyes (1u -> 2u) and glance toward bubble or upper-left/right corner
                if (isBlinkingOpen) {
                    drawPx(8f, 12f, 2f, 0.85f, coralBrightColor, 1f)
                    drawPx(14f, 12f, 2f, 0.85f, coralBrightColor, 1f)
                } else {
                    val eyeH = 1f + effectiveOpen
                    val eyeY = 12f - effectiveOpen
                    drawPx(8f, eyeY, 2f, eyeH, coralColor, 1f)
                    drawPx(14f, eyeY, 2f, eyeH, coralColor, 1f)
                    val gx = if (glanceRight) 1f else 0f
                    val glintAlpha = ((effectiveOpen - 0.25f) / 0.75f).coerceIn(0f, 1f)
                    drawPx(8f + gx, eyeY, 1f, minOf(1f, eyeH), creamColor, glintAlpha)
                    drawPx(14f + gx, eyeY, 1f, minOf(1f, eyeH), creamColor, glintAlpha)
                }
                // Fade out half-squint lid during corner -> half-squint return transition
                val halfFade = expr.halfFactor * (1f - bubbleOpenSmooth)
                if (halfFade > 0.02f) {
                    drawPx(7.8f, 11.4f, 2.4f, 0.55f, sleepyLidColor, halfFade)
                    drawPx(13.8f, 11.4f, 2.4f, 0.55f, sleepyLidColor, halfFade)
                }
            }
            else -> {
                // Smooth blend between 半眯眼 (`▄ ▄`) and 平眯眼 (`— —`)
                val half = expr.halfFactor * (1f - expr.quickBlink)
                val barH = 1f - expr.quickBlink * 0.35f
                val barY = 12f + expr.quickBlink * 0.20f
                val barColor = if (half > 0.5f) coralColor else coralBrightColor
                drawPx(8f, barY, 2f, barH, barColor, 1f)
                drawPx(14f, barY, 2f, barH, barColor, 1f)

                if (half > 0.02f) {
                    val lidY = 11.9f - half * 0.5f
                    drawPx(7.8f, lidY, 2.4f, 0.55f, sleepyLidColor, half)
                    drawPx(13.8f, lidY, 2.4f, 0.55f, sleepyLidColor, half)
                    drawPx(8.5f, 12f, 1f, 0.55f, creamColor, half)
                    drawPx(14.5f, 12f, 1f, 0.55f, creamColor, half)
                }
            }
        }

        // Soft pink blush cheeks + coral smile
        drawPx(7f, 14f, 1f, 1f, blushColor, 1f)
        drawPx(16f, 14f, 1f, 1f, blushColor, 1f)
        drawPx(11f, 14f, 2f, 1f, coralBrightColor, 1f)
    }

    /**
     * Draws WORKING cat head looking down-left toward the open pixel book & writing pen.
     */
    private fun drawWorkingCatHead(
        drawPx: (Float, Float, Float, Float, Int) -> Unit,
        blinking: Boolean
    ) {
        drawBaseCatShell { x, y, sw, sh, c, _ -> drawPx(x, y, sw, sh, c) }

        val eyeDx = -0.45f
        val eyeDy = 0.55f
        if (blinking) {
            drawPx(8f + eyeDx, 12f + eyeDy, 2f, 0.85f, coralBrightColor)
            drawPx(14f + eyeDx, 12f + eyeDy, 2f, 0.85f, coralBrightColor)
        } else {
            drawPx(8f + eyeDx, 11f + eyeDy, 2f, 2f, coralColor)
            drawPx(14f + eyeDx, 11f + eyeDy, 2f, 2f, coralColor)
            drawPx(8f + eyeDx, 11.7f + eyeDy, 0.95f, 0.95f, creamColor)
            drawPx(14f + eyeDx, 11.7f + eyeDy, 0.95f, 0.95f, creamColor)
        }

        drawPx(7f, 14f, 1f, 1f, blushColor)
        drawPx(16f, 14f, 1f, 1f, blushColor)
        drawPx(11.1f, 14.1f, 1.6f, 0.9f, coralBrightColor)
    }

    /**
     * Draws the happy `^ ^` smiling face matching the user's selected celebration expression.
     */
    private fun drawHappyCatFace(
        drawPx: (Float, Float, Float, Float, Int) -> Unit,
        elapsedMs: Long
    ) {
        // Cat ears with coral inner-ear pixels
        drawPx(6f, 6f, 1f, 1f, creamColor)
        drawPx(6f, 7f, 2f, 1f, creamColor)
        drawPx(6f, 8f, 3f, 1f, creamColor)
        drawPx(7f, 8f, 1f, 1f, coralColor)

        drawPx(17f, 6f, 1f, 1f, creamColor)
        drawPx(16f, 7f, 2f, 1f, creamColor)
        drawPx(15f, 8f, 3f, 1f, creamColor)
        drawPx(16f, 8f, 1f, 1f, coralColor)

        // Cream pixel rounded-square head + warm bevel + side ear-buds
        drawPx(6f, 9f, 12f, 9f, creamColor)
        drawPx(5f, 10f, 14f, 7f, creamColor)
        drawPx(6f, 17f, 12f, 1f, bevelColor)
        drawPx(4f, 12f, 1f, 3f, earBudColor)
        drawPx(19f, 12f, 1f, 3f, earBudColor)

        // Dark charcoal visor screen
        drawPx(7f, 10f, 10f, 6f, visorColor)

        // Glowing coral `^ ^` happy arched eyes
        drawPx(9f, 11f, 1f, 1f, coralBrightColor)
        drawPx(8f, 12f, 1f, 1f, coralColor)
        drawPx(10f, 12f, 1f, 1f, coralColor)

        drawPx(14f, 11f, 1f, 1f, coralBrightColor)
        drawPx(13f, 12f, 1f, 1f, coralColor)
        drawPx(15f, 12f, 1f, 1f, coralColor)

        // Pink blush dots + coral pixel smile
        drawPx(8f, 14f, 1f, 1f, blushColor)
        drawPx(15f, 14f, 1f, 1f, blushColor)
        drawPx(11f, 14f, 2f, 1f, coralBrightColor)

        // Tiny twinkling festive pixel sparkles
        val twinkle = ((elapsedMs / 220L) % 2L) == 0L
        if (twinkle) {
            drawPx(3.6f, 6.2f, 1f, 1f, creamColor)
            drawPx(19.6f, 7.6f, 0.9f, 0.9f, creamColor)
        } else {
            drawPx(4.2f, 8.2f, 0.9f, 0.9f, creamColor)
            drawPx(19.0f, 5.6f, 1f, 1f, creamColor)
        }
    }

    /**
     * Draws an open pixel book tucked in the bottom-left and an animated pixel pencil writing on it.
     */
    private fun drawWorkingBookAndPen(
        drawAbsPx: (Float, Float, Float, Float, Int) -> Unit,
        frame: MascotAnimationMath.WritingFrame
    ) {
        // 1. Open pixel book in bottom-left (x: 2.0..11.4, y: 15.0..20.8) with dark crisp outline
        drawAbsPx(1.8f, 15.0f, 9.8f, 5.8f, bookOutlineColor)
        // Terracotta book cover bottom & sides
        drawAbsPx(2.2f, 15.6f, 9.0f, 4.8f, bookCoverColor)
        // Left & right open pages
        drawAbsPx(2.6f, 15.4f, 3.7f, 4.1f, pageLeftColor)
        drawAbsPx(6.3f, 15.8f, 0.8f, 4.1f, spineColor)
        drawAbsPx(7.1f, 15.4f, 3.7f, 4.1f, pageRightColor)

        // Written ink lines on left page
        drawAbsPx(3.2f, 16.3f, 2.5f, 0.55f, inkMutedColor)
        drawAbsPx(3.2f, 17.4f, 2.2f, 0.55f, inkMutedColor)
        drawAbsPx(3.2f, 18.5f, 1.9f, 0.55f, inkMutedColor)

        // Progressively written lines on right page
        if (frame.line1Ratio > 0.04f) {
            drawAbsPx(7.5f, 16.3f, 2.8f * frame.line1Ratio, 0.6f, coralColor)
        }
        if (frame.line2Ratio > 0.04f) {
            drawAbsPx(7.5f, 17.5f, 2.6f * frame.line2Ratio, 0.6f, inkMutedColor)
        }

        // 2. Animated pixel pen angled up-right from the active ink tip
        val tx = frame.penTipX
        val ty = frame.penTipY
        // Subtle dark drop shadow behind pen shaft for crisp legibility over cream/dark areas
        drawAbsPx(tx + 0.1f, ty + 0.35f, 1.0f, 1.0f, penOutlineColor)
        drawAbsPx(tx + 0.9f, ty - 0.45f, 1.35f, 1.35f, penOutlineColor)
        drawAbsPx(tx + 1.8f, ty - 1.35f, 1.45f, 1.45f, penOutlineColor)
        drawAbsPx(tx + 2.7f, ty - 2.25f, 1.45f, 1.45f, penOutlineColor)
        drawAbsPx(tx + 3.6f, ty - 3.15f, 1.45f, 1.45f, penOutlineColor)
        drawAbsPx(tx + 4.4f, ty - 3.95f, 1.35f, 1.35f, penOutlineColor)

        // Nib + wooden cone
        drawAbsPx(tx, ty, 0.9f, 0.9f, penOutlineColor)
        drawAbsPx(tx + 0.7f, ty - 0.75f, 1.1f, 1.1f, penWoodColor)

        // Stepped golden-coral pencil barrel + top highlight
        drawAbsPx(tx + 1.5f, ty - 1.6f, 1.3f, 1.3f, penBarrelColor)
        drawAbsPx(tx + 1.5f, ty - 1.6f, 0.65f, 0.65f, penHighlightColor)

        drawAbsPx(tx + 2.4f, ty - 2.5f, 1.3f, 1.3f, penBarrelColor)
        drawAbsPx(tx + 2.4f, ty - 2.5f, 0.65f, 0.65f, penHighlightColor)

        drawAbsPx(tx + 3.3f, ty - 3.4f, 1.3f, 1.3f, penBarrelColor)
        drawAbsPx(tx + 3.3f, ty - 3.4f, 0.65f, 0.65f, penHighlightColor)

        // Ferrule + pink pixel eraser cap
        drawAbsPx(tx + 4.1f, ty - 4.2f, 1.0f, 1.0f, penFerruleColor)
        drawAbsPx(tx + 4.75f, ty - 4.85f, 1.15f, 1.15f, blushColor)
    }
}

/**
 * Rounded-square corner resize grip placed cleanly in the bottom-left slot of the overlay
 * composer bar so it never occludes input text while keeping intuitive drag-to-resize.
 */
class ResizeHandleView(context: Context) : View(context) {

    private val density = context.resources.displayMetrics.density
    private var dragging = false

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#14FFFFFF")
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
        color = Color.parseColor("#24FFFFFF")
    }
    private val arrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.6f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = Color.parseColor("#ABA69C")
    }
    private val arrowPath = Path()
    private val boxRect = RectF()

    fun setDragging(active: Boolean) {
        if (dragging == active) return
        dragging = active
        bgPaint.color = if (active) Color.parseColor("#2ED97757") else Color.parseColor("#14FFFFFF")
        arrowPaint.color = if (active) Color.WHITE else Color.parseColor("#ABA69C")
        borderPaint.color = if (active) Color.parseColor("#CCE89A7E") else Color.parseColor("#24FFFFFF")
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val halfStroke = borderPaint.strokeWidth / 2f
        val r = 10f * density
        boxRect.set(halfStroke, halfStroke, width - halfStroke, height - halfStroke)
        canvas.drawRoundRect(boxRect, r, r, bgPaint)
        canvas.drawRoundRect(boxRect, r, r, borderPaint)

        val cx = width / 2f
        val cy = height / 2f
        val d = minOf(width, height) * 0.20f
        val head = minOf(width, height) * 0.16f
        val blX = cx - d
        val blY = cy + d
        val trX = cx + d
        val trY = cy - d

        arrowPath.reset()
        arrowPath.moveTo(blX, blY)
        arrowPath.lineTo(trX, trY)
        arrowPath.moveTo(blX, blY - head)
        arrowPath.lineTo(blX, blY)
        arrowPath.lineTo(blX + head, blY)
        arrowPath.moveTo(trX - head, trY)
        arrowPath.lineTo(trX, trY)
        arrowPath.lineTo(trX, trY + head)

        canvas.drawPath(arrowPath, arrowPaint)
    }
}

/**
 * Compact circular microphone / recording-stop button matching the main app composer.
 */
class OverlayMicButtonView(context: Context) : View(context) {

    private val density = context.resources.displayMetrics.density
    private var listening = false

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.TRANSPARENT
    }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.65f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = Color.parseColor("#C7C3B9")
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#FCA5A5")
    }
    private val rect = RectF()
    private val arcRect = RectF()

    fun setListening(active: Boolean) {
        if (listening == active) return
        listening = active
        bgPaint.color = if (active) Color.parseColor("#FF4A2525") else Color.TRANSPARENT
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val radius = minOf(width, height) / 2f
        if (listening) {
            canvas.drawCircle(cx, cy, radius - 0.5f * density, bgPaint)
            val half = radius * 0.34f
            rect.set(cx - half, cy - half, cx + half, cy + half)
            canvas.drawRoundRect(rect, 2.2f * density, 2.2f * density, fillPaint)
            return
        }
        val s = minOf(width, height) / 24f
        rect.set(cx - 2.6f * s, cy - 7.4f * s, cx + 2.6f * s, cy + 1.4f * s)
        canvas.drawRoundRect(rect, 2.6f * s, 2.6f * s, strokePaint)
        arcRect.set(cx - 5.8f * s, cy - 3.8f * s, cx + 5.8f * s, cy + 4.4f * s)
        canvas.drawArc(arcRect, 0f, 180f, false, strokePaint)
        canvas.drawLine(cx, cy + 4.4f * s, cx, cy + 7.4f * s, strokePaint)
        canvas.drawLine(cx - 2.8f * s, cy + 7.4f * s, cx + 2.8f * s, cy + 7.4f * s, strokePaint)
    }
}

/**
 * Circular coral send button with an upward arrow matching the Claude-style composer.
 */
class OverlaySendButtonView(context: Context) : View(context) {

    private val density = context.resources.displayMetrics.density
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#FFD97757")
    }
    private val arrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.0f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = Color.WHITE
    }
    private val path = Path()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val radius = minOf(width, height) / 2f
        canvas.drawCircle(cx, cy, radius, bgPaint)

        val d = radius * 0.42f
        path.reset()
        path.moveTo(cx, cy + d)
        path.lineTo(cx, cy - d)
        path.moveTo(cx - d * 0.92f, cy - d * 0.08f)
        path.lineTo(cx, cy - d)
        path.lineTo(cx + d * 0.92f, cy - d * 0.08f)
        canvas.drawPath(path, arrowPaint)
    }
}

/**
 * Compact downward/upward chevron icon for the floating header session dropdown.
 */
class OverlayChevronIconView(context: Context) : View(context) {

    private val density = context.resources.displayMetrics.density
    private var expanded = false
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.65f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = Color.parseColor("#ABA69C")
    }
    private val path = Path()

    fun setExpanded(isExpanded: Boolean) {
        if (expanded == isExpanded) return
        expanded = isExpanded
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val dx = minOf(width, height) * 0.27f
        val dy = minOf(width, height) * 0.14f
        path.reset()
        if (expanded) {
            path.moveTo(cx - dx, cy + dy)
            path.lineTo(cx, cy - dy)
            path.lineTo(cx + dx, cy + dy)
        } else {
            path.moveTo(cx - dx, cy - dy)
            path.lineTo(cx, cy + dy)
            path.lineTo(cx + dx, cy - dy)
        }
        canvas.drawPath(path, paint)
    }
}
