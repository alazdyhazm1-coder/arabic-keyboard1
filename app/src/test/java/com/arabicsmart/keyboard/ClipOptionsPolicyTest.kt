package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.clip.BodyFormat
import com.arabicsmart.keyboard.clip.ClipMeta
import com.arabicsmart.keyboard.clip.ClipOptionsPolicy
import com.arabicsmart.keyboard.clip.PendingKind
import com.arabicsmart.keyboard.clip.StorageState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClipOptionsPolicyTest {

    private fun meta(
        locked: Boolean = false,
        state: Int = StorageState.ACTIVE,
        pending: Int = PendingKind.NONE,
        format: Int = BodyFormat.ENCRYPTED_V1
    ) = ClipMeta(
        id = 1L, createdAt = 1L, updatedAt = 1L, pinned = false, pinPos = 0,
        lineCount = 1, charCount = 10, byteCount = 10L, preview = "preview",
        bodyFile = "body", storageState = state, pendingKind = pending,
        formatVersion = format, locked = locked
    )

    @Test
    fun actionOrderMatchesRtlOptionsDesign() {
        assertEquals(
            listOf(
                ClipOptionsPolicy.Action.DELETE,
                ClipOptionsPolicy.Action.SHARE,
                ClipOptionsPolicy.Action.EDIT,
                ClipOptionsPolicy.Action.PIN,
                ClipOptionsPolicy.Action.SEND,
                ClipOptionsPolicy.Action.LOCK_UNLOCK
            ),
            ClipOptionsPolicy.ORDERED_ACTIONS
        )
    }

    @Test
    fun lockedActiveClipAllowsOnlyMetadataPinAndUnlock() {
        val locked = meta(locked = true)
        for (action in listOf(
            ClipOptionsPolicy.Action.DELETE,
            ClipOptionsPolicy.Action.SHARE,
            ClipOptionsPolicy.Action.EDIT,
            ClipOptionsPolicy.Action.SEND
        )) assertFalse(ClipOptionsPolicy.isAllowed(locked, action))
        assertTrue(ClipOptionsPolicy.isAllowed(locked, ClipOptionsPolicy.Action.PIN))
        assertTrue(ClipOptionsPolicy.isAllowed(locked, ClipOptionsPolicy.Action.LOCK_UNLOCK))
    }

    @Test
    fun legacyAndPendingLockedClipsNeverGainLockOrPinEligibility() {
        val legacy = meta(locked = true, state = StorageState.LEGACY_PLAINTEXT, format = BodyFormat.LEGACY_UTF8)
        val pending = meta(locked = true, state = StorageState.PENDING, pending = PendingKind.MIGRATE)
        for (value in listOf(legacy, pending)) {
            assertFalse(ClipOptionsPolicy.supportsIndividualLock(value))
            assertFalse(ClipOptionsPolicy.isAllowed(value, ClipOptionsPolicy.Action.PIN))
            assertFalse(ClipOptionsPolicy.isAllowed(value, ClipOptionsPolicy.Action.LOCK_UNLOCK))
        }
    }

    @Test
    fun unlockedClipsKeepExistingContentActions() {
        val unlocked = meta()
        for (action in listOf(
            ClipOptionsPolicy.Action.DELETE,
            ClipOptionsPolicy.Action.SHARE,
            ClipOptionsPolicy.Action.EDIT,
            ClipOptionsPolicy.Action.PIN,
            ClipOptionsPolicy.Action.SEND,
            ClipOptionsPolicy.Action.LOCK_UNLOCK
        )) assertTrue(ClipOptionsPolicy.isAllowed(unlocked, action))
    }
}
