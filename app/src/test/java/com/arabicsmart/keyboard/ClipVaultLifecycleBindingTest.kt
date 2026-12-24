package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.clip.BodyFormat
import com.arabicsmart.keyboard.clip.ClipAccessAuthority
import com.arabicsmart.keyboard.clip.ClipAccessDeniedException
import com.arabicsmart.keyboard.clip.ClipMeta
import com.arabicsmart.keyboard.clip.ClipVaultAccessGuard
import com.arabicsmart.keyboard.clip.ClipVaultLifecycleBinding
import com.arabicsmart.keyboard.clip.PendingKind
import com.arabicsmart.keyboard.clip.StorageState
import com.arabicsmart.keyboard.vault.VaultSession
import com.arabicsmart.keyboard.vault.VaultSessionAccessToken
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClipVaultLifecycleBindingTest {

    private class TestVaultGuard(
        private val currentSession: VaultSession
    ) : ClipVaultAccessGuard {
        private val lock = Any()
        private val epoch = 1L

        override fun capture(session: VaultSession?): VaultSessionAccessToken = synchronized(lock) {
            val expected = session
                ?: throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NO_SESSION)
            if (expected !== currentSession || !expected.isOpen) {
                throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NO_SESSION)
            }
            VaultSessionAccessToken(epoch, currentSession.accessIdentity)
        }

        override fun matches(token: VaultSessionAccessToken): Boolean? = synchronized(lock) {
            epoch == token.epoch &&
                currentSession.isOpen &&
                token.sessionIdentity === currentSession.accessIdentity
        }

        override fun <T> withCurrent(
            token: VaultSessionAccessToken,
            requireOpenSession: Boolean,
            block: () -> T
        ): T = synchronized(lock) {
            if (matches(token) != true) {
                throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NO_SESSION)
            }
            if (requireOpenSession) currentSession.withOpen(block) else block()
        }
    }

    @Test
    fun lockingRevokesEveryClipGrantAndUsesOnlyTheStateCallbackForRefresh() {
        val session = VaultSession(ByteArray(32) { 3 }, ByteArray(16) { 4 })
        val guard = TestVaultGuard(session)
        val meta = ClipMeta(
            41L, 1L, 1L, false, 0, 1, 1, 1L, "", "body",
            storageState = StorageState.ACTIVE,
            pendingKind = PendingKind.NONE,
            formatVersion = BodyFormat.ENCRYPTED_V1,
            locked = true
        )
        val authority = ClipAccessAuthority({ 1_000L }, guard) { id ->
            meta.takeIf { it.id == id }
        }
        val dek = ByteArray(32) { it.toByte() }
        val context = authority.issueUnlockContext(meta.id, session)!!
        authority.grantLocked(context, meta.id, dek)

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
