package com.arabicsmart.keyboard.ime

object BackspacePolicy {
    /** عدد الحذفات المتتالية (بتكرار المفتاح) التي بعدها يصير الحذف بالكلمة. */
    const val WORD_DELETE_AFTER = 12

    fun useWordDelete(streak: Int): Boolean = streak >= WORD_DELETE_AFTER
}
