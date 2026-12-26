package com.arabicsmart.keyboard.clip

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import com.arabicsmart.keyboard.keyboard.KeyboardTheme
import com.arabicsmart.keyboard.keyboard.ThemeSlot
import com.arabicsmart.keyboard.keyboard.ToolIds

/** يضمن أن قرار المستخدم (متابعة أو إلغاء) يُنفَّذ مرة واحدة فقط مهما تكرر الضغط. */
class OneShot {
    private var fired = false

    fun tryFire(): Boolean {
        if (fired) {
            return false
        }

        fired = true
        return true
    }
}

/**
 * شاشة تأكيد المشاركة المستقلة: رسالة الإفصاح وزرّان فقط («متابعة» و«إلغاء»). تُعرض وحدها بدل كل
 * واجهة لوحة المفاتيح (KeyboardView.showExclusive)، ولا تحمل معاينة نص ولا أدوات عارض.
 * لا تُطلق المشاركة بنفسها: القرار يعود إلى [Callbacks] مرة واحدة فقط.
 */
class ShareConfirmPanel(
    private val context: Context,
    private val themeProvider: () -> KeyboardTheme,
    private val callbacks: Callbacks
) {

    interface Callbacks {
        fun onProceed()
        fun onCancel()
    }

    val view = LinearLayout(context)

    private val theme: KeyboardTheme get() = themeProvider()
    private val decision = OneShot()
    private lateinit var body: TextView
    private lateinit var buttonsRow: LinearLayout

    init {
        build()
    }

    private fun dp(value: Int): Int =
        (value * context.resources.displayMetrics.density).toInt()

    private fun rounded(fill: Int): GradientDrawable {
        val shape = GradientDrawable()
        shape.setColor(fill)
        shape.cornerRadius = dp(8).toFloat()
        return shape
    }

    private fun button(label: String, onClick: () -> Unit): TextView {
        val style = theme.toolStyle(ToolIds.CLIPBOARD)
        val b = TextView(context)

        b.text = label
        b.gravity = Gravity.CENTER
        b.textSize = 15f
        b.isSingleLine = true
        b.setTextColor(style.icon)
        b.background = rounded(style.background)
        b.setPadding(dp(8), dp(12), dp(8), dp(12))
        b.setOnClickListener { onClick() }

        return b
    }

    /** بعد «متابعة»: الرسالة تصير حالة التجهيز ويختفي الزرّان فلا يتكرر القرار. */
    private fun showPreparing() {
        body.text = ClipShareMessages.PREPARING_SHARE
        buttonsRow.visibility = View.GONE
    }

    private fun build() {
        view.orientation = LinearLayout.VERTICAL
        view.gravity = Gravity.CENTER
        view.layoutDirection = View.LAYOUT_DIRECTION_RTL
        view.setBackgroundColor(theme.color(ThemeSlot.KEYBOARD_BG))
        view.setPadding(dp(10), dp(8), dp(10), dp(8))

        // يمنع وصول اللمس إلى أي شيء خلف الشاشة.
        view.isClickable = true

        val card = LinearLayout(context)
        card.orientation = LinearLayout.VERTICAL
        card.background = rounded(theme.color(ThemeSlot.LETTER_KEY_BG))
        card.setPadding(dp(12), dp(12), dp(12), dp(10))

        body = TextView(context)
        body.text = ClipShareMessages.SHARE_WARNING
        body.textSize = 14f
        body.setTextColor(theme.color(ThemeSlot.KEY_TEXT))
        card.addView(body)

        val row = LinearLayout(context)
        row.orientation = LinearLayout.HORIZONTAL
        buttonsRow = row

        val rowParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        rowParams.topMargin = dp(10)

        val proceed = button(ClipShareMessages.SHARE_PROCEED) {
            if (decision.tryFire()) {
                // تبقى الشاشة حاجبة أثناء التجهيز؛ الإغلاق بيد الخدمة بعد إطلاق المشاركة أو فشلها.
                showPreparing()
                callbacks.onProceed()
            }
        }

        val cancel = button(ClipShareMessages.SHARE_CANCEL) {
            if (decision.tryFire()) {
                callbacks.onCancel()
            }
        }

        val half = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        half.setMargins(dp(3), 0, dp(3), 0)

        row.addView(proceed, half)
        row.addView(cancel, LinearLayout.LayoutParams(half))

        card.addView(row, rowParams)

        view.addView(
            card,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
    }
}
