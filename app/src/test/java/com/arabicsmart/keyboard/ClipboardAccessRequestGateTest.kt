package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.ime.ClipboardAccessRequestGate
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClipboardAccessRequestGateTest {
    @Test
    fun newlyCreatedTokenBecomesCurrent() {
        val gate = ClipboardAccessRequestGate()

        val token = gate.begin()

        assertTrue(gate.isCurrent(token))
    }

    @Test
    fun invalidateMakesPreviousTokenNotCurrent() {
        val gate = ClipboardAccessRequestGate()
        val token = gate.begin()

        gate.invalidate()

        assertFalse(gate.isCurrent(token))
    }

    @Test
    fun beginningANewRequestInvalidatesThePreviousToken() {
        val gate = ClipboardAccessRequestGate()
        val previous = gate.begin()

        val current = gate.begin()

        assertFalse(gate.isCurrent(previous))
        assertTrue(gate.isCurrent(current))
    }

    @Test
    fun anOldRequestNeverBecomesCurrentAgainAfterNewerRequestsBegin() {
        val gate = ClipboardAccessRequestGate()
        val old = gate.begin()
        val newer = gate.begin()
        gate.invalidate()
        val latest = gate.begin()

        assertFalse(gate.isCurrent(old))
        assertFalse(gate.isCurrent(newer))
        assertTrue(gate.isCurrent(latest))
    }
}
