package com.arabicsmart.keyboard.settings

import android.content.Context
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import com.arabicsmart.keyboard.clip.ClipEditLogic
import com.arabicsmart.keyboard.clip.EditFocusLogic
import com.arabicsmart.keyboard.clip.FocusRestoreRequest

/**
 * ينفّذ طلب استعادة التركيز بعد تدوير الشاشة. يُستدعى فقط حين يوجد طلب معلّق ناتج عن حالة محفوظة
 * كان فيها الحقل مركّزًا؛ فتح الشاشة أول مرة لا يمر من هنا أبدًا (انظر EditFocusLogic.plan).
 *
 * ArrowKeyMovementMethod.onTakeFocus قد يعيد وضع المؤشر عند اكتساب التركيز، لذا يُعاد تطبيق نطاق
 * التحديد المقصود بعد التركيز مباشرة (إزاحات أحرف منطقية، لا إحداثيات شاشة).
 */
internal object EditFocusRestorer {

    fun apply(target: EditText, request: FocusRestoreRequest) {
        if (request.step == EditFocusLogic.Step.NONE) {
            return
        }

        target.requestFocus()

        val (start, end) = ClipEditLogic.clampSelection(
            request.selStart,
            request.selEnd,
            target.text.length
        )

        target.setSelection(start, end)

        if (request.step == EditFocusLogic.Step.FOCUS_AND_SHOW) {
            showKeyboard(target)
        }
    }

    private fun showKeyboard(target: EditText) {
        val imm = target.context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            ?: return

        if (!imm.showSoftInput(target, InputMethodManager.SHOW_IMPLICIT)) {
            // قد لا يكون الحقل «المخدوم» بعد؛ محاولة واحدة إضافية في الإطار التالي.
            target.post { imm.showSoftInput(target, InputMethodManager.SHOW_IMPLICIT) }
        }
    }
}
