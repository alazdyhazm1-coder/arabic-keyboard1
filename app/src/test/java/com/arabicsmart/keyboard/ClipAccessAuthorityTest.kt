package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.clip.ClipAccessAuthority
import com.arabicsmart.keyboard.clip.ClipAccessDeniedException
import com.arabicsmart.keyboard.clip.ClipAccessOperation
import com.arabicsmart.keyboard.clip.ClipAccessTicket
import com.arabicsmart.keyboard.clip.ClipMeta
import com.arabicsmart.keyboard.clip.ClipVaultAccessGuard
import com.arabicsmart.keyboard.clip.StorageState
import com.arabicsmart.keyboard.vault.VaultSession
import com.arabicsmart.keyboard.vault.VaultSessionAccessToken
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ClipAccessAuthorityTest {

    private class Clock(var now: Long = 1_000L) {
        fun read(): Long = now
    }

    private class FakeVaultGuard : ClipVaultAccessGuard {
        private val lock = Any()
        @Volatile var beforeWithCurrentLock: (() -> Unit)? = null
        private var epoch = 1L
        private var current: VaultSession? = null
        private var transitioning = false

        fun install(session: VaultSession?) = synchronized(lock) {
            current?.close()
            current = session
            epoch++
        }

        fun setTransitioning(value: Boolean) = synchronized(lock) {
            transitioning = value
        }

        override fun capture(session: VaultSession?): VaultSessionAccessToken = synchronized(lock) {
            if (transitioning) {
                throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NO_SESSION)
            }
            if (session != null && current !== session) {
                throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NO_SESSION)
            }
            if (current != null && !current!!.isOpen) {
                throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NO_SESSION)
            }
            VaultSessionAccessToken(epoch, current?.accessIdentity)
        }

        override fun matches(token: VaultSessionAccessToken): Boolean? = synchronized(lock) {
            if (transitioning) return@synchronized null
            epoch == token.epoch &&
                current?.takeIf { it.isOpen }?.accessIdentity === token.sessionIdentity
        }

        fun holdLock(block: () -> Unit) {
            synchronized(lock) { block() }
        }

        override fun <T> withCurrent(
            token: VaultSessionAccessToken,
            requireOpenSession: Boolean,
            block: () -> T
        ): T {
            // Pause immediately before attempting the manager-lock acquisition.
            beforeWithCurrentLock?.invoke()
            return synchronized(lock) {
                if (epoch != token.epoch ||
                    current?.takeIf { it.isOpen }?.accessIdentity !== token.sessionIdentity
                ) {
                    throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NO_SESSION)
                }
                if (requireOpenSession) {
                    val opened = current
                        ?: throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NO_SESSION)
                    opened.withOpen(block)
                } else {
                    block()
                }
            }
        }
    }

    private fun meta(
        id: Long = 7L,
        locked: Boolean = false,
        state: Int = StorageState.ACTIVE
    ) = ClipMeta(
        id, 1L, 1L, false, 0, 1, 1, 1L, "", "body",
        storageState = state,
        locked = locked
    )

    private fun session() = VaultSession(ByteArray(32) { 3 }, ByteArray(16) { 4 })

    private fun denied(block: () -> Unit) {
        try {
            block()
            fail("expected ClipAccessDeniedException")
        } catch (_: ClipAccessDeniedException) {
            // expected
        }
    }

    private fun awaitBlocked(thread: Thread) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
        while (thread.state != Thread.State.BLOCKED && System.nanoTime() < deadline) {
            Thread.yield()
        }
        assertEquals("competing operation did not block on the shared monitor", Thread.State.BLOCKED, thread.state)
    }

    @Test
    fun ticketIsIssuedOnlyAfterInitialAuthorization() {
        val guard = FakeVaultGuard()
        val authority = ClipAccessAuthority({ 1_000L }, guard)
        denied { authority.issueTicket(meta(), ClipAccessOperation.READ_CONTENT, null) }
        denied { authority.issueTicket(meta(locked = true), ClipAccessOperation.COPY) }

        val session = session()
        guard.install(session)
        assertEquals(7L, authority.issueTicket(meta(), ClipAccessOperation.READ_CONTENT, session).clipId)
    }

    @Test
    fun ticketIsBoundToClipAndOperationAndCannotBeForged() {
        val guard = FakeVaultGuard()
        val authority = ClipAccessAuthority({ 1_000L }, guard)
        val session = session()
        guard.install(session)
        val ticket = authority.issueTicket(meta(), ClipAccessOperation.COPY, session)

        denied { authority.withAuthorizedEffect(ticket, meta(8L), ClipAccessOperation.COPY) {} }
        denied { authority.withAuthorizedEffect(ticket, meta(), ClipAccessOperation.PASTE) {} }

        val ticketFieldTypes = ticket.javaClass.declaredFields.map { it.type }
        assertFalse(ticketFieldTypes.any { VaultSession::class.java.isAssignableFrom(it) })
        assertFalse(ticketFieldTypes.any { it == ByteArray::class.java || it == String::class.java })

        val forged = object : ClipAccessTicket {
            override val authorityIdentity: Any = Any()
            override val clipId = 7L
            override val operation = ClipAccessOperation.COPY
            override val storageState = StorageState.ACTIVE
            override val locked = false
            override val vaultToken = ticket.vaultToken
            override val grantGeneration: Long? = null
            override val grantExpiresAt: Long? = null
        }
        denied { authority.withAuthorizedEffect(forged, meta(), ClipAccessOperation.COPY) {} }
    }

    @Test
    fun sessionTicketRequiresTheOriginalCurrentSessionAndEpoch() {
        val guard = FakeVaultGuard()
        val authority = ClipAccessAuthority({ 1_000L }, guard)
        val first = session()
        guard.install(first)
        val ticket = authority.issueTicket(meta(), ClipAccessOperation.READ_CONTENT, first)

        var ran = false
        authority.withAuthorizedEffect(ticket, meta(), ClipAccessOperation.READ_CONTENT) { ran = true }
        assertTrue(ran)

        guard.install(session())
        ran = false
        denied {
            authority.withAuthorizedEffect(ticket, meta(), ClipAccessOperation.READ_CONTENT) {
                ran = true
            }
        }
        assertFalse(ran)
    }

    @Test
    fun missingSessionCannotIssueOrUseAnActiveTicket() {
        val guard = FakeVaultGuard()
        val authority = ClipAccessAuthority({ 1_000L }, guard)
        denied { authority.issueTicket(meta(), ClipAccessOperation.PASTE) }
    }

    @Test
    fun revokedAndReissuedGrantDoesNotReviveTheOldTicket() {
        val guard = FakeVaultGuard()
        val authority = ClipAccessAuthority({ 1_000L }, guard)
        val locked = meta(locked = true)
        val dek = ByteArray(32) { 9 }
        authority.grantLocked(7L, dek, 500L)
        val ticket = authority.issueTicket(locked, ClipAccessOperation.COPY)

        authority.revoke(7L)
        authority.grantLocked(7L, dek, 500L)
        denied { authority.withAuthorizedEffect(ticket, locked, ClipAccessOperation.COPY) {} }
    }

    @Test
    fun globalVaultGenerationInvalidatesOldGrantAndOnlyANewGrantCanIssueANewTicket() {
        val guard = FakeVaultGuard()
        val authority = ClipAccessAuthority({ 1_000L }, guard)
        val locked = meta(locked = true)
        val dek = ByteArray(32) { 5 }

        authority.grantLocked(7L, dek, 500L)
        val oldTicket = authority.issueTicket(locked, ClipAccessOperation.COPY)

        guard.install(null) // محاكاة قفل/إغلاق يرفع جيل المدير قبل مستمع revokeAll.
        assertFalse(authority.hasGrant(7L))
        denied { authority.withAuthorizedEffect(oldTicket, locked, ClipAccessOperation.COPY) {} }

        authority.grantLocked(7L, dek, 500L)
        val newTicket = authority.issueTicket(locked, ClipAccessOperation.COPY)
        var ran = false
        authority.withAuthorizedEffect(newTicket, locked, ClipAccessOperation.COPY) { ran = true }
        assertTrue(ran)
    }

    @Test
    fun aFailedLockPreparationTemporarilyDeniesButDoesNotDestroyTheGrant() {
        val guard = FakeVaultGuard()
        val authority = ClipAccessAuthority({ 1_000L }, guard)
        val locked = meta(locked = true)
        authority.grantLocked(7L, ByteArray(32) { 6 }, 500L)
        val ticket = authority.issueTicket(locked, ClipAccessOperation.COPY)

        guard.setTransitioning(true)
        denied { authority.withAuthorizedEffect(ticket, locked, ClipAccessOperation.COPY) {} }

        guard.setTransitioning(false)
        var ran = false
        authority.withAuthorizedEffect(ticket, locked, ClipAccessOperation.COPY) { ran = true }
        assertTrue(ran)
    }

    @Test
    fun revokeAllInvalidatesLockedTicket() {
        val guard = FakeVaultGuard()
        val authority = ClipAccessAuthority({ 1_000L }, guard)
        val locked = meta(locked = true)
        authority.grantLocked(7L, ByteArray(32) { 1 }, 500L)
        val ticket = authority.issueTicket(locked, ClipAccessOperation.SHARE)

        authority.revokeAll()
        denied { authority.withAuthorizedEffect(ticket, locked, ClipAccessOperation.SHARE) {} }
    }

    @Test
    fun grantExpiresAtAndAfterTheExactBoundary() {
        val clock = Clock()
        val guard = FakeVaultGuard()
        val authority = ClipAccessAuthority(clock::read, guard)
        val locked = meta(locked = true)
        authority.grantLocked(7L, ByteArray(32) { 1 }, 10L)
        val ticket = authority.issueTicket(locked, ClipAccessOperation.COPY)

        clock.now = 1_009L
        authority.withAuthorizedEffect(ticket, locked, ClipAccessOperation.COPY) {}

        clock.now = 1_010L
        denied { authority.withAuthorizedEffect(ticket, locked, ClipAccessOperation.COPY) {} }

        authority.grantLocked(7L, ByteArray(32) { 1 }, 10L)
        val afterTicket = authority.issueTicket(locked, ClipAccessOperation.COPY)
        clock.now = 1_021L
        denied { authority.withAuthorizedEffect(afterTicket, locked, ClipAccessOperation.COPY) {} }
    }

    @Test
    fun grantExpiryWhileWaitingForVaultLockPreventsEffectAndWipesDek() {
        val clock = Clock()
        val guard = FakeVaultGuard()
        val authority = ClipAccessAuthority(clock::read, guard)
        val locked = meta(locked = true)
        val suppliedDek = ByteArray(32) { 0x5A }
        authority.grantLocked(7L, suppliedDek, 10L)
        val ticket = authority.issueTicket(locked, ClipAccessOperation.COPY)

        // Keep a reference to the stored DEK so the wipe can be asserted after expiry.
        val grantsField = ClipAccessAuthority::class.java.getDeclaredField("grants").apply {
            isAccessible = true
        }
        @Suppress("UNCHECKED_CAST")
        val grants = grantsField.get(authority) as Map<Long, Any>
        val storedGrant = grants.getValue(7L)
        val dekField = storedGrant.javaClass.getDeclaredField("dek").apply {
            isAccessible = true
        }
        val storedDek = dekField.get(storedGrant) as ByteArray

        val reachedGuard = CountDownLatch(1)
        val proceedToLock = CountDownLatch(1)
        guard.beforeWithCurrentLock = {
            reachedGuard.countDown()
            check(proceedToLock.await(3, TimeUnit.SECONDS))
        }
        val effectRan = AtomicBoolean(false)
        val effectFailure = java.util.concurrent.atomic.AtomicReference<Throwable?>()
        val effect = Thread {
            try {
                authority.withAuthorizedEffect(ticket, locked, ClipAccessOperation.COPY) {
                    effectRan.set(true)
                }
            } catch (error: Throwable) {
                effectFailure.set(error)
            }
        }

        effect.start()
        assertTrue("effect did not reach the manager-lock boundary", reachedGuard.await(3, TimeUnit.SECONDS))

        val lockAcquired = CountDownLatch(1)
        val releaseLock = CountDownLatch(1)
        val lockHolder = Thread {
            guard.holdLock {
                lockAcquired.countDown()
                check(releaseLock.await(3, TimeUnit.SECONDS))
            }
        }
        lockHolder.start()
        assertTrue("test did not acquire the manager lock", lockAcquired.await(3, TimeUnit.SECONDS))

        proceedToLock.countDown()
        awaitBlocked(effect)
        assertFalse(effectRan.get())

        // The effect is now blocked on the same monitor used by withCurrent().
        clock.now = 1_010L
        releaseLock.countDown()
        effect.join(3_000L)
        lockHolder.join(3_000L)

        assertFalse("lock-holder thread did not finish", lockHolder.isAlive)
        assertFalse("effect thread did not finish", effect.isAlive)
        assertFalse("expired grant must not run the effect", effectRan.get())
        assertTrue("expired grant should be rejected", effectFailure.get() is ClipAccessDeniedException)
        assertFalse("expired grant should be removed", authority.hasGrant(7L))
        assertTrue("stored DEK must be wiped", storedDek.all { it == 0.toByte() })
        assertFalse("caller-owned DEK must remain unchanged", suppliedDek.all { it == 0.toByte() })
    }

    @Test
    fun grantRevocationWaitsForAnEffectThatAlreadyEnteredTheAtomicBoundary() {
        val guard = FakeVaultGuard()
        val authority = ClipAccessAuthority({ 1_000L }, guard)
        val locked = meta(locked = true)
        authority.grantLocked(7L, ByteArray(32) { 1 }, 500L)
        val ticket = authority.issueTicket(locked, ClipAccessOperation.COPY)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val revokeStarted = CountDownLatch(1)
        val revokeCompleted = CountDownLatch(1)
        val effectRan = AtomicBoolean(false)

        val effect = Thread {
            authority.withAuthorizedEffect(ticket, locked, ClipAccessOperation.COPY) {
                effectRan.set(true)
                entered.countDown()
                check(release.await(5, TimeUnit.SECONDS))
            }
        }
        effect.start()
        assertTrue(entered.await(3, TimeUnit.SECONDS))

        val revoker = Thread {
            revokeStarted.countDown()
            authority.revoke(7L)
            revokeCompleted.countDown()
        }
        revoker.start()
        assertTrue(revokeStarted.await(3, TimeUnit.SECONDS))
        awaitBlocked(revoker)
        assertEquals(1L, revokeCompleted.count)

        release.countDown()
        effect.join(3_000L)
        revoker.join(3_000L)
        assertFalse(effect.isAlive)
        assertFalse(revoker.isAlive)
        assertTrue(effectRan.get())
        assertEquals(0L, revokeCompleted.count)

        var laterEffectRan = false
        denied {
            authority.withAuthorizedEffect(ticket, locked, ClipAccessOperation.COPY) {
                laterEffectRan = true
            }
        }
        assertFalse(laterEffectRan)
    }

    @Test
    fun revocationThatWinsBeforeAnEffectPreventsTheEffect() {
        val guard = FakeVaultGuard()
        val authority = ClipAccessAuthority({ 1_000L }, guard)
        val locked = meta(locked = true)
        authority.grantLocked(7L, ByteArray(32) { 1 }, 500L)
        val ticket = authority.issueTicket(locked, ClipAccessOperation.COPY)
        authority.revoke(7L)

        var ran = false
        denied {
            authority.withAuthorizedEffect(ticket, locked, ClipAccessOperation.COPY) {
                ran = true
            }
        }
        assertFalse(ran)
    }
}
