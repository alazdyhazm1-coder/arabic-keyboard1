package com.arabicsmart.keyboard.ime

import android.text.InputType
import android.view.inputmethod.InputConnection

/** محاولة إدراج سطر جديد دون الاعتماد على إعلان الحقل أنه متعدد الأسطر. */
object NewlineSupport {

    enum class InsertResult {
        INSERTED,
        REJECTED,
        UNVERIFIED,
        SELECTION,
        NO_CONNECTION
    }

    /** يسمح بالمحاولة في حقول النص العادية، بما فيها الحقول أحادية السطر. */
    fun canAttempt(inputType: Int, passwordField: Boolean): Boolean {
        if (passwordField) return false
        val cls = inputType and InputType.TYPE_MASK_CLASS
        return cls == InputType.TYPE_CLASS_TEXT
    }

    /**
     * يحاول إدراج محرف سطر جديد مرة واحدة فقط.
     * لا يستعمل إجراء إرسال ولا KEYCODE_ENTER.
     *
     * INSERTED تعني أن النص المقروء بعد الإدراج يطابق السياق المتوقع.
     * UNVERIFIED تعني أن commitText قُبل، لكن تعذر إثبات ظهور المحرف.
     */
    fun insertLineBreak(connection: InputConnection?): InsertResult {
        val ic = connection ?: return InsertResult.NO_CONNECTION

        val selected = try {
            ic.getSelectedText(0)
        } catch (_: Exception) {
            // لا نغيّر الحقل عندما يتعذر التأكد من حالة التحديد.
            return InsertResult.UNVERIFIED
        }

        if (!selected.isNullOrEmpty()) {
            return InsertResult.SELECTION
        }

        val before = try {
            ic.getTextBeforeCursor(CONTEXT_LENGTH, 0)?.toString()
        } catch (_: Exception) {
            null
        }

        val after = try {
            ic.getTextAfterCursor(CONTEXT_LENGTH, 0)?.toString()
        } catch (_: Exception) {
            null
        }

        val accepted = try {
            ic.commitText("\n", 1)
        } catch (_: Exception) {
            // قد يكون التطبيق قد غيّر النص قبل وقوع الاستثناء؛ لا نكرر المحاولة.
            return InsertResult.UNVERIFIED
        }

        if (!accepted) return InsertResult.REJECTED

        if (before == null || after == null) {
            return InsertResult.UNVERIFIED
        }

        val actualBefore = try {
            ic.getTextBeforeCursor(before.length + 1, 0)?.toString()
        } catch (_: Exception) {
            null
        }

        val actualAfter = try {
            ic.getTextAfterCursor(after.length, 0)?.toString()
        } catch (_: Exception) {
            null
        }

        return if (
            actualBefore == before + "\n" &&
            actualAfter == after
        ) {
            InsertResult.INSERTED
        } else {
            InsertResult.UNVERIFIED
        }
    }

    private const val CONTEXT_LENGTH = 2
}
