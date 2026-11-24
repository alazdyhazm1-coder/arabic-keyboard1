package com.arabicsmart.keyboard.clip

import android.text.InputType

/**
 * بوابة الالتقاط (منطق نقي): تُحدَّد من جلسة الإدخال الحالية فقط، لا من حالة قديمة.
 * - CAPTURE: جلسة صالحة وحقل معروف وغير حساس.
 * - SKIP: حقل حساس (كلمة مرور): لا يُقرأ المحتوى ويُسجَّل المقطع كمتجاهَل فلا يُلتقط لاحقًا.
 * - DEFER: لا جلسة صالحة أو حقل غير معروف: لا يُقرأ ولا يُسجَّل شيء، ويُنظر فيه عند بدء جلسة صالحة.
 * لا يُقرأ نص الحقل المضيف لتحديد الحساسية؛ فقط نوع الإدخال.
 */
object CaptureGate {

    enum class Action { CAPTURE, SKIP, DEFER }

    data class SessionState(val valid: Boolean, val known: Boolean, val sensitive: Boolean)

    val NONE = SessionState(valid = false, known = false, sensitive = false)

    /** نفس منطق التعرف على حقول كلمات المرور في الخدمة (نصية أو رقمية). */
    fun isPasswordInputType(inputType: Int): Boolean {
        val cls = inputType and InputType.TYPE_MASK_CLASS
        val variation = inputType and InputType.TYPE_MASK_VARIATION

        return when (cls) {
            InputType.TYPE_CLASS_TEXT ->
                variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                    variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
                    variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD

            InputType.TYPE_CLASS_NUMBER ->
                variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD

            else -> false
        }
    }

    /** null أو TYPE_NULL (لا إدخال نصي) تعني حقلًا غير معروف. */
    fun forInputType(inputType: Int?): SessionState {
        if (inputType == null || (inputType and InputType.TYPE_MASK_CLASS) == InputType.TYPE_NULL) {
            return NONE
        }

        return SessionState(
            valid = true,
            known = true,
            sensitive = isPasswordInputType(inputType)
        )
    }

    fun action(state: SessionState): Action = when {
        !state.valid || !state.known -> Action.DEFER
        state.sensitive -> Action.SKIP
        else -> Action.CAPTURE
    }
}

/** حالة جلسة الإدخال الحالية: تبدأ عند onStartInput وتنتهي عند onFinishInput. */
class CaptureSession {

    var state: CaptureGate.SessionState = CaptureGate.NONE
        private set

    fun start(inputType: Int?) {
        state = CaptureGate.forInputType(inputType)
    }

    fun finish() {
        state = CaptureGate.NONE
    }

    fun action(): CaptureGate.Action = CaptureGate.action(state)
}
