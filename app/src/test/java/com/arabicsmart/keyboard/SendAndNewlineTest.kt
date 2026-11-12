package com.arabicsmart.keyboard

import android.text.InputType
import android.view.inputmethod.EditorInfo
import com.arabicsmart.keyboard.ime.NewlineSupport
import com.arabicsmart.keyboard.ime.SendSupport
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SendAndNewlineTest {

    private val text = InputType.TYPE_CLASS_TEXT

    @Test
    fun onlySendCountsAsEvidenceWithoutVerification() {
        assertTrue(
            SendSupport.canSend(
                text,
                EditorInfo.IME_ACTION_SEND,
                false
            )
        )

        assertFalse(
            SendSupport.canSend(
                text,
                EditorInfo.IME_ACTION_GO,
                false
            )
        )

        assertFalse(
            SendSupport.canSend(
                text,
                EditorInfo.IME_ACTION_SEARCH,
                false
            )
        )

        assertFalse(
            SendSupport.canSend(
                text,
                EditorInfo.IME_ACTION_DONE,
                false
            )
        )
    }

    @Test
    fun verificationOverridesTheActionButNotTheNoEnterFlag() {
        assertTrue(
            SendSupport.canSend(
                text,
                EditorInfo.IME_ACTION_GO,
                true
            )
        )

        assertTrue(
            SendSupport.canSend(
                text,
                EditorInfo.IME_ACTION_DONE,
                true
            )
        )

        assertFalse(
            SendSupport.canSend(
                text,
                EditorInfo.IME_ACTION_SEND or
                    EditorInfo.IME_FLAG_NO_ENTER_ACTION,
                true
            )
        )
    }

    @Test
    fun newlineAttemptIsAllowedForSingleLineTextFields() {
        assertTrue(
            NewlineSupport.canAttempt(text, false)
        )

        assertTrue(
            NewlineSupport.canAttempt(
                text or InputType.TYPE_TEXT_FLAG_MULTI_LINE,
                false
            )
        )
    }

    @Test
    fun newlineAttemptIsBlockedForPasswordAndNonTextFields() {
        assertFalse(
            NewlineSupport.canAttempt(text, true)
        )

        assertFalse(
            NewlineSupport.canAttempt(
                InputType.TYPE_CLASS_NUMBER,
                false
            )
        )

        assertFalse(
            NewlineSupport.canAttempt(
                InputType.TYPE_CLASS_PHONE,
                false
            )
        )
    }
}
