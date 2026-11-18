package com.arabicsmart.keyboard.ime

import android.view.inputmethod.InputConnection

/** يوصل AutoPairing بـInputConnection الحقيقي. */
class InputConnectionPairEditor(
    private val connectionProvider: () -> InputConnection?
) : PairEditor {

    override fun selectedText(): CharSequence? =
        connectionProvider()?.getSelectedText(0)

    override fun commit(text: String, newCursorPosition: Int): Boolean =
        connectionProvider()?.commitText(text, newCursorPosition) ?: false

    override fun deleteSurrounding(before: Int, after: Int): Boolean =
        connectionProvider()?.deleteSurroundingText(before, after) ?: false

    override fun setSelection(start: Int, end: Int): Boolean =
        connectionProvider()?.setSelection(start, end) ?: false

    override fun batch(block: () -> Unit) {
        val ic = connectionProvider()

        ic?.beginBatchEdit()

        try {
            block()
        } finally {
            ic?.endBatchEdit()
        }
    }
}
