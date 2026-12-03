package com.arabicsmart.keyboard.clip

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * حسابات التمرير والنفض (8.1-ب §4–6): دوال نقية بلا Android، بالمعادلات المعتمدة حرفيًا.
 * يشمل حسابات مقبض التمرير القابل للسحب في ClipEditActivity (8.1-ج).
 */
object ScrollMath {

    /** viewportHeight = view.height - paddingTop - paddingBottom */
    fun viewportHeight(viewHeight: Int, paddingTop: Int, paddingBottom: Int): Int =
        viewHeight - paddingTop - paddingBottom

    /** maxScrollY = max(0, layout.height - viewportHeight) */
    fun maxScrollY(layoutHeight: Int, viewportHeight: Int): Int = max(0, layoutHeight - viewportHeight)

    /** scrollRatio = maxScrollY == 0 ? 0 : (scrollY / maxScrollY).coerceIn(0, 1) */
    fun scrollRatio(scrollY: Int, maxScrollY: Int): Float =
        if (maxScrollY == 0) 0f else (scrollY.toFloat() / maxScrollY.toFloat()).coerceIn(0f, 1f)

    /** يمنع التمرير خارج [0, maxScrollY]. */
    fun clampScroll(scrollY: Int, maxScrollY: Int): Int = min(max(scrollY, 0), max(maxScrollY, 0))

    /** النص قابل للتمرير فقط إن كان maxScrollY > 0 (قياس فعلي بعد اكتمال التخطيط). */
    fun isScrollable(maxScrollY: Int): Boolean = maxScrollY > 0

    /**
     * نقرة ثابتة لا سحب: abs(dx) < touchSlop && abs(dy) < touchSlop. ما عداها سحب أو نفض
     * فلا ينتقل المؤشر إلى موضع اللمس النهائي.
     */
    fun isTap(dx: Float, dy: Float, touchSlop: Int): Boolean = abs(dx) < touchSlop && abs(dy) < touchSlop

    /**
     * سرعة النفض للمُمرِّر: velocityY = -yVelocity (السحب للأعلى يزيد scrollY). تحت الحد الأدنى
     * (scaledMinimumFlingVelocity) لا نفض (0)، وفوق الأقصى تُقيَّد (scaledMaximumFlingVelocity).
     */
    fun flingVelocity(trackerYVelocity: Float, minVelocity: Float, maxVelocity: Float): Float {
        val v = -trackerYVelocity

        if (abs(v) < minVelocity) {
            return 0f
        }

        return v.coerceIn(-maxVelocity, maxVelocity)
    }

    /** موضع التمرير الجديد أثناء السحب المباشر: الإصبع للأعلى (deltaY سالب) يزيد scrollY، مع التقييد. */
    fun dragScroll(currentScrollY: Int, previousTouchY: Float, touchY: Float, maxScrollY: Int): Int =
        clampScroll(currentScrollY + Math.round(previousTouchY - touchY), maxScrollY)

    // ---------------- مقبض التمرير القابل للسحب ----------------

    /**
     * ارتفاع المقبض: rawThumbHeight = viewportHeight * (viewportHeight / max(1, layout.height))، مقيّدًا بين
     * الحد الأدنى (minThumbPx) وارتفاع المسار. إن كان المسار أصغر من الحد الأدنى يُخفَّض الحد الأدنى الفعلي
     * إلى ارتفاع المسار فلا ينشأ نطاق coerceIn غير صالح.
     */
    fun thumbHeight(viewportHeight: Float, layoutHeight: Int, minThumbPx: Float, trackHeight: Float): Float {
        if (trackHeight <= 0f) {
            return 0f
        }

        val raw = viewportHeight * (viewportHeight / max(1, layoutHeight).toFloat())
        val lower = min(minThumbPx, trackHeight)

        return raw.coerceIn(lower, trackHeight)
    }

    /** thumbTop = trackTop + scrollRatio * (trackHeight - thumbHeight) */
    fun thumbTop(trackTop: Float, scrollRatio: Float, trackHeight: Float, thumbHeight: Float): Float =
        trackTop + scrollRatio * (trackHeight - thumbHeight)

    /** عند ACTION_DOWN: grabOffsetY = initialTouchY - thumbTopAtDown (فلا يقفز مركز المقبض إلى الإصبع). */
    fun grabOffset(initialTouchY: Float, thumbTopAtDown: Float): Float = initialTouchY - thumbTopAtDown

    /** clampedThumbTop = (touchY - grabOffsetY).coerceIn(trackTop, trackTop + trackHeight - thumbHeight) */
    fun clampThumbTop(rawTop: Float, trackTop: Float, trackHeight: Float, thumbHeight: Float): Float =
        rawTop.coerceIn(trackTop, max(trackTop, trackTop + trackHeight - thumbHeight))

    /**
     * targetScrollY = round(dragRatio * maxScrollY) حيث
     * dragRatio = (clampedThumbTop - trackTop) / max(1, trackHeight - thumbHeight). الناتج داخل 0..maxScrollY.
     */
    fun dragTargetScroll(
        touchY: Float,
        grabOffsetY: Float,
        trackTop: Float,
        trackHeight: Float,
        thumbHeight: Float,
        maxScrollY: Int
    ): Int {
        val clamped = clampThumbTop(touchY - grabOffsetY, trackTop, trackHeight, thumbHeight)
        val dragRatio = (clamped - trackTop) / max(1f, trackHeight - thumbHeight)

        return clampScroll(Math.round(dragRatio * maxScrollY), maxScrollY)
    }
}

/**
 * حالة سحب المقبض: أثناء isDraggingThumb يُمنع تحديث موضع المقبض من onScrollChanged لأن المقبض هو المتحكم
 * الوحيد وإلا تذبذب بين تحديث المقبض وتحديث النص (8.1-ج §5).
 */
class ScrollThumbState {

    var isDraggingThumb = false
        private set

    var grabOffsetY = 0f
        private set

    fun begin(initialTouchY: Float, thumbTopAtDown: Float) {
        isDraggingThumb = true
        grabOffsetY = ScrollMath.grabOffset(initialTouchY, thumbTopAtDown)
    }

    fun end() {
        isDraggingThumb = false
    }

    /** هل يجوز تحديث موضع المقبض من تغيّر التمرير؟ لا أثناء السحب. */
    fun canSyncFromScroll(): Boolean = !isDraggingThumb
}
