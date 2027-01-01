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
    fun emergencySessionCloseBetweenUnlockPreparationAndAtomicEffectIsRejectedUsingCountDownLatch() {
        val guard = FakeVaultGuard()
        val rows = HashMap<Long, ClipMeta>()
        val locked = meta(locked = true)
        rows[locked.id] = locked
        val authority = ClipAccessAuthority({ 1_000L }, guard) { rows[it] }
        val activeSession = session()
        guard.install(activeSession)
        val context = authority.issueUnlockContext(locked.id, activeSession)!!
        val reachedGuard = CountDownLatch(1)
        val releaseEffect = CountDownLatch(1)
        val failure = java.util.concurrent.atomic.AtomicReference<Throwable?>()
        val effectRan = AtomicBoolean(false)
        guard.beforeWithCurrentLock = {
            reachedGuard.countDown()
            check(releaseEffect.await(3, TimeUnit.SECONDS))
        }
        val worker = Thread {
            try {
                authority.withUnlockEffect(context, locked.id, activeSession) { effectRan.set(true) }
            } catch (error: Throwable) {
                failure.set(error)
            }
        }
        worker.start()
        assertTrue(reachedGuard.await(3, TimeUnit.SECONDS))
        guard.install(null)
        releaseEffect.countDown()
        worker.join(3_000L)
        assertFalse(worker.isAlive)
        assertTrue(failure.get() is ClipAccessDeniedException)
        assertFalse(effectRan.get())
    }

    @Test
    fun changedClipGenerationOrDeletionInvalidatesUnlockContextBeforeAtomicEffect() {
        val storage = MemorySecureStorage()
        val changedId = activeClip(storage, locked = true)
        val deletedId = activeClip(storage, locked = true)
        val guard = FakeVaultGuard()
        val activeSession = session()
        guard.install(activeSession)
        val authority = ClipAccessAuthority({ 1_000L }, guard, storage)
        val changed = authority.issueUnlockContext(changedId, activeSession)!!
        val deleted = authority.issueUnlockContext(deletedId, activeSession)!!
        authority.withStorageMutation { changedRefresher -> changedRefresher(changedId) }
        denied { authority.withUnlockEffect(changed, changedId, activeSession) {} }
        authority.withStorageMutation {
            storage.delete(deletedId)
            it(deletedId)
        }
        denied { authority.withUnlockEffect(deleted, deletedId, activeSession) {} }
        activeSession.close()
    }

    @Test
    fun migrationGenerationChangeDoesNotCloseTheOwnersVmkKeys() {
        val storage = MemorySecureStorage()
        val id = storage.insert(NewRow(1L, 1L, 1, 1, 1L, "legacy-hash", "legacy", "legacy.txt"))
        val guard = FakeVaultGuard()
        val ownerSession = session()
        guard.install(ownerSession)
        val authority = ClipAccessAuthority({ 1_000L }, guard, storage)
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
    fun legacyTicketWithoutSessionKeepsPreInitializationCompatibility() {
        val rows = HashMap<Long, ClipMeta>()
        val authority = ClipAccessAuthority({ 1_000L }, null) { rows[it] }
        val ticket = issue(rows, authority, meta(state = StorageState.LEGACY_PLAINTEXT), ClipAccessOperation.PASTE)
        var effects = 0
        authority.withAuthorizedEffect(ticket, 7L, ClipAccessOperation.PASTE) { effects++ }
        assertEquals(1, effects)
        assertEquals(null, ticket.vaultToken)
    }

    @Test
    fun legacyTicketCapturesOnlySessionTokenAndRejectsClosedOrReplacedSessionBeforeEffect() {
        val guard = FakeVaultGuard()
        val rows = HashMap<Long, ClipMeta>()
        val authority = ClipAccessAuthority({ 1_000L }, guard) { rows[it] }
        val first = session()
        guard.install(first)
        val ticket = issue(rows, authority, meta(state = StorageState.LEGACY_PLAINTEXT), ClipAccessOperation.PASTE, first)
        assertNotNull(ticket.vaultToken)
        assertFalse(ticket.javaClass.declaredFields.any { VaultSession::class.java.isAssignableFrom(it.type) })
        var effects = 0
        first.close()
        denied { authority.withAuthorizedEffect(ticket, 7L, ClipAccessOperation.PASTE) { effects++ } }
        assertEquals(0, effects)
        val replacement = session()
        guard.install(replacement)
        denied { authority.withAuthorizedEffect(ticket, 7L, ClipAccessOperation.PASTE) { effects++ } }
        assertEquals(0, effects)
        replacement.close()
    }

    @Test
    fun withAccessProtectsLegacyOnlyCollectionsWhenASessionIsSupplied() {
        val guard = FakeVaultGuard()
        val rows = HashMap<Long, ClipMeta>()
        val authority = ClipAccessAuthority({ 1_000L }, guard) { rows[it] }
        val active = session()
        guard.install(active)
        val legacy = meta(state = StorageState.LEGACY_PLAINTEXT)
        rows[legacy.id] = legacy
        var effects = 0
        authority.withAccess(listOf(legacy), active) { effects++ }
        assertEquals(1, effects)
        guard.install(null)
        denied { authority.withAccess(listOf(legacy), active) { effects++ } }
        assertEquals(1, effects)
    }

}
