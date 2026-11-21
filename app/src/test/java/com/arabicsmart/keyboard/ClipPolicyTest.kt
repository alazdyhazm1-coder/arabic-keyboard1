package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.clip.ClipLimits
import com.arabicsmart.keyboard.clip.ClipPolicy
import com.arabicsmart.keyboard.clip.SaveResult
import com.arabicsmart.keyboard.clip.ClipPolicy.Skip
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ClipPolicyTest {

    private fun decide(
        enabled: Boolean = true,
        paused: Boolean = false,
        password: Boolean = false,
        sensitive: Boolean = false,
        own: Boolean = false,
        text: CharSequence? = "hello"
    ) = ClipPolicy.decide(enabled, paused, password, sensitive, own, text)

    @Test
    fun ordinaryTextIsAccepted() {
        assertNull(decide())
    }

    @Test
    fun disabledIsTheDefaultReason() {
        assertEquals(Skip.DISABLED, decide(enabled = false))
    }

    @Test
    fun pausedIsSkipped() {
        assertEquals(Skip.PAUSED, decide(paused = true))
    }

    @Test
    fun passwordFieldIsSkipped() {
        assertEquals(Skip.PASSWORD_FIELD, decide(password = true))
    }

    @Test
    fun sensitiveFlagIsSkipped() {
        assertEquals(Skip.SENSITIVE, decide(sensitive = true))
    }

    @Test
    fun ourOwnClipIsSkipped() {
        assertEquals(Skip.OWN_CLIP, decide(own = true))
    }

    @Test
    fun nonTextAndBlankAreSkipped() {
        assertEquals(Skip.NOT_TEXT, decide(text = null))
        assertEquals(Skip.EMPTY, decide(text = ""))
        assertEquals(Skip.EMPTY, decide(text = " \n\t "))
    }

    @Test
    fun disabledWinsOverEveryOtherReason() {
        assertEquals(
            Skip.DISABLED,
            decide(enabled = false, paused = true, password = true, sensitive = true, own = true, text = null)
        )
    }

    @Test
    fun passwordWinsOverSensitiveAndOwn() {
        assertEquals(Skip.PASSWORD_FIELD, decide(password = true, sensitive = true, own = true))
    }

    @Test
    fun timestampIsRecordedOnlyForFinalResults() {
        assertTrue(ClipPolicy.recordsTimestamp(SaveResult.Saved(1L)))
        assertTrue(ClipPolicy.recordsTimestamp(SaveResult.Duplicate(1L)))
        assertTrue(
            ClipPolicy.recordsTimestamp(SaveResult.Rejected(ClipLimits.Violation.TOO_MANY_CLIPS))
        )
        assertFalse(ClipPolicy.recordsTimestamp(SaveResult.Failed))
        assertFalse(ClipPolicy.recordsTimestamp(null))
    }
}
