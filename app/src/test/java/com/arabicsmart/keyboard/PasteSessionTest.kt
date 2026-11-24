package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.clip.ChunkNotSentException
import com.arabicsmart.keyboard.clip.ChunkUncertainException
import com.arabicsmart.keyboard.clip.PasteSession
import com.arabicsmart.keyboard.clip.PasteSession.State
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PasteSessionTest {

    @Test
    fun completesOnlyAfterEveryChunkIsSent() {
        val s = PasteSession(listOf("a", "b", "c"), 1)
        val sent = ArrayList<String>()

        assertTrue(s.step(1) { sent.add(it) })
        assertEquals(State.RUNNING, s.state)
        assertTrue(s.step(1) { sent.add(it) })
        assertEquals(State.RUNNING, s.state)
        assertFalse(s.step(1) { sent.add(it) })

        assertEquals(State.COMPLETED, s.state)
        assertEquals(listOf("a", "b", "c"), sent)
        assertEquals(3, s.sent)
    }

    @Test
    fun stopsWhenTheFieldChanges() {
        val s = PasteSession(listOf("a", "b", "c"), 1)

        assertTrue(s.step(1) { true })
        assertFalse(s.step(2) { true })

        assertEquals(State.STOPPED_FIELD_CHANGED, s.state)
        assertEquals(1, s.sent)
    }

    @Test
    fun stopsWhenAChunkIsRejectedAndNeverRetries() {
        val s = PasteSession(listOf("a", "b", "c"), 1)
        var calls = 0

        assertTrue(s.step(1) { true })
        assertFalse(s.step(1) { calls++; false })
        assertFalse(s.step(1) { calls++; true })

        assertEquals(State.STOPPED_REJECTED, s.state)
        assertEquals(1, s.sent)
        assertEquals(1, calls)
    }

    @Test
    fun userCanStopIt() {
        val s = PasteSession(listOf("a", "b"), 1)

        assertTrue(s.step(1) { true })
        s.stopByUser()

        assertFalse(s.step(1) { true })
        assertEquals(State.STOPPED_BY_USER, s.state)
        assertEquals(1, s.sent)
    }

    @Test
    fun finishedSessionIgnoresLaterStops() {
        val s = PasteSession(listOf("a"), 1)

        assertFalse(s.step(1) { true })
        s.stopByUser()
        s.markFieldChanged()

        assertEquals(State.COMPLETED, s.state)
    }

    @Test
    fun emptySessionCompletesWithoutCommitting() {
        val s = PasteSession(emptyList(), 1)
        var calls = 0

        assertFalse(s.step(1) { calls++; true })

        assertEquals(State.COMPLETED, s.state)
        assertEquals(0, calls)
    }

    @Test
    fun lostConnectionCanBeMarkedAsFieldChange() {
        val s = PasteSession(listOf("a", "b"), 1)

        s.markFieldChanged()

        assertEquals(State.STOPPED_FIELD_CHANGED, s.state)
    }

    @Test
    fun exceptionInCommitStopsTheSessionWithoutRetry() {
        val s = PasteSession(listOf("a", "b", "c"), 1)
        var calls = 0

        assertTrue(s.step(1) { true })
        assertFalse(s.step(1) { calls++; throw IllegalStateException("boom") })
        assertFalse(s.step(1) { calls++; true })

        assertEquals(State.STOPPED_ERROR, s.state)
        assertEquals(1, s.sent)
        assertEquals(1, calls)
    }

    @Test
    fun markErrorStopsARunningSessionOnly() {
        val running = PasteSession(listOf("a", "b"), 1)
        running.markError()
        assertEquals(State.STOPPED_ERROR, running.state)

        val done = PasteSession(listOf("a"), 1)
        done.step(1) { true }
        done.markError()
        assertEquals(State.COMPLETED, done.state)
    }

    @Test
    fun sessionStartsOnlyWhenTheTokenAtClickIsStillCurrent() {
        assertTrue(PasteSession.startIfCurrent(listOf("a"), 5, 5) != null)
        assertNull(PasteSession.startIfCurrent(listOf("a"), 5, 6))
    }

    @Test
    fun sessionKeepsTheOriginalTokenNotALaterOne() {
        val s = PasteSession.startIfCurrent(listOf("a", "b"), 5, 5)!!

        // لو التقط اللصق رمزًا جديدًا بعد القراءة لاستمر؛ هنا الحقل تغيّر إلى الرمز 6 فيتوقف.
        assertFalse(s.step(6) { true })
        assertEquals(State.STOPPED_FIELD_CHANGED, s.state)
        assertEquals(0, s.sent)
    }

    @Test
    fun notSentErrorIsNotUncertainAndSendsNothing() {
        val s = PasteSession(listOf("a", "b"), 1)

        assertFalse(s.step(1) { throw ChunkNotSentException(null) })

        assertEquals(State.STOPPED_ERROR, s.state)
        assertFalse(s.uncertainChunk)
        assertEquals(0, s.sent)
    }

    @Test
    fun uncertainErrorKeepsTheConfirmedCountAndMarksUncertainty() {
        val s = PasteSession(listOf("a", "b", "c"), 1)

        assertTrue(s.step(1) { true })
        assertFalse(s.step(1) { throw ChunkUncertainException(null) })
        assertFalse(s.step(1) { true })

        assertEquals(State.STOPPED_ERROR, s.state)
        assertTrue(s.uncertainChunk)
        assertEquals(1, s.sent)
    }
}
