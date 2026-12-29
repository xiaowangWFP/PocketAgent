package com.pocketagent.service

import kotlin.math.roundToInt

/**
 * Pure JVM placement math for the two-window floating overlay (`Gravity.TOP | Gravity.START`).
 * The fixed-size mascot window never resizes or jumps when opening or closing the bubble window.
 */
data class BubblePlacement(
    val windowX: Int,
    val windowY: Int,
    val tailOnRight: Boolean,
    val tailCenterYInBubble: Float
)

data class ResizedBubbleBounds(
    val windowX: Int,
    val windowY: Int,
    val width: Int,
    val height: Int
)

object OverlayPositionCalculator {

    fun computeResizedBubbleFromBottomLeft(
        startX: Int,
        startY: Int,
        startW: Int,
        startH: Int,
        dx: Int,
        dy: Int,
        minW: Int,
        maxW: Int,
        minH: Int,
        maxH: Int,
        screenW: Int,
        screenH: Int,
        safeLeft: Int,
        safeTop: Int,
        safeRight: Int,
        safeBottom: Int
    ): ResizedBubbleBounds {
        val anchorRight = startX + startW
        val effectiveMaxW = minOf(
            maxW,
            (anchorRight - safeLeft).coerceAtLeast(minW),
            (screenW - safeLeft - safeRight).coerceAtLeast(minW)
        )
        val newW = (startW - dx).coerceIn(minW, effectiveMaxW)
        val newX = (anchorRight - newW).coerceIn(safeLeft, (screenW - safeRight - newW).coerceAtLeast(safeLeft))

        val effectiveMaxH = minOf(
            maxH,
            (screenH - safeBottom - startY).coerceAtLeast(minH),
            (screenH - safeTop - safeBottom).coerceAtLeast(minH)
        )
        val newH = (startH + dy).coerceIn(minH, effectiveMaxH)
        val newY = startY.coerceIn(safeTop, (screenH - safeBottom - newH).coerceAtLeast(safeTop))

        return ResizedBubbleBounds(
            windowX = newX,
            windowY = newY,
            width = newW,
            height = newH
        )
    }

    fun clampMascotPosition(
        x: Int,
        y: Int,
        mascotSize: Int,
        screenW: Int,
        screenH: Int,
        safeLeft: Int,
        safeTop: Int,
        safeRight: Int,
        safeBottom: Int
    ): Pair<Int, Int> {
        val maxX = (screenW - safeRight - mascotSize).coerceAtLeast(safeLeft)
        val maxY = (screenH - safeBottom - mascotSize).coerceAtLeast(safeTop)
        return x.coerceIn(safeLeft, maxX) to y.coerceIn(safeTop, maxY)
    }

    fun dockedMascotX(screenW: Int, mascotSize: Int): Int =
        screenW - mascotSize / 2

    fun repositionMascotForScreenChange(
        currentX: Int,
        currentY: Int,
        isDocked: Boolean,
        mascotSize: Int,
        oldScreenW: Int,
        oldScreenH: Int,
        oldSafeLeft: Int,
        oldSafeTop: Int,
        oldSafeRight: Int,
        oldSafeBottom: Int,
        newScreenW: Int,
        newScreenH: Int,
        newSafeLeft: Int,
        newSafeTop: Int,
        newSafeRight: Int,
        newSafeBottom: Int
    ): Pair<Int, Int> {
        val newMaxX = (newScreenW - newSafeRight - mascotSize).coerceAtLeast(newSafeLeft)
        val newMaxY = (newScreenH - newSafeBottom - mascotSize).coerceAtLeast(newSafeTop)

        val newY = if (oldScreenH != newScreenH) {
            val oldUsableH = (oldScreenH - oldSafeTop - oldSafeBottom - mascotSize).coerceAtLeast(1)
            val ratioY = ((currentY - oldSafeTop).toFloat() / oldUsableH.toFloat()).coerceIn(0f, 1f)
            val newUsableH = (newMaxY - newSafeTop).coerceAtLeast(0)
            (newSafeTop + (ratioY * newUsableH).roundToInt()).coerceIn(newSafeTop, newMaxY)
        } else {
            currentY.coerceIn(newSafeTop, newMaxY)
        }

        if (isDocked) {
            return dockedMascotX(newScreenW, mascotSize) to newY
        }

        val newX = if (oldScreenW != newScreenW) {
            val oldUsableW = (oldScreenW - oldSafeLeft - oldSafeRight - mascotSize).coerceAtLeast(1)
            val ratioX = ((currentX - oldSafeLeft).toFloat() / oldUsableW.toFloat()).coerceIn(0f, 1f)
            val newUsableW = (newMaxX - newSafeLeft).coerceAtLeast(0)
            (newSafeLeft + (ratioX * newUsableW).roundToInt()).coerceIn(newSafeLeft, newMaxX)
        } else {
            currentX.coerceIn(newSafeLeft, newMaxX)
        }

        return newX to newY
    }

    fun computeBubblePlacement(
        mascotX: Int,
        mascotY: Int,
        mascotSize: Int,
        bubbleW: Int,
        bubbleH: Int,
        gapW: Int,
        screenW: Int,
        screenH: Int,
        safeLeft: Int,
        safeTop: Int,
        safeRight: Int,
        safeBottom: Int,
        preferredBubbleY: Int? = null
    ): BubblePlacement {
        val spaceLeft = mascotX - safeLeft
        val spaceRight = (screenW - safeRight) - (mascotX + mascotSize)
        val tailOnRight = spaceLeft >= bubbleW + gapW || spaceLeft >= spaceRight
        val rawX = if (tailOnRight) {
            mascotX - gapW - bubbleW
        } else {
            mascotX + mascotSize + gapW
        }
        val maxBubbleX = (screenW - safeRight - bubbleW).coerceAtLeast(safeLeft)
        val windowX = rawX.coerceIn(safeLeft, maxBubbleX)

        val mascotCenterY = mascotY + mascotSize / 2
        val maxBubbleY = (screenH - safeBottom - bubbleH).coerceAtLeast(safeTop)
        val idealY = preferredBubbleY ?: (mascotCenterY - bubbleH / 2)
        val windowY = idealY.coerceIn(safeTop, maxBubbleY)
        val tailCenterYInBubble = (mascotCenterY - windowY).toFloat()

        return BubblePlacement(
            windowX = windowX,
            windowY = windowY,
            tailOnRight = tailOnRight,
            tailCenterYInBubble = tailCenterYInBubble
        )
    }

    /**
     * Resolves the effective `(mode, size)` for a bounded ScrollView so that unbounded
     * `maxHeightPx` (used when the user resizes the bubble to a fixed height) preserves
     * the parent LinearLayout's `EXACTLY remainingHeight` constraint instead of expanding
     * past sibling rows like the input/send bar.
     */
    fun resolveConstrainedHeight(
        specMode: Int,
        specSize: Int,
        maxHeightPx: Int,
        modeExactly: Int,
        modeAtMost: Int
    ): Pair<Int, Int> {
        if (maxHeightPx <= 0 || maxHeightPx == Int.MAX_VALUE) {
            return specMode to specSize
        }
        return when (specMode) {
            modeExactly -> modeExactly to minOf(specSize, maxHeightPx)
            modeAtMost -> modeAtMost to minOf(specSize, maxHeightPx)
            else -> modeAtMost to maxHeightPx
        }
    }

    /**
     * Positions a floating text-selection toolbar centered above the selection rect,
     * flipping below when there isn't enough room under `safeTop`, and clamping horizontally
     * within safe screen bounds.
     */
    fun computeFloatingToolbarPosition(
        selLeft: Int,
        selTop: Int,
        selRight: Int,
        selBottom: Int,
        popupW: Int,
        popupH: Int,
        marginPx: Int,
        screenW: Int,
        screenH: Int,
        safeLeft: Int,
        safeTop: Int,
        safeRight: Int,
        safeBottom: Int
    ): Pair<Int, Int> {
        val maxX = (screenW - safeRight - popupW).coerceAtLeast(safeLeft)
        val idealX = (selLeft + selRight) / 2 - popupW / 2
        val x = idealX.coerceIn(safeLeft, maxX)

        val maxY = (screenH - safeBottom - popupH).coerceAtLeast(safeTop)
        val aboveY = selTop - popupH - marginPx
        val y = if (aboveY >= safeTop) {
            aboveY
        } else {
            (selBottom + marginPx).coerceIn(safeTop, maxY)
        }
        return x to y
    }
}
