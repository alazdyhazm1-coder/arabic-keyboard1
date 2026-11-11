package com.arabicsmart.keyboard.ime

import com.arabicsmart.keyboard.display.Strategy

enum class EnterAction { PLAIN_ENTER, SEND_ONLY, FIX_AND_SEND, FIX_ONLY }

/** القرار الوحيد لما يفعله المفتاح السفلي الأيمن. دالة نقية قابلة للاختبار. */
object EnterPolicy {
    fun decide(
        passwordField: Boolean,
        mode: Int,
        strategy: Strategy,
        sendAvailable: Boolean
    ): EnterAction {
        if (passwordField || mode == 0) return EnterAction.PLAIN_ENTER
        val fixes = strategy != Strategy.NATIVE_UNICODE
        if (mode == 1) {
            return when {
                fixes && sendAvailable -> EnterAction.FIX_AND_SEND
                fixes -> EnterAction.FIX_ONLY
                sendAvailable -> EnterAction.SEND_ONLY
                else -> EnterAction.PLAIN_ENTER
            }
        }
        return if (fixes) EnterAction.FIX_ONLY else EnterAction.PLAIN_ENTER
    }
}
