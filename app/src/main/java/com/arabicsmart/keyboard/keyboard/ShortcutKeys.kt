package com.arabicsmart.keyboard.keyboard

import android.view.KeyEvent

/** معرّفات اختصارات التحرير وتحويل الحروف إلى رموز أزرار Android. */
object ShortcutKeys {
    const val ALL = "all"
    const val COPY = "copy"
    const val CUT = "cut"
    const val PASTE = "paste"
    const val UNDO = "undo"
    const val REDO = "redo"

    val ALL_IDS: List<String> = listOf(ALL, COPY, CUT, PASTE, UNDO, REDO)

    /**
     * رمز الزر المقابل للحرف أو الرقم عند الجمع مع Ctrl، أو null إن لم يكن له رمز.
     * الحروف الكبيرة والصغيرة لها الرمز نفسه، ويفرّق بينهما [needsShift].
     */
    fun keyCodeFor(c: Char): Int? = when (c) {
        in 'a'..'z' -> KeyEvent.KEYCODE_A + (c - 'a')
        in 'A'..'Z' -> KeyEvent.KEYCODE_A + (c - 'A')
        in '0'..'9' -> KeyEvent.KEYCODE_0 + (c - '0')
        else -> null
    }

    /** الحرف الكبير يُرسل مع Shift (مثل Ctrl+Shift+Z). */
    fun needsShift(c: Char): Boolean = c in 'A'..'Z'
}
