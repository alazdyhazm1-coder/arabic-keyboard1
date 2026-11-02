package com.personal.arabickeyboard

import android.inputmethodservice.InputMethodService
import android.text.InputType
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.LinearLayout
import android.widget.TextView

class KeyboardService : InputMethodService() {

    private val rows = listOf(
        "ضصثقفغعهخحج",
        "شسيبلاتنمكط",
        "ذءؤرىةوزظد"
    )

    private val keyboardView: View by lazy { buildKeyboard() }

    override fun onCreateInputView(): View = keyboardView

    private fun buildKeyboard(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xFF1E1E1E.toInt())
            setPadding(dp(4), dp(6), dp(4), dp(6))
        }

        for (row in rows) {
            val line = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for (ch in row) {
                line.addView(key(ch.toString()) { commit(ch.toString()) }, weighted(1f))
            }
            root.addView(line, matchWrap())
        }

        val bottom = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        bottom.addView(key("⌫") { deleteOne() }, weighted(1.5f))
        bottom.addView(key("مسافة") { commit(" ") }, weighted(4f))
        bottom.addView(key("↵") { onEnter() }, weighted(1.5f))
        root.addView(bottom, matchWrap())

        return root
    }

    private fun key(label: String, onTap: () -> Unit): TextView =
        TextView(this).apply {
            text = label
            gravity = Gravity.CENTER
            textSize = 20f
            setTextColor(0xFFFFFFFF.toInt())
            setBackgroundColor(0xFF3A3A3A.toInt())
            isClickable = true
            setOnTouchListener { _, event ->
                if (event.action == MotionEvent.ACTION_DOWN) onTap()
                true
            }
        }

    private fun weighted(weight: Float) =
        LinearLayout.LayoutParams(0, dp(52), weight).apply {
            setMargins(dp(3), dp(3), dp(3), dp(3))
        }

    private fun matchWrap() =
        LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    private fun commit(text: String) {
        currentInputConnection?.commitText(text, 1)
    }

    private fun deleteOne() {
        currentInputConnection?.deleteSurroundingText(1, 0)
    }

    private fun onEnter() {
        val info: EditorInfo? = currentInputEditorInfo
        val multiLine = info != null &&
            (info.inputType and InputType.TYPE_TEXT_FLAG_MULTI_LINE) != 0
        val noEnterAction = info != null &&
            (info.imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0
        val action = info?.imeOptions?.and(EditorInfo.IME_MASK_ACTION)
            ?: EditorInfo.IME_ACTION_NONE

        if (multiLine || noEnterAction || action == EditorInfo.IME_ACTION_NONE) {
            commit("\n")
        } else {
            sendDefaultEditorAction(true)
        }
    }
}
