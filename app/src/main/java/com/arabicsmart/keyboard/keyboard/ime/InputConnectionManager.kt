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

    fun deleteBackward() {
        val ic = connectionProvider() ?: return
        val selected = ic.getSelectedText(0)
        if (!selected.isNullOrEmpty()) {
            ic.commitText("", 1)
            return
        }
        val before = ic.getTextBeforeCursor(DELETE_WINDOW, 0)
        if (before.isNullOrEmpty()) {
            sendKey(KeyEvent.KEYCODE_DEL)
            return
        }
        ic.deleteSurroundingText(UnicodeUtils.lastDeleteLength(before), 0)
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
            return if (ic.performEditorAction(action)) true else sendKey(KeyEvent.KEYCODE_ENTER)
        }

        val multiLine = (info.inputType and InputType.TYPE_TEXT_FLAG_MULTI_LINE) != 0
        val noEnterAction = (info.imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0
        if (multiLine || noEnterAction) {
            commit("\n")
            return true
        }
        if (!hasAction) return sendKey(KeyEvent.KEYCODE_ENTER)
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
    }
}
