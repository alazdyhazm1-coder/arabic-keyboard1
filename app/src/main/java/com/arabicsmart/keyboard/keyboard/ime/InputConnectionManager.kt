
package com.arabicsmart.keyboard.ime

import android.text.InputType
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import com.arabicsmart.keyboard.text.UnicodeUtils

class InputConnectionManager(
    private val connectionProvider: () -> InputConnection?,
    private val editorInfoProvider: () -> EditorInfo?
) {

    fun commit(text: String) {
        connectionProvider()?.commitText(text, 1)
    }

    /**
     * يحذف مجموعة المحارف الأخيرة، أو الوحدة الأخيرة المحددة بالمسافات.
     * إذا تعذرت قراءة النص السابق للمؤشر، يعود إلى حدث حذف عادي.
     */
    fun deleteBackward(wordMode: Boolean = false) {
        val ic = connectionProvider() ?: return

        val selected = ic.getSelectedText(0)

        if (!selected.isNullOrEmpty()) {
            ic.commitText("", 1)
            return
        }

        val window = if (wordMode) WORD_WINDOW else DELETE_WINDOW
        val before = ic.getTextBeforeCursor(window, 0)

        if (before.isNullOrEmpty()) {
            sendKey(KeyEvent.KEYCODE_DEL)
            return
        }

        val length = if (wordMode) {
            val unitLength = UnicodeUtils.lastUnitDeleteLength(before)

            val noBoundary = before.none {
                it.isWhitespace() || Character.isSpaceChar(it)
            }

            // لا نحذف جزءًا من وحدة طويلة إذا اقتُطع سياقها.
            if (
                before.length >= WORD_WINDOW_LIMIT &&
                unitLength == before.length &&
                noBoundary
            ) {
                UnicodeUtils.lastDeleteLength(before)
            } else {
                unitLength
            }
        } else {
            UnicodeUtils.lastDeleteLength(before)
        }

        if (length > 0) {
            ic.deleteSurroundingText(length, 0)
        }
    }

    /**
     * ينفذ مفتاح الإدخال. يعيد true إذا أُرسل الأمر إلى الحقل.
     * (لا يمكن التأكد أن التطبيق تصرف به.)
     * forceSend: لتطبيق ثبّت المستخدم أن مفتاح الإدخال فيه يرسل.
     */
    fun enter(forceSend: Boolean = false): Boolean {
        val info = editorInfoProvider()

        if (info == null) {
            commit("\n")
            return true
        }

        val action = info.imeOptions and EditorInfo.IME_MASK_ACTION
        val hasAction = action != EditorInfo.IME_ACTION_NONE &&
            action != EditorInfo.IME_ACTION_UNSPECIFIED

        if (forceSend) {
            if (!hasAction) return sendKey(KeyEvent.KEYCODE_ENTER)

            val ic = connectionProvider() ?: return false

            return if (ic.performEditorAction(action)) {
                true
            } else {
                sendKey(KeyEvent.KEYCODE_ENTER)
            }
        }

        val multiLine =
            (info.inputType and InputType.TYPE_TEXT_FLAG_MULTI_LINE) != 0

        val noEnterAction =
            (info.imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0

        if (multiLine || noEnterAction) {
            commit("\n")
            return true
        }

        if (!hasAction) {
            return sendKey(KeyEvent.KEYCODE_ENTER)
        }

        return connectionProvider()?.performEditorAction(action) ?: false
    }

    private fun sendKey(code: Int): Boolean {
        val ic = connectionProvider() ?: return false

        val down = ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        val up = ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))

        return down && up
    }

    private companion object {
        const val DELETE_WINDOW = 24

        // نطلب وحدة إضافية لاكتشاف احتمال اقتطاع وحدة طويلة.
        const val WORD_WINDOW_LIMIT = 2048
        const val WORD_WINDOW = WORD_WINDOW_LIMIT + 1
    }
}
