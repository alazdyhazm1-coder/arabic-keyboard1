package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.vault.EnvelopeCipher
import com.arabicsmart.keyboard.vault.HmacKey
import com.arabicsmart.keyboard.vault.PinAttemptGuard
import com.arabicsmart.keyboard.vault.VaultCore
import com.arabicsmart.keyboard.vault.PinEnvelopeRotationCoordinator
import com.arabicsmart.keyboard.vault.PinRotationMode
import com.arabicsmart.keyboard.vault.PinKdf
import com.arabicsmart.keyboard.vault.VaultEnvelope
import com.arabicsmart.keyboard.vault.VaultError
import com.arabicsmart.keyboard.vault.VaultException
import com.arabicsmart.keyboard.vault.VaultRecord
import com.arabicsmart.keyboard.vault.VaultSession
import com.arabicsmart.keyboard.vault.VaultStatus
import com.arabicsmart.keyboard.vault.VaultStore
import java.security.SecureRandom
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * 8.2-A2 — منطق الخزنة بأغلفتها (VMK + PIN Envelope + Device Envelope). بدائل JCE لـKeystore؛
 * هذه الاختبارات لا تثبت سلوك Android Keystore (انظر اختبارات Instrumentation).
 */
class VaultCoreTest {

    private val random = SecureRandom()

    private val store = MemoryVaultStore()
    private val pepper = SoftHmacKey(VaultErrorHolder.PEPPER)
    private val attemptsKey = SoftHmacKey(VaultErrorHolder.KEY)
    private val attempts = MemoryAttemptStorage()
    private val clock = FakeClock()
    private val device = SoftDeviceCipher()

    private fun guard() = PinAttemptGuard(attempts, attemptsKey, clock)

    private fun core(iterations: Int = 100_000) = VaultCore(store, pepper, guard(), random, iterations)

    private fun pin(text: String = "123456") = text.toCharArray()

    private fun errorOf(block: () -> Unit): VaultError {
        try {
            block()
        } catch (e: VaultException) {
            return e.error
        }

        fail("expected VaultException")
        throw IllegalStateException()
    }

    /** يثبت أن لجلستين نفس VMK: ما غلّفته إحداهما تفكه الأخرى. */
    private fun sameVmk(a: VaultSession, b: VaultSession): Boolean {
        val fileKey = ByteArray(32).also { random.nextBytes(it) }
        val aad = "probe".toByteArray()
        val wrapped = a.keyWrapper().wrap(fileKey, aad)

        return try {
            b.keyWrapper().unwrap(wrapped, aad).contentEquals(fileKey)
        } catch (e: java.io.IOException) {
            false
        }
    }

    private fun setupVault(core: VaultCore = core()): VaultSession = core.setup(pin(), device)

    // ---------------- الإعداد والفتح ----------------

    @Test
    fun statusBeforeAndAfterSetup() {
        val core = core()

        assertEquals(VaultStatus.UNINITIALIZED, core.status())

        val session = setupVault(core)

        assertEquals(VaultStatus.LOCKED, core.status())
        assertEquals(VaultStatus.UNLOCKED, core.status(open = true))
        assertEquals(VaultStatus.DEVICE_KEY_MISSING, core.status(deviceKeyExists = false))
        assertTrue(session.isOpen)
    }

    @Test
    fun theCorrectPinOpensTheVaultWithTheSameVmk() {
        val core = core()
        val first = setupVault(core)
        val second = core.unlockWithPin(pin())

        assertTrue(sameVmk(first, second))
    }

    @Test
    fun aWrongPinIsRejectedWithoutASession() {
        val core = core()
        setupVault(core)

        assertEquals(VaultError.WRONG_PIN, errorOf { core.unlockWithPin(pin("654321")) })
    }

    @Test
    fun aMalformedPinIsRejectedAndNotCountedAsAFailure() {
        val core = core()
        setupVault(core)

        val before = guard().snapshot().failures

        assertEquals(VaultError.INVALID_PIN, errorOf { core.unlockWithPin(pin("12345")) })
        assertEquals(VaultError.INVALID_PIN, errorOf { core.unlockWithPin(pin("abcdef")) })
        assertEquals(before, guard().snapshot().failures)
    }

    @Test
    fun thePinArrayIsWipedAfterUse() {
        val core = core()
        val pinArray = pin()

        core.setup(pinArray, device)

        assertTrue(pinArray.all { it == '\u0000' })

        val attempt = pin()
        core.unlockWithPin(attempt)

        assertTrue(attempt.all { it == '\u0000' })

        val wrong = pin("000000")

        try {
            core.unlockWithPin(wrong)
        } catch (e: VaultException) {
            // المتوقع.
        }

        assertTrue(wrong.all { it == '\u0000' })
    }

    @Test
    fun setupNeverOverwritesAnExistingVault() {
        val core = core()
        val first = setupVault(core)
        val snapshot = store.data!!.copyOf()

        assertEquals(VaultError.ALREADY_INITIALIZED, errorOf { core.setup(pin("111111"), device) })
        assertArrayEquals(snapshot, store.data)
        assertTrue(sameVmk(first, core.unlockWithPin(pin())))
    }

    @Test
    fun aCorruptExistingRecordIsNeverReplacedBySetup() {
        store.data = ByteArray(40) { 7 }
        val core = core()

        assertEquals(VaultError.ALREADY_INITIALIZED, errorOf { core.setup(pin(), device) })
        assertEquals(VaultStatus.ENVELOPE_CORRUPT, core.status())
        assertEquals(VaultError.ENVELOPE_CORRUPT, errorOf { core.unlockWithPin(pin()) })
        assertArrayEquals(ByteArray(40) { 7 }, store.data)
    }

    @Test
    fun unlockingAnUninitializedVaultDoesNotCreateOne() {
        val core = core()

        assertEquals(VaultError.NOT_INITIALIZED, errorOf { core.unlockWithPin(pin()) })
        assertEquals(VaultError.NOT_INITIALIZED, errorOf { core.unlockWithDevice(device) })
        assertEquals(null, store.data)
    }

    @Test
    fun setupFailingOnTheDeviceSideLeavesNoVaultBehind() {
        val core = core()
        device.failure = VaultError.AUTH_REQUIRED

        assertEquals(VaultError.AUTH_REQUIRED, errorOf { core.setup(pin(), device) })
        assertEquals(null, store.data)
        assertEquals(VaultStatus.UNINITIALIZED, core.status())

        device.failure = null
        val session = core.setup(pin(), device)

        assertTrue(session.isOpen)
    }

    // ---------------- تغيير الرقم ----------------

    @Test
    fun changingThePinKeepsTheVmkAndTheDeviceEnvelope() {
        val core = core()
        val original = setupVault(core)
        val before = VaultRecord.decode(store.data!!)

        core.changePin(pin("123456"), pin("246810"))

        val after = VaultRecord.decode(store.data!!)

        assertArrayEquals(before.deviceEnvelope, after.deviceEnvelope)
        assertFalse(before.pinEnvelope.contentEquals(after.pinEnvelope))
        assertTrue(sameVmk(original, core.unlockWithPin(pin("246810"))))
    }

    @Test
    fun theOldPinFailsAfterAChangeAndTheNewOneWorks() {
        val core = core()
        setupVault(core)

        core.changePin(pin("123456"), pin("246810"))

        assertEquals(VaultError.WRONG_PIN, errorOf { core.unlockWithPin(pin("123456")) })
        assertTrue(core.unlockWithPin(pin("246810")).isOpen)
    }

    @Test
    fun changingThePinNeedsTheOldOne() {
        val core = core()
        setupVault(core)
        val snapshot = store.data!!.copyOf()

        assertEquals(VaultError.WRONG_PIN, errorOf { core.changePin(pin("000000"), pin("246810")) })
        assertArrayEquals(snapshot, store.data)
        assertTrue(core.unlockWithPin(pin("123456")).isOpen)
    }

    @Test
    fun changingThePinUsesAFreshSaltAndNeverTouchesContent() {
        val core = core()
        setupVault(core)
        val before = VaultRecord.decode(store.data!!).pinEnvelope

        core.changePin(pin("123456"), pin("123456"))

        val after = VaultRecord.decode(store.data!!).pinEnvelope

        // الرقم نفسه لكن ملح جديد ⇒ غلاف مختلف.
        assertFalse(before.contentEquals(after))
        assertTrue(core.unlockWithPin(pin("123456")).isOpen)
    }

    @Test
    fun aFailedStoreWriteDuringAChangeLeavesTheOldPinWorking() {
        val core = core()
        setupVault(core)
        val snapshot = store.data!!.copyOf()

        store.failWrites = true

        assertEquals(VaultError.STORE_FAILURE, errorOf { core.changePin(pin("123456"), pin("246810")) })

        store.failWrites = false

        assertArrayEquals(snapshot, store.data)
        assertTrue(core.unlockWithPin(pin("123456")).isOpen)
        assertEquals(VaultError.WRONG_PIN, errorOf { core.unlockWithPin(pin("246810")) })
    }

    // ---------------- الاستعادة بمصادقة الجهاز ----------------

    @Test
    fun theDeviceEnvelopeOpensTheSameVmkWithoutThePin() {
        val core = core()
        val original = setupVault(core)

        assertTrue(sameVmk(original, core.unlockWithDevice(device)))
    }

    @Test
    fun resettingThePinThroughTheDeviceKeepsTheVmk() {
        val core = core()
        val original = setupVault(core)

        val reset = core.resetPin(device, pin("999999"))

        assertTrue(sameVmk(original, reset))
        assertTrue(sameVmk(original, core.unlockWithPin(pin("999999"))))
        assertEquals(VaultError.WRONG_PIN, errorOf { core.unlockWithPin(pin("123456")) })
    }

    @Test
    fun aFailedDeviceAuthenticationChangesNothing() {
        val core = core()
        setupVault(core)
        val snapshot = store.data!!.copyOf()

        for (failure in listOf(
            VaultError.AUTH_REQUIRED,
            VaultError.AUTH_CANCELED,
            VaultError.AUTH_FAILED,
            VaultError.KEY_INVALIDATED,
            VaultError.KEY_MISSING
        )) {
            device.failure = failure

            assertEquals(failure, errorOf { core.resetPin(device, pin("999999")) })
            assertEquals(failure, errorOf { core.unlockWithDevice(device) })
            assertArrayEquals(snapshot, store.data)
        }

        device.failure = null

        assertTrue(core.unlockWithPin(pin("123456")).isOpen)
    }

    @Test
    fun anInvalidatedDeviceKeyDoesNotBlockThePinPath() {
        val core = core()
        setupVault(core)
        device.failure = VaultError.KEY_INVALIDATED

        assertTrue(core.unlockWithPin(pin("123456")).isOpen)
        assertEquals(VaultError.KEY_INVALIDATED, errorOf { core.unlockWithDevice(device) })
    }

    @Test
    fun aDifferentDeviceKeyCannotOpenTheDeviceEnvelope() {
        val core = core()
        setupVault(core)

        assertEquals(VaultError.ENVELOPE_CORRUPT, errorOf { core.unlockWithDevice(SoftDeviceCipher()) })
        assertEquals(VaultError.ENVELOPE_CORRUPT, errorOf { core.resetPin(SoftDeviceCipher(), pin("999999")) })
    }

    @Test
    fun resettingThroughTheDeviceResetsTheFailureCounter() {
        val core = core()
        setupVault(core)

        repeat(3) {
            try {
                core.unlockWithPin(pin("000000"))
            } catch (e: VaultException) {
                // متوقع: المحاولة الثالثة تبدأ الحظر الزمني.
            }
        }

        assertEquals(3, guard().snapshot().failures)

        core.resetPin(device, pin("999999"))

        assertEquals(0, guard().snapshot().failures)
    }

    // ---------------- فقد Pepper ----------------

    @Test
    fun aLostPepperIsADistinctErrorNotAWrongPinAndIsNotCounted() {
        val core = core()
        setupVault(core)

        pepper.lose()

        val before = guard().snapshot().failures

        assertEquals(VaultError.PEPPER_MISSING, errorOf { core.unlockWithPin(pin()) })
        assertEquals(before, guard().snapshot().failures)
        assertEquals(VaultStatus.PEPPER_MISSING, core.status())
    }

    @Test
    fun aLostPepperStillAllowsTheDevicePathAndRecoveryRecreatesIt() {
        val core = core()
        val original = setupVault(core)
        val snapshot = store.data!!.copyOf()

        pepper.lose()

        assertTrue(sameVmk(original, core.unlockWithDevice(device)))
        assertArrayEquals(snapshot, store.data)

        val recovered = core.resetPin(device, pin("777777"))

        assertTrue(pepper.exists())
        assertTrue(sameVmk(original, recovered))
        assertTrue(sameVmk(original, core.unlockWithPin(pin("777777"))))
    }

    @Test
    fun aLostPepperIsNeverReplacedSilentlyByUnlockOrSetup() {
        val core = core()
        setupVault(core)

        pepper.lose()

        errorOf { core.unlockWithPin(pin()) }
        errorOf { core.setup(pin(), device) }

        assertFalse(pepper.exists())
    }

    @Test
    fun aLostAttemptsKeyBlocksThePinPathButNotTheDevicePath() {
        val core = core()
        setupVault(core)

        attemptsKey.lose()

        assertEquals(VaultError.KEY_MISSING, errorOf { core.unlockWithPin(pin()) })
        assertTrue(core.unlockWithDevice(device).isOpen)

        core.resetPin(device, pin("888888"))

        assertTrue(core.unlockWithPin(pin("888888")).isOpen)
    }

    // ---------------- تلف الأغلفة ----------------

    @Test
    fun aTamperedPinEnvelopeIsRejectedAndTheDevicePathStillWorks() {
        val core = core()
        val original = setupVault(core)
        val record = VaultRecord.decode(store.data!!)
        val bad = record.pinEnvelope.copyOf()
        bad[bad.size - 5] = (bad[bad.size - 5].toInt() xor 0x01).toByte()
        store.data = VaultRecord(bad, record.deviceEnvelope).encode()

        assertEquals(VaultError.WRONG_PIN, errorOf { core.unlockWithPin(pin()) })
        assertTrue(sameVmk(original, core.unlockWithDevice(device)))
    }

    @Test
    fun aTamperedDeviceEnvelopeIsRejectedAndThePinPathStillWorks() {
        val core = core()
        val original = setupVault(core)
        val record = VaultRecord.decode(store.data!!)
        val bad = record.deviceEnvelope.copyOf()
        bad[bad.size - 5] = (bad[bad.size - 5].toInt() xor 0x01).toByte()
        store.data = VaultRecord(record.pinEnvelope, bad).encode()

        assertEquals(VaultError.ENVELOPE_CORRUPT, errorOf { core.unlockWithDevice(device) })
        assertTrue(sameVmk(original, core.unlockWithPin(pin())))
    }

    @Test
    fun envelopesOfDifferentVaultsAreInconsistent() {
        val core = core()
        setupVault(core)
        val record = VaultRecord.decode(store.data!!)

        val otherStore = MemoryVaultStore()
        val otherCore = VaultCore(otherStore, SoftHmacKey().also { it.create() }, guard(), random, 100_000)
        otherCore.setup(pin(), SoftDeviceCipher())

        val other = VaultRecord.decode(otherStore.data!!)

        store.data = VaultRecord(record.pinEnvelope, other.deviceEnvelope).encode()

        assertEquals(VaultStatus.ENVELOPE_CORRUPT, core.status())
        assertEquals(VaultError.ENVELOPE_CORRUPT, errorOf { core.unlockWithPin(pin()) })
    }

    @Test
    fun garbageOrTruncatedRecordsAreCorrupt() {
        val core = core()
        setupVault(core)
        val good = store.data!!

        for (bad in listOf(ByteArray(0), ByteArray(5), good.copyOf(good.size - 1), good.copyOf(good.size + 1))) {
            store.data = bad

            assertEquals(VaultStatus.ENVELOPE_CORRUPT, core.status())
            assertEquals(VaultError.ENVELOPE_CORRUPT, errorOf { core.unlockWithPin(pin()) })
        }
    }

    @Test
    fun anUnsupportedKdfVersionOrIterationsInAStoredEnvelopeIsRefusedWithoutDeriving() {
        val core = core()
        setupVault(core)
        val record = VaultRecord.decode(store.data!!)

        val badVersion = record.pinEnvelope.copyOf()
        badVersion[28] = 2
        store.data = VaultRecord(badVersion, record.deviceEnvelope).encode()

        assertEquals(VaultError.UNSUPPORTED_VERSION, errorOf { core.unlockWithPin(pin()) })

        val badIterations = record.pinEnvelope.copyOf()
        java.nio.ByteBuffer.wrap(badIterations).putInt(29, 5)
        store.data = VaultRecord(badIterations, record.deviceEnvelope).encode()

        assertEquals(VaultError.INVALID_PARAMS, errorOf { core.unlockWithPin(pin()) })
    }

    // ---------------- حفظ المفاتيح عند الفشل ----------------

    @Test
    fun wrongPinsNeverDeleteOrRegenerateKeysOrChangeTheRecord() {
        val core = core()
        val original = setupVault(core)
        val snapshot = store.data!!.copyOf()
        val probe = pepper.hmac(ByteArray(4))

        repeat(3) {
            assertEquals(VaultError.WRONG_PIN, errorOf { core.unlockWithPin(pin("000000")) })
        }

        assertTrue(pepper.exists())
        assertArrayEquals(probe, pepper.hmac(ByteArray(4)))
        assertArrayEquals(snapshot, store.data)
        assertEquals(VaultError.LOCKED_OUT, errorOf { core.unlockWithPin(pin("123456")) })

        // المحاولة الثالثة تبدأ مهلة 30 ثانية؛ لا يُسمح بتجاوزها حتى بالرقم الصحيح.
        clock.now += 30_000L
        assertTrue(sameVmk(original, core.unlockWithPin(pin("123456"))))
    }

    // ---------------- ترحيل المحاولات عبر العمليات ----------------

    @Test
    fun theAttemptDelayAppliesToPinUnlockButNotToTheDevicePath() {
        val core = core()
        setupVault(core)

        repeat(3) {
            assertEquals(VaultError.WRONG_PIN, errorOf { core.unlockWithPin(pin("000000")) })
        }

        // الثالثة فاشلة ⇒ تأخير 30 ثانية؛ حتى الرقم الصحيح يُرفض أثناءه.
        val locked = try {
            core.unlockWithPin(pin("123456"))
            null
        } catch (e: VaultException) {
            e
        }

        assertNotNull(locked)
        assertEquals(VaultError.LOCKED_OUT, locked!!.error)
        assertEquals(30_000L, locked.retryAfterMillis)

        // مصادقة الجهاز لا تتأثر بالتأخير.
        assertTrue(core.unlockWithDevice(device).isOpen)

        clock.now += 30_000L

        assertTrue(core.unlockWithPin(pin("123456")).isOpen)
        assertEquals(0, guard().snapshot().failures)
    }

    @Test
    fun noAmountOfWrongAttemptsDeletesTheVault() {
        val core = core()
        val original = setupVault(core)
        val snapshot = store.data!!.copyOf()

        repeat(25) {
            clock.now += 1_000_000L

            errorOf { core.unlockWithPin(pin("000000")) }
        }

        assertArrayEquals(snapshot, store.data)

        clock.now += 1_000_000L

        assertTrue(sameVmk(original, core.unlockWithPin(pin("123456"))))
    }

    // ---------------- ترتيب عمليات الإعداد (B2-1 FIX2) ----------------
    //
    // سبب الاختبارات: غلاف الجهاز يحتاج مصادقة جهاز حديثة (نافذة محدودة)، واشتقاق الرقم (PBKDF2 ثم HMAC
    // بالـPepper) بطيء. كل اشتقاق ينتهي باستدعاء pepper.hmac، ولا توجد استدعاءات أخرى داخله؛ فحدوث
    // عمليتي الجهاز قبل أول pepper.hmac يعني حدوثهما قبل أي اشتقاق للرقم.

    /** Pepper تجريبي يسجل الأحداث؛ [tamperFromCall] يفسد ناتج الاستدعاء رقم n فصاعدًا (لاختبار التحقق). */
    private class RecordingPepper(
        private val log: MutableList<String>,
        private val tamperFromCall: Int = Int.MAX_VALUE
    ) : HmacKey {

        private val inner = SoftHmacKey()
        private var calls = 0

        override fun exists(): Boolean = inner.exists()

        override fun create() {
            log.add("pepper.create")
            inner.create()
        }

        override fun hmac(data: ByteArray): ByteArray {
            calls++
            log.add("pepper.hmac")

            val out = inner.hmac(data)

            if (calls >= tamperFromCall) {
                out[0] = (out[0].toInt() xor 1).toByte()
            }

            return out
        }
    }

    /** غلاف جهاز تجريبي يسجل الختم والفتح؛ يمكنه إفشال أيٍّ منهما أو إفساد ناتج الفتح. */
    private class RecordingDevice(
        private val log: MutableList<String>,
        private val failSealWith: VaultError? = null,
        private val failOpenWith: VaultError? = null,
        private val corruptOpenedPlaintext: Boolean = false
    ) : EnvelopeCipher {

        private val inner = SoftDeviceCipher()

        override fun seal(aad: ByteArray, plain: ByteArray): ByteArray {
            log.add("device.seal")
            failSealWith?.let { throw VaultException(it) }

            return inner.seal(aad, plain)
        }

        override fun open(aad: ByteArray, sealed: ByteArray): ByteArray {
            log.add("device.open")
            failOpenWith?.let { throw VaultException(it) }

            val plain = inner.open(aad, sealed)

            if (corruptOpenedPlaintext) {
                plain[0] = (plain[0].toInt() xor 1).toByte()
            }

            return plain
        }
    }

    /** مخزن تجريبي يسجل لحظة الكتابة. */
    private class RecordingStore(private val log: MutableList<String>, private val inner: MemoryVaultStore) : VaultStore {

        override fun read(): ByteArray? = inner.read()

        override fun write(data: ByteArray) {
            log.add("store.write")
            inner.write(data)
        }
    }

    private fun recordingCore(log: MutableList<String>, pepperKey: RecordingPepper): VaultCore =
        VaultCore(RecordingStore(log, store), pepperKey, guard(), random, 100_000)

    /** Pepper موجود مسبقًا كي لا يظهر إنشاؤه في السجل؛ ثم يُمسح السجل. */
    private fun readyPepper(log: MutableList<String>, tamperFromCall: Int = Int.MAX_VALUE): RecordingPepper {
        val recording = RecordingPepper(log, tamperFromCall)

        recording.create()
        log.clear()

        return recording
    }

    @Test
    fun setupSealsAndVerifiesTheDeviceEnvelopeBeforeAnyPinDerivationAndWritesLast() {
        val log = mutableListOf<String>()
        val core = recordingCore(log, readyPepper(log))
        val enteredPin = pin()

        assertTrue(core.setup(enteredPin, RecordingDevice(log)).isOpen)

        // device.seal ثم device.open (تحقق الجهاز) أولًا؛ ثم اشتقاقا الرقم (بناء ثم تحقق)؛ ثم الكتابة أخيرًا.
        assertEquals(
            listOf("device.seal", "device.open", "pepper.hmac", "pepper.hmac", "store.write"),
            log
        )
        assertTrue(log.indexOf("device.open") < log.indexOf("pepper.hmac"))
        assertTrue(log.lastIndexOf("pepper.hmac") < log.indexOf("store.write"))
        assertTrue(enteredPin.all { it == '\u0000' })
    }

    @Test
    fun aDeviceFailureDuringSetupHappensBeforeAnyPinDerivationAndWritesNothing() {
        val sealLog = mutableListOf<String>()
        val sealError = errorOf {
            recordingCore(sealLog, readyPepper(sealLog)).setup(pin(), RecordingDevice(sealLog, failSealWith = VaultError.AUTH_REQUIRED))
        }

        assertEquals(VaultError.AUTH_REQUIRED, sealError)
        assertEquals(listOf("device.seal"), sealLog)
        assertEquals(null, store.data)

        val openLog = mutableListOf<String>()
        val openError = errorOf {
            recordingCore(openLog, readyPepper(openLog)).setup(pin(), RecordingDevice(openLog, failOpenWith = VaultError.AUTH_REQUIRED))
        }

        // فشل فتح غلاف الجهاز يوقف الإعداد دون أي اشتقاق للرقم ودون كتابة.
        assertEquals(VaultError.AUTH_REQUIRED, openError)
        assertEquals(listOf("device.seal", "device.open"), openLog)
        assertEquals(null, store.data)
        assertEquals(0, store.writes)
    }

    @Test
    fun aDeviceEnvelopeThatDoesNotOpenTheSameVmkIsRejectedBeforeAnyPinDerivation() {
        val log = mutableListOf<String>()
        val p = pin()
        val error = errorOf {
            recordingCore(log, readyPepper(log)).setup(p, RecordingDevice(log, corruptOpenedPlaintext = true))
        }

        // التحقق الفعلي من المطابقة باقٍ (لا اختبار شكلي).
        assertEquals(VaultError.CRYPTO_FAILURE, error)
        assertEquals(listOf("device.seal", "device.open"), log)
        assertEquals(null, store.data)
        assertTrue(p.all { it == '\u0000' })
    }

    @Test
    fun thePinEnvelopeIsStillVerifiedBeforeTheRecordIsWritten() {
        val log = mutableListOf<String>()
        val p = pin()

        // الاشتقاق الثاني (تحقق غلاف الرقم) يُفسَد ⇒ يجب أن يفشل الإعداد قبل الكتابة.
        val error = errorOf {
            recordingCore(log, readyPepper(log, tamperFromCall = 2)).setup(p, RecordingDevice(log))
        }

        assertEquals(VaultError.CRYPTO_FAILURE, error)
        assertEquals(listOf("device.seal", "device.open", "pepper.hmac", "pepper.hmac"), log)
        assertFalse(log.contains("store.write"))
        assertEquals(null, store.data)
        assertEquals(0, store.writes)
        assertTrue(p.all { it == '\u0000' })
    }
    @Test
    fun changePinCoordinatorReceivesActualSourceAndTargetKdfKeysBeforeVaultWrite() {
        val vault = core()
        val originalSession = setupVault(vault)
        val oldPin = pin()
        val newPin = pin("246810")
        val sourceRecord = checkNotNull(store.data).copyOf()
        var coordinatorEntered = false
        var committed = false

        val coordinator = object : PinEnvelopeRotationCoordinator {
            override fun recover(currentPinEnvelope: ByteArray?): Boolean = true

            override fun rotate(
                sourcePinEnvelope: ByteArray,
                targetPinEnvelope: ByteArray,
                vaultId: ByteArray,
                oldPinWrapKey: ByteArray?,
                newPinWrapKey: ByteArray,
                mode: PinRotationMode,
                commitVaultEnvelope: () -> Unit
            ) {
                coordinatorEntered = true
                assertEquals(PinRotationMode.CHANGE, mode)
                assertNotNull(oldPinWrapKey)
                val before = VaultRecord.decode(sourceRecord)
                val source = VaultEnvelope.parse(sourcePinEnvelope)
                val target = VaultEnvelope.parse(targetPinEnvelope)
                assertArrayEquals(before.pinEnvelope, sourcePinEnvelope)
                assertArrayEquals(source.vaultId, vaultId)

                val expectedOld = PinKdf(pepper).deriveWrapKey(pin(), checkNotNull(source.kdf))
                val expectedNew = PinKdf(pepper).deriveWrapKey(pin("246810"), checkNotNull(target.kdf))
                try {
                    assertArrayEquals(expectedOld, checkNotNull(oldPinWrapKey))
                    assertArrayEquals(expectedNew, newPinWrapKey)
                } finally {
                    expectedOld.fill(0)
                    expectedNew.fill(0)
                }

                assertArrayEquals(sourceRecord, checkNotNull(store.data))
                commitVaultEnvelope()
                committed = true
            }
        }

        vault.changePin(oldPin, newPin, coordinator)

        assertTrue(coordinatorEntered)
        assertTrue(committed)
        assertTrue(oldPin.all { it == '\u0000' })
        assertTrue(newPin.all { it == '\u0000' })
        val reopened = vault.unlockWithPin(pin("246810"))
        assertTrue(sameVmk(originalSession, reopened))
    }

    @Test
    fun resetPinCoordinatorUsesRecoveryModeWithoutSupplyingAnOldPinKey() {
        val vault = core()
        val originalSession = setupVault(vault)
        val newPin = pin("999999")
        var committed = false

        val coordinator = object : PinEnvelopeRotationCoordinator {
            override fun recover(currentPinEnvelope: ByteArray?): Boolean = true

            override fun rotate(
                sourcePinEnvelope: ByteArray,
                targetPinEnvelope: ByteArray,
                vaultId: ByteArray,
                oldPinWrapKey: ByteArray?,
                newPinWrapKey: ByteArray,
                mode: PinRotationMode,
                commitVaultEnvelope: () -> Unit
            ) {
                assertEquals(PinRotationMode.RESET, mode)
                assertEquals(null, oldPinWrapKey)
                val target = VaultEnvelope.parse(targetPinEnvelope)
                val expected = PinKdf(pepper).deriveWrapKey(pin("999999"), checkNotNull(target.kdf))
                try {
                    assertArrayEquals(expected, newPinWrapKey)
                } finally {
                    expected.fill(0)
                }
                commitVaultEnvelope()
                committed = true
            }
        }

        val reopened = vault.resetPin(device, newPin, coordinator)

        assertTrue(committed)
        assertTrue(newPin.all { it == '\u0000' })
        assertTrue(sameVmk(originalSession, reopened))
    }
    @Test
    fun verifiedPinWrapKeyPassesTheCurrentVaultMaterialAndWipesItAfterCallback() {
        val core = core()
        setupVault(core)
        val record = VaultRecord.decode(store.data!!)
        val parsed = VaultEnvelope.parse(record.pinEnvelope)
        val expectedPinWrapKey = PinKdf(pepper).deriveWrapKey(pin(), parsed.kdf!!)
        val enteredPin = pin()
        var receivedVaultId: ByteArray? = null
        var receivedPinWrapKey: ByteArray? = null

        core.withVerifiedPinWrapKey(enteredPin) { vaultId, pinWrapKey ->
            receivedVaultId = vaultId
            receivedPinWrapKey = pinWrapKey
            assertArrayEquals(parsed.vaultId, vaultId)
            assertArrayEquals(expectedPinWrapKey, pinWrapKey)
            assertEquals("the guarded attempt has succeeded before the callback", 0, guard().snapshot().failures)
        }

        assertTrue(enteredPin.all { it == '\u0000' })
        assertTrue(receivedVaultId!!.all { it == 0.toByte() })
        assertTrue(receivedPinWrapKey!!.all { it == 0.toByte() })
        assertFalse(expectedPinWrapKey.all { it == 0.toByte() })
        expectedPinWrapKey.fill(0)
        parsed.vaultId.fill(0)
        parsed.aad.fill(0)
        parsed.sealed.fill(0)
        parsed.kdf!!.salt.fill(0)
    }

    @Test
    fun verifiedPinWrapKeyRejectsWrongPinAndCountsExactlyOneFailure() {
        val core = core()
        setupVault(core)
        val wrongPin = pin("654321")
        var callbackInvoked = false

        assertEquals(
            VaultError.WRONG_PIN,
            errorOf {
                core.withVerifiedPinWrapKey(wrongPin) { _, _ -> callbackInvoked = true }
            }
        )

        assertFalse(callbackInvoked)
        assertTrue(wrongPin.all { it == '\u0000' })
        assertEquals(1, guard().snapshot().failures)
    }

    @Test
    fun verifiedPinWrapKeyRejectsMalformedPinWithoutCountingAnAttempt() {
        val core = core()
        setupVault(core)
        val before = guard().snapshot().failures
        val malformed = pin("12")
        var callbackInvoked = false

        assertEquals(
            VaultError.INVALID_PIN,
            errorOf {
                core.withVerifiedPinWrapKey(malformed) { _, _ -> callbackInvoked = true }
            }
        )

        assertFalse(callbackInvoked)
        assertTrue(malformed.all { it == '\u0000' })
        assertEquals(before, guard().snapshot().failures)
    }

    @Test
    fun verifiedPinWrapKeyHonorsTheExistingPinLockout() {
        val core = core()
        setupVault(core)
        repeat(3) {
            assertEquals(
                VaultError.WRONG_PIN,
                errorOf { core.withVerifiedPinWrapKey(pin("000000")) { _, _ -> fail("wrong PIN reached callback") } }
            )
        }
        var callbackInvoked = false
        val correctPin = pin()

        assertEquals(
            VaultError.LOCKED_OUT,
            errorOf {
                core.withVerifiedPinWrapKey(correctPin) { _, _ -> callbackInvoked = true }
            }
        )

        assertFalse(callbackInvoked)
        assertTrue(correctPin.all { it == '\u0000' })
        assertEquals(3, guard().snapshot().failures)
    }

    @Test
    fun verifiedPinWrapKeyFailsClosedForMissingPepperAndDoesNotRecreateIt() {
        val core = core()
        setupVault(core)
        pepper.lose()
        val attempt = pin()
        var callbackInvoked = false

        assertEquals(
            VaultError.PEPPER_MISSING,
            errorOf {
                core.withVerifiedPinWrapKey(attempt) { _, _ -> callbackInvoked = true }
            }
        )

        assertFalse(callbackInvoked)
        assertFalse(pepper.exists())
        assertTrue(attempt.all { it == '\u0000' })
        assertEquals(0, guard().snapshot().failures)
    }

    @Test
    fun verifiedPinWrapKeyRejectsATamperedPinEnvelopeWithoutReplacingIt() {
        val core = core()
        setupVault(core)
        val original = VaultRecord.decode(store.data!!)
        val damagedPinEnvelope = original.pinEnvelope.copyOf()
        damagedPinEnvelope[damagedPinEnvelope.size - 5] =
            (damagedPinEnvelope[damagedPinEnvelope.size - 5].toInt() xor 1).toByte()
        store.data = VaultRecord(damagedPinEnvelope, original.deviceEnvelope).encode()
        val damagedRecord = store.data!!.copyOf()
        val attempt = pin()
        var callbackInvoked = false

        assertEquals(
            VaultError.WRONG_PIN,
            errorOf {
                core.withVerifiedPinWrapKey(attempt) { _, _ -> callbackInvoked = true }
            }
        )

        assertFalse(callbackInvoked)
        assertTrue(pepper.exists())
        assertTrue(attempt.all { it == '\u0000' })
        assertArrayEquals(damagedRecord, store.data)
    }

    @Test
    fun verifiedPinCallbackRunsAfterGuardAndCallbackFailureDoesNotCountAsWrongPin() {
        val core = core()
        setupVault(core)
        val attempt = pin()
        var receivedVaultId: ByteArray? = null
        var receivedPinWrapKey: ByteArray? = null

        try {
            core.withVerifiedPinWrapKey(attempt) { vaultId, pinWrapKey ->
                receivedVaultId = vaultId
                receivedPinWrapKey = pinWrapKey
                assertEquals("PIN proof is already committed before callback", 0, guard().snapshot().failures)
                throw IllegalStateException("simulated storage/encryption callback failure")
            }
            fail("expected callback failure")
        } catch (_: IllegalStateException) {
            // Expected: callback errors are outside PinAttemptGuard.
        }

        assertTrue(attempt.all { it == '\u0000' })
        assertTrue(receivedVaultId!!.all { it == 0.toByte() })
        assertTrue(receivedPinWrapKey!!.all { it == 0.toByte() })
        assertEquals(0, guard().snapshot().failures)
    }


}

/** أنواع أخطاء المفاتيح المستخدمة في بدائل الاختبار (تطابق ما يستخدمه Keystore الفعلي). */
private object VaultErrorHolder {
    val PEPPER = VaultError.PEPPER_MISSING
    val KEY = VaultError.KEY_MISSING
}
