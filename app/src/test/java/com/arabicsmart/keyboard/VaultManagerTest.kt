package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.clip.ClipAccessAuthority
import com.arabicsmart.keyboard.clip.ClipAccessDeniedException
import com.arabicsmart.keyboard.clip.ClipAccessOperation
import com.arabicsmart.keyboard.clip.BodyFormat
import com.arabicsmart.keyboard.clip.ClipMeta
import com.arabicsmart.keyboard.clip.PendingKind
import com.arabicsmart.keyboard.clip.StorageState
import com.arabicsmart.keyboard.clip.VaultManagerClipAccessGuard
import com.arabicsmart.keyboard.vault.DeviceKeyProvider
import com.arabicsmart.keyboard.vault.EnvelopeCipher
import com.arabicsmart.keyboard.vault.FileAttemptStorage
import com.arabicsmart.keyboard.vault.FileVaultStore
import com.arabicsmart.keyboard.vault.VaultError
import com.arabicsmart.keyboard.vault.VaultException
import com.arabicsmart.keyboard.vault.VaultFault
import com.arabicsmart.keyboard.vault.VaultManager
import com.arabicsmart.keyboard.vault.PinEnvelopeRotationCoordinator
import com.arabicsmart.keyboard.vault.PinKdf
import com.arabicsmart.keyboard.vault.VaultEnvelope
import com.arabicsmart.keyboard.vault.PinRotationMode
import com.arabicsmart.keyboard.vault.VaultLockLease
import com.arabicsmart.keyboard.vault.VaultLockPreparation
import com.arabicsmart.keyboard.vault.VaultOutcome
import com.arabicsmart.keyboard.vault.VaultPhase
import com.arabicsmart.keyboard.vault.VaultSession
import com.arabicsmart.keyboard.vault.VaultAccessTokenRejectedException
import com.arabicsmart.keyboard.vault.VaultRecord
import com.arabicsmart.keyboard.vault.VaultStore
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 8.2-B2-1 — منطق VaultManager (JVM): الحالات، المسارات الدائمة بملفات حقيقية، المحاولات عبر إعادة
 * التشغيل، القفل، تغيير الرقم وإعادة التعيين، وفشل المفاتيح/السجل مغلقًا. مفاتيح Keystore هنا بدائل JCE
 * (لا تثبت سلوك Keystore؛ ذلك في اختبارات Instrumentation).
 */
class VaultManagerTest {

    @get:Rule
    val tmp = TemporaryFolder()

    /** مفتاح جهاز وهمي: يحاكي الإنشاء/الحذف/الفقد؛ إعادة الإنشاء تعطي مفتاحًا جديدًا لا يفتح الأغلفة القديمة. */
    private class FakeDeviceKey : DeviceKeyProvider {

        var present = false
        var creates = 0
        var deletes = 0
        var cipherImpl = SoftDeviceCipher()

        override fun exists(): Boolean = present

        override fun create() {
            if (present) {
                throw VaultException(VaultError.ALREADY_INITIALIZED, "exists")
            }

            creates++
            cipherImpl = SoftDeviceCipher()
            present = true
        }

        override fun delete() {
            deletes++
            present = false
        }

        override fun cipher(): EnvelopeCipher = object : EnvelopeCipher {

            override fun seal(aad: ByteArray, plain: ByteArray): ByteArray {
                requirePresent()

                return cipherImpl.seal(aad, plain)
            }

            override fun open(aad: ByteArray, sealed: ByteArray): ByteArray {
                requirePresent()

                return cipherImpl.open(aad, sealed)
            }
        }

        private fun requirePresent() {
            if (!present) {
                throw VaultException(VaultError.KEY_MISSING, "device key missing")
            }
        }
    }

    /** «الجهاز»: ملفات ومفاتيح تبقى عبر إعادة إنشاء المدير (محاكاة موت العملية). */
    private inner class Env {

        val dir = File(tmp.newFolder(), "vault")
        val pepper = SoftHmacKey()
        val attemptsKey = SoftHmacKey(VaultError.KEY_MISSING)
        val device = FakeDeviceKey()
        val clock = FakeClock()
        var secure = true

        val vaultFile get() = File(dir, "vault.bin")
        val attemptsFile get() = File(dir, "attempts.bin")

        fun manager(
            executor: Executor = Executor { it.run() },
            registerPreparation: Boolean = true,
            preparationSucceeds: Boolean = true,
            deviceProvider: DeviceKeyProvider = device,
            vaultStore: VaultStore = FileVaultStore(vaultFile)
        ): VaultManager {
            val manager = VaultManager(
                dir,
                vaultStore,
                FileAttemptStorage(attemptsFile),
                pepper,
                attemptsKey,
                deviceProvider,
                { secure },
                executor,
                { it.run() },
                clock,
                100_000
            )
            if (registerPreparation) {
                manager.registerLockPreparation(object : VaultLockPreparation {
                    override fun prepareLock(lease: VaultLockLease, completed: (Boolean) -> Unit) {
                        completed(preparationSucceeds && lease.isValid())
                    }
                })
            }
            return manager
        }

        fun setup(m: VaultManager, pin: String = PIN): VaultOutcome {
            val begun = call { m.beginSetup(it) }

            assertTrue("beginSetup failed: ${begun.error}", begun.ok)

            return call { m.completeSetup(pin(pin), it) }
        }
    }

    private fun call(op: ((VaultOutcome) -> Unit) -> Unit): VaultOutcome {
        var result: VaultOutcome? = null

        op { result = it }

        return result!!
    }

    private fun callAsync(op: ((VaultOutcome) -> Unit) -> Unit): VaultOutcome {
        val latch = CountDownLatch(1)
        var result: VaultOutcome? = null
        op {
            result = it
            latch.countDown()
        }
        assertTrue("vault operation callback timed out", latch.await(30, TimeUnit.SECONDS))
        return result!!
    }

    private fun pin(value: String = PIN): CharArray = value.toCharArray()

    private fun vmk(session: VaultSession): ByteArray = session.withVmk { it.copyOf() }

    private fun containsBytes(haystack: ByteArray, needle: ByteArray): Boolean {
        outer@ for (i in 0..haystack.size - needle.size) {
            for (j in needle.indices) {
                if (haystack[i + j] != needle[j]) {
                    continue@outer
                }
            }

            return true
        }

        return false
    }

    private fun bytesOrNull(file: File): ByteArray? = if (file.isFile) file.readBytes() else null

    private fun assertWiped(array: CharArray) {
        assertTrue(array.all { it == '\u0000' })
    }

    // ---------------- الحالة الأولى والإعداد ----------------

    @Test
    fun aDeviceWithNoVaultIsUninitializedAndNothingIsCreated() {
        val env = Env()
        val outcome = call { env.manager().refresh(it) }

        assertEquals(VaultPhase.UNINITIALIZED, outcome.state.phase)
        assertEquals(VaultFault.NONE, outcome.state.fault)
        assertFalse(env.dir.exists())
        assertFalse(env.pepper.exists())
        assertFalse(env.attemptsKey.exists())
        assertFalse(env.device.present)
    }

    @Test
    fun setupCreatesTheVaultFilesKeysAndAnOpenSession() {
        val env = Env()
        val m = env.manager()
        val outcome = env.setup(m)

        assertTrue(outcome.ok)
        assertEquals(VaultPhase.UNLOCKED, outcome.state.phase)
        assertTrue(env.vaultFile.isFile)
        assertTrue(env.attemptsFile.isFile)
        assertEquals("vault.bin", env.vaultFile.name)
        assertEquals("attempts.bin", env.attemptsFile.name)
        assertTrue(env.pepper.exists())
        assertTrue(env.attemptsKey.exists())
        assertTrue(env.device.present)
        assertTrue(m.isUnlocked())
    }

    @Test
    fun theVaultFileHoldsNeitherThePinNorTheVmkInTheClear() {
        val env = Env()
        val m = env.manager()

        env.setup(m)

        val raw = env.vaultFile.readBytes()
        val key = vmk(m.currentSession()!!)

        assertFalse(containsBytes(raw, PIN.toByteArray()))
        assertFalse(containsBytes(raw, key))
        assertFalse(containsBytes(env.attemptsFile.readBytes(), PIN.toByteArray()))
    }

    @Test
    fun setupIsRefusedWithoutASecureLockScreenAndCreatesNothing() {
        val env = Env()

        env.secure = false

        val outcome = call { env.manager().beginSetup(it) }

        assertEquals(VaultError.NO_SECURE_LOCK_SCREEN, outcome.error)
        assertEquals(VaultPhase.UNINITIALIZED, outcome.state.phase)
        assertEquals(0, env.device.creates)
        assertFalse(env.vaultFile.exists())
    }

    @Test
    fun setupIsRefusedWhenAVaultAlreadyExistsAndTheFileIsUntouched() {
        val env = Env()

        env.setup(env.manager())

        val before = env.vaultFile.readBytes()
        val second = env.manager()
        val begin = call { second.beginSetup(it) }

        assertEquals(VaultError.ALREADY_INITIALIZED, begin.error)
        assertEquals(1, env.device.creates)
        assertEquals(0, env.device.deletes)

        val complete = call { second.completeSetup(pin("654321"), it) }

        assertEquals(VaultError.ALREADY_INITIALIZED, complete.error)
        assertArrayEquals(before, env.vaultFile.readBytes())
    }

    @Test
    fun anOrphanDeviceKeyIsReplacedOnlyWhenNoVaultExists() {
        val env = Env()

        env.device.present = true

        val outcome = env.setup(env.manager())

        assertTrue(outcome.ok)
        assertEquals(1, env.device.deletes)
        assertEquals(1, env.device.creates)
    }

    @Test
    fun completingSetupWithoutPreparingTheDeviceKeyFailsClosed() {
        val env = Env()
        val outcome = call { env.manager().completeSetup(pin(), it) }

        assertEquals(VaultError.KEY_MISSING, outcome.error)
        assertFalse(env.vaultFile.exists())
        assertEquals(VaultPhase.UNINITIALIZED, outcome.state.phase)
    }

    @Test
    fun aFailedSetupWriteLeavesNoVaultAndALaterRetrySucceeds() {
        val env = Env()
        val m = env.manager()
        val blocker = File(env.dir, "vault.bin.tmp")

        // مجلد مكان الملف المؤقت يجعل الكتابة تفشل.
        assertTrue(blocker.mkdirs())
        File(blocker, "keep").writeBytes(byteArrayOf(1))
        assertTrue(call { m.beginSetup(it) }.ok)

        val failed = call { m.completeSetup(pin(), it) }

        assertEquals(VaultError.STORE_FAILURE, failed.error)
        assertEquals(VaultPhase.UNINITIALIZED, failed.state.phase)
        assertFalse(env.vaultFile.exists())
        assertFalse(m.isUnlocked())

        assertTrue(blocker.deleteRecursively())
        assertTrue(env.setup(m).ok)
        assertTrue(m.isUnlocked())
    }

    // ---------------- الفتح والمحاولات وإعادة التشغيل ----------------

    @Test
    fun aNewProcessStartsLockedAndTheCorrectPinOpensASession() {
        val env = Env()
        val first = env.manager()

        env.setup(first)

        val restarted = env.manager()
        val state = call { restarted.refresh(it) }.state

        assertEquals(VaultPhase.LOCKED, state.phase)
        assertNull(restarted.currentSession())

        val outcome = call { restarted.unlock(pin(), it) }

        assertTrue(outcome.ok)
        assertEquals(VaultPhase.UNLOCKED, outcome.state.phase)
        assertArrayEquals(vmk(first.currentSession()!!), vmk(restarted.currentSession()!!))
    }

    @Test
    fun aWrongPinIsRejectedAndTheFailuresSurviveARestart() {
        val env = Env()

        env.setup(env.manager())

        val m = env.manager()

        repeat(3) {
            val outcome = call { m.unlock(pin("000000"), it) }

            assertEquals(VaultError.WRONG_PIN, outcome.error)
            assertEquals(VaultPhase.LOCKED, outcome.state.phase)
            assertNull(m.currentSession())
        }

        val restarted = env.manager()
        val locked = call { restarted.unlock(pin(), it) }

        assertEquals(VaultError.LOCKED_OUT, locked.error)
        assertTrue(locked.retryAfterMillis > 0L)
        assertTrue(locked.state.retryAfterMillis > 0L)
        assertNull(restarted.currentSession())

        env.clock.now += 31_000L

        assertTrue(call { restarted.unlock(pin(), it) }.ok)
    }

    @Test
    fun unlockingWhileAlreadyUnlockedDoesNotCountAnAttempt() {
        val env = Env()
        val m = env.manager()

        env.setup(m)

        val before = env.attemptsFile.readBytes()

        assertTrue(call { m.unlock(pin("000000"), it) }.ok)
        assertArrayEquals(before, env.attemptsFile.readBytes())
    }

    @Test
    fun aMalformedPinIsRejectedBeforeAnyAttemptIsRecorded() {
        val env = Env()

        env.setup(env.manager())

        val m = env.manager()
        val before = env.attemptsFile.readBytes()

        for (bad in listOf("12345", "1234567", "12345a", "")) {
            assertEquals(VaultError.INVALID_PIN, call { m.unlock(pin(bad), it) }.error)
        }

        assertArrayEquals(before, env.attemptsFile.readBytes())
    }

    // ---------------- القفل ----------------

    @Test
    fun lockingWithoutCoordinatorIsRejectedAndKeepsSessionOpen() {
        val env = Env()
        val m = env.manager(registerPreparation = false)
        env.setup(m)
        val session = m.currentSession()!!
        var result: VaultOutcome? = null

        m.lock { result = it }

        assertEquals(VaultError.LOCK_PREPARATION_FAILED, result?.error)
        assertTrue(session.isOpen)
        assertSame(session, m.currentSession())
        val wrapped = session.keyWrapper().wrap(ByteArray(32) { 7 }, "probe".toByteArray())
        assertArrayEquals(ByteArray(32) { 7 }, session.keyWrapper().unwrap(wrapped, "probe".toByteArray()))
    }

    @Test
    fun failedLockPreparationLeavesSessionAndVmkUsable() {
        val env = Env()
        val m = env.manager(preparationSucceeds = false)
        env.setup(m)
        val session = m.currentSession()!!
        val before = vmk(session)

        val outcome = call { m.lock(it) }

        assertEquals(VaultError.LOCK_PREPARATION_FAILED, outcome.error)
        assertTrue(session.isOpen)
        assertSame(session, m.currentSession())
        assertArrayEquals(before, vmk(session))
    }

    @Test
    fun duplicateLockDuringPreparationDoesNotDuplicateLockNotification() {
        val env = Env()
        val m = env.manager(registerPreparation = false)
        var finishPreparation: ((Boolean) -> Unit)? = null
        m.registerLockPreparation(object : VaultLockPreparation {
            override fun prepareLock(lease: VaultLockLease, completed: (Boolean) -> Unit) {
                finishPreparation = completed
            }
        })
        env.setup(m)
        val session = m.currentSession()!!
        var notifications = 0
        m.addLockListener { notifications++ }

        m.lock()
        assertTrue(session.isOpen)
        assertNull(m.currentSession())

        var repeated: VaultOutcome? = null
        m.lock { repeated = it }
        assertEquals(VaultError.LOCK_PREPARATION_FAILED, repeated?.error)
        assertEquals(0, notifications)

        finishPreparation!!(true)
        assertFalse(session.isOpen)
        assertNull(m.currentSession())
        assertEquals(1, notifications)
    }

    @Test
    fun lockingClosesTheSessionAndRejectsFurtherUse() {
        val env = Env()
        val m = env.manager()
        var locks = 0

        m.addLockListener { locks++ }
        env.setup(m)

        val session = m.currentSession()!!

        assertTrue(session.isOpen)

        val outcome = call { m.lock(it) }

        assertEquals(VaultPhase.LOCKED, outcome.state.phase)
        assertFalse(session.isOpen)
        assertNull(m.currentSession())
        assertFalse(m.isUnlocked())
        assertEquals(1, locks)

        try {
            session.keyWrapper().wrap(ByteArray(32), "aad".toByteArray())
            fail("expected SESSION_CLOSED")
        } catch (e: VaultException) {
            assertEquals(VaultError.SESSION_CLOSED, e.error)
        }

        // قفل ثانٍ لا يكرر الإشعار.
        call { m.lock(it) }

        assertEquals(1, locks)
    }

    @Test
    fun aThrowingLockListenerNeitherKeepsTheSessionOpenNorStopsTheOthers() {
        val env = Env()
        val m = env.manager()
        var reached = false

        m.addLockListener { throw IllegalStateException("boom") }
        m.addLockListener { reached = true }
        env.setup(m)
        m.lock()

        assertNull(m.currentSession())
        assertTrue(reached)
    }


    @Test
    fun clipAccessEffectHoldsTheManagerSessionBoundaryAheadOfLock() {
        val env = Env()
        val manager = env.manager()
        assertTrue(env.setup(manager).ok)
        val original = manager.currentSession()!!
        val token = manager.captureClipAccessToken(original)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val lockStarted = CountDownLatch(1)
        val lockCompleted = CountDownLatch(1)
        var lockOutcome: VaultOutcome? = null

        val effect = Thread {
            manager.withClipAccessToken(token, requireOpenSession = true) {
                entered.countDown()
                check(release.await(5, TimeUnit.SECONDS))
            }
        }
        effect.start()
        assertTrue(entered.await(3, TimeUnit.SECONDS))

        val locker = Thread {
            lockStarted.countDown()
            manager.lock {
                lockOutcome = it
                lockCompleted.countDown()
            }
        }
        locker.start()
        assertTrue(lockStarted.await(3, TimeUnit.SECONDS))
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
        while (locker.state != Thread.State.BLOCKED && System.nanoTime() < deadline) {
            Thread.yield()
        }
        assertEquals(Thread.State.BLOCKED, locker.state)
        assertEquals(1L, lockCompleted.count)

        release.countDown()
        effect.join(3_000L)
        locker.join(3_000L)
        assertFalse(effect.isAlive)
        assertFalse(locker.isAlive)
        assertTrue(lockOutcome?.ok == true)
        assertFalse(original.isOpen)

        var laterEffectRan = false
        try {
            manager.withClipAccessToken(token, requireOpenSession = true) { laterEffectRan = true }
            fail("old access token must be rejected after lock")
        } catch (_: VaultAccessTokenRejectedException) {
            // expected
        }
        assertFalse(laterEffectRan)
    }

    @Test
    fun authorityTicketForUnlockedClipAndRealVaultManagerShareTheAtomicLockBoundary() {
        val env = Env()
        val manager = env.manager()
        assertTrue(env.setup(manager).ok)
        val session = manager.currentSession()!!
        val meta = ClipMeta(
            71L, 1L, 1L, false, 0, 1, 1, 1L, "", "body",
            storageState = StorageState.ACTIVE,
            pendingKind = PendingKind.NONE,
            formatVersion = BodyFormat.ENCRYPTED_V1,
            locked = false
        )
        val rows = mapOf(meta.id to meta)
        val authority = ClipAccessAuthority({ 1_000L }, VaultManagerClipAccessGuard(manager)) { rows[it] }
        val ticket = authority.issueTicket(meta.id, ClipAccessOperation.COPY, session)!!
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val lockStarted = CountDownLatch(1)
        val lockCompleted = CountDownLatch(1)

        val effect = Thread {
            authority.withAuthorizedEffect(ticket, meta.id, ClipAccessOperation.COPY) {
                entered.countDown()
                check(release.await(5, TimeUnit.SECONDS))
            }
        }
        effect.start()
        assertTrue(entered.await(3, TimeUnit.SECONDS))

        val locker = Thread {
            lockStarted.countDown()
            manager.lock { lockCompleted.countDown() }
        }
        locker.start()
        assertTrue(lockStarted.await(3, TimeUnit.SECONDS))
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
        while (locker.state != Thread.State.BLOCKED && System.nanoTime() < deadline) {
            Thread.yield()
        }
        assertEquals(Thread.State.BLOCKED, locker.state)
        assertEquals(1L, lockCompleted.count)

        release.countDown()
        effect.join(3_000L)
        locker.join(3_000L)
        assertFalse(effect.isAlive)
        assertFalse(locker.isAlive)
        assertEquals(0L, lockCompleted.count)

        var laterEffectRan = false
        try {
            authority.withAuthorizedEffect(ticket, meta.id, ClipAccessOperation.COPY) {
                laterEffectRan = true
            }
            fail("authority must reject its old session ticket after vault lock")
        } catch (_: ClipAccessDeniedException) {
            // expected
        }
        assertFalse(laterEffectRan)
    }

    @Test
    fun grantScopedEffectAlsoSerializesWithVaultLock() {
        val env = Env()
        val manager = env.manager()
        assertTrue(env.setup(manager).ok)
        val token = manager.captureClipAccessToken()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val lockStarted = CountDownLatch(1)
        val lockCompleted = CountDownLatch(1)

        val effect = Thread {
            manager.withClipAccessToken(token, requireOpenSession = false) {
                entered.countDown()
                check(release.await(5, TimeUnit.SECONDS))
            }
        }
        effect.start()
        assertTrue(entered.await(3, TimeUnit.SECONDS))

        val locker = Thread {
            lockStarted.countDown()
            manager.lock { lockCompleted.countDown() }
        }
        locker.start()
        assertTrue(lockStarted.await(3, TimeUnit.SECONDS))
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
        while (locker.state != Thread.State.BLOCKED && System.nanoTime() < deadline) {
            Thread.yield()
        }
        assertEquals(Thread.State.BLOCKED, locker.state)
        assertEquals(1L, lockCompleted.count)

        release.countDown()
        effect.join(3_000L)
        locker.join(3_000L)
        assertFalse(effect.isAlive)
        assertFalse(locker.isAlive)
        assertEquals(0L, lockCompleted.count)

        var laterEffectRan = false
        try {
            manager.withClipAccessToken(token, requireOpenSession = false) { laterEffectRan = true }
            fail("grant-scoped token must be invalid after vault lock")
        } catch (_: VaultAccessTokenRejectedException) {
            // expected
        }
        assertFalse(laterEffectRan)
    }

    @Test
    fun sessionReplacementWaitsForAnEffectAlreadyInsideTheManagerBoundary() {
        val env = Env()
        val manager = env.manager()
        assertTrue(env.setup(manager).ok)
        val original = manager.currentSession()!!
        val token = manager.captureClipAccessToken(original)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val replacementStarted = CountDownLatch(1)
        val replacementCompleted = CountDownLatch(1)

        val effect = Thread {
            manager.withClipAccessToken(token, requireOpenSession = true) {
                entered.countDown()
                check(release.await(5, TimeUnit.SECONDS))
            }
        }
        effect.start()
        assertTrue(entered.await(3, TimeUnit.SECONDS))

        val replacer = Thread {
            replacementStarted.countDown()
            manager.emergencyClose()
            replacementCompleted.countDown()
        }
        replacer.start()
        assertTrue(replacementStarted.await(3, TimeUnit.SECONDS))
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
        while (replacer.state != Thread.State.BLOCKED && System.nanoTime() < deadline) {
            Thread.yield()
        }
        assertEquals(Thread.State.BLOCKED, replacer.state)
        assertEquals(1L, replacementCompleted.count)

        release.countDown()
        effect.join(3_000L)
        replacer.join(3_000L)
        assertFalse(effect.isAlive)
        assertFalse(replacer.isAlive)
        assertEquals(0L, replacementCompleted.count)
        assertFalse(original.isOpen)

        assertTrue(call { manager.unlock(pin(), it) }.ok)
        val replacement = manager.currentSession()!!
        assertNotEquals(original.accessIdentity, replacement.accessIdentity)

        var laterEffectRan = false
        try {
            manager.withClipAccessToken(token, requireOpenSession = true) { laterEffectRan = true }
            fail("token from the prior session must be rejected")
        } catch (_: VaultAccessTokenRejectedException) {
            // expected
        }
        assertFalse(laterEffectRan)
    }

    @Test
    fun clipAccessTokenIsRejectedAsSoonAsLockPreparationStarts() {
        val env = Env()
        val manager = env.manager(registerPreparation = false)
        var finishPreparation: ((Boolean) -> Unit)? = null
        manager.registerLockPreparation(object : VaultLockPreparation {
            override fun prepareLock(lease: VaultLockLease, completed: (Boolean) -> Unit) {
                finishPreparation = completed
            }
        })
        assertTrue(env.setup(manager).ok)
        val original = manager.currentSession()!!
        val token = manager.captureClipAccessToken(original)

        manager.lock()
        assertTrue(original.isOpen)
        assertNull(manager.currentSession())

        var ran = false
        try {
            manager.withClipAccessToken(token, requireOpenSession = true) { ran = true }
            fail("token must be rejected during PREPARING_LOCK")
        } catch (_: VaultAccessTokenRejectedException) {
            // expected
        }
        assertFalse(ran)

        finishPreparation!!(false)
        assertSame(original, manager.currentSession())
        assertTrue(original.isOpen)
    }

    @Test
    fun clipAccessEffectCannotRunAfterManagerLockWins() {
        val env = Env()
        val manager = env.manager()
        assertTrue(env.setup(manager).ok)
        val original = manager.currentSession()!!
        val token = manager.captureClipAccessToken(original)
        assertTrue(call { manager.lock(it) }.ok)

        var ran = false
        try {
            manager.withClipAccessToken(token, requireOpenSession = true) { ran = true }
            fail("old access token must be rejected")
        } catch (_: VaultAccessTokenRejectedException) {
            // expected
        }
        assertFalse(ran)
    }

    @Test
    fun anOldClipAccessTokenIsRejectedAfterSessionReplacement() {
        val env = Env()
        val manager = env.manager()
        assertTrue(env.setup(manager).ok)
        val original = manager.currentSession()!!
        val token = manager.captureClipAccessToken(original)

        manager.emergencyClose()
        assertTrue(call { manager.unlock(pin(), it) }.ok)
        val replacement = manager.currentSession()!!
        assertNotEquals(original.accessIdentity, replacement.accessIdentity)

        var ran = false
        try {
            manager.withClipAccessToken(token, requireOpenSession = true) { ran = true }
            fail("token from the previous session must be rejected")
        } catch (_: VaultAccessTokenRejectedException) {
            // expected
        }
        assertFalse(ran)
    }

    @Test
    fun grantScopedEffectAlsoSerializesWithDirectSessionClose() {
        val env = Env()
        val manager = env.manager()
        assertTrue(env.setup(manager).ok)
        val original = manager.currentSession()!!
        val token = manager.captureClipAccessToken(original)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val closeStarted = CountDownLatch(1)
        val closeCompleted = CountDownLatch(1)

        val effect = Thread {
            manager.withClipAccessToken(token, requireOpenSession = false) {
                entered.countDown()
                check(release.await(5, TimeUnit.SECONDS))
            }
        }
        effect.start()
        assertTrue(entered.await(3, TimeUnit.SECONDS))

        val closer = Thread {
            closeStarted.countDown()
            original.close()
            closeCompleted.countDown()
        }
        closer.start()
        assertTrue(closeStarted.await(3, TimeUnit.SECONDS))
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
        while (closer.state != Thread.State.BLOCKED && System.nanoTime() < deadline) {
            Thread.yield()
        }
        assertEquals(Thread.State.BLOCKED, closer.state)
        assertEquals(1L, closeCompleted.count)

        release.countDown()
        effect.join(3_000L)
        closer.join(3_000L)
        assertFalse(effect.isAlive)
        assertFalse(closer.isAlive)
        assertFalse(original.isOpen)
        assertEquals(0L, closeCompleted.count)

        var laterEffectRan = false
        try {
            manager.withClipAccessToken(token, requireOpenSession = false) {
                laterEffectRan = true
            }
            fail("grant token tied to the closed session must be rejected")
        } catch (_: VaultAccessTokenRejectedException) {
            // expected
        }
        assertFalse(laterEffectRan)
    }

    @Test
    fun authorityActiveSessionTicketSerializesWithVaultLock() {
        val env = Env()
        val manager = env.manager()
        assertTrue(env.setup(manager).ok)
        val session = manager.currentSession()!!
        val meta = ClipMeta(
            72L, 1L, 1L, false, 0, 1, 1, 1L, "", "body",
            storageState = StorageState.ACTIVE,
            locked = false
        )
        val rows = mapOf(meta.id to meta)
        val authority = ClipAccessAuthority({ 1_000L }, VaultManagerClipAccessGuard(manager)) { rows[it] }
        val ticket = authority.issueTicket(meta.id, ClipAccessOperation.READ_CONTENT, session)!!
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val lockStarted = CountDownLatch(1)
        val lockCompleted = CountDownLatch(1)
        var lockOutcome: VaultOutcome? = null

        val effect = Thread {
            authority.withAuthorizedEffect(ticket, meta.id, ClipAccessOperation.READ_CONTENT) {
                entered.countDown()
                check(release.await(5, TimeUnit.SECONDS))
            }
        }
        effect.start()
        assertTrue(entered.await(3, TimeUnit.SECONDS))

        val locker = Thread {
            lockStarted.countDown()
            manager.lock {
                lockOutcome = it
                lockCompleted.countDown()
            }
        }
        locker.start()
        assertTrue(lockStarted.await(3, TimeUnit.SECONDS))
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
        while (locker.state != Thread.State.BLOCKED && System.nanoTime() < deadline) {
            Thread.yield()
        }
        assertEquals(Thread.State.BLOCKED, locker.state)
        assertEquals(1L, lockCompleted.count)

        release.countDown()
        effect.join(3_000L)
        locker.join(3_000L)
        assertFalse(effect.isAlive)
        assertFalse(locker.isAlive)
        assertTrue(lockOutcome?.ok == true)
        assertFalse(session.isOpen)

        var laterEffectRan = false
        try {
            authority.withAuthorizedEffect(ticket, meta.id, ClipAccessOperation.READ_CONTENT) {
                laterEffectRan = true
            }
            fail("old active-session ticket must be rejected after vault lock")
        } catch (_: ClipAccessDeniedException) {
            // expected
        }
        assertFalse(laterEffectRan)
    }

    @Test
    fun resetPinOnAnOpenVaultPreservesTheExactSessionObject() {
        val env = Env()
        val manager = env.manager()
        assertTrue(env.setup(manager).ok)
        val session = manager.currentSession()!!
        val before = vmk(session)

        val outcome = call { manager.resetPin(pin("246810"), it) }

        assertTrue("resetPin failed: ${outcome.error}", outcome.ok)
        assertSame("same VMK and vault must preserve the active session instance", session, manager.currentSession())
        assertTrue(session.isOpen)
        assertArrayEquals(before, vmk(session))
    }

    @Test
    fun resetPinRejectsDifferentVmkAndNeverInstallsTheTemporarySession() {
        val env = Env()
        val alterNextOpen = AtomicBoolean(false)
        val mismatchingDevice = object : DeviceKeyProvider {
            override fun exists(): Boolean = env.device.exists()
            override fun create() = env.device.create()
            override fun delete() = env.device.delete()

            override fun cipher(): EnvelopeCipher {
                val delegate = env.device.cipher()
                return object : EnvelopeCipher {
                    override fun seal(aad: ByteArray, plain: ByteArray): ByteArray =
                        delegate.seal(aad, plain)

                    override fun open(aad: ByteArray, sealed: ByteArray): ByteArray =
                        delegate.open(aad, sealed).also { plaintext ->
                            if (alterNextOpen.compareAndSet(true, false)) {
                                plaintext[0] = (plaintext[0].toInt() xor 0x01).toByte()
                            }
                        }
                }
            }
        }
        val manager = env.manager(deviceProvider = mismatchingDevice)
        assertTrue(env.setup(manager).ok)
        val activeSession = manager.currentSession()!!
        var lockNotifications = 0
        manager.addLockListener { lockNotifications++ }

        alterNextOpen.set(true)
        val outcome = call { manager.resetPin(pin("975310"), it) }

        assertEquals(VaultError.CRYPTO_FAILURE, outcome.error)
        assertFalse("mismatched VMK must close the previous active session safely", activeSession.isOpen)
        assertNull("temporary mismatched session must never replace the active session", manager.currentSession())
        assertEquals(1, lockNotifications)
    }

    @Test
    fun resetPinRejectsDifferentVaultIdAndNeverInstallsTheTemporarySession() {
        val env = Env()
        val rewritingStore = object : VaultStore {
            private val delegate = FileVaultStore(env.vaultFile)
            var rewriteVaultIdOnRead = false
            var replacementVaultId: ByteArray? = null

            private fun rewriteEnvelope(envelope: ByteArray, id: ByteArray): ByteArray =
                envelope.copyOf().also { id.copyInto(it, destinationOffset = 11) }

            override fun read(): ByteArray? {
                val raw = delegate.read() ?: return null
                if (!rewriteVaultIdOnRead) return raw
                val replacement = replacementVaultId ?: return raw
                val record = VaultRecord.decode(raw)
                return VaultRecord(
                    rewriteEnvelope(record.pinEnvelope, replacement),
                    rewriteEnvelope(record.deviceEnvelope, replacement)
                ).encode()
            }

            override fun write(data: ByteArray) = delegate.write(data)
        }

        var originalVaultId: ByteArray? = null
        val rebindingDevice = object : DeviceKeyProvider {
            override fun exists(): Boolean = env.device.exists()
            override fun create() = env.device.create()
            override fun delete() = env.device.delete()

            override fun cipher(): EnvelopeCipher {
                val delegate = env.device.cipher()
                return object : EnvelopeCipher {
                    override fun seal(aad: ByteArray, plain: ByteArray): ByteArray =
                        delegate.seal(aad, plain)

                    override fun open(aad: ByteArray, sealed: ByteArray): ByteArray {
                        val originalId = originalVaultId
                        if (!rewritingStore.rewriteVaultIdOnRead || originalId == null) {
                            return delegate.open(aad, sealed)
                        }
                        val originalAad = aad.copyOf()
                        originalId.copyInto(originalAad, destinationOffset = 11)
                        return try {
                            delegate.open(originalAad, sealed)
                        } finally {
                            originalAad.fill(0)
                        }
                    }
                }
            }
        }

        val manager = env.manager(
            deviceProvider = rebindingDevice,
            vaultStore = rewritingStore
        )
        assertTrue(env.setup(manager).ok)
        val activeSession = manager.currentSession()!!
        originalVaultId = activeSession.vaultId.copyOf()
        val replacementId = activeSession.vaultId.copyOf().also {
            it[0] = (it[0].toInt() xor 0x01).toByte()
        }
        rewritingStore.replacementVaultId = replacementId
        var lockNotifications = 0
        manager.addLockListener { lockNotifications++ }

        rewritingStore.rewriteVaultIdOnRead = true
        val outcome = call { manager.resetPin(pin("975311"), it) }

        assertEquals(VaultError.CRYPTO_FAILURE, outcome.error)
        assertFalse("different vaultId must close the previous active session safely", activeSession.isOpen)
        assertNull("temporary session with another vaultId must never replace the active session", manager.currentSession())
        assertEquals(1, lockNotifications)

        originalVaultId?.fill(0)
        replacementId.fill(0)
    }

    @Test
    fun emergencyCloseInvalidatesSessionAndRejectsEveryLaterDraftCommit() {
        val env = Env()
        val manager = env.manager()
        assertTrue(env.setup(manager).ok)
        val session = manager.currentSession()!!
        var notifications = 0
        manager.addLockListener { notifications++ }
        val committed = AtomicBoolean(false)

        manager.emergencyClose()

        assertFalse(session.isOpen)
        assertNull(manager.currentSession())
        assertFalse(manager.commitDraftIfCurrent(session) { committed.set(true) })
        assertFalse(committed.get())
        assertEquals(1, notifications)

        manager.emergencyClose()
        assertEquals("repeated emergency close must not duplicate close notification", 1, notifications)
        assertFalse(manager.commitDraftIfCurrent(session) { committed.set(true) })
    }

    @Test
    fun emergencyCloseInvalidatesAnOutstandingNaturalLockLeaseAndIgnoresLateCompletion() {
        val env = Env()
        val manager = env.manager(registerPreparation = false)
        var lease: VaultLockLease? = null
        var finish: ((Boolean) -> Unit)? = null
        manager.registerLockPreparation(object : VaultLockPreparation {
            override fun prepareLock(leaseValue: VaultLockLease, completed: (Boolean) -> Unit) {
                lease = leaseValue
                finish = completed
            }
        })
        assertTrue(env.setup(manager).ok)
        val session = manager.currentSession()!!
        var notifications = 0
        var callbackCount = 0
        var outcome: VaultOutcome? = null
        manager.addLockListener { notifications++ }

        manager.lock {
            callbackCount++
            outcome = it
        }

        assertNull("public session must be hidden while lock preparation is pending", manager.currentSession())
        assertTrue(lease!!.isValid())
        manager.emergencyClose()

        assertFalse(session.isOpen)
        assertFalse(lease!!.isValid())
        assertEquals(1, notifications)

        // إكمال متأخر من المنسق لا يمكنه إغلاق جلسة أخرى أو تكرار الإشعار.
        finish!!(true)
        finish!!(false)
        assertEquals(1, callbackCount)
        assertEquals(VaultError.LOCK_PREPARATION_FAILED, outcome?.error)
        assertEquals(1, notifications)
        assertNull(manager.currentSession())
    }

    @Test
    fun lockPreparationCompletionCallbackIsConsumedExactlyOnce() {
        val env = Env()
        val manager = env.manager(registerPreparation = false)
        var finish: ((Boolean) -> Unit)? = null
        manager.registerLockPreparation(object : VaultLockPreparation {
            override fun prepareLock(lease: VaultLockLease, completed: (Boolean) -> Unit) {
                finish = completed
            }
        })
        assertTrue(env.setup(manager).ok)
        val session = manager.currentSession()!!
        var notifications = 0
        var callbackCount = 0
        var outcome: VaultOutcome? = null
        manager.addLockListener { notifications++ }

        manager.lock {
            callbackCount++
            outcome = it
        }
        finish!!(true)
        finish!!(false)

        assertFalse(session.isOpen)
        assertNull(manager.currentSession())
        assertEquals(1, notifications)
        assertEquals(1, callbackCount)
        assertNull(outcome?.error)
    }

    @Test
    fun throwingLockPreparationFailsClosedWithoutClosingTheSession() {
        val env = Env()
        val manager = env.manager(registerPreparation = false)
        manager.registerLockPreparation(object : VaultLockPreparation {
            override fun prepareLock(lease: VaultLockLease, completed: (Boolean) -> Unit) {
                throw IllegalStateException("injected preparation failure")
            }
        })
        assertTrue(env.setup(manager).ok)
        val session = manager.currentSession()!!
        val before = vmk(session)

        val outcome = call { manager.lock(it) }

        assertEquals(VaultError.LOCK_PREPARATION_FAILED, outcome.error)
        assertSame(session, manager.currentSession())
        assertTrue(session.isOpen)
        assertArrayEquals(before, vmk(session))
    }

    @Test
    fun vaultSessionMaterialComparisonRejectsDifferentVmkOrVaultId() {
        val expected = VaultSession(ByteArray(32) { 7 }, ByteArray(16) { 3 })
        val sameMaterial = VaultSession(ByteArray(32) { 7 }, ByteArray(16) { 3 })
        val differentVmk = VaultSession(ByteArray(32) { 8 }, ByteArray(16) { 3 })
        val differentVaultId = VaultSession(ByteArray(32) { 7 }, ByteArray(16) { 4 })

        try {
            assertTrue(expected.sameMaterialAs(sameMaterial))
            assertFalse(expected.sameMaterialAs(differentVmk))
            assertFalse(expected.sameMaterialAs(differentVaultId))
        } finally {
            expected.close()
            sameMaterial.close()
            differentVmk.close()
            differentVaultId.close()
        }
    }

    @Test
    fun resetPinRequestedDuringNaturalLockCannotReplaceSessionOrInvalidateItsLease() {
        val env = Env()
        val manager = env.manager(registerPreparation = false)
        var activeLease: VaultLockLease? = null
        var completePreparation: ((Boolean) -> Unit)? = null
        manager.registerLockPreparation(object : VaultLockPreparation {
            override fun prepareLock(lease: VaultLockLease, completed: (Boolean) -> Unit) {
                activeLease = lease
                completePreparation = completed
            }
        })
        assertTrue(env.setup(manager).ok)
        val session = manager.currentSession()!!

        manager.lock()
        val lease = activeLease!!
        assertTrue(lease.isValid())
        assertTrue(lease.isBoundTo(session))
        assertNull(manager.currentSession())
        assertTrue(session.isOpen)

        val reset = call { manager.resetPin(pin("864209"), it) }

        assertEquals(VaultError.LOCK_PREPARATION_FAILED, reset.error)
        assertTrue("rejected resetPin must not close the authenticated session", session.isOpen)
        assertTrue("rejected resetPin must not invalidate the active natural-lock lease", lease.isValid())
        assertTrue(lease.isBoundTo(session))

        completePreparation!!(true)
        assertFalse(session.isOpen)
        assertNull(manager.currentSession())
        assertFalse(lease.isValid())
    }

    @Test
    fun resetPinKeepsAutosaveCommitsAvailableAndRejectsNaturalLockUntilDone() {
        val env = Env()
        val resetEntered = CountDownLatch(1)
        val releaseReset = CountDownLatch(1)
        val blockReset = AtomicBoolean(false)
        val blockingDevice = object : DeviceKeyProvider {
            override fun exists(): Boolean = env.device.exists()
            override fun create() = env.device.create()
            override fun delete() = env.device.delete()
            override fun cipher(): EnvelopeCipher {
                val delegate = env.device.cipher()
                return object : EnvelopeCipher {
                    override fun seal(aad: ByteArray, plain: ByteArray): ByteArray =
                        delegate.seal(aad, plain)

                    override fun open(aad: ByteArray, sealed: ByteArray): ByteArray {
                        if (blockReset.get()) {
                            resetEntered.countDown()
                            assertTrue("reset release timed out", releaseReset.await(20, TimeUnit.SECONDS))
                        }
                        return delegate.open(aad, sealed)
                    }
                }
            }
        }
        val executor = Executors.newSingleThreadExecutor()
        try {
            val manager = env.manager(executor = executor, deviceProvider = blockingDevice)
            assertTrue(callAsync { manager.beginSetup(it) }.ok)
            assertTrue(callAsync { manager.completeSetup(pin(), it) }.ok)
            val session = manager.currentSession()!!
            val commitCount = AtomicBoolean(false)
            blockReset.set(true)

            val resetDone = CountDownLatch(1)
            var resetOutcome: VaultOutcome? = null
            manager.resetPin(pin("864209")) {
                resetOutcome = it
                resetDone.countDown()
            }

            assertTrue("resetPin did not reach the device unwrap operation", resetEntered.await(10, TimeUnit.SECONDS))
            assertSame("current session must remain available while the VMK is being rewrapped", session, manager.currentSession())

            assertTrue(
                "draft commit should still be accepted with the unchanged VMK",
                manager.commitDraftIfCurrent(session) { commitCount.set(true) }
            )
            assertTrue(commitCount.get())

            val lockOutcome = call { manager.lock(it) }
            assertEquals("natural lock must wait until resetPin finishes", VaultError.LOCK_PREPARATION_FAILED, lockOutcome.error)
            assertSame(session, manager.currentSession())
            assertTrue(session.isOpen)

            releaseReset.countDown()
            assertTrue("resetPin completion timed out", resetDone.await(15, TimeUnit.SECONDS))
            assertTrue("resetPin failed: ${resetOutcome?.error}", resetOutcome!!.ok)
            assertSame("same VMK reset must retain the current session instance", session, manager.currentSession())
            assertTrue(session.isOpen)
        } finally {
            releaseReset.countDown()
            executor.shutdownNow()
        }
    }

    // ---------------- تغيير الرقم وإعادة التعيين ----------------

    @Test
    fun changingThePinRequiresTheOldPinAndKeepsTheVmk() {
        val env = Env()
        val m = env.manager()

        env.setup(m)

        val original = vmk(m.currentSession()!!)
        val before = env.vaultFile.readBytes()
        val wrongOld = call { m.changePin(pin("000000"), pin("654321"), it) }

        assertEquals(VaultError.WRONG_PIN, wrongOld.error)
        assertArrayEquals(before, env.vaultFile.readBytes())

        assertTrue(call { m.changePin(pin(), pin("654321"), it) }.ok)
        assertFalse(before.contentEquals(env.vaultFile.readBytes()))

        val restarted = env.manager()

        assertEquals(VaultError.WRONG_PIN, call { restarted.unlock(pin(), it) }.error)
        assertTrue(call { restarted.unlock(pin("654321"), it) }.ok)
        assertArrayEquals(original, vmk(restarted.currentSession()!!))
    }

    @Test
    fun resettingThePinThroughTheDeviceKeepsTheVmkAndOpensTheVault() {
        val env = Env()
        val first = env.manager()

        env.setup(first)

        val original = vmk(first.currentSession()!!)
        val restarted = env.manager()
        val outcome = call { restarted.resetPin(pin("999999"), it) }

        assertTrue(outcome.ok)
        assertEquals(VaultPhase.UNLOCKED, outcome.state.phase)
        assertArrayEquals(original, vmk(restarted.currentSession()!!))

        val third = env.manager()

        assertEquals(VaultError.WRONG_PIN, call { third.unlock(pin(), it) }.error)
        assertTrue(call { third.unlock(pin("999999"), it) }.ok)
    }

    @Test
    fun deviceAuthenticationFailuresStayDistinctFromAWrongPinAndChangeNothing() {
        for (error in listOf(VaultError.AUTH_REQUIRED, VaultError.AUTH_CANCELED, VaultError.AUTH_FAILED)) {
            val env = Env()

            env.setup(env.manager())

            val vaultBefore = env.vaultFile.readBytes()
            val attemptsBefore = env.attemptsFile.readBytes()
            val m = env.manager()

            env.device.cipherImpl.failure = error

            val outcome = call { m.resetPin(pin("999999"), it) }

            assertEquals(error, outcome.error)
            assertNotEquals(VaultError.WRONG_PIN, outcome.error)
            assertEquals(VaultPhase.LOCKED, outcome.state.phase)
            assertNull(m.currentSession())
            assertArrayEquals(vaultBefore, env.vaultFile.readBytes())
            assertArrayEquals(attemptsBefore, env.attemptsFile.readBytes())

            env.device.cipherImpl.failure = null

            assertTrue(call { m.unlock(pin(), it) }.ok)
        }
    }

    // ---------------- فشل المفاتيح والسجل مغلقًا ----------------

    @Test
    fun anInvalidatedDeviceKeyIsAnAdvisoryAndThePinStillWorksWithoutRecreatingAnything() {
        val env = Env()

        env.setup(env.manager())

        val m = env.manager()

        env.device.cipherImpl.failure = VaultError.KEY_INVALIDATED

        val outcome = call { m.resetPin(pin("999999"), it) }

        assertEquals(VaultError.KEY_INVALIDATED, outcome.error)
        assertEquals(VaultPhase.LOCKED, outcome.state.phase)
        assertEquals(VaultFault.DEVICE_KEY_INVALIDATED, outcome.state.fault)
        assertEquals(1, env.device.creates)
        assertTrue(call { m.unlock(pin(), it) }.ok)
    }

    @Test
    fun aMissingDeviceKeyIsAnAdvisoryResetFailsClosedAndNothingIsRecreated() {
        val env = Env()

        env.setup(env.manager())

        val before = env.vaultFile.readBytes()
        val m = env.manager()

        env.device.present = false

        val state = call { m.refresh(it) }.state

        assertEquals(VaultPhase.LOCKED, state.phase)
        assertEquals(VaultFault.DEVICE_KEY_MISSING, state.fault)

        assertEquals(VaultError.KEY_MISSING, call { m.resetPin(pin("999999"), it) }.error)
        assertEquals(1, env.device.creates)
        assertFalse(env.device.present)
        assertArrayEquals(before, env.vaultFile.readBytes())
        assertTrue(call { m.unlock(pin(), it) }.ok)
    }

    @Test
    fun aLostPepperIsAFaultNeverRecreatedByUnlockOrSetupAndOnlyResetRecovers() {
        val env = Env()
        val m = env.manager()

        env.setup(m)

        val original = vmk(m.currentSession()!!)
        val before = env.vaultFile.readBytes()

        env.pepper.lose()

        val state = call { m.refresh(it) }.state

        assertEquals(VaultPhase.FAULT, state.phase)
        assertEquals(VaultFault.PEPPER_MISSING, state.fault)
        assertNull(m.currentSession())

        assertEquals(VaultError.PEPPER_MISSING, call { m.unlock(pin(), it) }.error)
        assertEquals(VaultError.PEPPER_MISSING, call { m.beginSetup(it) }.error)
        assertFalse(env.pepper.exists())
        assertArrayEquals(before, env.vaultFile.readBytes())

        val recovered = call { m.resetPin(pin("999999"), it) }

        assertTrue(recovered.ok)
        assertTrue(env.pepper.exists())
        assertEquals(VaultPhase.UNLOCKED, recovered.state.phase)
        assertArrayEquals(original, vmk(m.currentSession()!!))
    }

    @Test
    fun aLostAttemptsKeyIsAFaultAndOnlyResetRecreatesIt() {
        val env = Env()
        val m = env.manager()

        env.setup(m)
        env.attemptsKey.lose()

        val state = call { m.refresh(it) }.state

        assertEquals(VaultPhase.FAULT, state.phase)
        assertEquals(VaultFault.ATTEMPTS_KEY_MISSING, state.fault)
        assertNull(m.currentSession())
        assertEquals(VaultError.KEY_MISSING, call { m.unlock(pin(), it) }.error)
        assertFalse(env.attemptsKey.exists())

        val recovered = call { m.resetPin(pin("999999"), it) }

        assertTrue(recovered.ok)
        assertTrue(env.attemptsKey.exists())
        assertEquals(VaultPhase.UNLOCKED, recovered.state.phase)
    }

    @Test
    fun aCorruptRecordIsAFaultAndNothingReplacesIt() {
        val env = Env()

        env.dir.mkdirs()
        env.vaultFile.writeBytes(ByteArray(64) { 7 })

        val m = env.manager()
        val state = call { m.refresh(it) }.state

        assertEquals(VaultPhase.FAULT, state.phase)
        assertEquals(VaultFault.ENVELOPE_CORRUPT, state.fault)

        assertEquals(VaultError.ALREADY_INITIALIZED, call { m.beginSetup(it) }.error)
        assertEquals(VaultError.ALREADY_INITIALIZED, call { m.completeSetup(pin(), it) }.error)
        assertEquals(VaultError.ENVELOPE_CORRUPT, call { m.unlock(pin(), it) }.error)
        assertEquals(VaultError.ENVELOPE_CORRUPT, call { m.resetPin(pin(), it) }.error)
        assertEquals(VaultError.ENVELOPE_CORRUPT, call { m.changePin(pin(), pin("654321"), it) }.error)

        assertArrayEquals(ByteArray(64) { 7 }, env.vaultFile.readBytes())
        assertFalse(env.pepper.exists())
        assertEquals(0, env.device.creates)
    }

    @Test
    fun aTamperedPinEnvelopeIsRejectedClosedAndNeverReplaced() {
        val env = Env()

        env.setup(env.manager())

        val raw = env.vaultFile.readBytes()

        // داخل الجزء المغلَّف (iv/VMK/وسم) من غلاف الرقم: ترويسة السجل 12 بايتًا + ترويسة الغلاف 49.
        raw[12 + 49 + 4] = (raw[12 + 49 + 4].toInt() xor 1).toByte()
        env.vaultFile.writeBytes(raw)

        val restarted = env.manager()
        val outcome = call { restarted.unlock(pin(), it) }

        // فشل المصادقة لا يُميَّز عن رقم خاطئ (موثَّق في A2) وكلاهما مرفوض؛ لا فتح ولا خزنة جديدة.
        assertEquals(VaultError.WRONG_PIN, outcome.error)
        assertNull(restarted.currentSession())
        assertEquals(VaultError.ALREADY_INITIALIZED, call { restarted.beginSetup(it) }.error)
        assertArrayEquals(raw, env.vaultFile.readBytes())
    }

    @Test
    fun aDirectoryInPlaceOfTheVaultFileIsStorageUnusableAndSetupIsRefused() {
        val env = Env()

        env.vaultFile.mkdirs()

        val m = env.manager()
        val state = call { m.refresh(it) }.state

        assertEquals(VaultPhase.FAULT, state.phase)
        assertEquals(VaultFault.STORAGE_UNUSABLE, state.fault)
        assertEquals(VaultError.STORE_FAILURE, call { m.beginSetup(it) }.error)
        assertEquals(0, env.device.creates)
    }

    @Test
    fun aVaultFileThatDisappearsAtRuntimeClosesTheSession() {
        val env = Env()
        val m = env.manager()

        env.setup(m)

        assertTrue(env.vaultFile.delete())

        val state = call { m.refresh(it) }.state

        assertEquals(VaultPhase.UNINITIALIZED, state.phase)
        assertNull(m.currentSession())
    }

    // ---------------- الخيوط والمسح والمراقبون ----------------

    @Test
    fun operationsRunOnTheBackgroundExecutorNotOnTheCaller() {
        val env = Env()

        env.setup(env.manager())

        val executor = Executors.newSingleThreadExecutor { Thread(it, "vault-test-io") }

        try {
            val m = env.manager(executor)
            val latch = CountDownLatch(1)
            var threadName: String? = null
            val caller = Thread.currentThread().name

            m.unlock(pin()) {
                threadName = Thread.currentThread().name
                latch.countDown()
            }

            assertTrue(latch.await(30, TimeUnit.SECONDS))
            assertEquals("vault-test-io", threadName)
            assertNotEquals(caller, threadName)
            assertTrue(m.isUnlocked())
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun pinArraysAreWipedOnEveryPath() {
        val env = Env()
        val m = env.manager()
        val setupPin = pin()

        assertTrue(call { m.beginSetup(it) }.ok)
        call { m.completeSetup(setupPin, it) }
        assertWiped(setupPin)

        val ok = pin()
        val wrong = pin("000000")
        val malformed = pin("12")
        val oldPin = pin()
        val newPin = pin("654321")
        val resetPin = pin("111111")
        val refused = pin("222222")

        call { m.unlock(ok, it) }
        call { m.unlock(wrong, it) }
        call { m.unlock(malformed, it) }
        call { m.changePin(oldPin, newPin, it) }
        call { m.resetPin(resetPin, it) }
        call { env.manager().completeSetup(refused, it) }

        for (array in listOf(ok, wrong, malformed, oldPin, newPin, resetPin, refused)) {
            assertWiped(array)
        }
    }

    @Test
    fun throwingStateListenerDoesNotBlockOtherListenersOrOperationCallback() {
        val env = Env()
        val manager = env.manager()
        var successfulListenerCalls = 0
        manager.addStateListener { throw IllegalStateException("injected state listener failure") }
        manager.addStateListener { successfulListenerCalls++ }

        val result = call { manager.refresh(it) }

        assertTrue("state listener exception must not turn refresh into an operation failure", result.ok)
        assertEquals("later listeners must still be notified", 1, successfulListenerCalls)
    }

    @Test
    fun stateListenersAreNotifiedAfterEachOperation() {
        val env = Env()
        val m = env.manager()
        var notifications = 0

        m.addStateListener { notifications++ }
        call { m.refresh(it) }
        env.setup(m)
        call { m.lock(it) }

        assertEquals(4, notifications)
    }

    private companion object {
        const val PIN = "123456"
    }

    @Test
    fun aVaultStoreWriteFollowedByUnresolvedRotationClosesTheOpenSession() {
        val env = Env()
        val manager = env.manager()
        env.setup(manager)
        var recoverCalls = 0

        manager.registerPinRotationCoordinator(object : PinEnvelopeRotationCoordinator {
            override fun recover(currentPinEnvelope: ByteArray?): Boolean {
                recoverCalls++
                return recoverCalls < 3
            }

            override fun rotate(
                sourcePinEnvelope: ByteArray,
                targetPinEnvelope: ByteArray,
                vaultId: ByteArray,
                oldPinWrapKey: ByteArray?,
                newPinWrapKey: ByteArray,
                mode: PinRotationMode,
                commitVaultEnvelope: () -> Unit
            ) {
                commitVaultEnvelope()
                throw IllegalStateException("synthetic SQLite finalization failure")
            }
        })

        val changed = call { manager.changePin(pin(), pin("654321"), it) }

        assertEquals(VaultError.CRYPTO_FAILURE, changed.error)
        assertNull("an unresolved READY journal must not leave the old VMK session usable", manager.currentSession())
        assertFalse(manager.isUnlocked())

        val reopen = call { manager.unlock(pin("654321"), it) }
        assertEquals(VaultError.STORE_FAILURE, reopen.error)
        assertNull(manager.currentSession())
    }
    @Test
    fun managerPinProofReturnsTheCurrentEnvelopeKeyWithoutCreatingOrReplacingTheSession() {
        val env = Env()
        val manager = env.manager()
        assertTrue(env.setup(manager).ok)
        val session = manager.currentSession()!!
        val token = manager.captureClipAccessToken(session)
        val record = VaultRecord.decode(env.vaultFile.readBytes())
        val parsed = VaultEnvelope.parse(record.pinEnvelope)
        val expectedPinWrapKey = PinKdf(env.pepper).deriveWrapKey(pin(), parsed.kdf!!)
        val enteredPin = pin()
        var receivedVaultId: ByteArray? = null
        var receivedPinWrapKey: ByteArray? = null
        var authorizedEffectRan = false

        val result = manager.withVerifiedPinWrapKey(enteredPin) { vaultId, pinWrapKey ->
            receivedVaultId = vaultId
            receivedPinWrapKey = pinWrapKey
            assertArrayEquals(parsed.vaultId, vaultId)
            assertArrayEquals(expectedPinWrapKey, pinWrapKey)
            assertSame(session, manager.currentSession())
            assertEquals(true, manager.matchesClipAccessToken(token))
            manager.withClipAccessToken(token, requireOpenSession = true) {
                authorizedEffectRan = true
            }
            "proof-complete"
        }

        assertEquals("proof-complete", result)
        assertTrue(authorizedEffectRan)
        assertSame(session, manager.currentSession())
        assertTrue(session.isOpen)
        assertTrue(enteredPin.all { it == '\u0000' })
        assertTrue(receivedVaultId!!.all { it == 0.toByte() })
        assertTrue(receivedPinWrapKey!!.all { it == 0.toByte() })
        expectedPinWrapKey.fill(0)
        parsed.vaultId.fill(0)
        parsed.aad.fill(0)
        parsed.sealed.fill(0)
        parsed.kdf!!.salt.fill(0)
    }

    @Test
    fun managerPinProofReservationKeepsSessionAccessAndRejectsOverlappingVaultOperations() {
        val env = Env()
        val manager = env.manager()
        assertTrue(env.setup(manager).ok)
        val session = manager.currentSession()!!
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val finished = CountDownLatch(1)
        val workerFailure = java.util.concurrent.atomic.AtomicReference<Throwable?>()
        val proofThread = Thread({
            try {
                manager.withVerifiedPinWrapKey(pin()) { _, _ ->
                    entered.countDown()
                    check(release.await(10, TimeUnit.SECONDS))
                    "worker-finished"
                }
            } catch (error: Throwable) {
                workerFailure.set(error)
            } finally {
                finished.countDown()
            }
        }, "clip-io-pin-proof")

        proofThread.start()
        assertTrue("PIN proof callback did not start", entered.await(10, TimeUnit.SECONDS))
        assertSame("proof must not hide the current VMK session", session, manager.currentSession())

        val token = manager.captureClipAccessToken(session)
        assertEquals(true, manager.matchesClipAccessToken(token))
        var authorizedEffectRan = false
        manager.withClipAccessToken(token, requireOpenSession = true) {
            authorizedEffectRan = true
        }
        assertTrue("proof must not block existing clip access tokens", authorizedEffectRan)

        val lockResult = call { manager.lock(it) }
        assertEquals(VaultError.LOCK_PREPARATION_FAILED, lockResult.error)

        val changeOld = pin()
        val changeNew = pin("654321")
        val resetPin = pin("999999")
        val unlockPin = pin()
        val completeSetupPin = pin("222222")
        assertEquals(VaultError.LOCK_PREPARATION_FAILED, call { manager.changePin(changeOld, changeNew, it) }.error)
        assertEquals(VaultError.LOCK_PREPARATION_FAILED, call { manager.resetPin(resetPin, it) }.error)
        assertEquals(VaultError.LOCK_PREPARATION_FAILED, call { manager.unlock(unlockPin, it) }.error)
        assertEquals(VaultError.LOCK_PREPARATION_FAILED, call { manager.beginSetup(it) }.error)
        assertEquals(VaultError.LOCK_PREPARATION_FAILED, call { manager.completeSetup(completeSetupPin, it) }.error)
        for (array in listOf(changeOld, changeNew, resetPin, unlockPin, completeSetupPin)) {
            assertWiped(array)
        }
        assertSame(session, manager.currentSession())

        // الطوارئ لا تنتظر callback ولا تُمنع بحجز إثبات PIN.
        manager.emergencyClose()
        assertFalse(session.isOpen)
        assertNull(manager.currentSession())

        release.countDown()
        assertTrue("proof worker did not finish", finished.await(10, TimeUnit.SECONDS))
        proofThread.join(3_000L)
        assertFalse(proofThread.isAlive)
        assertNull(workerFailure.get())
        assertNull("proof must not install a new session after emergencyClose", manager.currentSession())
    }

    @Test
    fun managerPinProofIsRejectedWhileNaturalLockPreparationIsActive() {
        val env = Env()
        val manager = env.manager(registerPreparation = false)
        assertTrue(env.setup(manager).ok)
        val session = manager.currentSession()!!
        var completeLock: ((Boolean) -> Unit)? = null
        manager.registerLockPreparation(object : VaultLockPreparation {
            override fun prepareLock(lease: VaultLockLease, completed: (Boolean) -> Unit) {
                completeLock = completed
            }
        })

        manager.lock()
        assertNull(manager.currentSession())
        val attempt = pin()
        try {
            manager.withVerifiedPinWrapKey(attempt) { _, _ ->
                fail("PIN proof must not run while lock preparation is active")
            }
            fail("expected lock preparation refusal")
        } catch (error: VaultException) {
            assertEquals(VaultError.LOCK_PREPARATION_FAILED, error.error)
        }

        assertWiped(attempt)
        completeLock!!(false)
        assertSame(session, manager.currentSession())
        assertTrue(session.isOpen)
    }

    @Test
    fun managerPinProofWipesCallbackBuffersAndReleasesReservationWhenCallbackThrows() {
        val env = Env()
        val manager = env.manager()
        assertTrue(env.setup(manager).ok)
        val attempt = pin()
        var receivedVaultId: ByteArray? = null
        var receivedPinWrapKey: ByteArray? = null

        try {
            manager.withVerifiedPinWrapKey(attempt) { vaultId, pinWrapKey ->
                receivedVaultId = vaultId
                receivedPinWrapKey = pinWrapKey
                throw IllegalStateException("simulated downstream work failure")
            }
            fail("expected callback failure")
        } catch (_: IllegalStateException) {
            // Expected: the proof reservation and callback buffers must still be released.
        }

        assertWiped(attempt)
        assertTrue(receivedVaultId!!.all { it == 0.toByte() })
        assertTrue(receivedPinWrapKey!!.all { it == 0.toByte() })
        assertTrue("natural lock is available after callback returns", call { manager.lock(it) }.ok)
        assertNull(manager.currentSession())
    }


    @Test
    fun currentSessionPinVerificationUsesExistingEnvelopeWithoutReplacingSession() {
        val env = Env()
        val manager = env.manager()
        assertTrue(env.setup(manager).ok)
        val session = manager.currentSession()!!
        val token = manager.captureClipAccessToken(session)

        val goodPin = pin()
        val good = callAsync { manager.verifyPinForCurrentSession(goodPin, it) }
        assertTrue(good.ok)
        assertWiped(goodPin)
        assertSame(session, manager.currentSession())
        assertEquals(true, manager.matchesClipAccessToken(token))

        val wrongPin = pin("654321")
        val wrong = callAsync { manager.verifyPinForCurrentSession(wrongPin, it) }
        assertEquals(VaultError.WRONG_PIN, wrong.error)
        assertWiped(wrongPin)
        assertSame(session, manager.currentSession())
        assertEquals(true, manager.matchesClipAccessToken(token))
    }

    @Test
    fun screenLockBarrierSurvivesFailedPreparationUntilNaturalLockSucceeds() {
        val env = Env()
        val manager = env.manager(preparationSucceeds = false)
        assertTrue(env.setup(manager).ok)
        val session = manager.currentSession()!!
        val token = manager.captureClipAccessToken(session)

        assertTrue(manager.blockAccessUntilLock())
        assertTrue(manager.isAccessBlockedUntilLock())
        assertNull(manager.currentSession())
        assertEquals(false, manager.matchesClipAccessToken(token))

        val failed = callAsync { manager.lock(it) }
        assertEquals(VaultError.LOCK_PREPARATION_FAILED, failed.error)
        assertEquals(VaultPhase.UNLOCKED, failed.state.phase)
        assertTrue(manager.isAccessBlockedUntilLock())
        assertNull(manager.currentSession())

        val blockedPin = pin()
        val proof = callAsync { manager.verifyPinForCurrentSession(blockedPin, it) }
        assertEquals(VaultError.LOCK_PREPARATION_FAILED, proof.error)
        assertWiped(blockedPin)
        assertTrue(manager.isAccessBlockedUntilLock())

        manager.registerLockPreparation(object : VaultLockPreparation {
            override fun prepareLock(lease: VaultLockLease, completed: (Boolean) -> Unit) {
                completed(lease.isValid())
            }
        })
        val locked = callAsync { manager.lock(it) }
        assertTrue(locked.ok)
        assertEquals(VaultPhase.LOCKED, locked.state.phase)
        assertFalse(manager.isAccessBlockedUntilLock())
        assertNull(manager.currentSession())
    }

    @Test
    fun rejectedManualLockCanReleaseItsTemporaryAccessBarrier() {
        val env = Env()
        val manager = env.manager()
        assertTrue(env.setup(manager).ok)
        val session = manager.currentSession()!!
        assertTrue(manager.blockAccessUntilLock(preserveOnFailure = false))
        assertNull(manager.currentSession())
        assertTrue(manager.clearAccessBlockAfterRejectedManualLock())
        assertFalse(manager.isAccessBlockedUntilLock())
        assertSame(session, manager.currentSession())
    }


    @Test
    fun screenLockBarrierUpgradeCannotBeClearedByManualLockRejection() {
        val env = Env()
        val manager = env.manager()
        assertTrue(env.setup(manager).ok)
        val session = manager.currentSession()!!
        assertTrue(manager.blockAccessUntilLock(preserveOnFailure = false))
        assertTrue(manager.isAccessBlockedUntilLock())
        assertNull(manager.currentSession())

        // حدث قفل الشاشة يرقّي حاجز القفل اليدوي إلى حاجز لا يجوز تحريره عند الفشل.
        assertTrue(manager.blockAccessUntilLock(preserveOnFailure = true))
        // لا يستطيع طلب يدوي لاحق تخفيض حماية حاجز الشاشة.
        assertTrue(manager.blockAccessUntilLock(preserveOnFailure = false))
        assertFalse(manager.clearAccessBlockAfterRejectedManualLock())
        assertTrue(manager.isAccessBlockedUntilLock())
        assertNull(manager.currentSession())
        assertTrue(session.isOpen)
    }



    @Test
    fun cancelSetupRemovesOnlyTheOrphanDeviceKeyBeforeVaultRecordExists() {
        val env = Env()
        val manager = env.manager()
        val begun = call { manager.beginSetup(it) }
        assertTrue(begun.ok)
        assertTrue(env.device.present)
        assertFalse(env.vaultFile.exists())

        val cancelled = call { manager.cancelSetup(it) }
        assertTrue(cancelled.ok)
        assertFalse(env.device.present)
        assertFalse(env.vaultFile.exists())
        assertFalse(manager.exists())
    }

    @Test
    fun cancelSetupRefusesToDeleteKeysForAnInitializedVault() {
        val env = Env()
        val manager = env.manager()
        assertTrue(env.setup(manager).ok)
        val session = manager.currentSession()!!
        val before = env.vaultFile.readBytes()

        val cancelled = call { manager.cancelSetup(it) }
        assertEquals(VaultError.ALREADY_INITIALIZED, cancelled.error)
        assertTrue(env.device.present)
        assertArrayEquals(before, env.vaultFile.readBytes())
        assertSame(session, manager.currentSession())
    }


}
