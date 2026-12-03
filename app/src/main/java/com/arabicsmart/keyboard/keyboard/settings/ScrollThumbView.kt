package com.arabicsmart.keyboard.settings

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.text.Editable
import android.text.TextWatcher
import android.view.MotionEvent
import android.view.View
import com.arabicsmart.keyboard.clip.ScrollMath
import com.arabicsmart.keyboard.clip.ScrollThumbState

/**
 * مؤشر تمرير رأسي بمقبض قابل للسحب بجانب [FlingEditText] (8.1-ج).
 *
 * - طبقة مستقلة في FrameLayout مشترك على الحافة اليسرى (بصريًا)، عرضها 28dp، والنص محجوز له حشوة بالعرض نفسه.
 * - لا يملك حالة تمرير: يقرأ scrollY وscrollRangeY من الحقل ويكتب عبر scrollToY فقط (مصدر وحيد للحقيقة).
 * - يظهر فقط عندما maxScrollY > 0 (قياسًا فعليًا)، ولا يستقبل لمسًا إلا إذا بدأ على المقبض نفسه.
 * - سحبه تمرير لا تحرير: لا يمس المؤشر ولا التحديد ولا النص.
 */
class ScrollThumbView(context: Context, private val target: FlingEditText) : View(context) {

    private val density = resources.displayMetrics.density
    private val minThumbPx = MIN_THUMB_DP * density
    private val margin = 4f * density
    private val state = ScrollThumbState()

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x33888888 }
    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xCC888888.toInt() }
    private val rect = RectF()

    private var scrollable = false
    private var trackTop = 0f
    private var trackHeight = 0f
    private var thumbHeight = 0f
    private var thumbTop = 0f

    init {
        visibility = INVISIBLE
        isClickable = false

        target.onScrollPositionChanged = { refresh() }
        target.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> refresh() }
        target.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}

            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}

            override fun afterTextChanged(s: Editable?) {
                // التخطيط يُحدَّث بعد تغيير النص: نعيد الحساب في الإطار التالي (تحميل/استعادة/تحرير).
                postOnAnimation { refresh() }
            }
        })
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        refresh()
    }

    /** يعيد حساب الظهور وارتفاع المقبض وموضعه من القياسات الفعلية. لا يغيّر الموضع أثناء السحب. */
    fun refresh() {
        val layout = target.layout

        if (layout == null || height <= 0) {
            scrollable = false
            visibility = INVISIBLE
            return
        }

        val viewport = ScrollMath.viewportHeight(target.height, target.paddingTop, target.paddingBottom)
        val maxScroll = ScrollMath.maxScrollY(layout.height, viewport)

        scrollable = ScrollMath.isScrollable(maxScroll)

        if (!scrollable) {
            visibility = INVISIBLE
            return
        }

        visibility = VISIBLE
        trackTop = margin
        trackHeight = (height - 2f * margin).coerceAtLeast(0f)
        thumbHeight = ScrollMath.thumbHeight(viewport.toFloat(), layout.height, minThumbPx, trackHeight)

        if (state.canSyncFromScroll()) {
            val ratio = ScrollMath.scrollRatio(target.scrollY, maxScroll)

            thumbTop = ScrollMath.thumbTop(trackTop, ratio, trackHeight, thumbHeight)
        }

        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        if (!scrollable) {
            return
        }

        val cx = width / 2f
        val half = 3f * density

        rect.set(cx - half, trackTop, cx + half, trackTop + trackHeight)
        canvas.drawRoundRect(rect, half, half, trackPaint)

        val thumbHalf = 5f * density

        rect.set(cx - thumbHalf, thumbTop, cx + thumbHalf, thumbTop + thumbHeight)
        canvas.drawRoundRect(rect, thumbHalf, thumbHalf, thumbPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                // لا نعترض إلا لمسة بدأت على المقبض نفسه؛ غيرها تمر إلى الحقل.
                if (!scrollable || event.y < thumbTop || event.y > thumbTop + thumbHeight) {
                    return false
                }

                target.abortFling()
                target.setExternalScrolling(true)
                state.begin(event.y, thumbTop)
                parent?.requestDisallowInterceptTouchEvent(true)

                return true
            }

            MotionEvent.ACTION_MOVE -> {
                if (!state.isDraggingThumb) {
                    return false
                }

                val max = target.scrollRangeY()

                thumbTop = ScrollMath.clampThumbTop(event.y - state.grabOffsetY, trackTop, trackHeight, thumbHeight)
                target.scrollToY(
                    ScrollMath.dragTargetScroll(event.y, state.grabOffsetY, trackTop, trackHeight, thumbHeight, max)
                )
                invalidate()

                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (!state.isDraggingThumb) {
                    return false
                }

                state.end()
                target.setExternalScrolling(false)
                parent?.requestDisallowInterceptTouchEvent(false)

                // بعد الرفع نعيد المزامنة مع الموضع النهائي الفعلي.
                refresh()

                return true
            }
        }

        return state.isDraggingThumb
    }

    companion object {
        const val MIN_THUMB_DP = 40f
        const val TOUCH_TARGET_DP = 28f
    }
}
