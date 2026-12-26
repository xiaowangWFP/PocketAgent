package com.pocketagent.service

import android.content.Context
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
import kotlin.math.sin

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
 * Circular floating badge rendering the user's crisp pixel-art mascot with subtle
 * speaking bob, periodic blinking, arm wiggle, and a pulsing live status dot.
 */
class PixelMascotAvatarView(context: Context) : View(context) {

    private val density = context.resources.displayMetrics.density
    private val frameHandler = Handler(Looper.getMainLooper())
    private var animating = false
    private var isSpeaking = true
    private var approvalAlert = false
    private var animStartMs = 0L

    private val badgeFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#FF21201D")
    }
    private val badgeInnerHighlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
        color = Color.parseColor("#24FFFFFF")
    }
    private val badgeRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.8f * density
        color = Color.parseColor("#DDD97757")
    }
    private val dotBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#F522201D")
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

    private val hatMainColor = Color.parseColor("#8B5E3C")
    private val hatDarkColor = Color.parseColor("#6B4A31")
    private val brimTopColor = Color.parseColor("#A87B51")
    private val brimBottomColor = Color.parseColor("#7E5638")
    private val bodyColor = Color.parseColor("#D97757")
    private val seamShadowColor = Color.parseColor("#8F523C")
    private val bottomShadowColor = Color.parseColor("#6B3C2B")
    private val eyeColor = Color.parseColor("#141518")

    private val frameRunnable = object : Runnable {
        override fun run() {
            if (!animating) return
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

    fun setSpeaking(speaking: Boolean) {
        isSpeaking = speaking
        invalidate()
    }

    fun setApprovalAlert(alert: Boolean) {
        approvalAlert = alert
        val color = if (alert) Color.parseColor("#F59E0B") else Color.parseColor("#DDD97757")
        val dotColor = if (alert) Color.parseColor("#F59E0B") else Color.parseColor("#D97757")
        badgeRingPaint.color = color
        dotPaint.color = dotColor
        invalidate()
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

        val elapsed = (SystemClock.uptimeMillis() - animStartMs).coerceAtLeast(0L)
        val phase = elapsed / 1000.0
        val bobY = if (isSpeaking || approvalAlert) {
            (sin(phase * 5.2) * 1.45 * density).toFloat()
        } else {
            (sin(phase * 2.1) * 0.6 * density).toFloat()
        }
        val blinkCycle = elapsed % 3_200L
        val isBlinking = blinkCycle in 2_980L..3_120L
        val armUp = if (isSpeaking) sin(phase * 10.5) > 0.15 else false
        val dotPulse = 0.85f + 0.15f * sin(phase * 6.0).toFloat()

        val cx = w / 2f
        val cy = h / 2f
        val ringPad = 3f * density
        val radius = (minOf(w, h) / 2f - ringPad).coerceAtLeast(10f)

        // Badge background & rim
        canvas.drawCircle(cx, cy, radius, badgeFillPaint)
        canvas.drawCircle(cx, cy, radius - 1.6f * density, badgeInnerHighlightPaint)

        // Clip pixel mascot cleanly inside the circular avatar
        canvas.save()
        clipPath.reset()
        ovalRect.set(cx - radius + 1.5f * density, cy - radius + 1.5f * density, cx + radius - 1.5f * density, cy + radius - 1.5f * density)
        clipPath.addOval(ovalRect, Path.Direction.CW)
        canvas.clipPath(clipPath)

        // 16 x 8.4 logical pixel grid centered in badge with comfortable breathing room
        val gridCols = 16f
        val gridRows = 8.4f
        val px = (radius * 1.48f) / gridCols
        val ox = cx - (gridCols * px) / 2f
        val oy = cy - (gridRows * px) / 2f + 0.20f * px + bobY

        fun drawPx(colStart: Float, rowStart: Float, colSpan: Float, rowSpan: Float, color: Int) {
            pixelPaint.color = color
            canvas.drawRect(
                ox + colStart * px,
                oy + rowStart * px,
                ox + (colStart + colSpan) * px,
                oy + (rowStart + rowSpan) * px,
                pixelPaint
            )
        }

        // Row 0: Hat crown (cols 5..10) with dark outline edges
        drawPx(5f, 0f, 6f, 1f, hatMainColor)
        drawPx(5f, 0f, 0.55f, 1f, hatDarkColor)
        drawPx(10.45f, 0f, 0.55f, 1f, hatDarkColor)
        drawPx(5f, 0f, 6f, 0.25f, hatDarkColor)

        // Row 1: Hat mid (cols 3..12)
        drawPx(3f, 1f, 10f, 1f, hatMainColor)
        drawPx(3f, 1f, 0.55f, 1f, hatDarkColor)
        drawPx(12.45f, 1f, 0.55f, 1f, hatDarkColor)

        // Row 2: Hat brim (cols 2..13) — warm tan top 2/3, shadow bottom 1/3
        drawPx(2f, 2f, 12f, 0.68f, brimTopColor)
        drawPx(2f, 2.68f, 12f, 0.32f, brimBottomColor)

        // Row 3: Forehead (cols 2..13)
        drawPx(2f, 3f, 12f, 1f, bodyColor)

        // Row 4: Face + eyes (cols 2..13)
        drawPx(2f, 4f, 12f, 1f, bodyColor)
        if (isBlinking) {
            drawPx(4f, 4.48f, 1.05f, 0.34f, eyeColor)
            drawPx(10.95f, 4.48f, 1.05f, 0.34f, eyeColor)
        } else {
            drawPx(4f, 4.08f, 1.05f, 0.92f, eyeColor)
            drawPx(10.95f, 4.08f, 1.05f, 0.92f, eyeColor)
        }

        // Row 5: Mid ridge + arms (cols 0..15)
        val armLift = if (armUp) -0.35f else 0f
        // Center body seam & ridge
        drawPx(2f, 5f, 12f, 0.26f, seamShadowColor)
        drawPx(2f, 5.26f, 12f, 0.74f, bodyColor)
        // Left arm (cols 0..1)
        drawPx(0f, 5f + armLift, 2.05f, 0.26f, seamShadowColor)
        drawPx(0f, 5.26f + armLift, 2.05f, 0.74f, bodyColor)
        // Right arm (cols 14..15)
        drawPx(13.95f, 5f + armLift, 2.05f, 0.26f, seamShadowColor)
        drawPx(13.95f, 5.26f + armLift, 2.05f, 0.74f, bodyColor)

        // Row 6: Lower torso (cols 2..13)
        drawPx(2f, 6f, 12f, 0.78f, bodyColor)
        drawPx(2f, 6.78f, 12f, 0.24f, bottomShadowColor)

        // Row 7: 4 little legs (cols 3, 5, 10, 12)
        val legY = 7.0f
        val legH = 1.2f
        val legBounce = if (armUp) 0.14f else 0f
        drawPx(3f, legY, 1.0f, legH - legBounce, bodyColor)
        drawPx(5f, legY, 1.0f, legH + legBounce, bodyColor)
        drawPx(10f, legY, 1.0f, legH + legBounce, bodyColor)
        drawPx(12f, legY, 1.0f, legH - legBounce, bodyColor)

        canvas.restore()

        // Outer badge ring
        canvas.drawCircle(cx, cy, radius, badgeRingPaint)

        // Bottom-right pulsing status dot
        val dotAngle = Math.toRadians(42.0)
        val dotCx = cx + (radius * kotlin.math.cos(dotAngle)).toFloat()
        val dotCy = cy + (radius * kotlin.math.sin(dotAngle)).toFloat()
        val dotRadius = 3.6f * density
        canvas.drawCircle(dotCx, dotCy, dotRadius + 1.6f * density, dotBgPaint)
        canvas.drawCircle(dotCx, dotCy, dotRadius * dotPulse, dotPaint)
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
