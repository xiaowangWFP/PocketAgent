package com.pocketagent.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OverlayPositionCalculatorTest {

    private val screenW = 1080
    private val screenH = 2400
    private val mascotSize = 168
    private val bubbleW = 768
    private val gapW = 12
    private val safeLeft = 24
    private val safeTop = 96
    private val safeRight = 24
    private val safeBottom = 144

    @Test
    fun mascotOnRight_opensBubbleToTheLeftWithoutMovingMascot() {
        val mascotX = screenW - safeRight - mascotSize
        val mascotY = 800
        val placement = OverlayPositionCalculator.computeBubblePlacement(
            mascotX = mascotX,
            mascotY = mascotY,
            mascotSize = mascotSize,
            bubbleW = bubbleW,
            bubbleH = 420,
            gapW = gapW,
            screenW = screenW,
            screenH = screenH,
            safeLeft = safeLeft,
            safeTop = safeTop,
            safeRight = safeRight,
            safeBottom = safeBottom
        )
        assertTrue(placement.tailOnRight)
        assertEquals(mascotX - gapW - bubbleW, placement.windowX)
        assertEquals(mascotY + mascotSize / 2 - 210, placement.windowY)
        assertEquals(210f, placement.tailCenterYInBubble, 0.01f)
    }

    @Test
    fun mascotOnLeft_opensBubbleToTheRightWithoutMovingMascot() {
        val mascotX = safeLeft
        val mascotY = 900
        val placement = OverlayPositionCalculator.computeBubblePlacement(
            mascotX = mascotX,
            mascotY = mascotY,
            mascotSize = mascotSize,
            bubbleW = bubbleW,
            bubbleH = 400,
            gapW = gapW,
            screenW = screenW,
            screenH = screenH,
            safeLeft = safeLeft,
            safeTop = safeTop,
            safeRight = safeRight,
            safeBottom = safeBottom
        )
        assertFalse(placement.tailOnRight)
        assertEquals(mascotX + mascotSize + gapW, placement.windowX)
        assertEquals(mascotY + mascotSize / 2 - 200, placement.windowY)
        assertEquals(200f, placement.tailCenterYInBubble, 0.01f)
    }

    @Test
    fun mascotNearTopAndBottom_clampsBubbleInsideSafeBoundsAndTracksTail() {
        val topPlacement = OverlayPositionCalculator.computeBubblePlacement(
            mascotX = screenW - safeRight - mascotSize,
            mascotY = safeTop,
            mascotSize = mascotSize,
            bubbleW = bubbleW,
            bubbleH = 520,
            gapW = gapW,
            screenW = screenW,
            screenH = screenH,
            safeLeft = safeLeft,
            safeTop = safeTop,
            safeRight = safeRight,
            safeBottom = safeBottom
        )
        assertEquals(safeTop, topPlacement.windowY)
        assertEquals(mascotSize / 2f, topPlacement.tailCenterYInBubble, 0.01f)

        val bottomMascotY = screenH - safeBottom - mascotSize
        val bottomPlacement = OverlayPositionCalculator.computeBubblePlacement(
            mascotX = screenW - safeRight - mascotSize,
            mascotY = bottomMascotY,
            mascotSize = mascotSize,
            bubbleW = bubbleW,
            bubbleH = 600,
            gapW = gapW,
            screenW = screenW,
            screenH = screenH,
            safeLeft = safeLeft,
            safeTop = safeTop,
            safeRight = safeRight,
            safeBottom = safeBottom
        )
        assertEquals(screenH - safeBottom - 600, bottomPlacement.windowY)
        assertEquals((bottomMascotY + mascotSize / 2) - bottomPlacement.windowY.toFloat(), bottomPlacement.tailCenterYInBubble, 0.01f)
    }

    @Test
    fun streamingBubbleGrowth_keepsPreferredTopUntilHittingBottomBound() {
        val mascotX = screenW - safeRight - mascotSize
        val mascotY = 1800
        val initialTop = 1600
        val roomAvailable = OverlayPositionCalculator.computeBubblePlacement(
            mascotX = mascotX,
            mascotY = mascotY,
            mascotSize = mascotSize,
            bubbleW = bubbleW,
            bubbleH = 500,
            gapW = gapW,
            screenW = screenW,
            screenH = screenH,
            safeLeft = safeLeft,
            safeTop = safeTop,
            safeRight = safeRight,
            safeBottom = safeBottom,
            preferredBubbleY = initialTop
        )
        assertEquals(initialTop, roomAvailable.windowY)

        val hitsBottom = OverlayPositionCalculator.computeBubblePlacement(
            mascotX = mascotX,
            mascotY = mascotY,
            mascotSize = mascotSize,
            bubbleW = bubbleW,
            bubbleH = 900,
            gapW = gapW,
            screenW = screenW,
            screenH = screenH,
            safeLeft = safeLeft,
            safeTop = safeTop,
            safeRight = safeRight,
            safeBottom = safeBottom,
            preferredBubbleY = initialTop
        )
        assertEquals(screenH - safeBottom - 900, hitsBottom.windowY)
        assertEquals((mascotY + mascotSize / 2) - hitsBottom.windowY.toFloat(), hitsBottom.tailCenterYInBubble, 0.01f)
    }

    @Test
    fun resizeFromBottomLeft_expandsLeftAndDownKeepingRightAndTopAnchored() {
        val startX = 200
        val startY = 600
        val startW = 600
        val startH = 400
        val resized = OverlayPositionCalculator.computeResizedBubbleFromBottomLeft(
            startX = startX,
            startY = startY,
            startW = startW,
            startH = startH,
            dx = -100,
            dy = 150,
            minW = 450,
            maxW = 900,
            minH = 300,
            maxH = 1200,
            screenW = screenW,
            screenH = screenH,
            safeLeft = safeLeft,
            safeTop = safeTop,
            safeRight = safeRight,
            safeBottom = safeBottom
        )
        assertEquals(700, resized.width)
        assertEquals(550, resized.height)
        assertEquals(startX + startW, resized.windowX + resized.width)
        assertEquals(startY, resized.windowY)
    }

    @Test
    fun resizeFromBottomLeft_shrinksAndClampsAtMinBounds() {
        val startX = 200
        val startY = 600
        val startW = 600
        val startH = 400
        val resized = OverlayPositionCalculator.computeResizedBubbleFromBottomLeft(
            startX = startX,
            startY = startY,
            startW = startW,
            startH = startH,
            dx = 500,
            dy = -500,
            minW = 450,
            maxW = 900,
            minH = 300,
            maxH = 1200,
            screenW = screenW,
            screenH = screenH,
            safeLeft = safeLeft,
            safeTop = safeTop,
            safeRight = safeRight,
            safeBottom = safeBottom
        )
        assertEquals(450, resized.width)
        assertEquals(300, resized.height)
        assertEquals(startX + startW, resized.windowX + resized.width)
        assertEquals(startY, resized.windowY)
    }

    @Test
    fun resizeFromBottomLeft_clampsInsideSafeScreenBounds() {
        val startX = 200
        val startY = 1800
        val startW = 600
        val startH = 300
        val resized = OverlayPositionCalculator.computeResizedBubbleFromBottomLeft(
            startX = startX,
            startY = startY,
            startW = startW,
            startH = startH,
            dx = -500,
            dy = 900,
            minW = 450,
            maxW = 1000,
            minH = 300,
            maxH = 1200,
            screenW = screenW,
            screenH = screenH,
            safeLeft = safeLeft,
            safeTop = safeTop,
            safeRight = safeRight,
            safeBottom = safeBottom
        )
        assertEquals(safeLeft, resized.windowX)
        assertEquals(startX + startW - safeLeft, resized.width)
        assertEquals(screenH - safeBottom - startY, resized.height)
        assertEquals(startY, resized.windowY)
    }

    @Test
    fun resolveConstrainedHeight_preservesParentExactSpecWhenUnbounded() {
        val modeExactly = 1 shl 30
        val modeAtMost = Int.MIN_VALUE
        val (mode, size) = OverlayPositionCalculator.resolveConstrainedHeight(
            specMode = modeExactly,
            specSize = 360,
            maxHeightPx = Int.MAX_VALUE,
            modeExactly = modeExactly,
            modeAtMost = modeAtMost
        )
        assertEquals(modeExactly, mode)
        assertEquals(360, size)
    }

    @Test
    fun resolveConstrainedHeight_clampsFiniteMaxHeightForAllModes() {
        val modeExactly = 1 shl 30
        val modeAtMost = Int.MIN_VALUE
        val modeUnspecified = 0

        assertEquals(
            modeAtMost to 504,
            OverlayPositionCalculator.resolveConstrainedHeight(
                modeAtMost, 2000, 504, modeExactly, modeAtMost
            )
        )
        assertEquals(
            modeAtMost to 300,
            OverlayPositionCalculator.resolveConstrainedHeight(
                modeAtMost, 300, 504, modeExactly, modeAtMost
            )
        )
        assertEquals(
            modeExactly to 504,
            OverlayPositionCalculator.resolveConstrainedHeight(
                modeExactly, 800, 504, modeExactly, modeAtMost
            )
        )
        assertEquals(
            modeAtMost to 504,
            OverlayPositionCalculator.resolveConstrainedHeight(
                modeUnspecified, 0, 504, modeExactly, modeAtMost
            )
        )
    }

    @Test
    fun floatingToolbar_centersAboveSelectionWhenRoomAvailable() {
        val (x, y) = OverlayPositionCalculator.computeFloatingToolbarPosition(
            selLeft = 300,
            selTop = 600,
            selRight = 540,
            selBottom = 660,
            popupW = 240,
            popupH = 96,
            marginPx = 20,
            screenW = screenW,
            screenH = screenH,
            safeLeft = safeLeft,
            safeTop = safeTop,
            safeRight = safeRight,
            safeBottom = safeBottom
        )
        assertEquals(300, x)
        assertEquals(600 - 96 - 20, y)
    }

    @Test
    fun floatingToolbar_flipsBelowSelectionNearTopAndClampsEdges() {
        val (leftX, belowY) = OverlayPositionCalculator.computeFloatingToolbarPosition(
            selLeft = 10,
            selTop = 110,
            selRight = 90,
            selBottom = 170,
            popupW = 260,
            popupH = 96,
            marginPx = 20,
            screenW = screenW,
            screenH = screenH,
            safeLeft = safeLeft,
            safeTop = safeTop,
            safeRight = safeRight,
            safeBottom = safeBottom
        )
        assertEquals(safeLeft, leftX)
        assertEquals(170 + 20, belowY)

        val (rightX, _) = OverlayPositionCalculator.computeFloatingToolbarPosition(
            selLeft = 980,
            selTop = 500,
            selRight = 1070,
            selBottom = 560,
            popupW = 260,
            popupH = 96,
            marginPx = 20,
            screenW = screenW,
            screenH = screenH,
            safeLeft = safeLeft,
            safeTop = safeTop,
            safeRight = safeRight,
            safeBottom = safeBottom
        )
        assertEquals(screenW - safeRight - 260, rightX)
    }
}
