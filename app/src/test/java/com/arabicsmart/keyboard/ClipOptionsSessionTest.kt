package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.clip.ClipOptionsSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ClipOptionsSessionTest {

    @Test
    fun openingAnOptionsWindowCreatesACurrentTokenForItsClip() {
        val session = ClipOptionsSession()

        val token = session.open(41L)

        assertEquals(token, session.tokenFor(41L))
        assertTrue(session.isCurrent(41L, token))
        assertNull(session.tokenFor(42L))
        assertFalse(session.isCurrent(42L, token))
    }

    @Test
    fun closingAnOptionsWindowInvalidatesItsToken() {
        val session = ClipOptionsSession()
        val token = session.open(41L)

        session.close()

        assertNull(session.tokenFor(41L))
        assertFalse(session.isCurrent(41L, token))
    }

    @Test
    fun reopeningTheSameClipCannotReuseThePreviousToken() {
        val session = ClipOptionsSession()
        val firstToken = session.open(41L)

        session.close()
        val secondToken = session.open(41L)

        assertNotEquals(firstToken, secondToken)
        assertFalse(session.isCurrent(41L, firstToken))
        assertTrue(session.isCurrent(41L, secondToken))
    }
}
