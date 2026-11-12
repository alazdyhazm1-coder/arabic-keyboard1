package com.arabicsmart.keyboard.ime

import android.text.InputType

object NewlineSupport {
    /** هل يقبل الحقل سطرًا جديدًا؟ نص متعدد الأسطر وليس كلمة مرور. */
    fun canInsert(inputType: Int, passwordField: Boolean): Boolean {
        if (passwordField) return false
        val cls = inputType and InputType.TYPE_MASK_CLASS
        if (cls != InputType.TYPE_CLASS_TEXT) return false
        return (inputType and InputType.TYPE_TEXT_FLAG_MULTI_LINE) != 0
    }
}
