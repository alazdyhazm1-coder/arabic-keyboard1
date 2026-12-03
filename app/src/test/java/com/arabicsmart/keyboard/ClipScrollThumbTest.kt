package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.clip.ScrollMath
import com.arabicsmart.keyboard.clip.ScrollThumbState
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** حسابات مقبض التمرير القابل للسحب (8.1-ج §3–5) + فحوص بنيوية نصية لربطه بالشاشة. */
class ClipScrollThumbTest {

    private val minThumb = 120f // 40dp عند كثافة 3.
    private val track = 380f

    @Test
    fun thumbHeightForShortAndLongText() {
        // نص قصير (لا تمرير): المقبض بملء المسار (لا يُعرض أصلًا).
        assertEquals(track, ScrollMath.thumbHeight(400f, 300, minThumb, track), 0f)
        // نص متوسط: 400 * (400/800) = 200.
        assertEquals(200f, ScrollMath.thumbHeight(400f, 800, minThumb, track), 0.001f)
        // نص طويل جدًا: raw = 40 → يُرفع للحد الأدنى 120.
        assertEquals(minThumb, ScrollMath.thumbHeight(400f, 4000, minThumb, track), 0f)
    }

    @Test
    fun minimumHeightIsHonouredAndNeverExceedsTheTrack() {
        assertEquals(minThumb, ScrollMath.thumbHeight(400f, 1_000_000, minThumb, track), 0f)
        // مسار أصغر من الحد الأدنى: لا نطاق coerceIn غير صالح ولا استثناء؛ المقبض = المسار.
        assertEquals(90f, ScrollMath.thumbHeight(400f, 4000, minThumb, 90f), 0f)
        assertEquals(0f, ScrollMath.thumbHeight(400f, 4000, minThumb, 0f), 0f)
        assertEquals(0f, ScrollMath.thumbHeight(400f, 4000, minThumb, -5f), 0f)
    }

    @Test
    fun layoutHeightZeroDoesNotDivideByZero() {
        assertEquals(track, ScrollMath.thumbHeight(400f, 0, minThumb, track), 0f)
    }

    @Test
    fun thumbTopStaysInsideTheTrackAtStartMiddleAndEnd() {
        val trackTop = 12f
        val h = ScrollMath.thumbHeight(400f, 1600f.toInt(), minThumb, track)

        val start = ScrollMath.thumbTop(trackTop, ScrollMath.scrollRatio(0, 1200), track, h)
        val mid = ScrollMath.thumbTop(trackTop, ScrollMath.scrollRatio(600, 1200), track, h)
        val end = ScrollMath.thumbTop(trackTop, ScrollMath.scrollRatio(1200, 1200), track, h)

        assertEquals(trackTop, start, 0f)                    // أعلى المقبض = بداية المسار = بداية النص
        assertEquals(trackTop + (track - h) / 2f, mid, 0.001f)
        assertEquals(trackTop + track - h, end, 0.001f)      // أسفل المقبض = نهاية المسار = نهاية النص
    }

    @Test
    fun scrollRatioAtStartMiddleAndEnd() {
        assertEquals(0f, ScrollMath.scrollRatio(0, 1200), 0f)
        assertEquals(0.5f, ScrollMath.scrollRatio(600, 1200), 0f)
        assertEquals(1f, ScrollMath.scrollRatio(1200, 1200), 0f)
    }

    @Test
    fun draggingToTheTrackEndsReachesTheTextEnds() {
        val trackTop = 12f
        val h = 120f
        val max = 5000

        // سحب إلى ما فوق أعلى المسار → البداية. إلى ما تحت أسفله → النهاية.
        assertEquals(0, ScrollMath.dragTargetScroll(-500f, 0f, trackTop, track, h, max))
        assertEquals(max, ScrollMath.dragTargetScroll(5000f, 0f, trackTop, track, h, max))
        assertEquals(0, ScrollMath.dragTargetScroll(trackTop, 0f, trackTop, track, h, max))
        assertEquals(max, ScrollMath.dragTargetScroll(trackTop + track - h, 0f, trackTop, track, h, max))
    }

    @Test
    fun grabOffsetPreventsAJumpWhenTheDragStarts() {
        val trackTop = 12f
        val h = 120f
        val max = 5000
        val startScroll = 1700
        val ratio = ScrollMath.scrollRatio(startScroll, max)
        val topAtDown = ScrollMath.thumbTop(trackTop, ratio, track, h)
        val touchY = topAtDown + 37f                      // أمسك المستخدم المقبض في نقطة غير مركزه
        val grab = ScrollMath.grabOffset(touchY, topAtDown)

        assertEquals(37f, grab, 0.001f)

        // أول MOVE في الموضع نفسه لا يحرك النص (±1 بسبب التقريب).
        val target = ScrollMath.dragTargetScroll(touchY, grab, trackTop, track, h, max)

        assertTrue("target=$target", kotlin.math.abs(target - startScroll) <= 1)
    }

    @Test
    fun resultIsAlwaysInsideZeroToMaxScroll() {
        val trackTop = 8f

        for (max in listOf(1, 50, 2400, 123_456)) {
            var y = -300f

            while (y < 900f) {
                val t = ScrollMath.dragTargetScroll(y, 20f, trackTop, track, 120f, max)

                assertTrue("y=$y max=$max t=$t", t in 0..max)
                y += 7.3f
            }
        }
    }

    @Test
    fun slowAndFastDragsMapProportionallyAndLongerTextMovesFurtherPerThumbPixel() {
        val trackTop = 0f
        val h = 120f
        val span = track - h
        val max = 2600

        // إزاحة المقبض بمقدار Δ تحرك النص بـ Δ * max / span (ربط نسبي، لا سرعات ثابتة).
        val slow = ScrollMath.dragTargetScroll(10f, 0f, trackTop, track, h, max)
        val fast = ScrollMath.dragTargetScroll(130f, 0f, trackTop, track, h, max)

        assertEquals(Math.round(10f / span * max), slow)
        assertEquals(Math.round(130f / span * max), fast)
        assertTrue(fast > slow)

        // نص أطول → مسافة أكبر لحركة المقبض نفسها.
        val short = ScrollMath.dragTargetScroll(100f, 0f, trackTop, track, h, 1_000)
        val long = ScrollMath.dragTargetScroll(100f, 0f, trackTop, track, h, 100_000)

        assertTrue(long > short * 50)
    }

    @Test
    fun scrollSyncIsSuppressedWhileDraggingTheThumbToAvoidOscillation() {
        val state = ScrollThumbState()

        assertTrue(state.canSyncFromScroll())

        state.begin(150f, 100f)

        assertTrue(state.isDraggingThumb)
        assertEquals(50f, state.grabOffsetY, 0f)
        assertFalse(state.canSyncFromScroll()) // onScrollChanged لا يحدّث المقبض أثناء السحب

        state.end()

        assertFalse(state.isDraggingThumb)
        assertTrue(state.canSyncFromScroll())  // بعد الرفع تعود المزامنة
    }

    // ---------------- فحوص بنيوية نصية (لا تثبت سلوك Android) ----------------

    private val root = "src/main/java/com/arabicsmart/keyboard/keyboard/settings/"
    private val activity get() = File(root + "ClipEditActivity.kt").readText(Charsets.UTF_8)
    private val thumb get() = File(root + "ScrollThumbView.kt").readText(Charsets.UTF_8)
    private val fling get() = File(root + "FlingEditText.kt").readText(Charsets.UTF_8)

    @Test
    fun thumbAndFieldShareAFrameWithTheThumbOnTheLeftEdgeAndReservedPadding() {
        val a = activity

        assertTrue(a.contains("val editFrame = FrameLayout(this)"))
        assertTrue(a.contains("ScrollThumbView(this, editText)"))
        assertTrue(a.contains("FrameLayout.LayoutParams(thumbWidth, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.LEFT)"))
        assertTrue(a.contains("editText.paddingLeft + thumbWidth"))
        assertTrue(a.contains("root.addView(editFrame, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))"))
        assertTrue(thumb.contains("TOUCH_TARGET_DP = 28f"))
        assertTrue(thumb.contains("MIN_THUMB_DP = 40f"))
        // لا ScrollView متداخل.
        assertFalse(a.contains("ScrollView"))
    }

    @Test
    fun thumbNeverTouchesSelectionTextOrCursor() {
        val t = thumb

        assertFalse(t.contains("setSelection"))
        assertFalse(t.contains("selectionStart"))
        assertFalse(t.contains("selectionEnd"))
        assertFalse(t.contains("setText"))
        assertFalse(t.contains("requestFocus"))
        assertFalse(t.contains("bringPointIntoView"))
    }

    @Test
    fun thumbUsesTheFieldAsTheSingleSourceOfScrollTruth() {
        val t = thumb

        assertTrue(t.contains("target.scrollY"))
        assertTrue(t.contains("target.scrollToY("))
        assertTrue(t.contains("target.scrollRangeY()"))
        assertTrue(t.contains("target.abortFling()"))
        assertFalse(t.contains("scrollTo("))
        assertFalse(t.contains("OverScroller"))
    }

    @Test
    fun syncFromScrollIsGuardedByTheDraggingState() {
        val t = thumb

        assertTrue(t.contains("if (state.canSyncFromScroll())"))
        assertTrue(t.contains("target.onScrollPositionChanged = { refresh() }"))
        assertTrue(fling.contains("override fun onScrollChanged("))
        assertTrue(fling.contains("onScrollPositionChanged?.invoke()"))
    }

    @Test
    fun thumbOnlyInterceptsATouchThatStartsOnTheThumbItself() {
        val t = thumb

        assertTrue(t.contains("event.y < thumbTop || event.y > thumbTop + thumbHeight"))
        assertTrue(t.contains("state.begin(event.y, thumbTop)"))
        assertTrue(t.contains("requestDisallowInterceptTouchEvent(true)"))
        assertTrue(t.contains("visibility = INVISIBLE"))
        assertTrue(t.contains("ScrollMath.isScrollable(maxScroll)"))
    }

    @Test
    fun flingFieldStillKeepsItsMechanismsAfterTheAddition() {
        val f = fling

        assertTrue(f.contains("OverScroller(context)"))
        assertTrue(f.contains("VelocityTracker.obtain()"))
        assertTrue(f.contains("override fun computeScroll()"))
        assertTrue(f.contains("scroller.abortAnimation()"))
        assertTrue(f.contains("config.scaledMinimumFlingVelocity"))
        assertFalse(f.contains("setSelection"))
    }
}
