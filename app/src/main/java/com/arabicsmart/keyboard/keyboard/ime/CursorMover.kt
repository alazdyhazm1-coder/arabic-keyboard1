package com.arabicsmart.keyboard.ime

import android.os.SystemClock
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.inputmethod.InputConnection
import kotlin.math.abs

/**
 * يحرك مؤشر الكتابة بإرسال أحداث الأسهم الرسمية عبر InputConnection.
 * الحركة بصرية: الإصبع إلى اليمين يحرك المؤشر إلى اليمين على الشاشة،
 * وهذا ما تفعله الأسهم في حقول Android حتى مع النص العربي.
 * لا يمس النص ولا يحذف ولا يُدرج شيئًا؛ وإن لم يستجب الحقل فلا يحدث شيء.
 */
class CursorMover(
    private val connectionProvider: () -> InputConnection?
) {

    fun move(steps: Int) {
        if (steps == 0) {
            return
        }

        val ic = connectionProvider() ?: return

        val keyCode =
            if (steps > 0) KeyEvent.KEYCODE_DPAD_RIGHT else KeyEvent.KEYCODE_DPAD_LEFT

        for (i in 0 until abs(steps)) {
            if (!send(ic, KeyEvent.ACTION_DOWN, keyCode)) {
                return
            }

            send(ic, KeyEvent.ACTION_UP, keyCode)
        }
    }

    private fun send(ic: InputConnection, action: Int, keyCode: Int): Boolean {
        val now = SystemClock.uptimeMillis()

        val event = KeyEvent(
            now,
            now,
            action,
            keyCode,
            0,
            0,
            KeyCharacterMap.VIRTUAL_KEYBOARD,
            0,
            KeyEvent.FLAG_SOFT_KEYBOARD or KeyEvent.FLAG_KEEP_TOUCH_MODE
        )

        return ic.sendKeyEvent(event)
    }
}
