package com.arabicsmart.keyboard

import android.text.InputType
import com.arabicsmart.keyboard.clip.CaptureGate
import com.arabicsmart.keyboard.clip.CaptureGate.Action
import com.arabicsmart.keyboard.clip.CaptureSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptureGateTest {

    private val text = InputType.TYPE_CLASS_TEXT
    private val password = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD

    private fun sessionFor(type: Int?): CaptureSession {
        val s = CaptureSession()
        s.start(type)
        return s
    }

    @Test
    fun passwordInputTypesAreSensitive() {
        assertTrue(CaptureGate.isPasswordInputType(password))
        assertTrue(CaptureGate.isPasswordInputType(text or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD))
        assertTrue(CaptureGate.isPasswordInputType(text or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD))
        assertTrue(
            CaptureGate.isPasswordInputType(
                InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
            )
        )
    }

    @Test
    fun ordinaryInputTypesAreNotSensitive() {
        assertFalse(CaptureGate.isPasswordInputType(text))
        assertFalse(CaptureGate.isPasswordInputType(text or InputType.TYPE_TEXT_FLAG_MULTI_LINE))
        assertFalse(CaptureGate.isPasswordInputType(text or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS))
        assertFalse(CaptureGate.isPasswordInputType(text or InputType.TYPE_TEXT_VARIATION_URI))
        assertFalse(CaptureGate.isPasswordInputType(InputType.TYPE_CLASS_NUMBER))
        assertFalse(CaptureGate.isPasswordInputType(InputType.TYPE_CLASS_PHONE))
    }

    @Test
    fun normalFieldCapturesAndPasswordFieldSkips() {
        assertEquals(Action.CAPTURE, sessionFor(text).action())
        assertEquals(Action.SKIP, sessionFor(password).action())
    }

    @Test
    fun movingFromANormalFieldToAPasswordFieldAndBack() {
        val s = CaptureSession()

        s.start(text)
        assertEquals(Action.CAPTURE, s.action())

        s.start(password)
        assertEquals(Action.SKIP, s.action())

        s.start(text)
        assertEquals(Action.CAPTURE, s.action())
    }

    @Test
    fun finishingTheSessionInvalidatesIt() {
        val s = sessionFor(text)

        s.finish()

        assertEquals(Action.DEFER, s.action())
    }

    @Test
    fun aNewSessionAfterFinishIsEvaluatedFresh() {
        val s = sessionFor(password)

        s.finish()
        assertEquals(Action.DEFER, s.action())

        s.start(text)
        assertEquals(Action.CAPTURE, s.action())
    }

    @Test
    fun noSessionAtAllDefersAndNeverCaptures() {
        assertEquals(Action.DEFER, CaptureSession().action())
    }

    @Test
    fun unknownFieldDefersInsteadOfCapturing() {
        assertEquals(Action.DEFER, sessionFor(null).action())
        assertEquals(Action.DEFER, sessionFor(InputType.TYPE_NULL).action())
    }

    @Test
    fun oldSensitiveStateIsNotReusedByAnUnknownSession() {
        val s = sessionFor(password)

        s.start(null)

        assertEquals(Action.DEFER, s.action())
        assertNotEquals(Action.SKIP, s.action())
    }

    @Test
    fun sensitiveFieldsNeverCapture() {
        val sensitive = listOf(
            password,
            text or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            text or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
            InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
        )

        for (type in sensitive) {
            assertNotEquals(Action.CAPTURE, sessionFor(type).action())
        }
    }

    @Test
    fun stepOrdersSessionAndSensitivityBeforeTheEnabledSettings() {
        val s = CaptureGate.Step.values()

        for (enabled in listOf(true, false)) {
            for (paused in listOf(true, false)) {
                assertEquals(
                    CaptureGate.Step.DEFER,
                    CaptureGate.step(Action.DEFER, enabled, paused)
                )
                assertEquals(
                    CaptureGate.Step.MARK_SKIPPED,
                    CaptureGate.step(Action.SKIP, enabled, paused)
                )
            }
        }

        assertEquals(3, s.size)
    }

    @Test
    fun normalFieldReadsOnlyWhenEnabledAndNotPaused() {
        assertEquals(
            CaptureGate.Step.READ_AND_SAVE,
            CaptureGate.step(Action.CAPTURE, true, false)
        )
        assertEquals(
            CaptureGate.Step.MARK_SKIPPED,
            CaptureGate.step(Action.CAPTURE, false, false)
        )
        assertEquals(
            CaptureGate.Step.MARK_SKIPPED,
            CaptureGate.step(Action.CAPTURE, true, true)
        )
    }
}
