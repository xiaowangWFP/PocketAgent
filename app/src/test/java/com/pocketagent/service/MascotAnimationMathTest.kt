package com.pocketagent.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MascotAnimationMathTest {

    @Test
    fun idleBlink_blinksOnceOnNormalCycleAndDoubleBlinksEveryThirdCycle() {
        // Cycle 0: open early, blinking at 2980ms, open again at 3200ms
        assertFalse(MascotAnimationMath.isIdleBlinking(1_000L))
        assertTrue(MascotAnimationMath.isIdleBlinking(2_980L))
        assertFalse(MascotAnimationMath.isIdleBlinking(3_200L))

        // Cycle 2 (3rd cycle): double blink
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

        // At start and end offset is 0
        assertEquals(0f, MascotAnimationMath.celebrationBounceOffsetPx(0L, duration, 3f), 0.01f)
        assertEquals(0f, MascotAnimationMath.celebrationBounceOffsetPx(duration, duration, 3f), 0.01f)

        // At peak of first hop (1/8 of duration -> sin(pi/2) = 1), moves upward (negative Y)
        val peak = MascotAnimationMath.celebrationBounceOffsetPx(duration / 8L, duration, 3f)
        assertTrue("Expected negative upward bounce, got $peak", peak < -8f)

        assertFalse(MascotAnimationMath.shouldFinishCelebration(duration - 1L, duration))
        assertTrue(MascotAnimationMath.shouldFinishCelebration(duration, duration))
    }
}
