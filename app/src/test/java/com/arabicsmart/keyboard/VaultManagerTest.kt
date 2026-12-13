package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.vault.DeviceKeyProvider
import com.arabicsmart.keyboard.vault.EnvelopeCipher
import com.arabicsmart.keyboard.vault.FileAttemptStorage
import com.arabicsmart.keyboard.vault.FileVaultStore
import com.arabicsmart.keyboard.vault.VaultError
import com.arabicsmart.keyboard.vault.VaultException
import com.arabicsmart.keyboard.vault.VaultFault
import com.arabicsmart.keyboard.vault.VaultManager
import com.arabicsmart.keyboard.vault.VaultLockLease
import com.arabicsmart.keyboard.vault.VaultLockPreparation
import com.arabicsmart.keyboard.vault.VaultOutcome
import com.arabicsmart.keyboard.vault.VaultPhase
import com.arabicsmart.keyboard.vault.VaultSession
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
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
            preparationSucceeds: Boolean = true
        ): VaultManager {
            val manager = VaultManager(
                dir,
                FileVaultStore(vaultFile),
                FileAttemptStorage(attemptsFile),
                pepper,
                attemptsKey,
                device,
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
}
