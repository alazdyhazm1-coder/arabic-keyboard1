package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.display.Strategy
import com.arabicsmart.keyboard.ime.EnterAction
import com.arabicsmart.keyboard.ime.EnterPolicy
import org.junit.Assert.assertEquals
import org.junit.Test

class EnterPolicyTest {

    private fun decide(password: Boolean, mode: Int, strategy: Strategy, send: Boolean) =
        EnterPolicy.decide(password, mode, strategy, send)

    @Test
    fun passwordFieldsAndModeZeroAreAlwaysPlain() {
        for (strategy in Strategy.values()) {
            for (send in listOf(true, false)) {
                assertEquals(EnterAction.PLAIN_ENTER, decide(true, 1, strategy, send))
                assertEquals(EnterAction.PLAIN_ENTER, decide(false, 0, strategy, send))
            }
        }
    }

    @Test
    fun modeOneFixesAndSendsOnlyWhenSendIsAvailable() {
        val full = Strategy.LEGACY_VISUAL_RTL
        assertEquals(EnterAction.FIX_AND_SEND, decide(false, 1, full, true))
        assertEquals(EnterAction.FIX_ONLY, decide(false, 1, full, false))
        val shaped = Strategy.SHAPED_LOGICAL
        assertEquals(EnterAction.FIX_AND_SEND, decide(false, 1, shaped, true))
    }

    @Test
    fun modeTwoNeverSends() {
        assertEquals(EnterAction.FIX_ONLY, decide(false, 2, Strategy.LEGACY_VISUAL_RTL, true))
        assertEquals(EnterAction.FIX_ONLY, decide(false, 2, Strategy.SHAPED_LOGICAL, false))
    }

    @Test
    fun nativeStrategyNeverFixes() {
        val native = Strategy.NATIVE_UNICODE
        assertEquals(EnterAction.SEND_ONLY, decide(false, 1, native, true))
        assertEquals(EnterAction.PLAIN_ENTER, decide(false, 1, native, false))
        assertEquals(EnterAction.PLAIN_ENTER, decide(false, 2, native, true))
    }
}
