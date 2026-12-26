package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.clip.ShareReturn
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShareReturnTest {

    private val ttl = ShareReturn.DEFAULT_TTL_MS

    @Test
    fun returnsListSignalOnceForTheSameField() {
        val state = ShareReturn(ttl)
        state.begin("pkg:field-a", 1_000L)

        assertTrue(state.consume("pkg:field-a", 2_000L))
        assertFalse(state.consume("pkg:field-a", 3_000L))
        assertFalse(state.hasPending())
    }

    @Test
    fun differentAppOrFieldDiscardsTheSignal() {
        val app = ShareReturn(ttl)
        app.begin("app-a:field", 1_000L)
        assertFalse(app.consume("app-b:field", 2_000L))
        assertFalse(app.consume("app-a:field", 2_500L))

        val field = ShareReturn(ttl)
        field.begin("pkg:field-a", 1_000L)
        assertFalse(field.consume("pkg:field-b", 2_000L))
        assertFalse(field.consume("pkg:field-a", 2_500L))
    }

    @Test
    fun missingPendingOrNullFieldNeverRestores() {
        val state = ShareReturn(ttl)
        assertFalse(state.consume("pkg:field", 1_000L))
        state.begin("pkg:field", 1_000L)
        assertFalse(state.consume(null, 2_000L))
    }

    @Test
    fun expiredSignalIsRejectedAndConsumed() {
        val state = ShareReturn(ttl)
        state.begin("pkg:field", 1_000L)
        assertFalse(state.consume("pkg:field", 1_000L + ttl + 1L))
        assertFalse(state.consume("pkg:field", 1_000L + ttl + 2L))
    }

    @Test
    fun signalAtExactTtlBoundaryIsAccepted() {
        val state = ShareReturn(ttl)
        state.begin("pkg:field", 1_000L)
        assertTrue(state.consume("pkg:field", 1_000L + ttl))
    }

    @Test
    fun backwardsMonotonicClockIsRejected() {
        val state = ShareReturn(ttl)
        state.begin("pkg:field", 5_000L)
        assertFalse(state.consume("pkg:field", 4_999L))
    }

    @Test
    fun cancellationClearsPendingSignal() {
        val state = ShareReturn(ttl)
        state.begin("pkg:field", 1_000L)
        state.cancel()
        assertFalse(state.hasPending())
        assertFalse(state.consume("pkg:field", 2_000L))
    }

    @Test
    fun newShareReplacesOlderSignal() {
        val state = ShareReturn(ttl)
        state.begin("pkg:old", 1_000L)
        state.begin("pkg:new", 2_000L)
        assertFalse(state.consume("pkg:old", 2_500L))
        assertFalse(state.hasPending())
        state.begin("pkg:new", 3_000L)
        assertTrue(state.consume("pkg:new", 3_100L))
    }
}
