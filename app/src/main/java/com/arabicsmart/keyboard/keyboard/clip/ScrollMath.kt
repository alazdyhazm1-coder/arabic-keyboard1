package com.arabicsmart.keyboard.clip

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * حسابات التمرير والنفض (8.1-ب §4–6): دوال نقية بلا Android، بالمعادلات المعتمدة حرفيًا.
 * لا مقبض تمرير مخصص في التصميم الحالي، فلا حسابات للمقبض هنا.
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
}
