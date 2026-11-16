package com.arabicsmart.keyboard.keyboard

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView

data class ToolbarState(
    val undoEnabled: Boolean,
    val modeLabel: String,
    val strategyLabel: String,
    val sendLabel: String,
    val status: String,
    val warning: Boolean
)

class KeyboardView(
    context: Context,
    private val listener: Listener
) : LinearLayout(context) {

    interface Listener {
        fun onKey(key: Key)

        /** تكرار الحذف أثناء الإمساك، مع تحديد ما إذا كان حذف وحدة كاملة. */
        fun onBackspaceRepeat(wordMode: Boolean)

        /** اختيار بديل أو علامة تشكيل من قائمة الضغط المطوّل على حرف. */
        fun onAlternateSelected(text: String, replaceBase: Boolean)

        fun onEnterLongPress()
        fun onUndoClick()
        fun onModeClick()
        fun onStrategyClick()
        fun onSendToggleClick()
    }

    private class PopupItem(
        val view: TextView,
        val output: String,
        val replaceBase: Boolean
    )

    private val uiHandler = Handler(Looper.getMainLooper())
    private var repeater: Runnable? = null
    private var backspaceDownTime = 0L
    private var backspaceCancelled = false

    private var longPressTask: Runnable? = null
    private var longPressFired = false
    private var enterCancelled = false

    private var popupTask: Runnable? = null
    private var popupWindow: PopupWindow? = null
    private var popupItems: List<PopupItem> = emptyList()
    private var popupSelected: PopupItem? = null

    private val undoChip = TextView(context)
    private val modeChip = TextView(context)
    private val strategyChip = TextView(context)
    private val sendChip = TextView(context)
    private val statusView = TextView(context)
    private val keysContainer = LinearLayout(context)

    private var enterView: TextView? = null
    private var enterBaseLabel = ""
    private var enterLabel: String? = null
    private var enterColor = 0

    init {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(0xFF1E1E1E.toInt())
        setPadding(dp(4), dp(6), dp(4), dp(6))

        buildToolbar()

        keysContainer.orientation = LinearLayout.VERTICAL

        addView(
            keysContainer,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )
    }

    override fun onDetachedFromWindow() {
        cancelPopupTask()
        dismissPopup()
        stopRepeat()
        cancelEnterLongPress()
        super.onDetachedFromWindow()
    }

    private fun buildToolbar() {
        val bar = LinearLayout(context)
        bar.orientation = LinearLayout.HORIZONTAL
        bar.layoutDirection = View.LAYOUT_DIRECTION_LTR

        val chips = listOf(
            undoChip,
            modeChip,
            strategyChip,
            sendChip
        )

        for (chip in chips) {
            styleChip(chip)

            val params = LinearLayout.LayoutParams(
                0,
                dp(36),
                1f
            )

            params.setMargins(dp(2), dp(2), dp(2), dp(2))
            bar.addView(chip, params)
        }

        undoChip.text = "\u21B6"

        undoChip.setOnClickListener {
            listener.onUndoClick()
        }

        modeChip.setOnClickListener {
            listener.onModeClick()
        }

        strategyChip.setOnClickListener {
            listener.onStrategyClick()
        }

        sendChip.setOnClickListener {
            listener.onSendToggleClick()
        }

        addView(
            bar,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )

        statusView.textSize = 11f
        statusView.setTextColor(STATUS_COLOR)
        statusView.isSingleLine = true
        statusView.ellipsize = TextUtils.TruncateAt.END
        statusView.gravity = Gravity.CENTER
        statusView.textDirection = View.TEXT_DIRECTION_FIRST_STRONG

        addView(
            statusView,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )
    }

    private fun styleChip(chip: TextView) {
        chip.gravity = Gravity.CENTER
        chip.textSize = 12f
        chip.isSingleLine = true
        chip.setTextColor(0xFFFFFFFF.toInt())
        chip.setPadding(dp(2), 0, dp(2), 0)

        val shape = GradientDrawable()
        shape.setColor(0xFF37474F.toInt())
        shape.cornerRadius = dp(6).toFloat()

        chip.background = shape
    }

    fun setToolbar(state: ToolbarState) {
        undoChip.alpha = if (state.undoEnabled) 1f else 0.4f

        modeChip.text = state.modeLabel
        strategyChip.text = state.strategyLabel
        sendChip.text = state.sendLabel

        statusView.text = state.status
        statusView.setTextColor(
            if (state.warning) WARNING_COLOR else STATUS_COLOR
        )
    }

    /** يغيّر شكل مفتاح الإدخال: label = null يعيد شكله الأصلي. */
    fun setEnterKey(label: String?, color: Int) {
        enterLabel = label
        enterColor = color

        enterView?.let {
            applyEnterStyle(it)
        }
    }

    private fun applyEnterStyle(view: TextView) {
        val text = enterLabel ?: enterBaseLabel

        view.text = text
        view.textSize = if (text.length > 2) 12f else 16f

        val shape = GradientDrawable()
        shape.setColor(
            if (enterColor != 0) enterColor else FUNCTION_COLOR
        )
        shape.cornerRadius = dp(6).toFloat()

        view.background = shape
    }

    fun show(layout: KeyboardLayout) {
        stopRepeat()
        cancelEnterLongPress()
        cancelPopupTask()
        dismissPopup()

        keysContainer.removeAllViews()
        enterView = null

        keysContainer.layoutDirection =
            if (layout.rtl) {
                View.LAYOUT_DIRECTION_RTL
            } else {
                View.LAYOUT_DIRECTION_LTR
            }

        for (row in layout.rows) {
            val line = LinearLayout(context)
            line.orientation = LinearLayout.HORIZONTAL

            for (key in row) {
                val params = LinearLayout.LayoutParams(
                    0,
                    dp(KEY_HEIGHT_DP),
                    key.weight
                )

                params.setMargins(dp(2), dp(3), dp(2), dp(3))

                line.addView(createKey(key), params)
            }

            keysContainer.addView(
                line,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            )
        }
    }

    private fun createKey(key: Key): TextView {
        val view = TextView(context)

        view.text = key.label
        view.gravity = Gravity.CENTER

        view.textSize =
            if (key.isFunction || key.action == KeyAction.SPACE) {
                16f
            } else {
                20f
            }

        view.setTextColor(0xFFFFFFFF.toInt())

        val shape = GradientDrawable()
        shape.setColor(
            if (key.isFunction) FUNCTION_COLOR else 0xFF3A3A3A.toInt()
        )
        shape.cornerRadius = dp(6).toFloat()

        view.background = shape
        view.isClickable = true

        if (key.action == KeyAction.ENTER) {
            enterView = view
            enterBaseLabel = key.label
            applyEnterStyle(view)
        }

        view.setOnTouchListener { v, event ->
            if (key.action == KeyAction.ENTER) {
                handleEnterTouch(v, event, key)
            } else {
                handleKeyTouch(v, event, key)
            }

            true
        }

        return view
    }

    /** باقي المفاتيح: تعمل عند اللمس مباشرة. */
    private fun handleKeyTouch(
        v: View,
        event: MotionEvent,
        key: Key
    ) {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                v.alpha = 0.6f
                tapFeedback(v)
                listener.onKey(key)

                if (key.action == KeyAction.BACKSPACE) {
                    startRepeat()
                }

                schedulePopup(v, key)
            }

            MotionEvent.ACTION_MOVE -> {
                if (
                    key.action == KeyAction.BACKSPACE &&
                    !backspaceCancelled &&
                    !isInside(v, event)
                ) {
                    backspaceCancelled = true
                    stopRepeat()
                    v.alpha = 1f
                }

                if (popupWindow != null) {
                    updatePopupSelection(event)
                } else if (!isInside(v, event)) {
                    cancelPopupTask()
                }
            }

            MotionEvent.ACTION_UP -> {
                v.alpha = 1f
                stopRepeat()
                finishPopup(event)
            }

            MotionEvent.ACTION_CANCEL -> {
                v.alpha = 1f
                backspaceCancelled = true
                stopRepeat()
                cancelPopupTask()
                dismissPopup()
            }
        }
    }

    // ---------- قائمة البدائل والتشكيل ----------

    private fun schedulePopup(anchor: View, key: Key) {
        cancelPopupTask()

        val content = KeyAlternates.forKey(key) ?: return

        val task = Runnable {
            popupTask = null
            showPopup(anchor, content)
        }

        popupTask = task

        uiHandler.postDelayed(
            task,
            ViewConfiguration.getLongPressTimeout().toLong()
        )
    }

    private fun showPopup(anchor: View, content: KeyPopup) {
        dismissPopup()

        val column = LinearLayout(context)
        column.orientation = LinearLayout.VERTICAL
        column.layoutDirection = View.LAYOUT_DIRECTION_LTR
        column.setPadding(dp(4), dp(4), dp(4), dp(4))

        val background = GradientDrawable()
        background.setColor(0xFF263238.toInt())
        background.cornerRadius = dp(8).toFloat()
        column.background = background

        val items = ArrayList<PopupItem>()

        if (content.alternates.isNotEmpty()) {
            column.addView(
                buildPopupRow(
                    content.alternates.map { Pair(it, it) },
                    true,
                    items
                )
            )
        }

        if (content.marks.isNotEmpty()) {
            column.addView(
                buildPopupRow(
                    content.marks.map { Pair("\u0640" + it, it) },
                    false,
                    items
                )
            )
        }

        column.measure(
            View.MeasureSpec.UNSPECIFIED,
            View.MeasureSpec.UNSPECIFIED
        )

        val width = column.measuredWidth
        val height = column.measuredHeight

        val location = IntArray(2)
        anchor.getLocationOnScreen(location)

        val screenWidth = resources.displayMetrics.widthPixels

        var x = location[0] + anchor.width / 2 - width / 2
        x = maxOf(0, minOf(x, screenWidth - width))

        val y = maxOf(0, location[1] - height - dp(4))

        val window = PopupWindow(column, width, height, false)
        window.isTouchable = false
        window.showAtLocation(this, Gravity.NO_GRAVITY, x, y)

        popupWindow = window
        popupItems = items
        popupSelected = null
    }

    private fun buildPopupRow(
        entries: List<Pair<String, String>>,
        replaceBase: Boolean,
        sink: MutableList<PopupItem>
    ): LinearLayout {
        val row = LinearLayout(context)
        row.orientation = LinearLayout.HORIZONTAL

        for (entry in entries) {
            val view = TextView(context)
            view.text = entry.first
            view.gravity = Gravity.CENTER
            view.textSize = 22f
            view.setTextColor(0xFFFFFFFF.toInt())

            row.addView(
                view,
                LinearLayout.LayoutParams(
                    dp(POPUP_ITEM_WIDTH_DP),
                    dp(POPUP_ITEM_HEIGHT_DP)
                )
            )

            sink.add(PopupItem(view, entry.second, replaceBase))
        }

        return row
    }

    private fun updatePopupSelection(event: MotionEvent) {
        val x = event.rawX.toInt()
        val y = event.rawY.toInt()
        val location = IntArray(2)

        var found: PopupItem? = null

        for (item in popupItems) {
            item.view.getLocationOnScreen(location)

            if (
                x >= location[0] &&
                x < location[0] + item.view.width &&
                y >= location[1] &&
                y < location[1] + item.view.height
            ) {
                found = item
                break
            }
        }

        if (found !== popupSelected) {
            popupSelected?.view?.setBackgroundColor(0)
            found?.view?.setBackgroundColor(HIGHLIGHT_COLOR)
            popupSelected = found
        }
    }

    private fun finishPopup(event: MotionEvent) {
        cancelPopupTask()

        if (popupWindow == null) return

        updatePopupSelection(event)

        val selected = popupSelected

        dismissPopup()

        if (selected != null) {
            listener.onAlternateSelected(selected.output, selected.replaceBase)
        }
    }

    private fun cancelPopupTask() {
        popupTask?.let {
            uiHandler.removeCallbacks(it)
        }

        popupTask = null
    }

    private fun dismissPopup() {
        popupWindow?.dismiss()

        popupWindow = null
        popupItems = emptyList()
        popupSelected = null
    }

    // ---------- مفتاح الإدخال ----------

    /**
     * مفتاح الإدخال:
     * الضغطة القصيرة تُنفَّذ عند الرفع،
     * والمطوّلة تُنفَّذ مرة واحدة عند انقضاء مهلة النظام وتلغي القصيرة.
     */
    private fun handleEnterTouch(
        v: View,
        event: MotionEvent,
        key: Key
    ) {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                v.alpha = 0.6f
                tapFeedback(v)
                
                longPressFired = false
                enterCancelled = false

                cancelEnterLongPress()

                val task = Runnable {
                    longPressFired = true
                    longPressTask = null

                    v.performHapticFeedback(
                        HapticFeedbackConstants.LONG_PRESS
                    )

                    listener.onEnterLongPress()
                }

                longPressTask = task

                uiHandler.postDelayed(
                    task,
                    ViewConfiguration.getLongPressTimeout().toLong()
                )
            }

            MotionEvent.ACTION_MOVE -> {
                val inside = isInside(v, event)

                if (!inside && !enterCancelled) {
                    enterCancelled = true
                    cancelEnterLongPress()
                }
            }

            MotionEvent.ACTION_UP -> {
                v.alpha = 1f

                val wasLong = longPressFired
                val cancelled = enterCancelled || !isInside(v, event)

                cancelEnterLongPress()

                if (!wasLong && !cancelled) {
                    listener.onKey(key)
                }
            }

            MotionEvent.ACTION_CANCEL -> {
                v.alpha = 1f
                enterCancelled = true
                cancelEnterLongPress()
            }
        }
    }

    private fun isInside(v: View, event: MotionEvent): Boolean {
        return event.x >= 0f &&
            event.x <= v.width.toFloat() &&
            event.y >= 0f &&
            event.y <= v.height.toFloat()
    }

    private fun cancelEnterLongPress() {
        longPressTask?.let {
            uiHandler.removeCallbacks(it)
        }

        longPressTask = null
    }

    /**
     * يبدأ تكرار الحذف بعد مهلة البداية.
     * مدة الإمساك تُقاس من ACTION_DOWN، لا من عدد الضغطات.
     */
    private fun startRepeat() {
        stopRepeat()

        backspaceCancelled = false
        backspaceDownTime = SystemClock.uptimeMillis()

        val task = object : Runnable {
            override fun run() {
                if (backspaceCancelled || backspaceDownTime == 0L) {
                    return
                }

                val heldDuration =
                    SystemClock.uptimeMillis() - backspaceDownTime

                val wordMode = BackspacePolicy.useWordDelete(heldDuration)

                listener.onBackspaceRepeat(wordMode)

                uiHandler.postDelayed(this, REPEAT_INTERVAL_MS)
            }
        }

        repeater = task
        uiHandler.postDelayed(task, REPEAT_DELAY_MS)
    }

    private fun stopRepeat() {
        repeater?.let {
            uiHandler.removeCallbacks(it)
        }

        repeater = null
        backspaceDownTime = 0L
    }

        /** اهتزاز خفيف اختياري، يُفعَّل من شاشة إعدادات التطبيق. */
    private fun tapFeedback(v: View) {
        val prefs = context.getSharedPreferences(
            com.arabicsmart.keyboard.ime.KeyboardPrefs.FILE,
            Context.MODE_PRIVATE
        )
        if (!prefs.getBoolean(com.arabicsmart.keyboard.ime.KeyboardPrefs.HAPTICS, false)) return

        v.performHapticFeedback(
            HapticFeedbackConstants.KEYBOARD_TAP,
            HapticFeedbackConstants.FLAG_IGNORE_GLOBAL_SETTING
        )
    }
    
    private fun dp(value: Int): Int {
        return (value * resources.displayMetrics.density).toInt()
    }

    private companion object {
        const val KEY_HEIGHT_DP = 48

        const val REPEAT_DELAY_MS = 400L
        const val REPEAT_INTERVAL_MS = 50L

        const val POPUP_ITEM_WIDTH_DP = 38
        const val POPUP_ITEM_HEIGHT_DP = 44

        const val STATUS_COLOR = 0xFFB0B0B0.toInt()
        const val WARNING_COLOR = 0xFFFFC107.toInt()
        const val FUNCTION_COLOR = 0xFF505050.toInt()
        const val HIGHLIGHT_COLOR = 0xFF2E7D32.toInt()
    }
}
