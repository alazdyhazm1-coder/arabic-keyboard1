package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.clip.ClipAccessAuthority
import com.arabicsmart.keyboard.clip.ClipVaultLifecycleBinding
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClipVaultLifecycleBindingTest {

    @Test
    fun lockingRevokesEveryClipGrantAndUsesOnlyTheStateCallbackForRefresh() {
        val authority = ClipAccessAuthority { 1_000L }
        val dek = ByteArray(32) { it.toByte() }
        authority.grantLocked(41L, dek, 60_000L)

        var lockListener: (() -> Unit)? = null
        var stateListener: (() -> Unit)? = null
        var refreshes = 0
        var lockNotifications = 0

        ClipVaultLifecycleBinding(
            registerLock = { listener -> lockListener = listener },
            registerState = { listener -> stateListener = listener },
            authority = authority,
            onVaultLocked = {
                lockNotifications++
                assertFalse(authority.hasGrant(41L))
            },
            onStateChanged = {
                refreshes++
                if (refreshes == 1) assertFalse(authority.hasGrant(41L))
            }
        ).attach()

        assertTrue(authority.hasGrant(41L))
        lockListener!!.invoke()

        assertFalse(authority.hasGrant(41L))
        assertEquals(1, lockNotifications)
        assertEquals(0, refreshes)
        stateListener!!.invoke()
        assertEquals(1, refreshes)
        assertTrue(dek.any { it != 0.toByte() })
    }
}
