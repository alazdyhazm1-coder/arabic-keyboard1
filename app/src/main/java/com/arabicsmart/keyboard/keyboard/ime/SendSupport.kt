package com.arabicsmart.keyboard.ime

import android.text.InputType
import android.view.inputmethod.EditorInfo

object SendSupport {
    /**
     * هل يرسل مفتاح الإدخال في هذا الحقل؟
     * التطبيق المثبَّت يدويًا (verified) يُصدَّق ما لم يمنع الحقل إجراء الإدخال.
     * غير ذلك: إجراء SEND وحده دليل كافٍ. GO وSEARCH وDONE لا تُعتمد دون تثبيت،
     * لأنها قد تعني تنقلًا أو بحثًا أو إغلاق اللوحة.
     */
    fun canSend(inputType: Int, imeOptions: Int, verified: Boolean): Boolean {
        val multiLine = (inputType and InputType.TYPE_TEXT_FLAG_MULTI_LINE) != 0
        val noEnterAction = (imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0
        if (noEnterAction) return false
        if (verified) return true
        if (multiLine) return false
        val action = imeOptions and EditorInfo.IME_MASK_ACTION
        return action == EditorInfo.IME_ACTION_SEND
    }
}
