package com.pocketagent.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MascotAnimationMathTest {

    @Test
    fun idleCycle_runs10sHalfSquint_30sFlatSquint_10sCornerGaze_andAlternatesDirection() {
        assertEquals(50_000L, MascotAnimationMath.IDLE_CYCLE_TOTAL_MS)

        // [0s, 10s): half squint
        val halfHold = MascotAnimationMath.computeIdleExpression(2_000L)
        assertEquals(IdlePhase.HALF_SQUINT, halfHold.phase)
        assertEquals(1f, halfHold.halfFactor, 0.001f)
        assertEquals(0f, halfHold.cornerOpenFactor, 0.001f)

        // Smooth transition half -> flat near 9.8s
        val halfToFlat = MascotAnimationMath.computeIdleExpression(9_800L)
        assertTrue(halfToFlat.halfFactor in 0.2f..0.8f)

        // [10s, 40s): flat squint for 30s
        val flatEarly = MascotAnimationMath.computeIdleExpression(10_500L)
        assertEquals(IdlePhase.FLAT_SQUINT, flatEarly.phase)
        assertEquals(0f, flatEarly.halfFactor, 0.001f)
        assertEquals(0f, flatEarly.cornerOpenFactor, 0.001f)

        val flatLate = MascotAnimationMath.computeIdleExpression(39_000L)
        assertEquals(IdlePhase.FLAT_SQUINT, flatLate.phase)
        assertEquals(0f, flatLate.cornerOpenFactor, 0.001f)

        // Smooth transition flat -> corner gaze near 39.8s
        val flatToCorner = MascotAnimationMath.computeIdleExpression(39_800L)
        assertTrue(flatToCorner.cornerOpenFactor in 0.2f..0.8f)

        // [40s, 50s): corner gaze (cycle 0 looks upper-left)
        val cornerCycle0 = MascotAnimationMath.computeIdleExpression(42_000L)
        assertEquals(IdlePhase.CORNER_GAZE, cornerCycle0.phase)
        assertEquals(1f, cornerCycle0.cornerOpenFactor, 0.001f)
        assertFalse(cornerCycle0.cornerGlanceRight)

        // Smooth transition corner -> half squint near 49.8s
        val cornerToHalf = MascotAnimationMath.computeIdleExpression(49_800L)
        assertTrue(cornerToHalf.cornerOpenFactor in 0.2f..0.8f)
        assertTrue(cornerToHalf.halfFactor in 0.2f..0.8f)

        // Next 50s cycle returns to half squint at 50s and looks upper-right at 92s
        val cycle1Start = MascotAnimationMath.computeIdleExpression(50_100L)
        assertEquals(IdlePhase.HALF_SQUINT, cycle1Start.phase)
        val cornerCycle1 = MascotAnimationMath.computeIdleExpression(92_000L)
        assertEquals(IdlePhase.CORNER_GAZE, cornerCycle1.phase)
        assertTrue(cornerCycle1.cornerGlanceRight)
    }

    @Test
    fun idleBlink_blinksOnceOnNormalCycleAndDoubleBlinksEveryThirdCycle() {
        assertFalse(MascotAnimationMath.isIdleBlinking(1_000L))
        assertTrue(MascotAnimationMath.isIdleBlinking(2_980L))
        assertFalse(MascotAnimationMath.isIdleBlinking(3_200L))

        val cycle2Start = MascotAnimationMath.IDLE_BLINK_CYCLE_MS * 2L
        assertTrue(MascotAnimationMath.isIdleBlinking(cycle2Start + 2_900L))
        assertFalse(MascotAnimationMath.isIdleBlinking(cycle2Start + 3_010L))
        assertTrue(MascotAnimationMath.isIdleBlinking(cycle2Start + 3_120L))
        assertFalse(MascotAnimationMath.isIdleBlinking(cycle2Start + 3_300L))
    }

    @Test
    fun workingWritingFrame_progressesAcrossTwoBookLinesWithinBounds() {
        val early = MascotAnimationMath.computeWritingFrame(100L)
        assertTrue(early.line1Ratio in 0f..1f)
        assertEquals(0f, early.line2Ratio, 0.001f)
        assertTrue(early.penTipX in 7.0f..11.0f)

        val midLine2 = MascotAnimationMath.computeWritingFrame(1_200L)
        assertEquals(1f, midLine2.line1Ratio, 0.001f)
        assertTrue(midLine2.line2Ratio > 0.3f)
        assertTrue(midLine2.penTipX in 7.0f..11.0f)
        assertTrue(midLine2.penTipY in 15.0f..19.5f)
    }

    @Test
    fun celebrationBounce_hopsUpwardAndFinishesAfterDefaultDuration() {
        val duration = MascotAnimationMath.DEFAULT_CELEBRATION_DURATION_MS
        assertEquals(2_200L, duration)

        assertEquals(0f, MascotAnimationMath.celebrationBounceOffsetPx(0L, duration, 3f), 0.01f)
        assertEquals(0f, MascotAnimationMath.celebrationBounceOffsetPx(duration, duration, 3f), 0.01f)

        val peak = MascotAnimationMath.celebrationBounceOffsetPx(duration / 8L, duration, 3f)
        assertTrue("Expected negative upward bounce, got $peak", peak < -8f)

        assertFalse(MascotAnimationMath.shouldFinishCelebration(duration - 1L, duration))
        assertTrue(MascotAnimationMath.shouldFinishCelebration(duration, duration))
    }
}
