package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.clip.ShareReturn
import com.arabicsmart.keyboard.clip.ViewerState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ShareReturnTest {

    private val ttl = 600_000L

    private fun state(id: Long = 5L) = ViewerState(id, 1234L, listOf(0L, 600L), 77, 5000L, 90)

    @Test
    fun returnsStateOnceForTheSameField() {
        val r = ShareReturn(ttl)
        r.begin("pkg:1:1", state(), 1000L)

        val restored = r.consume("pkg:1:1", 2000L)

        assertEquals(5L, restored!!.clipId)
        assertEquals(1234L, restored.batchStart)
        assertEquals(listOf(0L, 600L), restored.history)
        assertEquals(77, restored.scrollY)

        // مرة واحدة فقط: بدء إدخال عادي لاحق لا يستعيد شيئًا.
        assertNull(r.consume("pkg:1:1", 3000L))
    }

    @Test
    fun differentFieldDiscardsTheState() {
        val r = ShareReturn(ttl)
        r.begin("pkg:1:1", state(), 1000L)

        assertNull(r.consume("pkg:2:1", 2000L))
        // ولا تعود حتى لو رجع المستخدم إلى الحقل الأول بعدها.
        assertNull(r.consume("pkg:1:1", 3000L))
    }

    @Test
    fun differentAppDiscardsTheState() {
        val r = ShareReturn(ttl)
        r.begin("a.b:1:1", state(), 1000L)

        assertNull(r.consume("c.d:1:1", 2000L))
    }

    @Test
    fun noPendingShareMeansNoRestore() {
        val r = ShareReturn(ttl)

        assertNull(r.consume("pkg:1:1", 1000L))
        assertFalse(r.hasPending())
    }

    @Test
    fun expiredStateIsNotRestored() {
        val r = ShareReturn(ttl)
        r.begin("pkg:1:1", state(), 1000L)

        assertNull(r.consume("pkg:1:1", 1000L + ttl + 1))
    }

    @Test
    fun stateAtExactlyTtlIsStillRestored() {
        val r = ShareReturn(ttl)
        r.begin("pkg:1:1", state(), 1000L)

        assertTrue(r.consume("pkg:1:1", 1000L + ttl) != null)
    }

    @Test
    fun cancelledShareDoesNotRestore() {
        val r = ShareReturn(ttl)
        r.begin("pkg:1:1", state(), 1000L)
        r.cancel()

        assertNull(r.consume("pkg:1:1", 2000L))
    }

    @Test
    fun nullFieldKeyNeverRestores() {
        val r = ShareReturn(ttl)
        r.begin("pkg:1:1", state(), 1000L)

        assertNull(r.consume(null, 2000L))
    }

    @Test
    fun newerShareReplacesOlderState() {
        val r = ShareReturn(ttl)
        r.begin("pkg:1:1", state(1L), 1000L)
        r.begin("pkg:1:1", state(2L), 1500L)

        assertEquals(2L, r.consume("pkg:1:1", 2000L)!!.clipId)
    }

    @Test
    fun clockGoingBackwardsDoesNotRestore() {
        val r = ShareReturn(ttl)
        r.begin("pkg:1:1", state(), 5000L)

        assertNull(r.consume("pkg:1:1", 4000L))
    }
}
