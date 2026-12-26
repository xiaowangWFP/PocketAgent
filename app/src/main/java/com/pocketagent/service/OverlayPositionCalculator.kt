package com.pocketagent.service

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

object OverlayPositionCalculator {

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
}
