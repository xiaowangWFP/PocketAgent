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
    /** Resting idle on screen with natural periodic blinking. */
    IDLE,
    /** Executing a task: open pixel book in bottom-left + animated writing pen. */
    WORKING,
    /** Task completed: happy `^ ^` smiling face bouncing up & down for ~2.2s before returning to IDLE. */
    COMPLETED
}

/**
 * Pure animation frame calculation helpers for [PixelMascotAvatarView] (JVM-testable).
 */
object MascotAnimationMath {
    const val DEFAULT_CELEBRATION_DURATION_MS: Long = 2_200L
    const val IDLE_BLINK_CYCLE_MS: Long = 3_400L
    const val WORKING_BLINK_CYCLE_MS: Long = 4_400L
    const val WRITING_LOOP_MS: Long = 1_800L

    data class WritingFrame(
        val line1Ratio: Float,
        val line2Ratio: Float,
        val penTipX: Float,
        val penTipY: Float
    )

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

    private val cornerRadius = 16f * density
    private val tailWidth = 8f * density
    private val tailHalfHeight = 6f * density
    private val strokeWidth = 1.25f * density
    private val innerPadH = 12f * density
    private val innerPadV = 9f * density

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#FF21201D")
    }

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = this@SpeechBubbleDrawable.strokeWidth
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
        color = Color.parseColor("#B8D97757")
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
            Color.parseColor("#B8D97757")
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
        if (tailOnRight) {
            padding.set(
                innerPadH.toInt(),
                innerPadV.toInt(),
                (tailWidth + innerPadH).toInt(),
                innerPadV.toInt()
            )
        } else {
            padding.set(
                (tailWidth + innerPadH).toInt(),
                innerPadV.toInt(),
                innerPadH.toInt(),
                innerPadV.toInt()
            )
        }
        return true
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
        animStartMs = SystemClock.uptimeMillis()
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
        val elapsed = (now - animStartMs).coerceAtLeast(0L)
        val phase = elapsed / 1000.0
        val state = mascotState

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

        val headBobY = when (state) {
            MascotState.IDLE -> (sin(phase * 2.0) * 0.55 * density).toFloat()
            MascotState.WORKING -> (-1.15f * u) + (sin(phase * 4.2) * 0.45 * density).toFloat()
            MascotState.COMPLETED -> MascotAnimationMath.celebrationBounceOffsetPx(
                celebrationElapsedMs = (now - celebrationStartMs).coerceAtLeast(0L),
                durationMs = celebrationDurationMs,
                density = density
            )
        }
        val headShiftX = if (state == MascotState.WORKING) 0.55f * u else 0f

        fun drawPx(
            x: Float,
            y: Float,
            spanW: Float,
            spanH: Float,
            color: Int,
            ox: Float = baseOx + headShiftX,
            oy: Float = baseOy + headBobY
        ) {
            pixelPaint.color = color
            canvas.drawRect(
                ox + x * u,
                oy + y * u,
                ox + (x + spanW) * u + 0.4f,
                oy + (y + spanH) * u + 0.4f,
                pixelPaint
            )
        }

        when (state) {
            MascotState.COMPLETED -> {
                // Uploaded reference smiling face (`^ ^` eyes, side ear-buds, blush, coral smile)
                drawHappyCatFace(::drawPx, elapsed)
            }
            MascotState.IDLE -> {
                val blinking = MascotAnimationMath.isIdleBlinking(elapsed)
                drawStandardCatHead(::drawPx, lookDownLeft = false, blinking = blinking)
            }
            MascotState.WORKING -> {
                val blinking = MascotAnimationMath.isWorkingBlinking(elapsed)
                drawStandardCatHead(::drawPx, lookDownLeft = true, blinking = blinking)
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

    /**
     * Draws ④ 暗夜大眼猫耳 head with either blinking dashes or sparkling 2x2 coral eyes.
     */
    private fun drawStandardCatHead(
        drawPx: (Float, Float, Float, Float, Int) -> Unit,
        lookDownLeft: Boolean,
        blinking: Boolean
    ) {
        // Stepped pixel cat ears
        drawPx(6f, 5f, 1f, 1f, creamColor)
        drawPx(6f, 6f, 2f, 1f, creamColor)
        drawPx(6f, 7f, 3f, 2f, creamColor)
        drawPx(17f, 5f, 1f, 1f, creamColor)
        drawPx(16f, 6f, 2f, 1f, creamColor)
        drawPx(15f, 7f, 3f, 2f, creamColor)

        // Main head shell + warm bottom bevel
        drawPx(6f, 8f, 12f, 1f, creamColor)
        drawPx(5f, 9f, 14f, 9f, creamColor)
        drawPx(6f, 18f, 12f, 1f, bevelColor)

        // Coral inner-ear pixels
        drawPx(7f, 7f, 1f, 1f, coralColor)
        drawPx(16f, 7f, 1f, 1f, coralColor)

        // Dark charcoal visor screen
        drawPx(7f, 10f, 10f, 7f, visorColor)

        // Eyes (shift slightly down-left when reading/writing the book)
        val eyeDx = if (lookDownLeft) -0.45f else 0f
        val eyeDy = if (lookDownLeft) 0.55f else 0f
        if (blinking) {
            drawPx(8f + eyeDx, 12f + eyeDy, 2f, 0.85f, coralBrightColor)
            drawPx(14f + eyeDx, 12f + eyeDy, 2f, 0.85f, coralBrightColor)
        } else {
            drawPx(8f + eyeDx, 11f + eyeDy, 2f, 2f, coralColor)
            drawPx(14f + eyeDx, 11f + eyeDy, 2f, 2f, coralColor)
            // Sparkling 1x1 cream glint
            val glintDy = if (lookDownLeft) 0.7f else 0f
            drawPx(8f + eyeDx, 11f + eyeDy + glintDy, 0.95f, 0.95f, creamColor)
            drawPx(14f + eyeDx, 11f + eyeDy + glintDy, 0.95f, 0.95f, creamColor)
        }

        // Soft pink blush cheeks + coral smile
        drawPx(7f, 14f, 1f, 1f, blushColor)
        drawPx(16f, 14f, 1f, 1f, blushColor)
        if (lookDownLeft) {
            drawPx(11.1f, 14.1f, 1.6f, 0.9f, coralBrightColor)
        } else {
            drawPx(11f, 14f, 2f, 1f, coralBrightColor)
        }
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
 * Compact circular resize badge displaying a combined `↙↗` double-headed diagonal arrow,
 * anchored directly on the bottom-left border corner of the floating chat bubble.
 */
class ResizeHandleView(context: Context) : View(context) {

    private val density = context.resources.displayMetrics.density
    private var dragging = false

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#FF21201D")
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.2f * density
        color = Color.parseColor("#B8D97757")
    }
    private val arrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = Color.parseColor("#E5E0D6")
    }
    private val arrowPath = Path()

    fun setDragging(active: Boolean) {
        if (dragging == active) return
        dragging = active
        arrowPaint.color = if (active) Color.WHITE else Color.parseColor("#E5E0D6")
        borderPaint.color = if (active) Color.parseColor("#FFE89A7E") else Color.parseColor("#B8D97757")
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val halfStroke = borderPaint.strokeWidth / 2f
        val radius = (minOf(width, height) / 2f - halfStroke).coerceAtLeast(1f)

        canvas.drawCircle(cx, cy, radius, bgPaint)
        canvas.drawCircle(cx, cy, radius, borderPaint)

        // Combined ↙↗ diagonal double-headed arrow.
        val d = radius * 0.46f
        val head = radius * 0.42f
        val blX = cx - d
        val blY = cy + d
        val trX = cx + d
        val trY = cy - d

        arrowPath.reset()
        // Main shaft
        arrowPath.moveTo(blX, blY)
        arrowPath.lineTo(trX, trY)
        // Bottom-left ↙ chevron wings
        arrowPath.moveTo(blX, blY - head)
        arrowPath.lineTo(blX, blY)
        arrowPath.lineTo(blX + head, blY)
        // Top-right ↗ chevron wings
        arrowPath.moveTo(trX - head, trY)
        arrowPath.lineTo(trX, trY)
        arrowPath.lineTo(trX, trY + head)

        canvas.drawPath(arrowPath, arrowPaint)
    }
}
