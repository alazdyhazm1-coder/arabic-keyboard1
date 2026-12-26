package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.clip.OperationGate
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OperationGateTest {

    @Test
    fun newOperationCancelsAndSupersedesThePreviousOne() {
        val gate = OperationGate()

        val first = gate.begin()
        assertTrue(gate.isCurrent(first))

        val second = gate.begin()

        assertFalse(gate.isCurrent(first))
        assertTrue(first.token.isCancelled)
        assertTrue(gate.isCurrent(second))
        assertFalse(second.token.isCancelled)
    }

    @Test
    fun cancelAllInvalidatesEverythingIncludingLateResults() {
        val gate = OperationGate()
        val ticket = gate.begin()

        gate.cancelAll()

        assertFalse(gate.isCurrent(ticket))
        assertTrue(ticket.token.isCancelled)

        // نتيجة متأخرة لتذكرة قديمة لا تُعتبر حالية حتى بعد بدء جلسة جديدة.
        val fresh = gate.begin()
        assertFalse(gate.isCurrent(ticket))
        assertTrue(gate.isCurrent(fresh))
    }
}
