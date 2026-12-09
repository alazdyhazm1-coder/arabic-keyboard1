package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.vault.AuthOutcome
import com.arabicsmart.keyboard.vault.DeviceAuth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/** 8.2-B2-1 — فصل الإلغاء وعدم التوفر والفشل في مصادقة الجهاز (منطق صرف؛ لا يثبت سلوك النافذة الفعلي). */
class DeviceAuthOutcomeTest {

    @Test
    fun credentialResultOkIsSuccessAndAnythingElseIsNeverSuccess() {
        assertEquals(AuthOutcome.SUCCESS, DeviceAuth.outcomeForCredentialResult(-1))
        assertEquals(AuthOutcome.CANCELED, DeviceAuth.outcomeForCredentialResult(0))
        assertNotEquals(AuthOutcome.SUCCESS, DeviceAuth.outcomeForCredentialResult(1))
    }

    @Test
    fun userCancellationCodesMapToCanceled() {
        for (code in listOf(5, 10, 13)) {
            assertEquals("code $code", AuthOutcome.CANCELED, DeviceAuth.outcomeForBiometricError(code))
        }
    }

    @Test
    fun unavailabilityCodesMapToUnavailable() {
        for (code in listOf(1, 4, 7, 9, 11, 12, 14)) {
            assertEquals("code $code", AuthOutcome.UNAVAILABLE, DeviceAuth.outcomeForBiometricError(code))
        }
    }

    @Test
    fun otherTerminalErrorsMapToFailedAndNeverToSuccess() {
        for (code in listOf(2, 3, 8, 15, 99, -1)) {
            assertEquals("code $code", AuthOutcome.FAILED, DeviceAuth.outcomeForBiometricError(code))
        }
    }

    @Test
    fun noBiometricErrorEverProducesSuccess() {
        for (code in -5..40) {
            assertNotEquals("code $code", AuthOutcome.SUCCESS, DeviceAuth.outcomeForBiometricError(code))
        }
    }

    @Test
    fun theThreeNonSuccessOutcomesAreDistinct() {
        val set = setOf(AuthOutcome.CANCELED, AuthOutcome.UNAVAILABLE, AuthOutcome.FAILED)

        assertEquals(3, set.size)
    }
}
