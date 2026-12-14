package com.arabicsmart.keyboard.settings

import android.content.Context
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.ViewConfiguration
import android.widget.EditText
import android.widget.OverScroller
import com.arabicsmart.keyboard.clip.ScrollMath

/**
 * حقل تعديل بتمرير نفض (Fling) فعلي ومؤشر كتابة مستقل عن التمرير (8.1-ب §3–6).
 *
 * السبب: EditText الأصلي يسحب المحتوى دون قصور ذاتي، وعند رفع الإصبع بعد السحب ينقل الإطار المؤشر
 * إلى النطاق المرئي (تصحيح تلقائي لموضع المؤشر). الحل الموضعي:
 * - النقرة الثابتة، الضغط المطوّل، مقابض التحديد، النسخ/القص/اللصق والكتابة تبقى كلها على مسار الإطار.
 * - عند تجاوز السحب touchSlop يُلغى مسار الإطار للمسة (ACTION_CANCEL) ويتولى هذا الصنف التمرير وحده
 *   فلا يصله ACTION_UP، فلا يتحرك المؤشر ولا تتغير المنطقة المحددة.
 * - عند الرفع بسرعة فوق scaledMinimumFlingVelocity يبدأ OverScroller نفضًا يستمر حتى يتوقف تدريجيًا.
 * - لمس الشاشة أثناء الانزلاق يوقفه فورًا (abortAnimation) ويستهلك اللمسة كاملةً فلا تُحسب نقرة.
 */
class FlingEditText(context: Context) : EditText(context) {

    /** يُستدعى بعد superclass لكل تغير في موضع المؤشر أو التحديد. */
    var onSelectionPositionChanged: ((Int, Int) -> Unit)? = null

    private val scroller = OverScroller(context)
    private val config = ViewConfiguration.get(context)
    private val touchSlop = config.scaledTouchSlop
    private val minFling = config.scaledMinimumFlingVelocity.toFloat()
    private val maxFling = config.scaledMaximumFlingVelocity.toFloat()
    private val longPressMs = ViewConfiguration.getLongPressTimeout().toLong()

    private var tracker: VelocityTracker? = null
    private var downX = 0f
    private var downY = 0f
    private var lastY = 0f

    /** المسار الحالي للمسة: للإطار (نقرة/ضغط مطوّل)، أو لهذا الصنف (سحب/نفض). */
    private var ownGesture = false
    private var frameworkGesture = true

    /** هل كانت آخر لمسة سحبًا (لا نقرة)؟ */
    var lastGestureWasDrag = false
        private set

    /** أثناء السحب أو النفض: لا يُغيَّر المؤشر ولا التحديد من هذا المسار. */
    var isScrollingOrFlinging = false
        private set

    private fun maxScrollY(): Int {
        val layout = layout ?: return 0
        val viewport = ScrollMath.viewportHeight(height, paddingTop, paddingBottom)

        return ScrollMath.maxScrollY(layout.height, viewport)
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val wasFlinging = !scroller.isFinished

                if (wasFlinging) {
                    scroller.abortAnimation()
                }

                tracker?.recycle()
                tracker = VelocityTracker.obtain()
                downX = event.x
                downY = event.y
                lastY = event.y
                lastGestureWasDrag = false

                // لمسة أثناء الانزلاق: توقفه وتصير كلها لهذا الصنف (لا نقرة ولا نقل مؤشر).
                ownGesture = wasFlinging
                frameworkGesture = !wasFlinging
                isScrollingOrFlinging = wasFlinging

                if (wasFlinging) {
                    return true
                }
            }
        }

        tracker?.addMovement(event)

        if (!ownGesture && frameworkGesture && event.actionMasked == MotionEvent.ACTION_MOVE) {
            val longPressed = event.eventTime - event.downTime >= longPressMs
            val moved = !ScrollMath.isTap(event.x - downX, event.y - downY, touchSlop)

            if (moved && !longPressed) {
                // بداية سحب: يُسحب المسار من الإطار قبل أن يختار مؤشرًا أو تحديدًا.
                ownGesture = true
                frameworkGesture = false
                lastGestureWasDrag = true
                isScrollingOrFlinging = true
                lastY = event.y

                val cancel = MotionEvent.obtain(event)
                cancel.action = MotionEvent.ACTION_CANCEL
                super.dispatchTouchEvent(cancel)
                cancel.recycle()

                return true
            }
        }

        if (ownGesture) {
            when (event.actionMasked) {
                MotionEvent.ACTION_MOVE -> {
                    lastGestureWasDrag = true
                    scrollTo(0, ScrollMath.dragScroll(scrollY, lastY, event.y, maxScrollY()))
                    lastY = event.y
                }

                MotionEvent.ACTION_UP -> finishOwnGesture(true)
                MotionEvent.ACTION_CANCEL -> finishOwnGesture(false)
            }

            return true
        }

        return super.dispatchTouchEvent(event)
    }

    private fun finishOwnGesture(allowFling: Boolean) {
        val t = tracker

        ownGesture = false
        frameworkGesture = true

        var velocity = 0f

        if (allowFling && t != null) {
            t.computeCurrentVelocity(1000, maxFling)
            velocity = ScrollMath.flingVelocity(t.yVelocity, minFling, maxFling)
        }

        t?.recycle()
        tracker = null

        val max = maxScrollY()

        if (velocity != 0f && max > 0) {
            scroller.fling(0, scrollY, 0, velocity.toInt(), 0, 0, 0, max)
            isScrollingOrFlinging = true
            postInvalidateOnAnimation()
        } else {
            isScrollingOrFlinging = false
        }
    }

    override fun computeScroll() {
        super.computeScroll()

        if (scroller.computeScrollOffset()) {
            scrollTo(0, ScrollMath.clampScroll(scroller.currY, maxScrollY()))
            postInvalidateOnAnimation()
        } else if (isScrollingOrFlinging && !ownGesture && scroller.isFinished) {
            isScrollingOrFlinging = false
        }
    }

    override fun onSelectionChanged(selStart: Int, selEnd: Int) {
        super.onSelectionChanged(selStart, selEnd)
        onSelectionPositionChanged?.invoke(selStart, selEnd)
    }

    /** مستمع يُنادى بعد كل تغيّر في scrollY (لمزامنة مقبض التمرير). */
    var onScrollPositionChanged: (() -> Unit)? = null

    override fun onScrollChanged(horiz: Int, vert: Int, oldHoriz: Int, oldVert: Int) {
        super.onScrollChanged(horiz, vert, oldHoriz, oldVert)
        onScrollPositionChanged?.invoke()
    }

    /** أقصى تمرير ممكن الآن (0 إن لم يتجاوز النص المساحة المرئية). مصدر وحيد لحالة التمرير: scrollY هذا الحقل. */
    fun scrollRangeY(): Int = maxScrollY()

    /** يوقف أي انزلاق جارٍ فورًا (يُستخدم عند بدء سحب المقبض). */
    fun abortFling() {
        scroller.abortAnimation()
        isScrollingOrFlinging = false
    }

    /** تمرير مباشر مقيّد إلى [y]؛ لا يمس المؤشر ولا التحديد. */
    fun scrollToY(y: Int) {
        scrollTo(0, ScrollMath.clampScroll(y, maxScrollY()))
    }

    /** يعلّم أن تمريرًا خارجيًا (المقبض) جارٍ فلا تُصحَّح مواضع المؤشر خلاله. */
    fun setExternalScrolling(active: Boolean) {
        isScrollingOrFlinging = active
    }

    override fun onDetachedFromWindow() {
        scroller.abortAnimation()
        tracker?.recycle()
        tracker = null
        isScrollingOrFlinging = false

        super.onDetachedFromWindow()
    }
}
