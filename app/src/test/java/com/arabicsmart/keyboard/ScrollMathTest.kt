package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.clip.ScrollMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** المعادلات المعتمدة للتمرير والنفض (8.1-ب §4–6): حسابات نقية. */
class ScrollMathTest {

    @Test
    fun viewportAndMaxScrollFollowTheApprovedFormulas() {
        assertEquals(380, ScrollMath.viewportHeight(400, 12, 8))
        assertEquals(620, ScrollMath.maxScrollY(1000, 380))
        assertEquals(0, ScrollMath.maxScrollY(300, 380))
        assertEquals(0, ScrollMath.maxScrollY(380, 380))
    }

    @Test
    fun scrollRatioIsZeroWithoutScrollRangeAndClampedOtherwise() {
        assertEquals(0f, ScrollMath.scrollRatio(50, 0), 0f)
        assertEquals(0.5f, ScrollMath.scrollRatio(310, 620), 0.0001f)
        assertEquals(1f, ScrollMath.scrollRatio(9_999, 620), 0f)
        assertEquals(0f, ScrollMath.scrollRatio(-5, 620), 0f)
    }

    @Test
    fun clampNeverAllowsScrollingOutsideTheContent() {
        assertEquals(0, ScrollMath.clampScroll(-300, 620))
        assertEquals(620, ScrollMath.clampScroll(5_000, 620))
        assertEquals(100, ScrollMath.clampScroll(100, 620))
        assertEquals(0, ScrollMath.clampScroll(40, 0))
    }

    @Test
    fun scrollableOnlyWhenTheMeasuredRangeIsPositive() {
        assertTrue(ScrollMath.isScrollable(ScrollMath.maxScrollY(1000, 380)))
        assertFalse(ScrollMath.isScrollable(ScrollMath.maxScrollY(380, 380)))
        assertFalse(ScrollMath.isScrollable(ScrollMath.maxScrollY(100, 380)))
    }

    @Test
    fun tapVersusDragUsesTheTouchSlopStrictly() {
        assertTrue(ScrollMath.isTap(3f, -4f, 8))
        assertTrue(ScrollMath.isTap(7.9f, 7.9f, 8))
        assertFalse(ScrollMath.isTap(8f, 0f, 8))
        assertFalse(ScrollMath.isTap(0f, -9f, 8))
        assertFalse(ScrollMath.isTap(20f, 20f, 8))
    }

    @Test
    fun flingVelocityIsNegatedClampedAndIgnoredBelowTheMinimum() {
        // الإصبع للأعلى (yVelocity سالبة) → سرعة تمرير موجبة (scrollY يزيد).
        assertEquals(2000f, ScrollMath.flingVelocity(-2000f, 50f, 8000f), 0f)
        assertEquals(-1500f, ScrollMath.flingVelocity(1500f, 50f, 8000f), 0f)
        assertEquals(8000f, ScrollMath.flingVelocity(-20_000f, 50f, 8000f), 0f)
        assertEquals(-8000f, ScrollMath.flingVelocity(20_000f, 50f, 8000f), 0f)
        assertEquals(0f, ScrollMath.flingVelocity(-30f, 50f, 8000f), 0f)
        assertEquals(0f, ScrollMath.flingVelocity(49.9f, 50f, 8000f), 0f)
    }

    @Test
    fun dragMovesContentWithTheFingerAndStaysInsideTheBounds() {
        // الإصبع من y=500 إلى y=400 (للأعلى 100) → scrollY يزيد 100.
        assertEquals(300, ScrollMath.dragScroll(200, 500f, 400f, 1000))
        // للأسفل 100 → ينقص.
        assertEquals(100, ScrollMath.dragScroll(200, 400f, 500f, 1000))
        // لا تجاوز للحدود.
        assertEquals(0, ScrollMath.dragScroll(50, 400f, 800f, 1000))
        assertEquals(1000, ScrollMath.dragScroll(950, 500f, 100f, 1000))
        assertEquals(0, ScrollMath.dragScroll(0, 500f, 100f, 0))
    }

    @Test
    fun veryLongSingleLineAndVeryLongTextStayInsideRange() {
        // نص من سطر واحد طويل جدًا يلتف إلى 50,000 بكسل؛ العرض 400.
        val max = ScrollMath.maxScrollY(50_000, 400)

        assertEquals(49_600, max)
        assertEquals(max, ScrollMath.clampScroll(10_000_000, max))
        assertEquals(1f, ScrollMath.scrollRatio(max, max), 0f)
    }
}
