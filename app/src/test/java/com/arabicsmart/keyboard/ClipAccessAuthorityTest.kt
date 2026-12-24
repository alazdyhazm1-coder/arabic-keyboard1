package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.clip.ClipAccessAuthority
import com.arabicsmart.keyboard.clip.BodyFormat
import com.arabicsmart.keyboard.clip.ClipAccessDeniedException
import com.arabicsmart.keyboard.clip.ClipAccessOperation
import com.arabicsmart.keyboard.clip.ClipDekRotationGate
import com.arabicsmart.keyboard.clip.ClipAccessTicket
import com.arabicsmart.keyboard.clip.ClipMeta
import com.arabicsmart.keyboard.clip.NewRow
import com.arabicsmart.keyboard.clip.PendingKind
import com.arabicsmart.keyboard.clip.ClipVaultAccessGuard
import com.arabicsmart.keyboard.clip.StorageState
import com.arabicsmart.keyboard.vault.VaultSession
import com.arabicsmart.keyboard.vault.VaultSessionAccessToken
import java.math.BigInteger
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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

        fun currentSession(): VaultSession? = synchronized(lock) { current?.takeIf { it.isOpen } }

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
        state: Int = StorageState.ACTIVE,
        formatVersion: Int = BodyFormat.ENCRYPTED_V1
    ) = ClipMeta(
        id, 1L, 1L, false, 0, 1, 1, 1L, "", "body",
        storageState = state,
        pendingKind = PendingKind.NONE,
        formatVersion = formatVersion,
        locked = locked
    )

    private fun session() = VaultSession(ByteArray(32) { 3 }, ByteArray(16) { 4 })

    private fun issue(
        rows: MutableMap<Long, ClipMeta>,
        authority: ClipAccessAuthority,
        meta: ClipMeta,
        operation: ClipAccessOperation,
        session: VaultSession? = null
    ): ClipAccessTicket {
        rows[meta.id] = meta
        return authority.issueTicket(meta.id, operation, session)
            ?: throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NOT_READY)
    }


    private fun grantMapped(rows: MutableMap<Long, ClipMeta>, authority: ClipAccessAuthority, guard: FakeVaultGuard, locked: ClipMeta, dek: ByteArray) {
        rows[locked.id] = locked
        val active = guard.currentSession() ?: session().also(guard::install)
        val context = authority.issueUnlockContext(locked.id, active)
            ?: throw AssertionError("locked row did not produce an unlock context")
        authority.grantLocked(context, locked.id, dek)
    }

    private fun grantStored(authority: ClipAccessAuthority, guard: FakeVaultGuard, locked: ClipMeta, dek: ByteArray) {
        val active = guard.currentSession() ?: session().also(guard::install)
        val context = authority.issueUnlockContext(locked.id, active)
            ?: throw AssertionError("locked row did not produce an unlock context")
        authority.grantLocked(context, locked.id, dek)
    }

    private fun activeClip(storage: MemorySecureStorage, locked: Boolean): Long {
        val suffix = if (locked) "locked" else "vmk"
        val id = storage.reserveCreate(
            1_000L,
            ByteArray(16) { (it + 1).toByte() },
            "$suffix.enc",
            locked
        )
        assertTrue(
            storage.activateCreate(
                id,
                ByteArray(32) { (it + 2).toByte() },
                if (locked) ByteArray(48) { (it + 3).toByte() } else null
            )
        )
        return id
    }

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
    fun storageStateMutationInvalidatesOnlyTheChangedClipsTicket() {
        val storage = MemorySecureStorage()
        val a = storage.insert(NewRow(1L, 1L, 1, 1, 1L, "ha", "a", "a.txt"))
        val b = storage.insert(NewRow(1L, 1L, 1, 1, 1L, "hb", "b", "b.txt"))
        val authority = ClipAccessAuthority({ 1_000L }, null, storage)
        val aTicket = authority.issueTicket(a, ClipAccessOperation.PUBLISH_TEXT)!!
        val bTicket = authority.issueTicket(b, ClipAccessOperation.PUBLISH_TEXT)!!

        authority.withStorageMutation { changed ->
            assertTrue(storage.beginMigration(a, ByteArray(16) { 1 }, "a.txt", "a.enc"))
            changed(a)
        }

        denied { authority.withAuthorizedEffect(aTicket, a, ClipAccessOperation.PUBLISH_TEXT) {} }
        var otherRan = false
        authority.withAuthorizedEffect(bTicket, b, ClipAccessOperation.PUBLISH_TEXT) { otherRan = true }
        assertTrue(otherRan)
        assertEquals(StorageState.PENDING, storage.getIncludingHidden(a)!!.storageState)
    }


    @Test
    fun storageMutationWaitsForAnEffectAndInvalidatesItsTicketBeforeUnlocking() {
        val storage = MemorySecureStorage()
        val id = storage.insert(NewRow(1L, 1L, 1, 1, 1L, "h", "p", "body.txt"))
        val authority = ClipAccessAuthority({ 1_000L }, null, storage)
        val ticket = authority.issueTicket(id, ClipAccessOperation.PUBLISH_TEXT)!!

        val effectEntered = CountDownLatch(1)
        val releaseEffect = CountDownLatch(1)
        val mutationStarted = CountDownLatch(1)
        val mutationFinished = CountDownLatch(1)
        val workerFailed = AtomicBoolean(false)

        val effectThread = Thread {
            try {
                authority.withAuthorizedEffect(ticket, id, ClipAccessOperation.PUBLISH_TEXT) {
                    effectEntered.countDown()
                    if (!releaseEffect.await(3, TimeUnit.SECONDS)) {
                        workerFailed.set(true)
                    }
                }
            } catch (_: Exception) {
                workerFailed.set(true)
            }
        }
        effectThread.start()
        assertTrue(effectEntered.await(2, TimeUnit.SECONDS))

        val mutationThread = Thread {
            mutationStarted.countDown()
            try {
                authority.withStorageMutation { changed ->
                    assertTrue(storage.beginMigration(id, ByteArray(16) { 2 }, "body.txt", "body.enc"))
                    changed(id)
                }
            } catch (_: Exception) {
                workerFailed.set(true)
            } finally {
                mutationFinished.countDown()
            }
        }
        mutationThread.start()
        assertTrue(mutationStarted.await(2, TimeUnit.SECONDS))
        assertFalse("mutation must wait while the publication effect holds authority", mutationFinished.await(100, TimeUnit.MILLISECONDS))

        releaseEffect.countDown()
        assertTrue(mutationFinished.await(2, TimeUnit.SECONDS))
        effectThread.join(2_000)
        mutationThread.join(2_000)
        assertFalse(workerFailed.get())

        denied {
            authority.withAuthorizedEffect(ticket, id, ClipAccessOperation.PUBLISH_TEXT) {}
        }
    }

    @Test
    fun failedStorageTransactionDoesNotAdvanceTheClipGeneration() {
        val storage = MemorySecureStorage()
        val id = storage.insert(NewRow(1L, 1L, 1, 1, 1L, "h", "p", "body.txt"))
        val authority = ClipAccessAuthority({ 1_000L }, null, storage)
        val ticket = authority.issueTicket(id, ClipAccessOperation.PUBLISH_TEXT)!!

        try {
            authority.withStorageMutation { changed ->
                changed(id)
                throw IllegalStateException("simulated transaction failure")
            }
            fail("expected transaction failure")
        } catch (_: IllegalStateException) {
            // Expected: post-transaction generation advancement must not run.
        }

        var ran = false
        authority.withAuthorizedEffect(ticket, id, ClipAccessOperation.PUBLISH_TEXT) { ran = true }
        assertTrue(ran)
    }

    @Test
    fun ticketIsIssuedOnlyAfterInitialAuthorization() {
        val guard = FakeVaultGuard()
        val rows = HashMap<Long, ClipMeta>()
        val authority = ClipAccessAuthority({ 1_000L }, guard) { rows[it] }
        denied { issue(rows, authority, meta(), ClipAccessOperation.READ_CONTENT, null) }
        denied { issue(rows, authority, meta(locked = true), ClipAccessOperation.COPY) }

        val session = session()
        guard.install(session)
        assertEquals(7L, issue(rows, authority, meta(), ClipAccessOperation.READ_CONTENT, session).clipId)
    }

    @Test
    fun ticketIsBoundToClipAndOperationAndCannotBeForged() {
        val guard = FakeVaultGuard()
        val rows = HashMap<Long, ClipMeta>()
        val authority = ClipAccessAuthority({ 1_000L }, guard) { rows[it] }
        val session = session()
        guard.install(session)
        val ticket = issue(rows, authority, meta(), ClipAccessOperation.COPY, session)

        denied { authority.withAuthorizedEffect(ticket, meta(8L).id, ClipAccessOperation.COPY) {} }
        denied { authority.withAuthorizedEffect(ticket, meta().id, ClipAccessOperation.PASTE) {} }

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
            override val clipGeneration: BigInteger = BigInteger.ZERO
        }
        denied { authority.withAuthorizedEffect(forged, meta().id, ClipAccessOperation.COPY) {} }
    }

    @Test
    fun sessionTicketRequiresTheOriginalCurrentSessionAndEpoch() {
        val guard = FakeVaultGuard()
        val rows = HashMap<Long, ClipMeta>()
        val authority = ClipAccessAuthority({ 1_000L }, guard) { rows[it] }
        val first = session()
        guard.install(first)
        val ticket = issue(rows, authority, meta(), ClipAccessOperation.READ_CONTENT, first)

        var ran = false
        authority.withAuthorizedEffect(ticket, meta().id, ClipAccessOperation.READ_CONTENT) { ran = true }
        assertTrue(ran)

        guard.install(session())
        ran = false
        denied {
            authority.withAuthorizedEffect(ticket, meta().id, ClipAccessOperation.READ_CONTENT) {
                ran = true
            }
        }
        assertFalse(ran)
    }

    @Test
    fun missingSessionCannotIssueOrUseAnActiveTicket() {
        val guard = FakeVaultGuard()
        val rows = HashMap<Long, ClipMeta>()
        val authority = ClipAccessAuthority({ 1_000L }, guard) { rows[it] }
        denied { issue(rows, authority, meta(), ClipAccessOperation.PASTE) }
    }

    @Test
    fun unlockContextOnlyAcceptsActiveLockedEncryptedRowsAndCurrentSession() {
        val guard = FakeVaultGuard()
        val rows = HashMap<Long, ClipMeta>()
        val authority = ClipAccessAuthority({ 1_000L }, guard) { rows[it] }
        val activeSession = session()
        guard.install(activeSession)
        val eligible = meta(id = 101L, locked = true)
        rows[eligible.id] = eligible
        assertNotNull(authority.issueUnlockContext(eligible.id, activeSession))
        val ineligible = listOf(
            meta(id = 102L, locked = true, state = StorageState.LEGACY_PLAINTEXT),
            meta(id = 103L, locked = true, state = StorageState.PENDING),
            meta(id = 104L, locked = false),
            meta(id = 105L, locked = true).copy(formatVersion = -1)
        )
        ineligible.forEach {
            rows[it.id] = it
            assertEquals(null, authority.issueUnlockContext(it.id, activeSession))
        }
        denied { authority.issueUnlockContext(eligible.id, session()) }
        activeSession.close()
    }

    @Test
    fun emergencyCloseBetweenContextCaptureAndGrantIsRejectedUsingCountDownLatch() {
        val guard = FakeVaultGuard()
        val rows = HashMap<Long, ClipMeta>()
        val locked = meta(locked = true)
        rows[locked.id] = locked
        val authority = ClipAccessAuthority({ 1_000L }, guard) { rows[it] }
        val activeSession = session()
        guard.install(activeSession)
        val context = authority.issueUnlockContext(locked.id, activeSession)!!
        val reachedGuard = CountDownLatch(1)
        val releaseGrant = CountDownLatch(1)
        val failure = java.util.concurrent.atomic.AtomicReference<Throwable?>()
        guard.beforeWithCurrentLock = {
            reachedGuard.countDown()
            check(releaseGrant.await(3, TimeUnit.SECONDS))
        }
        val worker = Thread {
            try {
                authority.grantLocked(context, locked.id, ByteArray(32) { 0x6A })
            } catch (error: Throwable) {
                failure.set(error)
            }
        }
        worker.start()
        assertTrue(reachedGuard.await(3, TimeUnit.SECONDS))
        guard.install(null)
        releaseGrant.countDown()
        worker.join(3_000L)
        assertFalse(worker.isAlive)
        assertTrue(failure.get() is ClipAccessDeniedException)
        assertFalse(authority.hasGrant(locked.id))
    }

    @Test
    fun changedClipGenerationOrDeletionInvalidatesUnlockContext() {
        val storage = MemorySecureStorage()
        val changedId = activeClip(storage, locked = true)
        val deletedId = activeClip(storage, locked = true)
        val guard = FakeVaultGuard()
        val activeSession = session()
        guard.install(activeSession)
        val authority = ClipAccessAuthority({ 1_000L }, guard, storage)
        val changed = authority.issueUnlockContext(changedId, activeSession)!!
        val deleted = authority.issueUnlockContext(deletedId, activeSession)!!
        authority.withStorageMutation { changedIdRefresher -> changedIdRefresher(changedId) }
        denied { authority.grantLocked(changed, changedId, ByteArray(32) { 1 }) }
        authority.withStorageMutation {
            storage.delete(deletedId)
            it(deletedId)
        }
        denied { authority.grantLocked(deleted, deletedId, ByteArray(32) { 2 }) }
        assertFalse(authority.hasGrant(changedId))
        assertFalse(authority.hasGrant(deletedId))
        activeSession.close()
    }

    @Test
    fun revokedAndReissuedGrantDoesNotReviveTheOldTicket() {
        val guard = FakeVaultGuard()
        val rows = HashMap<Long, ClipMeta>()
        val authority = ClipAccessAuthority({ 1_000L }, guard) { rows[it] }
        val locked = meta(locked = true)
        val dek = ByteArray(32) { 9 }
        grantMapped(rows, authority, guard, locked, dek)
        val ticket = issue(rows, authority, locked, ClipAccessOperation.COPY)

        authority.revoke(7L)
        grantMapped(rows, authority, guard, locked, dek)
        denied { authority.withAuthorizedEffect(ticket, locked.id, ClipAccessOperation.COPY) {} }
    }

    @Test
    fun globalVaultGenerationInvalidatesOldGrantAndOnlyANewGrantCanIssueANewTicket() {
        val guard = FakeVaultGuard()
        val rows = HashMap<Long, ClipMeta>()
        val authority = ClipAccessAuthority({ 1_000L }, guard) { rows[it] }
        val locked = meta(locked = true)
        val dek = ByteArray(32) { 5 }

        grantMapped(rows, authority, guard, locked, dek)
        val oldTicket = issue(rows, authority, locked, ClipAccessOperation.COPY)

        guard.install(null) // محاكاة قفل/إغلاق يرفع جيل المدير قبل مستمع revokeAll.
        assertFalse(authority.hasGrant(7L))
        denied { authority.withAuthorizedEffect(oldTicket, locked.id, ClipAccessOperation.COPY) {} }

        grantMapped(rows, authority, guard, locked, dek)
        val newTicket = issue(rows, authority, locked, ClipAccessOperation.COPY)
        var ran = false
        authority.withAuthorizedEffect(newTicket, locked.id, ClipAccessOperation.COPY) { ran = true }
        assertTrue(ran)
    }

    @Test
    fun aFailedLockPreparationTemporarilyDeniesButDoesNotDestroyTheGrant() {
        val guard = FakeVaultGuard()
        val rows = HashMap<Long, ClipMeta>()
        val authority = ClipAccessAuthority({ 1_000L }, guard) { rows[it] }
        val locked = meta(locked = true)
        grantMapped(rows, authority, guard, locked, ByteArray(32) { 6 })
        val ticket = issue(rows, authority, locked, ClipAccessOperation.COPY)

        guard.setTransitioning(true)
        denied { authority.withAuthorizedEffect(ticket, locked.id, ClipAccessOperation.COPY) {} }

        guard.setTransitioning(false)
        var ran = false
        authority.withAuthorizedEffect(ticket, locked.id, ClipAccessOperation.COPY) { ran = true }
        assertTrue(ran)
    }

    @Test
    fun revokeAllInvalidatesLockedTicket() {
        val guard = FakeVaultGuard()
        val rows = HashMap<Long, ClipMeta>()
        val authority = ClipAccessAuthority({ 1_000L }, guard) { rows[it] }
        val locked = meta(locked = true)
        grantMapped(rows, authority, guard, locked, ByteArray(32) { 1 })
        val ticket = issue(rows, authority, locked, ClipAccessOperation.SHARE)

        authority.revokeAll()
        denied { authority.withAuthorizedEffect(ticket, locked.id, ClipAccessOperation.SHARE) {} }
    }

    @Test
    fun grantExpiresAtAndAfterTheExactBoundary() {
        val clock = Clock()
        val guard = FakeVaultGuard()
        val rows = HashMap<Long, ClipMeta>()
        val authority = ClipAccessAuthority(clock::read, guard) { rows[it] }
        val locked = meta(locked = true)
        grantMapped(rows, authority, guard, locked, ByteArray(32) { 1 })
        val ticket = issue(rows, authority, locked, ClipAccessOperation.COPY)

        clock.now = 1_000L + ClipAccessAuthority.DEFAULT_GRANT_TTL_MILLIS - 1L
        authority.withAuthorizedEffect(ticket, locked.id, ClipAccessOperation.COPY) {}

        clock.now = 1_000L + ClipAccessAuthority.DEFAULT_GRANT_TTL_MILLIS
        denied { authority.withAuthorizedEffect(ticket, locked.id, ClipAccessOperation.COPY) {} }

        grantMapped(rows, authority, guard, locked, ByteArray(32) { 1 })
        val afterTicket = issue(rows, authority, locked, ClipAccessOperation.COPY)
        clock.now = 1_000L + 2L * ClipAccessAuthority.DEFAULT_GRANT_TTL_MILLIS
        denied { authority.withAuthorizedEffect(afterTicket, locked.id, ClipAccessOperation.COPY) {} }
    }

    @Test
    fun grantExpiryWhileWaitingForVaultLockPreventsEffectAndWipesDek() {
        val clock = Clock()
        val guard = FakeVaultGuard()
        val rows = HashMap<Long, ClipMeta>()
        val authority = ClipAccessAuthority(clock::read, guard) { rows[it] }
        val locked = meta(locked = true)
        val suppliedDek = ByteArray(32) { 0x5A }
        grantMapped(rows, authority, guard, locked, suppliedDek)
        val ticket = issue(rows, authority, locked, ClipAccessOperation.COPY)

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
                authority.withAuthorizedEffect(ticket, locked.id, ClipAccessOperation.COPY) {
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
        clock.now = 1_000L + ClipAccessAuthority.DEFAULT_GRANT_TTL_MILLIS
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
        val rows = HashMap<Long, ClipMeta>()
        val authority = ClipAccessAuthority({ 1_000L }, guard) { rows[it] }
        val locked = meta(locked = true)
        grantMapped(rows, authority, guard, locked, ByteArray(32) { 1 })
        val ticket = issue(rows, authority, locked, ClipAccessOperation.COPY)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val revokeStarted = CountDownLatch(1)
        val revokeCompleted = CountDownLatch(1)
        val effectRan = AtomicBoolean(false)

        val effect = Thread {
            authority.withAuthorizedEffect(ticket, locked.id, ClipAccessOperation.COPY) {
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
            authority.withAuthorizedEffect(ticket, locked.id, ClipAccessOperation.COPY) {
                laterEffectRan = true
            }
        }
        assertFalse(laterEffectRan)
    }

    @Test
    fun revocationThatWinsBeforeAnEffectPreventsTheEffect() {
        val guard = FakeVaultGuard()
        val rows = HashMap<Long, ClipMeta>()
        val authority = ClipAccessAuthority({ 1_000L }, guard) { rows[it] }
        val locked = meta(locked = true)
        grantMapped(rows, authority, guard, locked, ByteArray(32) { 1 })
        val ticket = issue(rows, authority, locked, ClipAccessOperation.COPY)
        authority.revoke(7L)

        var ran = false
        denied {
            authority.withAuthorizedEffect(ticket, locked.id, ClipAccessOperation.COPY) {
                ran = true
            }
        }
        assertFalse(ran)
    }

    @Test
    fun rotationGateRevokesExistingGrantsAndRejectsNewGrantsWithoutStorageAccess() {
        val gate = ClipDekRotationGate()
        val guard = FakeVaultGuard()
        val locked = meta(locked = true)
        val rows = hashMapOf(locked.id to locked)
        val activeSession = session()
        guard.install(activeSession)
        val authority = ClipAccessAuthority({ 1_000L }, guard, null, { rows[it] }, gate)

        assertFalse(authority.isAllowed(locked))
        try {
            authority.issueUnlockContext(locked.id, activeSession)
            fail("rotation gate must reject unlock contexts before startup recovery")
        } catch (error: ClipAccessDeniedException) {
            assertEquals(ClipAccessDeniedException.Reason.NOT_READY, error.reason)
        }
        gate.releaseAfterRecovery()
        val context = authority.issueUnlockContext(locked.id, activeSession)!!
        authority.grantLocked(context, locked.id, ByteArray(32) { 8 })
        assertTrue(authority.hasGrant(locked.id))
        assertTrue(authority.isAllowed(locked))
        val issuedKeys = authority.openKeys(locked, null)
        issuedKeys.wrapper.wrap(ByteArray(32) { 4 }, "probe".toByteArray())

        gate.attachRevoker(authority::revokeAll)
        gate.blockAndRevoke()
        assertFalse(authority.hasGrant(locked.id))
        assertFalse(issuedKeys.isValid())
        try {
            issuedKeys.wrapper.wrap(ByteArray(32) { 5 }, "probe".toByteArray())
            fail("rotation revoke must wipe already-issued DEK key wrappers")
        } catch (_: Exception) {
            // expected
        }
        assertFalse(authority.isAllowed(locked))
        try {
            authority.issueUnlockContext(locked.id, activeSession)
            fail("rotation gate must reject unlock contexts during unresolved rotation")
        } catch (error: ClipAccessDeniedException) {
            assertEquals(ClipAccessDeniedException.Reason.NOT_READY, error.reason)
        }
        activeSession.close()
    }

    @Test
    fun migrationGenerationChangeDoesNotCloseTheOwnersVmkKeys() {
        val storage = MemorySecureStorage()
        val id = storage.insert(NewRow(1L, 1L, 1, 1, 1L, "legacy-hash", "legacy", "legacy.txt"))
        val authority = ClipAccessAuthority({ 1_000L }, null, storage)
        val ownerSession = session()
        val keys = authority.keysForNew(id, ownerSession, null)
        val fileKey = ByteArray(32) { (it + 1).toByte() }
        val aad = "migration-key".toByteArray()
        val wrapped = keys.wrapper.wrap(fileKey, aad)

        authority.withStorageMutation { changed ->
            assertTrue(storage.beginMigration(id, ByteArray(16) { (it + 2).toByte() }, "legacy.txt", "encrypted.enc"))
            changed(id)
        }

        assertEquals(StorageState.PENDING, storage.getIncludingHidden(id)!!.storageState)
        assertTrue("a clip generation change must not close VMK keys owned by the migration", keys.isValid())
        assertArrayEquals(fileKey, keys.wrapper.unwrap(wrapped, aad))

        keys.close()
        assertFalse(keys.isValid())
        ownerSession.close()
    }

    @Test
    fun revokingALockedClipGrantClosesItsDerivedClipKeys() {
        val locked = meta(locked = true)
        val rows = hashMapOf(locked.id to locked)
        val guard = FakeVaultGuard()
        val authority = ClipAccessAuthority({ 1_000L }, guard, null, { rows[it] })
        grantMapped(rows, authority, guard, locked, ByteArray(32) { 0x31 })
        val keys = authority.openKeys(locked, null)
        val derivedDekField = keys.wrapper.javaClass.getDeclaredField("dek").apply { isAccessible = true }
        val derivedDek = derivedDekField.get(keys.wrapper) as ByteArray

        authority.revoke(locked.id)

        assertFalse(keys.isValid())
        assertTrue("revocation must wipe the ClipKeys DEK copy", derivedDek.all { it == 0.toByte() })
        assertEquals(null, derivedDekField.get(keys.wrapper))
        try {
            keys.wrapper.wrap(ByteArray(32) { 1 }, "aad".toByteArray())
            fail("a DEK wrapper must stop working when its grant is revoked")
        } catch (_: Exception) {
            // Expected: revoke closes the derived wrapper.
        }
    }

    @Test
    fun changingALockedRowInsideStorageMutationClosesItsGrantKeys() {
        val storage = MemorySecureStorage()
        val id = activeClip(storage, locked = true)
        val guard = FakeVaultGuard()
        val authority = ClipAccessAuthority({ 1_000L }, guard, storage)
        grantStored(authority, guard, storage.get(id)!!, ByteArray(32) { 0x42 })
        val keys = authority.openKeys(storage.get(id)!!, null)
        val derivedDekField = keys.wrapper.javaClass.getDeclaredField("dek").apply { isAccessible = true }
        val derivedDek = derivedDekField.get(keys.wrapper) as ByteArray

        authority.withStorageMutation { changed ->
            assertTrue(storage.setLockedAndWrap(id, locked = false, dekWrap = null))
            changed(id)
        }

        assertFalse(authority.hasGrant(id))
        assertFalse(keys.isValid())
        assertTrue("row mutation must wipe the grant-derived DEK copy", derivedDek.all { it == 0.toByte() })
        assertEquals(null, derivedDekField.get(keys.wrapper))
    }

    @Test
    fun grantExpiryAtTheExactBoundaryWipesStoredAndDerivedDekAndClosesKeys() {
        val clock = Clock()
        val locked = meta(locked = true)
        val rows = hashMapOf(locked.id to locked)
        val guard = FakeVaultGuard()
        val authority = ClipAccessAuthority(clock::read, guard, null, { rows[it] })
        val suppliedDek = ByteArray(32) { 0x53 }
        grantMapped(rows, authority, guard, locked, suppliedDek)
        val grantsField = ClipAccessAuthority::class.java.getDeclaredField("grants").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val grants = grantsField.get(authority) as Map<Long, Any>
        val storedGrant = grants.getValue(locked.id)
        val storedDekField = storedGrant.javaClass.getDeclaredField("dek").apply { isAccessible = true }
        val storedDek = storedDekField.get(storedGrant) as ByteArray
        val keys = authority.openKeys(locked, null)
        val derivedDekField = keys.wrapper.javaClass.getDeclaredField("dek").apply { isAccessible = true }
        val derivedDek = derivedDekField.get(keys.wrapper) as ByteArray

        clock.now = 1_000L + ClipAccessAuthority.DEFAULT_GRANT_TTL_MILLIS
        assertFalse(keys.isValid())

        assertFalse(authority.hasGrant(locked.id))
        assertTrue("expiry must wipe the stored grant DEK", storedDek.all { it == 0.toByte() })
        assertTrue("expiry must wipe the DekKeyWrapper copy", derivedDek.all { it == 0.toByte() })
        assertEquals(null, derivedDekField.get(keys.wrapper))
        assertTrue("caller-owned DEK must remain unchanged", suppliedDek.all { it != 0.toByte() })
    }

    @Test
    fun staleVaultGenerationRevokesTheGrantAndWipesDerivedDek() {
        val guard = FakeVaultGuard()
        val firstSession = session()
        guard.install(firstSession)
        val locked = meta(locked = true)
        val rows = hashMapOf(locked.id to locked)
        val authority = ClipAccessAuthority({ 1_000L }, guard, null, { rows[it] })
        grantMapped(rows, authority, guard, locked, ByteArray(32) { 0x64 })
        val keys = authority.openKeys(locked, null)
        val derivedDekField = keys.wrapper.javaClass.getDeclaredField("dek").apply { isAccessible = true }
        val derivedDek = derivedDekField.get(keys.wrapper) as ByteArray

        guard.install(session())

        assertFalse(authority.hasGrant(locked.id))
        assertFalse(keys.isValid())
        assertTrue("stale vault generations must wipe derived DEK copies", derivedDek.all { it == 0.toByte() })
        assertEquals(null, derivedDekField.get(keys.wrapper))
    }

    @Test
    fun revokeAllClosesBothVmkAndGrantDerivedClipKeys() {
        val storage = MemorySecureStorage()
        val vmkClipId = activeClip(storage, locked = false)
        val dekClipId = activeClip(storage, locked = true)
        val guard = FakeVaultGuard()
        val authority = ClipAccessAuthority({ 1_000L }, guard, storage)
        val ownerSession = session()
        guard.install(ownerSession)
        val vmkKeys = authority.openKeys(storage.get(vmkClipId)!!, ownerSession)
        grantStored(authority, guard, storage.get(dekClipId)!!, ByteArray(32) { 0x75 })
        val dekKeys = authority.openKeys(storage.get(dekClipId)!!, null)
        val derivedDekField = dekKeys.wrapper.javaClass.getDeclaredField("dek").apply { isAccessible = true }
        val derivedDek = derivedDekField.get(dekKeys.wrapper) as ByteArray

        authority.revokeAll()

        assertFalse(vmkKeys.isValid())
        assertFalse(dekKeys.isValid())
        assertTrue(vmkKeys.metaKey.all { it == 0.toByte() })
        assertTrue(vmkKeys.hashKey.all { it == 0.toByte() })
        assertTrue(dekKeys.metaKey.all { it == 0.toByte() })
        assertTrue(dekKeys.hashKey.all { it == 0.toByte() })
        assertTrue(derivedDek.all { it == 0.toByte() })
        assertEquals(null, derivedDekField.get(dekKeys.wrapper))
        ownerSession.close()
    }
}
