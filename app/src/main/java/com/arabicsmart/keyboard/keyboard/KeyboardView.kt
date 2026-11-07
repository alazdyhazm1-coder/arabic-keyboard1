package com.arabicsmart.keyboard.keyboard

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView

class KeyboardView(
    context: Context,
    private val listener: Listener
) : LinearLayout(context) {

    interface Listener {
        fun onKey(key: Key)
    }

    private val uiHandler = Handler(Looper.getMainLooper())
    private var repeater: Runnable? = null

    init {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(0xFF1E1E1E.toInt())
        setPadding(dp(4), dp(6), dp(4), dp(6))
    }

    fun show(layout: KeyboardLayout) {
        stopRepeat()
        removeAllViews()
        layoutDirection =
            if (layout.rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
        for (row in layout.rows) {
            val line = LinearLayout(context)
            line.orientation = LinearLayout.HORIZONTAL
            for (key in row) {
                val params = LinearLayout.LayoutParams(0, dp(KEY_HEIGHT_DP), key.weight)
                params.setMargins(dp(2), dp(3), dp(2), dp(3))
                line.addView(createKey(key), params)
            }
            addView(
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
        view.textSize = if (key.isFunction || key.action == KeyAction.SPACE) 16f else 20f
        view.setTextColor(0xFFFFFFFF.toInt())
        val shape = GradientDrawable()
        shape.setColor(if (key.isFunction) 0xFF505050.toInt() else 0xFF3A3A3A.toInt())
        shape.cornerRadius = dp(6).toFloat()
        view.background = shape
        view.isClickable = true
        view.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.alpha = 0.6f
                    listener.onKey(key)
                    if (key.action == KeyAction.BACKSPACE) startRepeat(key)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.alpha = 1f
                    stopRepeat()
                }
            }
            true
        }
        return view
    }

    private fun startRepeat(key: Key) {
        stopRepeat()
        val task = object : Runnable {
            override fun run() {
                listener.onKey(key)
                uiHandler.postDelayed(this, REPEAT_INTERVAL_MS)
            }
        }
        repeater = task
        uiHandler.postDelayed(task, REPEAT_DELAY_MS)
    }

    private fun stopRepeat() {
        repeater?.let { uiHandler.removeCallbacks(it) }
        repeater = null
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    private companion object {
        const val KEY_HEIGHT_DP = 48
        const val REPEAT_DELAY_MS = 400L
        const val REPEAT_INTERVAL_MS = 50L
    }
}
