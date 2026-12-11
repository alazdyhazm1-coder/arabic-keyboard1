package com.arabicsmart.keyboard.vault

import android.content.Context
import android.graphics.Typeface
import android.content.res.ColorStateList
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import com.arabicsmart.keyboard.keyboard.KeyboardTheme
import com.arabicsmart.keyboard.keyboard.ThemeSlot

/** واجهة PIN داخل مساحة لوحة المفاتيح. لا تملك منطق الخزنة أو التحقق؛ تعرض الحالة وتعيد PIN كـCharArray. */
class VaultPinPanel(
    private val context: Context,
    private val themeProvider: () -> KeyboardTheme,
    private val callbacks: Callbacks
) {
    interface Callbacks {
        fun onUnlock(pin: CharArray)
        fun onReset(pin: CharArray)
        fun onBack()
        fun onRetryWindowEnded()
    }

    val view = LinearLayout(context)
    private val main = Handler(Looper.getMainLooper())
    private val digits = CharArray(6)
    private var digitCount = 0
    private var resetting = false
    private var confirmingReset = false
    private var firstResetPin: CharArray? = null
    private var verifying = false
    private var lockedUntilElapsed = 0L
    private var statusText: TextView? = null
    private var promptText: TextView? = null
    private var dots: LinearLayout? = null
    private var resetLink: TextView? = null
    private var keypad: LinearLayout? = null
    private var countdownRunnable: Runnable? = null
    private var disposed = false

    private val theme: KeyboardTheme get() = themeProvider()
    private fun dp(value: Int): Int = (value * context.resources.displayMetrics.density).toInt()
    private fun color(slot: ThemeSlot): Int = theme.color(slot)

    init {
        view.orientation = LinearLayout.VERTICAL
        view.gravity = Gravity.CENTER
        view.layoutDirection = View.LAYOUT_DIRECTION_RTL
        view.setPadding(dp(8), dp(2), dp(8), dp(2))
        view.setBackgroundColor(color(ThemeSlot.KEYBOARD_BG))
        build()
        renderDots()
    }

    private fun rounded(fill: Int, radius: Int = 10, stroke: Int? = null): GradientDrawable =
        GradientDrawable().apply {
            setColor(fill)
            cornerRadius = dp(radius).toFloat()
            if (stroke != null) setStroke(dp(1), stroke)
        }

    private fun ripple(fill: Int): RippleDrawable = RippleDrawable(
        ColorStateList.valueOf(color(ThemeSlot.POPUP_HIGHLIGHT)),
        rounded(fill, 8),
        null
    )

    private fun text(value: String, size: Float, slot: ThemeSlot, bold: Boolean = false): TextView =
        TextView(context).apply {
            text = value
            includeFontPadding = false
            textSize = size
            setTextColor(color(slot))
            gravity = Gravity.CENTER
            if (bold) setTypeface(typeface, Typeface.BOLD)
        }

    private fun build() {
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        val title = text("الحافظة", 16f, ThemeSlot.KEY_TEXT, true)
        header.addView(title, LinearLayout.LayoutParams(0, dp(26), 1f))
        val back = text("رجوع", 12f, ThemeSlot.STATUS_TEXT)
        back.setPadding(dp(10), 0, dp(10), 0)
        back.setOnClickListener { callbacks.onBack() }
        header.addView(back, LinearLayout.LayoutParams(dp(54), dp(26)))
        view.addView(header, LinearLayout.LayoutParams(-1, dp(26)))

        val prompt = text("أدخل الرقم السري لفتح الحافظة", 13f, ThemeSlot.STATUS_TEXT)
        promptText = prompt
        view.addView(prompt, LinearLayout.LayoutParams(-1, dp(20)))

        val dotRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutDirection = View.LAYOUT_DIRECTION_LTR
        }
        dots = dotRow
        view.addView(dotRow, LinearLayout.LayoutParams(-1, dp(22)))

        val status = text("", 12f, ThemeSlot.WARNING_TEXT)
        statusText = status
        view.addView(status, LinearLayout.LayoutParams(-1, dp(16)))

        val grid = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_LTR
        }
        keypad = grid
        val rows = listOf(listOf("1", "2", "3", "4", "5"), listOf("6", "7", "8", "9", "0"))
        for (row in rows) {
            val line = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                layoutDirection = View.LAYOUT_DIRECTION_LTR
            }
            for (digit in row) {
                val key = keyButton(digit) { append(digit[0]) }
                line.addView(key, LinearLayout.LayoutParams(0, dp(48), 1f).apply {
                    setMargins(dp(2), 0, dp(2), 0)
                })
            }
            grid.addView(line, LinearLayout.LayoutParams(-1, dp(48)))
        }
        val deleteRow = LinearLayout(context).apply {
            gravity = Gravity.CENTER
        }
        val delete = text("حذف", 13f, ThemeSlot.KEY_TEXT, true).apply {
            contentDescription = "حذف آخر رقم"
            background = ripple(color(ThemeSlot.FUNCTION_KEY_BG))
            setOnClickListener { deleteLast() }
        }
        deleteRow.addView(delete, LinearLayout.LayoutParams(dp(120), dp(48)))
        grid.addView(deleteRow, LinearLayout.LayoutParams(-1, dp(48)))
        view.addView(grid, LinearLayout.LayoutParams(-1, dp(144)))

        val forgot = text("نسيت كلمة المرور؟", 12f, ThemeSlot.POPUP_HIGHLIGHT)
        resetLink = forgot
        forgot.setOnClickListener { beginReset() }
        view.addView(forgot, LinearLayout.LayoutParams(-1, dp(18)))
    }

    private fun keyButton(label: String, action: () -> Unit): TextView =
        text(label, 19f, ThemeSlot.KEY_TEXT, true).apply {
            contentDescription = "رقم $label"
            background = ripple(color(ThemeSlot.LETTER_KEY_BG))
            setOnClickListener {
                if (!verifying && (resetting || remainingLockoutMillis() <= 0L)) action()
            }
        }

    private fun append(char: Char) {
        if (digitCount >= 6 || verifying || (!resetting && remainingLockoutMillis() > 0L)) return
        digits[digitCount++] = char
        renderDots()
        if (digitCount == 6) {
            if (resetting) {
                handleResetEntry()
            } else {
                verifying = true
                setStatus("جارٍ التحقق…", false)
                val submitted = digits.copyOf()
                clearDigits()
                callbacks.onUnlock(submitted)
            }
        }
    }

    private fun handleResetEntry() {
        val entered = digits.copyOf()
        clearDigits()
        if (!confirmingReset) {
            firstResetPin?.fill('\u0000')
            firstResetPin = entered
            confirmingReset = true
            promptText?.text = "تأكيد الرقم السري الجديد"
            setStatus("أعد إدخال الرقم السري الجديد للتأكيد", false)
        } else {
            val first = firstResetPin
            firstResetPin = null
            confirmingReset = false
            resetting = false
            if (first == null || !first.contentEquals(entered)) {
                first?.fill('\u0000')
                entered.fill('\u0000')
                promptText?.text = "إعادة تعيين رقم الحافظة"
                setStatus("الرقمان غير متطابقين. حاول مجددًا.", true)
            } else {
                first.fill('\u0000')
                promptText?.text = "إعادة تعيين رقم الحافظة"
                verifying = true
                setStatus("تحقق من قفل الهاتف لإعادة التعيين", false)
                callbacks.onReset(entered)
                entered.fill('\u0000')
            }
        }
        updateControls()
    }

    private fun beginReset() {
        if (verifying) return
        resetting = true
        confirmingReset = false
        firstResetPin?.fill('\u0000')
        firstResetPin = null
        clearDigits()
        promptText?.text = "إعادة تعيين رقم الحافظة"
        setStatus("أدخل رقمًا سريًا جديدًا من 6 أرقام", false)
        updateControls()
    }

    private fun deleteLast() {
        if (digitCount > 0 && !verifying && (resetting || remainingLockoutMillis() <= 0L)) {
            digits[--digitCount] = '\u0000'
            renderDots()
        }
    }

    private fun clearDigits() {
        digits.fill('\u0000')
        digitCount = 0
        renderDots()
    }

    private fun renderDots() {
        val row = dots ?: return
        row.removeAllViews()
        repeat(6) { index ->
            val dot = View(context)
            val filled = index < digitCount
            dot.background = rounded(
                if (filled) color(ThemeSlot.POPUP_HIGHLIGHT) else color(ThemeSlot.KEYBOARD_BG),
                20,
                color(ThemeSlot.STATUS_TEXT)
            )
            row.addView(dot, LinearLayout.LayoutParams(dp(17), dp(17)).apply {
                setMargins(dp(7), 0, dp(7), 0)
            })
        }
    }

    fun showState(state: VaultState) {
        verifying = false
        if (state.retryAfterMillis > 0L) {
            startCountdown(state.retryAfterMillis)
        } else {
            stopCountdown()
            promptText?.text = if (resetting) "إعادة تعيين رقم الحافظة" else "أدخل الرقم السري لفتح الحافظة"
            setStatus(if (resetting) "أدخل رقمًا سريًا جديدًا من 6 أرقام" else "أدخل الرقم السري لفتح الحافظة", false)
        }
        updateControls()
    }

    fun showOutcome(outcome: VaultOutcome) {
        verifying = false
        if (outcome.ok) {
            stopCountdown()
            return
        }
        clearDigits()
        if (outcome.state.retryAfterMillis > 0L) {
            startCountdown(outcome.state.retryAfterMillis)
            updateControls()
            return
        }
        when (outcome.error) {
            VaultError.WRONG_PIN -> setStatus("الرقم السري غير صحيح", true)
            VaultError.LOCKED_OUT -> startCountdown(maxOf(outcome.retryAfterMillis, outcome.state.retryAfterMillis))
            VaultError.PEPPER_MISSING -> setStatus("تعذر فتح الخزنة. استخدم استعادة الوصول إن كانت متاحة.", true)
            VaultError.KEY_MISSING, VaultError.KEY_INVALIDATED -> setStatus("تعذر استخدام مفتاح الجهاز. راجع إعدادات حماية الجهاز.", true)
            VaultError.AUTH_CANCELED -> setStatus("أُلغيت مصادقة الجهاز. لم يتغير الرقم السري.", true)
            VaultError.AUTH_REQUIRED -> setStatus("يلزم التحقق من قفل الهاتف أولًا.", true)
            VaultError.INVALID_PIN -> setStatus("أدخل ستة أرقام صحيحة.", true)
            else -> setStatus("تعذر إكمال العملية. لم تُغيَّر بيانات الخزنة.", true)
        }
        updateControls()
    }

    fun showMessage(message: String, warning: Boolean = false) {
        verifying = false
        setStatus(message, warning)
        updateControls()
    }

    private fun setStatus(message: String, warning: Boolean) {
        statusText?.text = message
        statusText?.setTextColor(color(if (warning) ThemeSlot.WARNING_TEXT else ThemeSlot.STATUS_TEXT))
    }

    private fun remainingLockoutMillis(): Long = maxOf(0L, lockedUntilElapsed - SystemClock.elapsedRealtime())

    private fun startCountdown(millis: Long) {
        stopCountdown()
        lockedUntilElapsed = SystemClock.elapsedRealtime() + millis
        val runnable = object : Runnable {
            override fun run() {
                if (disposed) return
                val remaining = remainingLockoutMillis()
                if (remaining <= 0L) {
                    lockedUntilElapsed = 0L
                    setStatus("انتهت المهلة. يمكنك المحاولة الآن.", false)
                    updateControls()
                    callbacks.onRetryWindowEnded()
                } else {
                    if (resetting) {
                        setStatus("يمكنك استعادة الوصول بعد تأكيد قفل الهاتف", false)
                    } else {
                        val seconds = (remaining + 999L) / 1000L
                        setStatus("انتظر $seconds ثانية قبل المحاولة التالية", true)
                    }
                    main.postDelayed(this, 250L)
                }
            }
        }
        countdownRunnable = runnable
        runnable.run()
        updateControls()
    }

    private fun stopCountdown() {
        countdownRunnable?.let { main.removeCallbacks(it) }
        countdownRunnable = null
        lockedUntilElapsed = 0L
    }

    private fun updateControls() {
        val disabled = verifying || (!resetting && remainingLockoutMillis() > 0L)
        keypad?.alpha = if (disabled) 0.45f else 1f
        resetLink?.alpha = if (verifying) 0.45f else 1f
        resetLink?.text = if (resetting) "إلغاء إعادة التعيين" else "نسيت كلمة المرور؟"
        resetLink?.setOnClickListener {
            if (resetting) {
                resetting = false
                confirmingReset = false
                firstResetPin?.fill('\u0000')
                firstResetPin = null
                clearDigits()
                promptText?.text = "أدخل الرقم السري لفتح الحافظة"
                setStatus("أدخل الرقم السري لفتح الحافظة", false)
            } else {
                beginReset()
            }
            updateControls()
        }
    }

    fun dispose() {
        disposed = true
        stopCountdown()
        firstResetPin?.fill('\u0000')
        firstResetPin = null
        digits.fill('\u0000')
        digitCount = 0
    }
}
