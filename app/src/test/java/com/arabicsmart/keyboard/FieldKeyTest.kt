package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.clip.FieldKey
import com.arabicsmart.keyboard.clip.ShareReturn
import com.arabicsmart.keyboard.clip.ViewerState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FieldKeyTest {

    private fun key(
        pkg: String? = "com.app",
        id: Int = 7,
        name: String? = "f",
        type: Int = 1,
        ime: Int = 2,
        action: Int = 0
    ) = FieldKey.of(pkg, id, name, type, ime, action)

    @Test
    fun identicalEvidenceGivesIdenticalKey() {
        assertEquals(key(), key())
    }

    @Test
    fun everyComponentChangesTheKey() {
        val base = key()

        assertNotEquals(base, key(pkg = "com.other"))
        assertNotEquals(base, key(id = 8))
        assertNotEquals(base, key(name = "g"))
        assertNotEquals(base, key(type = 3))
        assertNotEquals(base, key(ime = 6))
        assertNotEquals(base, key(action = 5))
    }

    @Test
    fun fieldNameSeparatesFieldsWithTheSameZeroFieldId() {
        assertNotEquals(key(id = 0, name = "email"), key(id = 0, name = "search"))
    }

    @Test
    fun componentBoundariesAreUnambiguous() {
        assertNotEquals(key(pkg = "a", name = "bc"), key(pkg = "ab", name = "c"))
    }

    @Test
    fun nullsAreHandled() {
        assertEquals(key(pkg = null, name = null), key(pkg = null, name = null))
        assertNotEquals(key(pkg = null), key(pkg = "x"))
    }

    @Test
    fun otherFieldInSameAppIsDiscardedAndOriginalIsNotRestoredLater() {
        val r = ShareReturn(600_000L)
        val state = ViewerState(1L, 0L, emptyList(), 0, 10L, 1)

        r.begin(key(name = "first"), state, 1000L)

        assertNull(r.consume(key(name = "second"), 2000L))
        assertNull(r.consume(key(name = "first"), 3000L))
    }

    @Test
    fun sameEvidenceStillDeliversTheStateOnce() {
        val r = ShareReturn(600_000L)
        val state = ViewerState(1L, 5L, listOf(0L), 3, 10L, 1)

        r.begin(key(), state, 1000L)

        assertEquals(5L, r.consume(key(), 2000L)!!.batchStart)
        assertNull(r.consume(key(), 2500L))
    }
}
