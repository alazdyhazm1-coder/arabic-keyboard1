package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.clip.ClipboardPinEntryAction
import com.arabicsmart.keyboard.clip.ClipboardPinEntryPolicy
import com.arabicsmart.keyboard.clip.ClipboardPinPolicy
import com.arabicsmart.keyboard.vault.VaultPhase
import org.junit.Assert.assertEquals
import org.junit.Test

class ClipboardPinEntryPolicyTest {
    @Test
    fun oneTimePolicyKeepsAnAlreadyOpenSessionAvailableDuringEntry() {
        assertEquals(
            ClipboardPinEntryAction.OPEN,
            ClipboardPinEntryPolicy.decide(VaultPhase.UNLOCKED, ClipboardPinPolicy.ONE_TIME, false)
        )
        assertEquals(
            ClipboardPinEntryAction.UNLOCK,
            ClipboardPinEntryPolicy.decide(VaultPhase.LOCKED, ClipboardPinPolicy.ONE_TIME, false)
        )
    }

    @Test
    fun screenLockPolicyRequestsUnlockAfterNaturalRelock() {
        assertEquals(
            ClipboardPinEntryAction.UNLOCK,
            ClipboardPinEntryPolicy.decide(VaultPhase.LOCKED, ClipboardPinPolicy.AFTER_SCREEN_LOCK, false)
        )
        assertEquals(
            ClipboardPinEntryAction.OPEN,
            ClipboardPinEntryPolicy.decide(VaultPhase.UNLOCKED, ClipboardPinPolicy.AFTER_SCREEN_LOCK, false)
        )
    }

    @Test
    fun everyEntryVerifiesPinEvenWhenTheVaultAlreadyHasAnOpenSession() {
        assertEquals(
            ClipboardPinEntryAction.VERIFY,
            ClipboardPinEntryPolicy.decide(VaultPhase.UNLOCKED, ClipboardPinPolicy.EVERY_ENTRY, false)
        )
        assertEquals(
            ClipboardPinEntryAction.OPEN,
            ClipboardPinEntryPolicy.decide(VaultPhase.UNLOCKED, ClipboardPinPolicy.EVERY_ENTRY, true)
        )
    }

    @Test
    fun missingPolicyCannotSilentlyOpenAConfiguredVault() {
        assertEquals(
            ClipboardPinEntryAction.REQUIRE_POLICY,
            ClipboardPinEntryPolicy.decide(VaultPhase.UNLOCKED, null, false)
        )
    }

    @Test
    fun faultsRemainDenied() {
        assertEquals(
            ClipboardPinEntryAction.DENY,
            ClipboardPinEntryPolicy.decide(VaultPhase.FAULT, ClipboardPinPolicy.ONE_TIME, false)
        )
    }

    @Test
    fun screenOffRelocksOnlyWhenTheScreenLockPolicyAndClipboardSessionAreActive() {
        assertEquals(false, ClipboardPinEntryPolicy.shouldRelockOnScreenOff(ClipboardPinPolicy.ONE_TIME, true))
        assertEquals(false, ClipboardPinEntryPolicy.shouldRelockOnScreenOff(ClipboardPinPolicy.EVERY_ENTRY, true))
        assertEquals(false, ClipboardPinEntryPolicy.shouldRelockOnScreenOff(ClipboardPinPolicy.AFTER_SCREEN_LOCK, false))
        assertEquals(true, ClipboardPinEntryPolicy.shouldRelockOnScreenOff(ClipboardPinPolicy.AFTER_SCREEN_LOCK, true))
        assertEquals(false, ClipboardPinEntryPolicy.shouldRelockOnScreenOff(null, true))
    }

    @Test
    fun screenOffRelocksOnlyWhenPolicyAndClipboardSectionAreActive() {
        assertEquals(false, ClipboardPinEntryPolicy.shouldRelockOnScreenOff(ClipboardPinPolicy.ONE_TIME, true))
        assertEquals(false, ClipboardPinEntryPolicy.shouldRelockOnScreenOff(ClipboardPinPolicy.EVERY_ENTRY, true))
        assertEquals(false, ClipboardPinEntryPolicy.shouldRelockOnScreenOff(ClipboardPinPolicy.AFTER_SCREEN_LOCK, false))
        assertEquals(true, ClipboardPinEntryPolicy.shouldRelockOnScreenOff(ClipboardPinPolicy.AFTER_SCREEN_LOCK, true))
        assertEquals(false, ClipboardPinEntryPolicy.shouldRelockOnScreenOff(null, true))
    }

}
