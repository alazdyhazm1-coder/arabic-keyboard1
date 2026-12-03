package com.arabicsmart.keyboard

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * فحوص بنيوية نصية لتنفيذ التمرير والنفض واستقلال المؤشر (8.1-ب §3–6). لا تثبت سلوك Android الفعلي
 * (النفض والمؤشر والمقابض تحتاج اختبار POCO X2)؛ تثبت فقط أن الشيفرة تتبع الشروط الملزمة.
 */
class ClipScrollStructureTest {

    private val root = "src/main/java/com/arabicsmart/keyboard/keyboard/"
    private val fling get() = File(root + "settings/FlingEditText.kt").readText(Charsets.UTF_8)
    private val activity get() = File(root + "settings/ClipEditActivity.kt").readText(Charsets.UTF_8)

    @Test
    fun activityUsesTheFlingFieldWithoutReplacingTheScreen() {
        assertTrue(activity.contains("editText = FlingEditText(this)"))
        assertEquals(1, Regex("editText = ").findAll(activity).count())
    }

    @Test
    fun flingUsesOverScrollerAndSystemThresholdsNotConstants() {
        val f = fling

        assertTrue(f.contains("OverScroller(context)"))
        assertTrue(f.contains("config.scaledMinimumFlingVelocity"))
        assertTrue(f.contains("config.scaledMaximumFlingVelocity"))
        assertTrue(f.contains("config.scaledTouchSlop"))
        assertTrue(f.contains("ScrollMath.flingVelocity(t.yVelocity, minFling, maxFling)"))
        assertTrue(f.contains("scroller.fling(0, scrollY, 0, velocity.toInt(), 0, 0, 0, max)"))
        assertFalse(Regex("fling\\([^)]*[0-9]{3,}").containsMatchIn(f))
    }

    @Test
    fun touchDuringFlingAbortsTheAnimationAndSwallowsTheGesture() {
        val f = fling

        assertTrue(f.contains("scroller.abortAnimation()"))
        assertTrue(f.contains("ownGesture = wasFlinging"))
        assertTrue(f.contains("if (wasFlinging) {\n                    return true"))
    }

    @Test
    fun dragCancelsTheFrameworkGestureSoCursorAndSelectionAreNeverMoved() {
        val f = fling

        assertTrue(f.contains("cancel.action = MotionEvent.ACTION_CANCEL"))
        assertTrue(f.contains("super.dispatchTouchEvent(cancel)"))
        // لا تغيير تلقائي للمؤشر أو التحديد في هذا الصنف.
        assertFalse(f.contains("setSelection"))
        assertFalse(f.contains("selectionStart ="))
        assertFalse(f.contains("selectionEnd ="))
        assertFalse(f.contains("bringPointIntoView"))
        assertFalse(f.contains("moveCursorToVisibleOffset"))
    }

    @Test
    fun longPressAndStaticTapStayOnTheFrameworkPath() {
        val f = fling

        assertTrue(f.contains("ViewConfiguration.getLongPressTimeout()"))
        assertTrue(f.contains("ScrollMath.isTap(event.x - downX, event.y - downY, touchSlop)"))
        assertTrue(f.contains("return super.dispatchTouchEvent(event)"))
        // المحرر لا يُنقل لمسته بعد السحب: لا يصل ACTION_UP إلى مستمع «أول لمسة».
        assertTrue(activity.contains("if (!firstTapDone && event.actionMasked == MotionEvent.ACTION_UP && loaded)"))
    }

    @Test
    fun boundsFollowTheApprovedFormulas() {
        val f = fling

        assertTrue(f.contains("ScrollMath.viewportHeight(height, paddingTop, paddingBottom)"))
        assertTrue(f.contains("ScrollMath.maxScrollY(layout.height, viewport)"))
        assertTrue(f.contains("ScrollMath.clampScroll(scroller.currY, maxScrollY())"))
        assertTrue(f.contains("ScrollMath.dragScroll(scrollY, lastY, event.y, maxScrollY())"))
    }

    @Test
    fun noNewPermissionsOrNetworkLibrariesWereAdded() {
        val manifest = File("src/main/AndroidManifest.xml").readText(Charsets.UTF_8)

        assertFalse(manifest.contains("android.permission.INTERNET"))
    }
}
