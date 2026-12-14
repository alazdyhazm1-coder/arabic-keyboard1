package com.arabicsmart.keyboard.vault

import android.content.Context
import android.content.Intent
import android.os.ParcelFileDescriptor
import android.os.Bundle
import android.os.Parcel
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.arabicsmart.keyboard.settings.ProtectionActivity
import com.arabicsmart.keyboard.settings.ClipEditActivity
import com.arabicsmart.keyboard.clip.ClipDraftCoordinator
import com.arabicsmart.keyboard.clip.ClipDraftRecord
import com.arabicsmart.keyboard.clip.EncryptedClipDraftStore
import com.arabicsmart.keyboard.clip.EditSnapshot
import com.arabicsmart.keyboard.clip.ClipManager
import com.arabicsmart.keyboard.clip.ClipEditLogic
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.io.File
import java.security.KeyStore
import java.security.SecureRandom
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 8.2-B2-1 — VaultManager مع Android Keystore الحقيقي وملفات حقيقية (API 29 وAPI 30 في CI).
 *
 * الجزء الأول يستعمل Pepper ومفتاح توثيق المحاولات الحقيقيين مع مفتاح جهاز بديل برمجي (لا يحتاج قفل
 * شاشة). الجزء الثاني يستعمل مفتاح الجهاز الحقيقي ويحتاج قفل شاشة آمنًا يهيّئه الاختبار عبر locksettings؛
 * وما يعتمد على «نجاح مصادقة النظام» يُتخطى بـAssume إن لم تمنح الصورة Keystore رمز مصادقة (يظهر skipped
 * ويُعدّ غير متحقق). لا اختبار هنا يعرض نافذة التأكيد أو BiometricPrompt المرئية: هذا على الهاتف.
 * الاختبارات تستعمل aliases اختبارية منفصلة، ولا تلمس aliases الإنتاج إلا اختبار فتح الشاشة (قراءة فقط).
 */
@RunWith(AndroidJUnit4::class)
class VaultManagerInstrumentedTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val random = SecureRandom()

    private val pepperAlias = "askb_test_mgr_pepper"
    private val attemptsAlias = "askb_test_mgr_attempts"
    private val deviceAlias = "askb_test_mgr_device"
    private val testPin = "135790"
    private var lockScreenSetByTest = false

    private fun pepper() = KeystoreHmacKey(pepperAlias, VaultError.PEPPER_MISSING)
    private fun attempts() = KeystoreHmacKey(attemptsAlias, VaultError.KEY_MISSING)
    private fun deviceKey(validity: Int = KeystoreDeviceKey.DEFAULT_VALIDITY_SECONDS) = KeystoreDeviceKey(deviceAlias, validity)

    /** مفتاح جهاز برمجي لاختبارات لا تحتاج قفل شاشة. */
    private class SoftDeviceProvider : DeviceKeyProvider {
        var present = false
        private var key = ByteArray(32)

        override fun exists() = present

        override fun create() {
            key = ByteArray(32).also { SecureRandom().nextBytes(it) }
            present = true
        }

        override fun delete() {
            present = false
        }

        override fun cipher(): EnvelopeCipher = object : EnvelopeCipher {
            override fun seal(aad: ByteArray, plain: ByteArray) = AesGcmEnvelopeCipher(key).seal(aad, plain)
            override fun open(aad: ByteArray, sealed: ByteArray) = AesGcmEnvelopeCipher(key).open(aad, sealed)
        }
    }

    @Before
    fun clean() {
        pepper().delete()
        attempts().delete()
        deviceKey().delete()
    }

    @After
    fun cleanUp() {
        pepper().delete()
        attempts().delete()
        deviceKey().delete()
        clearLockScreen()
    }

    // ---------------- أدوات ----------------

    private fun shell(command: String): String {
        val pfd = instrumentation.uiAutomation.executeShellCommand(command)

        return ParcelFileDescriptor.AutoCloseInputStream(pfd).use { it.readBytes().toString(Charsets.UTF_8) }
    }

    private fun requireLockScreen() {
        if (!DeviceAuth.isDeviceSecure(context)) {
            shell("locksettings set-pin $testPin")
            lockScreenSetByTest = true
        }

        assumeTrue("could not enable a secure lock screen on this emulator image", DeviceAuth.isDeviceSecure(context))
    }

    private fun clearLockScreen() {
        if (lockScreenSetByTest) {
            shell("locksettings clear --old $testPin")
            lockScreenSetByTest = false
        }
    }

    private fun authenticateOrSkip(key: KeystoreDeviceKey) {
        shell("locksettings verify --old $testPin")

        try {
            key.cipher().seal("probe".toByteArray(), ByteArray(32))
        } catch (e: VaultException) {
            assumeTrue("shell credential verification did not authorize Keystore use (${e.error})", false)
        }
    }

    private fun tempDir(): File = File(context.cacheDir, "vault-mgr-${System.nanoTime()}").also { it.mkdirs() }

    private fun manager(dir: File, device: DeviceKeyProvider, secure: () -> Boolean = { true }): VaultManager {
        val manager = VaultManager(
            dir,
            FileVaultStore(File(dir, "vault.bin")),
            FileAttemptStorage(File(dir, "attempts.bin")),
            pepper(),
            attempts(),
            device,
            secure,
            Executor { it.run() },
            { it.run() },
            SystemWallClock,
            100_000,
            random
        )
        manager.registerLockPreparation(object : VaultLockPreparation {
            override fun prepareLock(lease: VaultLockLease, completed: (Boolean) -> Unit) {
                completed(lease.isValid())
            }
        })
        return manager
    }

    private fun call(op: ((VaultOutcome) -> Unit) -> Unit): VaultOutcome {
        var result: VaultOutcome? = null

        op { result = it }

        return result!!
    }

    private fun setup(m: VaultManager, pin: String = "123456"): VaultOutcome {
        assertTrue(call { m.beginSetup(it) }.ok)

        return call { m.completeSetup(pin.toCharArray(), it) }
    }

    private fun sameVmk(a: VaultSession, b: VaultSession): Boolean {
        val fileKey = ByteArray(32).also { random.nextBytes(it) }
        val wrapped = a.keyWrapper().wrap(fileKey, "probe".toByteArray())

        return try {
            b.keyWrapper().unwrap(wrapped, "probe".toByteArray()).contentEquals(fileKey)
        } catch (e: Exception) {
            false
        }
    }

    private fun androidKeyStore(): KeyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    @Test
    fun coordinatorRestoresEncryptedDraftOnlyWithTheAuthenticatedSession() {
        val dir = tempDir()
        val device = SoftDeviceProvider()
        val m = manager(dir, device)
        assertTrue(setup(m).ok)
        val session = m.currentSession()!!
        val store = EncryptedClipDraftStore(File(dir, "clips"))
        val snapshot = EditSnapshot(77L, "original", "edited 🙂", 2, 8, true)
        val record = ClipDraftRecord.fromSnapshot(snapshot, 6L)

        store.write(record, session.keyWrapper()) { commit ->
            m.commitDraftIfCurrent(session, commit)
        }

        val coordinator = ClipDraftCoordinator(ClipManager.get(context), store, m)
        val latch = CountDownLatch(1)
        var restored: ClipDraftCoordinator.RestoreResult? = null
        coordinator.restoreEncryptedDraft(77L) {
            restored = it
            latch.countDown()
        }

        assertTrue("encrypted draft restore callback timed out", latch.await(10, TimeUnit.SECONDS))
        val found = restored as? ClipDraftCoordinator.RestoreResult.Found
        assertNotNull(found)
        assertEquals(6L, found!!.generation)
        assertEquals(snapshot.original, found.snapshot.original)
        assertEquals(snapshot.current, found.snapshot.current)
        assertEquals(snapshot.selStart, found.snapshot.selStart)
        assertEquals(snapshot.selEnd, found.snapshot.selEnd)
        assertTrue(found.snapshot.firstTapDone)
        assertFalse(found.snapshot.hadFocus)
        assertFalse(found.snapshot.imeShown)
    }


    private fun noOpEditorController(
        snapshot: EditSnapshot? = null
    ): ClipDraftCoordinator.EditorController = object : ClipDraftCoordinator.EditorController {
        override fun freezeForVaultLock(): EditSnapshot? = snapshot
        override fun resumeAfterVaultLockRejected() = Unit
        override fun clearSensitiveEditorState() = Unit
    }

    @Test
    fun coordinatorRejectsASecondEditorOwnerForTheSameClip() {
        val dir = tempDir()
        val vault = manager(dir, SoftDeviceProvider())
        val coordinator = ClipDraftCoordinator(
            ClipManager.get(context),
            EncryptedClipDraftStore(File(dir, "clips")),
            vault
        )
        val firstController = noOpEditorController()
        val secondController = noOpEditorController()

        assertTrue(coordinator.register("editor-one", 701L, firstController))
        assertFalse(coordinator.register("editor-two", 701L, secondController))
        assertFalse(coordinator.update("editor-two", EditSnapshot(701L, "o", "not-owner", 0, 0, false)))

        // إعادة ربط المرجع الضعيف للجلسة نفسها مسموحة عند إعادة إنشاء الواجهة.
        assertTrue(coordinator.register("editor-one", 701L, secondController))
    }

    @Test
    fun coordinatorAutosavesOnlyAfterTheQuietPeriod() {
        val dir = tempDir()
        val vault = manager(dir, SoftDeviceProvider())
        assertTrue(setup(vault).ok)
        val store = EncryptedClipDraftStore(File(dir, "clips"))
        val coordinator = ClipDraftCoordinator(ClipManager.get(context), store, vault)
        assertTrue(coordinator.register("quiet-session", 702L, noOpEditorController()))

        assertTrue(
            coordinator.update(
                "quiet-session",
                EditSnapshot(702L, "original", "quiet-period", 2, 7, true)
            )
        )

        Thread.sleep(450L)
        assertFalse("autosave ran before the one-second quiet period", store.hasDraft(702L))

        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8)
        while (!store.hasDraft(702L) && System.nanoTime() < deadline) {
            Thread.sleep(40L)
        }
        assertTrue("autosave did not commit after the quiet period", store.hasDraft(702L))
        val saved = store.read(702L, vault.currentSession()!!.keyWrapper())!!
        assertEquals(1L, saved.generation)
        assertEquals("quiet-period", saved.current)
        assertEquals(2, saved.selStart)
        assertEquals(7, saved.selEnd)
    }


    @Test
    fun coordinatorAutosavesDuringContinuousInputAtTheFiveSecondTarget() {
        val dir = tempDir()
        val vault = manager(dir, SoftDeviceProvider())
        assertTrue(setup(vault).ok)
        val store = EncryptedClipDraftStore(File(dir, "clips"))
        val coordinator = ClipDraftCoordinator(ClipManager.get(context), store, vault)
        assertTrue(coordinator.register("continuous-session", 705L, noOpEditorController()))

        val startedAt = android.os.SystemClock.elapsedRealtime()
        val deadline = startedAt + 8_500L
        var updateIndex = 0
        var firstCommitAt = -1L

        // لا توجد فترة سكون هنا: يستمر تحديث المسودة كل 300ms طوال الاختبار.
        while (android.os.SystemClock.elapsedRealtime() < deadline) {
            val text = "continuous-$updateIndex"
            assertTrue(
                coordinator.update(
                    "continuous-session",
                    EditSnapshot(705L, "original", text, 0, text.length, true)
                )
            )
            if (firstCommitAt < 0L && store.hasDraft(705L)) {
                firstCommitAt = android.os.SystemClock.elapsedRealtime() - startedAt
            }
            updateIndex++
            Thread.sleep(300L)
        }

        assertTrue(
            "continuous edits never produced an autosave before typing stopped",
            firstCommitAt >= 0L
        )
        assertTrue(
            "the continuous-edit autosave missed the five-second target by too much: ${firstCommitAt}ms",
            firstCommitAt <= 7_000L
        )

        val flushed = CountDownLatch(1)
        val flushSucceeded = AtomicBoolean(false)
        coordinator.flush("continuous-session") {
            flushSucceeded.set(it)
            flushed.countDown()
        }
        assertTrue("final continuous-edit flush timed out", flushed.await(15, TimeUnit.SECONDS))
        assertTrue(flushSucceeded.get())
        val saved = store.read(705L, vault.currentSession()!!.keyWrapper())!!
        assertEquals("continuous-${updateIndex - 1}", saved.current)
        assertEquals(saved.current.length, saved.selEnd)
    }

    @Test
    fun overlappingFlushRequestsAreSerializedAndOlderGenerationCannotWin() {
        val dir = tempDir()
        val vault = manager(dir, SoftDeviceProvider())
        assertTrue(setup(vault).ok)
        val clipManager = ClipManager.get(context)
        val store = EncryptedClipDraftStore(File(dir, "clips"))
        val coordinator = ClipDraftCoordinator(clipManager, store, vault)
        assertTrue(coordinator.register("race-session", 703L, noOpEditorController()))

        // احجز منفذ clip-io مؤقتًا حتى تصطف عمليتا flush قبل بدء الكتابة الأولى.
        val ioEntered = CountDownLatch(1)
        val releaseIo = CountDownLatch(1)
        clipManager.executeDraftIo {
            ioEntered.countDown()
            releaseIo.await(10, TimeUnit.SECONDS)
        }
        assertTrue("clip-io blocker did not start", ioEntered.await(5, TimeUnit.SECONDS))

        assertTrue(coordinator.update("race-session", EditSnapshot(703L, "o", "older", 1, 2, false)))
        val callbacks = CountDownLatch(2)
        val callbackFailed = AtomicBoolean(false)
        coordinator.flush("race-session") { ok ->
            if (!ok) callbackFailed.set(true)
            callbacks.countDown()
        }

        assertTrue(coordinator.update("race-session", EditSnapshot(703L, "o", "newer-final", 4, 9, true)))
        coordinator.flush("race-session") { ok ->
            if (!ok) callbackFailed.set(true)
            callbacks.countDown()
        }

        releaseIo.countDown()
        assertTrue("serialized flush callbacks timed out", callbacks.await(20, TimeUnit.SECONDS))
        assertFalse("a flush callback reported failure", callbackFailed.get())

        val saved = store.read(703L, vault.currentSession()!!.keyWrapper())!!
        assertEquals(2L, saved.generation)
        assertEquals("newer-final", saved.current)
        assertEquals(4, saved.selStart)
        assertEquals(9, saved.selEnd)
    }

    @Test
    fun newClipUsesTheSameEncryptedDraftCoordinatorPath() {
        val dir = tempDir()
        val vault = manager(dir, SoftDeviceProvider())
        assertTrue(setup(vault).ok)
        val store = EncryptedClipDraftStore(File(dir, "clips"))
        val coordinator = ClipDraftCoordinator(ClipManager.get(context), store, vault)
        val newClipId = ClipEditLogic.NEW_CLIP_KEY
        assertTrue(coordinator.register("new-clip-session", newClipId, noOpEditorController()))

        assertTrue(
            coordinator.update(
                "new-clip-session",
                EditSnapshot(newClipId, "", "protected new clip", 3, 7, true)
            )
        )
        val saved = CountDownLatch(1)
        val success = AtomicBoolean(false)
        coordinator.flush("new-clip-session") {
            success.set(it)
            saved.countDown()
        }

        assertTrue("NEW_CLIP encrypted flush timed out", saved.await(15, TimeUnit.SECONDS))
        assertTrue(success.get())
        val restored = store.read(newClipId, vault.currentSession()!!.keyWrapper())!!
        assertEquals("protected new clip", restored.current)
        assertEquals(3, restored.selStart)
        assertEquals(7, restored.selEnd)
    }

    @Test
    fun recreatedVaultManagerAndCoordinatorRestoreWithoutRetainedEditorState() {
        val dir = tempDir()
        val device = SoftDeviceProvider()
        val firstManager = manager(dir, device)
        assertTrue(setup(firstManager).ok)
        val firstSession = firstManager.currentSession()!!
        val store = EncryptedClipDraftStore(File(dir, "clips"))
        val snapshot = EditSnapshot(704L, "stored original", "after recreation", 5, 9, true)
        val record = ClipDraftRecord.fromSnapshot(snapshot, 12L)
        store.write(record, firstSession.keyWrapper()) { commit ->
            firstManager.commitDraftIfCurrent(firstSession, commit)
        }

        // إعادة بناء مدير الخزنة والمنسق تمثل فقدان كائنات الواجهة والجلسة القديمة.
        firstManager.lock()
        val recreatedManager = manager(dir, device)
        assertEquals(VaultPhase.LOCKED, call { recreatedManager.refresh(it) }.state.phase)
        assertTrue(call { recreatedManager.unlock("123456".toCharArray(), it) }.ok)
        val recreatedCoordinator = ClipDraftCoordinator(
            ClipManager.get(context),
            EncryptedClipDraftStore(File(dir, "clips")),
            recreatedManager
        )
        val latch = CountDownLatch(1)
        var result: ClipDraftCoordinator.RestoreResult? = null
        recreatedCoordinator.restoreEncryptedDraft(704L) {
            result = it
            latch.countDown()
        }

        assertTrue("recreated coordinator restore timed out", latch.await(10, TimeUnit.SECONDS))
        val found = result as? ClipDraftCoordinator.RestoreResult.Found
        assertNotNull(found)
        assertEquals(12L, found!!.generation)
        assertEquals("after recreation", found.snapshot.current)
        assertEquals(5, found.snapshot.selStart)
        assertEquals(9, found.snapshot.selEnd)
        assertFalse(found.snapshot.hadFocus)
        assertFalse(found.snapshot.imeShown)
    }


    @Test
    fun protectedEditorTextIsNotSerializedIntoTheActivityBundle() {
        val intent = ClipEditActivity.intent(context, ClipEditLogic.NEW_CLIP_KEY)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val activity = instrumentation.startActivitySync(intent) as ClipEditActivity
        assertNotNull(activity)
        instrumentation.waitForIdleSync()

        val secret = "protected-editor-secret"
        val protectedField = ClipEditActivity::class.java
            .getDeclaredField("protectedDraftSession").apply { isAccessible = true }
        val loadedField = ClipEditActivity::class.java
            .getDeclaredField("loaded").apply { isAccessible = true }
        val editTextField = ClipEditActivity::class.java
            .getDeclaredField("editText").apply { isAccessible = true }
        val saveState = ClipEditActivity::class.java
            .getDeclaredMethod("onSaveInstanceState", Bundle::class.java)
            .apply { isAccessible = true }

        instrumentation.runOnMainSync {
            protectedField.setBoolean(activity, true)
            loadedField.setBoolean(activity, true)
            (editTextField.get(activity) as android.widget.EditText).setText(secret)
        }

        val state = Bundle()
        instrumentation.runOnMainSync { saveState.invoke(activity, state) }

        // افحص Bundle نفسه وتمثيله المتسلسل؛ لا يكفي التأكد من غياب مفتاح بعينه.
        assertFalse(state.keySet().any { state.get(it) == secret })
        val parcel = Parcel.obtain()
        try {
            state.writeToParcel(parcel, 0)
            val bytes = parcel.marshall()
            val utf16Secret = secret.toByteArray(Charsets.UTF_16LE)
            var found = false
            for (start in 0..(bytes.size - utf16Secret.size).coerceAtLeast(-1)) {
                if (start >= 0 && utf16Secret.indices.all { bytes[start + it] == utf16Secret[it] }) {
                    found = true
                    break
                }
            }
            assertFalse("protected editor text leaked into saved Bundle bytes", found)
        } finally {
            parcel.recycle()
            instrumentation.runOnMainSync { activity.finish() }
        }
    }

    // ---------------- مفاتيح Keystore الحقيقية + ملفات حقيقية (بلا قفل شاشة) ----------------

    @Test
    fun anEmptyDeviceIsUninitializedAndNothingIsCreated() {
        val dir = tempDir()
        val outcome = call { manager(dir, SoftDeviceProvider()).refresh(it) }

        assertEquals(VaultPhase.UNINITIALIZED, outcome.state.phase)
        assertFalse(File(dir, "vault.bin").exists())
        assertFalse(pepper().exists())
        assertFalse(attempts().exists())
    }

    @Test
    fun setupCreatesTheFilesAndTheRealKeystoreKeys() {
        val dir = tempDir()
        val m = manager(dir, SoftDeviceProvider())
        val outcome = setup(m)

        assertTrue(outcome.ok)
        assertEquals(VaultPhase.UNLOCKED, outcome.state.phase)
        assertTrue(File(dir, "vault.bin").isFile)
        assertTrue(File(dir, "attempts.bin").isFile)
        assertTrue(androidKeyStore().containsAlias(pepperAlias))
        assertTrue(androidKeyStore().containsAlias(attemptsAlias))
        assertFalse(File(dir, "vault.bin").readBytes().toString(Charsets.ISO_8859_1).contains("123456"))
    }

    @Test
    fun aNewProcessStartsLockedAndWrongPinsPersistThroughTheRealKeystoreMac() {
        val dir = tempDir()
        val device = SoftDeviceProvider()
        val first = manager(dir, device)

        setup(first)

        val restarted = manager(dir, device)

        assertEquals(VaultPhase.LOCKED, call { restarted.refresh(it) }.state.phase)
        assertNull(restarted.currentSession())

        repeat(3) {
            assertEquals(VaultError.WRONG_PIN, call { restarted.unlock("000000".toCharArray(), it) }.error)
        }

        val again = manager(dir, device)

        assertEquals(VaultError.LOCKED_OUT, call { again.unlock("123456".toCharArray(), it) }.error)
        assertNull(again.currentSession())
    }

    @Test
    fun lockingClosesTheSessionForGood() {
        val dir = tempDir()
        val m = manager(dir, SoftDeviceProvider())

        setup(m)

        val session = m.currentSession()!!

        m.lock()

        assertFalse(session.isOpen)
        assertNull(m.currentSession())
    }

    @Test
    fun changingThePinKeepsTheVmkWithRealKeys() {
        val dir = tempDir()
        val device = SoftDeviceProvider()
        val m = manager(dir, device)

        setup(m)

        val original = m.currentSession()!!

        assertEquals(VaultError.WRONG_PIN, call { m.changePin("000000".toCharArray(), "654321".toCharArray(), it) }.error)
        assertTrue(call { m.changePin("123456".toCharArray(), "654321".toCharArray(), it) }.ok)

        val reopened = manager(dir, device)

        assertTrue(call { reopened.unlock("654321".toCharArray(), it) }.ok)
        assertTrue(sameVmk(original, reopened.currentSession()!!))
    }

    @Test
    fun aLostRealPepperIsAFaultAndIsNeverRecreatedByUnlockOrSetup() {
        val dir = tempDir()
        val device = SoftDeviceProvider()
        val m = manager(dir, device)

        setup(m)
        pepper().delete()

        val restarted = manager(dir, device)
        val state = call { restarted.refresh(it) }.state

        assertEquals(VaultPhase.FAULT, state.phase)
        assertEquals(VaultFault.PEPPER_MISSING, state.fault)
        assertEquals(VaultError.PEPPER_MISSING, call { restarted.unlock("123456".toCharArray(), it) }.error)
        assertEquals(VaultError.PEPPER_MISSING, call { restarted.beginSetup(it) }.error)
        assertFalse(pepper().exists())
    }

    @Test
    fun aLostRealAttemptsKeyIsAFaultAndIsNeverRecreatedByUnlock() {
        val dir = tempDir()
        val device = SoftDeviceProvider()

        setup(manager(dir, device))
        attempts().delete()

        val restarted = manager(dir, device)
        val state = call { restarted.refresh(it) }.state

        assertEquals(VaultFault.ATTEMPTS_KEY_MISSING, state.fault)
        assertEquals(VaultError.KEY_MISSING, call { restarted.unlock("123456".toCharArray(), it) }.error)
        assertFalse(attempts().exists())
    }

    @Test
    fun aRealPepperLossIsRecoveredOnlyByTheExplicitDeviceReset() {
        val dir = tempDir()
        val device = SoftDeviceProvider()
        val first = manager(dir, device)

        setup(first)

        val original = first.currentSession()!!

        pepper().delete()

        val restarted = manager(dir, device)
        val outcome = call { restarted.resetPin("999999".toCharArray(), it) }

        assertTrue(outcome.ok)
        assertTrue(pepper().exists())
        assertTrue(sameVmk(original, restarted.currentSession()!!))
    }

    @Test
    fun aCorruptRecordIsAFaultWithRealKeysAndSetupNeverReplacesIt() {
        val dir = tempDir()
        val device = SoftDeviceProvider()

        setup(manager(dir, device))

        val file = File(dir, "vault.bin")

        file.writeBytes(ByteArray(40) { 9 })

        val restarted = manager(dir, device)

        assertEquals(VaultFault.ENVELOPE_CORRUPT, call { restarted.refresh(it) }.state.fault)
        assertEquals(VaultError.ALREADY_INITIALIZED, call { restarted.beginSetup(it) }.error)
        assertArrayEquals(ByteArray(40) { 9 }, file.readBytes())
    }

    // ---------------- مفتاح الجهاز الحقيقي (يحتاج قفل شاشة آمنًا) ----------------

    @Test
    fun setupIsRefusedWithoutASecureLockScreenAndNoDeviceKeyIsCreated() {
        shell("locksettings clear --old $testPin")
        assumeTrue("this image has a secure lock screen that the test cannot clear", !DeviceAuth.isDeviceSecure(context))

        val m = manager(tempDir(), KeystoreDeviceKeyProvider(deviceKey())) { DeviceAuth.isDeviceSecure(context) }

        assertEquals(VaultError.NO_SECURE_LOCK_SCREEN, call { m.beginSetup(it) }.error)
        assertFalse(deviceKey().exists())
    }

    @Test
    fun resettingThePinThroughTheRealDeviceKeyKeepsTheVmk() {
        requireLockScreen()

        val dir = tempDir()
        val key = deviceKey()
        val m = manager(dir, KeystoreDeviceKeyProvider(key)) { DeviceAuth.isDeviceSecure(context) }

        assertTrue(call { m.beginSetup(it) }.ok)
        authenticateOrSkip(key)

        assertTrue(call { m.completeSetup("123456".toCharArray(), it) }.ok)

        val original = m.currentSession()!!
        val restarted = manager(dir, KeystoreDeviceKeyProvider(key)) { true }

        authenticateOrSkip(key)

        val outcome = call { restarted.resetPin("999999".toCharArray(), it) }

        assertTrue("reset failed: ${outcome.error}", outcome.ok)
        assertTrue(sameVmk(original, restarted.currentSession()!!))
    }

    @Test
    fun anExpiredAuthenticationWindowIsAuthRequiredNotAWrongPinAndChangesNothing() {
        requireLockScreen()

        val dir = tempDir()
        val key = deviceKey(validity = 10)
        val m = manager(dir, KeystoreDeviceKeyProvider(key)) { true }

        assertTrue(call { m.beginSetup(it) }.ok)
        authenticateOrSkip(key)

        assertTrue(call { m.completeSetup("123456".toCharArray(), it) }.ok)

        val record = File(dir, "vault.bin").readBytes()
        val restarted = manager(dir, KeystoreDeviceKeyProvider(key)) { true }

        Thread.sleep(11_500)

        val outcome = call { restarted.resetPin("999999".toCharArray(), it) }

        assertEquals(VaultError.AUTH_REQUIRED, outcome.error)
        assertEquals(VaultPhase.LOCKED, outcome.state.phase)
        assertArrayEquals(record, File(dir, "vault.bin").readBytes())
        assertTrue(call { restarted.unlock("123456".toCharArray(), it) }.ok)
    }

    @Test
    fun removingTheLockScreenLeavesThePinWorkingAndFlagsTheDeviceKey() {
        requireLockScreen()

        val dir = tempDir()
        val key = deviceKey()
        val m = manager(dir, KeystoreDeviceKeyProvider(key)) { true }

        assertTrue(call { m.beginSetup(it) }.ok)
        authenticateOrSkip(key)
        assertTrue(call { m.completeSetup("123456".toCharArray(), it) }.ok)

        shell("locksettings clear --old $testPin")
        lockScreenSetByTest = false
        assumeTrue("the lock screen could not be removed on this image", !DeviceAuth.isDeviceSecure(context))

        val restarted = manager(dir, KeystoreDeviceKeyProvider(key)) { true }
        val state = call { restarted.refresh(it) }.state

        // يختلف السلوك بين الإصدارات: مفتاح محذوف أو مُبطل؛ في الحالتين الرقم يعمل ولا يُنشأ مفتاح بديل.
        assertTrue(state.fault == VaultFault.DEVICE_KEY_MISSING || state.fault == VaultFault.NONE)
        assertTrue(call { restarted.unlock("123456".toCharArray(), it) }.ok)

        val reset = call { restarted.resetPin("999999".toCharArray(), it) }

        // لا يُنشأ مفتاح جهاز بديل بصمت: الإعادة تفشل بنوع مميز (مفقود أو مُبطل).
        assertNotNull(reset.error)
        assertTrue(reset.error == VaultError.KEY_MISSING || reset.error == VaultError.KEY_INVALIDATED)
    }

    // ---------------- الشاشة (فتح دون إنشاء أي شيء) ----------------

    @Test
    fun theProtectionScreenOpensWithoutCreatingAnyVaultFileOrKey() {
        val dir = VaultPaths.dir(context)
        val existedBefore = VaultPaths.vaultFile(dir).exists()
        val pepperBefore = KeystoreHmacKey.pepper().exists()

        val intent = Intent(context, ProtectionActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val activity = instrumentation.startActivitySync(intent)

        assertNotNull(activity)

        instrumentation.waitForIdleSync()

        assertFalse(activity.isFinishing)
        assertEquals(existedBefore, VaultPaths.vaultFile(dir).exists())
        assertEquals(pepperBefore, KeystoreHmacKey.pepper().exists())

        instrumentation.runOnMainSync { activity.finish() }
    }
}
