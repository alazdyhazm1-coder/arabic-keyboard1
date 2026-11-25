package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.clip.ClipLineIndexer
import com.arabicsmart.keyboard.clip.IndexResult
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

    @Test
    fun staleResultIsRejectedWhenAnewerRequestStartedMidRead() {
        val gate = OperationGate()
        val old = gate.begin()
        var newest: OperationGate.Ticket? = null

        // أثناء قراءة القديمة يبدأ طلب أحدث (انتقال إلى دفعة أخرى).
        val source = BytesSource("x".repeat(100).toByteArray(Charsets.UTF_8), 10) {
            if (newest == null) {
                newest = gate.begin()
            }
        }

        val result = ClipLineIndexer.build(source, 10_000, 10) { old.token.isCancelled }

        assertTrue(result is IndexResult.Cancelled)
        assertFalse(gate.isCurrent(old))
        assertTrue(gate.isCurrent(newest!!))
    }

    @Test
    fun closingViewerCancelsInFlightIndexing() {
        val gate = OperationGate()
        val ticket = gate.begin()

        val source = BytesSource("y".repeat(100).toByteArray(Charsets.UTF_8), 10) {
            gate.cancelAll()
        }

        val result = ClipLineIndexer.build(source, 10_000, 10) { ticket.token.isCancelled }

        assertTrue(result is IndexResult.Cancelled)
        assertFalse(gate.isCurrent(ticket))
    }
}
