package com.arabicsmart.keyboard.vault

import android.content.Context
import android.content.Intent
import android.os.ParcelFileDescriptor
import android.os.Bundle
import android.os.Parcel
import android.os.Looper
import android.os.Handler
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.arabicsmart.keyboard.settings.ProtectionActivity
import com.arabicsmart.keyboard.settings.ClipEditActivity
import com.arabicsmart.keyboard.clip.ClipDekEnvelope
import com.arabicsmart.keyboard.clip.ClipDekPinRotationCoordinator
import com.arabicsmart.keyboard.clip.ClipDekRotationGate
import com.arabicsmart.keyboard.clip.SqliteClipStorage
import com.arabicsmart.keyboard.clip.ClipDraftCoordinator
import com.arabicsmart.keyboard.clip.ClipDraftRecord
import com.arabicsmart.keyboard.clip.ClipDraftStore
import com.arabicsmart.keyboard.clip.ClipPaths
import com.arabicsmart.keyboard.clip.EncryptedClipDraftStore
import com.arabicsmart.keyboard.clip.EditSnapshot
import com.arabicsmart.keyboard.clip.ClipManager
import com.arabicsmart.keyboard.clip.ClipEditLogic
import com.arabicsmart.keyboard.crypto.KeyWrapper
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.io.File
import java.security.KeyStore
import java.security.SecureRandom
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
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
    private val recoveryAlias = "askb_test_mgr_clip_dek_recovery"
    private val testPin = "135790"
    private var lockScreenSetByTest = false

    private fun pepper() = KeystoreHmacKey(pepperAlias, VaultError.PEPPER_MISSING)
    private fun attempts() = KeystoreHmacKey(attemptsAlias, VaultError.KEY_MISSING)
    private fun deviceKey(validity: Int = KeystoreDeviceKey.DEFAULT_VALIDITY_SECONDS) = KeystoreDeviceKey(deviceAlias, validity)

    private fun recoveryKey() = KeystoreClipDekRecoveryKey(recoveryAlias)

    private fun requireLockScreenStrict() {
        if (!DeviceAuth.isDeviceSecure(context)) {
            shell("locksettings set-pin $testPin")
            lockScreenSetByTest = true
        }
        assertTrue("a secure lock screen is required for DEK recovery rotation", DeviceAuth.isDeviceSecure(context))
    }

    private fun authenticateStrict() {
        shell("locksettings verify --old $testPin")
    }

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
        recoveryKey().delete()
    }

    @After
    fun cleanUp() {
        pepper().delete()
        attempts().delete()
        deviceKey().delete()
        recoveryKey().delete()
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

    private fun manager(
        dir: File,
        device: DeviceKeyProvider,
        secure: () -> Boolean = { true },
        executor: Executor = Executor { it.run() }
    ): VaultManager {
        val manager = VaultManager(
            dir,
            FileVaultStore(File(dir, "vault.bin")),
            FileAttemptStorage(File(dir, "attempts.bin")),
            pepper(),
            attempts(),
            device,
            secure,
            executor,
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



    private fun uniqueMigrationClipId(): Long =
        (System.nanoTime() and Long.MAX_VALUE).coerceAtLeast(1L)

    private fun appLegacyDraftDir(): File =
        File(ClipPaths.root(context), "drafts").also { assertTrue(it.isDirectory || it.mkdirs()) }

    private fun createLegacySource(
        clipId: Long,
        extension: String,
        snapshot: EditSnapshot
    ): File {
        require(extension == "bin" || extension == "tmp")
        val staging = tempDir()
        try {
            ClipDraftStore(staging).write(snapshot)
            val generated = File(staging, "draft_$clipId.bin")
            assertTrue("legacy staging source was not created", generated.isFile)
            val target = File(appLegacyDraftDir(), "draft_$clipId.$extension")
            generated.copyTo(target, overwrite = true)
            return target
        } finally {
            staging.deleteRecursively()
        }
    }

    private fun migrationRecoveryId(file: File): Long {
        val identity = "${file.name}:${file.length()}".toByteArray(Charsets.UTF_8)
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(identity)
        val unsigned = java.nio.ByteBuffer.wrap(digest, 0, java.lang.Long.BYTES).long and Long.MAX_VALUE
        return Long.MIN_VALUE + 1L + unsigned.coerceAtMost(Long.MAX_VALUE - 1L)
    }

    private fun awaitMigrationReady(coordinator: ClipDraftCoordinator): Boolean {
        val completed = CountDownLatch(1)
        val ready = AtomicBoolean(false)
        coordinator.awaitMigrationReady {
            ready.set(it)
            completed.countDown()
        }
        assertTrue("migration readiness callback timed out", completed.await(30, TimeUnit.SECONDS))
        return ready.get()
    }

    private fun unlockExistingVault(vault: VaultManager) {
        assertEquals(VaultPhase.LOCKED, call { vault.refresh(it) }.state.phase)
        assertTrue(call { vault.unlock("123456".toCharArray(), it) }.ok)
    }

    private fun encryptedDraftRoot(): File = ClipPaths.root(context)

    private fun deleteMigrationArtifacts(clipIds: Collection<Long>, recoveryIds: Collection<Long> = emptyList()) {
        clipIds.forEach { File(File(encryptedDraftRoot(), "drafts_enc"), "draft_$it.enc").delete() }
        recoveryIds.forEach { id ->
            File(File(File(encryptedDraftRoot(), "drafts_enc"), "recovery"), "draft_$id.enc").delete()
            File(File(File(encryptedDraftRoot(), "drafts_enc"), "recovery"), "legacy_raw_$id.enc").delete()
        }
    }

    private fun hexBytes(bytes: ByteArray): String =
        bytes.joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }

    private class RecordingEditorController(
        @Volatile var frozenSnapshot: EditSnapshot?,
        private val throwOnFreeze: Boolean = false,
        private val throwOnResume: Boolean = false,
        private val throwOnClear: Boolean = false,
        private val duringFreeze: (() -> Unit)? = null
    ) : ClipDraftCoordinator.EditorController {
        val freezeCalls = AtomicInteger()
        val resumeCalls = AtomicInteger()
        val clearCalls = AtomicInteger()
        val clearLatch = CountDownLatch(1)
        val callbacksOnMain = AtomicBoolean(true)

        private fun checkMainThread() {
            if (Looper.myLooper() != Looper.getMainLooper()) callbacksOnMain.set(false)
        }

        override fun freezeForVaultLock(): EditSnapshot? {
            checkMainThread()
            freezeCalls.incrementAndGet()
            if (throwOnFreeze) throw IllegalStateException("injected editor freeze failure")
            duringFreeze?.invoke()
            return frozenSnapshot
        }

        override fun resumeAfterVaultLockRejected() {
            checkMainThread()
            resumeCalls.incrementAndGet()
            if (throwOnResume) throw IllegalStateException("injected editor resume failure")
        }

        override fun clearSensitiveEditorState() {
            checkMainThread()
            clearCalls.incrementAndGet()
            clearLatch.countDown()
            if (throwOnClear) throw IllegalStateException("injected editor clear failure")
        }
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


    @Test
    fun migrationChoosesBinAndPreservesTmpAcrossInterruptionAndRepeatedRestart() {
        val vaultDir = tempDir()
        val device = SoftDeviceProvider()
        val firstManager = manager(vaultDir, device)
        assertTrue(setup(firstManager).ok)

        val clipId = uniqueMigrationClipId()
        val binSnapshot = EditSnapshot(clipId, "original bin", "primary from bin", 3, 8, true)
        val tmpSnapshot = EditSnapshot(clipId, "original tmp", "recovery from tmp", 2, 10, false)
        val bin = createLegacySource(clipId, "bin", binSnapshot)
        val tmp = createLegacySource(clipId, "tmp", tmpSnapshot)
        val tmpRecoveryId = migrationRecoveryId(tmp)
        val root = encryptedDraftRoot()
        val firstStore = EncryptedClipDraftStore(root)
        val firstSession = firstManager.currentSession()!!
        val mainRecord = ClipDraftRecord.fromSnapshot(binSnapshot, 1L)
        val recoveryRecord = ClipDraftRecord.fromSnapshot(tmpSnapshot, 1L)

        try {
            // نقطة انقطاع محاكية: النسختان المشفرتان تم التحقق منهما وكتبتا،
            // لكن ملفات BIN وTMP الأصلية لم تُحذف بعد.
            firstStore.write(mainRecord, firstSession.keyWrapper()) { commit ->
                firstManager.commitDraftIfCurrent(firstSession, commit)
            }
            firstStore.writeRecoveryRecord(tmpRecoveryId, recoveryRecord, firstSession.keyWrapper()) { commit ->
                firstManager.commitDraftIfCurrent(firstSession, commit)
            }

            firstManager.lock()
            val secondManager = manager(vaultDir, device)
            unlockExistingVault(secondManager)
            val secondStore = EncryptedClipDraftStore(root)
            val secondCoordinator = ClipDraftCoordinator(ClipManager.get(context), secondStore, secondManager)

            assertTrue("migration did not resume after authenticated manager recreation", awaitMigrationReady(secondCoordinator))
            assertEquals(mainRecord, secondStore.read(clipId, secondManager.currentSession()!!.keyWrapper()))
            assertEquals(
                recoveryRecord,
                secondStore.readRecoveryRecord(tmpRecoveryId, clipId, secondManager.currentSession()!!.keyWrapper())
            )
            assertFalse("BIN source remained after verified migration", bin.exists())
            assertFalse("TMP source remained after verified migration", tmp.exists())

            secondManager.lock()
            val thirdManager = manager(vaultDir, device)
            unlockExistingVault(thirdManager)
            val thirdStore = EncryptedClipDraftStore(root)
            val thirdCoordinator = ClipDraftCoordinator(ClipManager.get(context), thirdStore, thirdManager)

            assertTrue("repeated migration was not idempotently ready", awaitMigrationReady(thirdCoordinator))
            assertEquals(mainRecord, thirdStore.read(clipId, thirdManager.currentSession()!!.keyWrapper()))
            assertEquals(
                recoveryRecord,
                thirdStore.readRecoveryRecord(tmpRecoveryId, clipId, thirdManager.currentSession()!!.keyWrapper())
            )
            val duplicateRecoveryFiles = thirdStore.listRecoveryFiles().filter { it.name == "draft_$tmpRecoveryId.enc" }
            assertEquals("repeated migration created duplicate TMP recovery records", 1, duplicateRecoveryFiles.size)
        } finally {
            bin.delete()
            tmp.delete()
            deleteMigrationArtifacts(listOf(clipId), listOf(tmpRecoveryId))
        }
    }

    @Test
    fun tmpOnlyLegacyDraftIsPromotedToTheEncryptedPrimaryDraft() {
        val vaultDir = tempDir()
        val vault = manager(vaultDir, SoftDeviceProvider())
        assertTrue(setup(vault).ok)
        val clipId = uniqueMigrationClipId()
        val snapshot = EditSnapshot(clipId, "before", "restored from tmp", 4, 8, true)
        val tmp = createLegacySource(clipId, "tmp", snapshot)
        val coordinator = ClipDraftCoordinator(
            ClipManager.get(context),
            EncryptedClipDraftStore(encryptedDraftRoot()),
            vault
        )

        try {
            assertTrue(awaitMigrationReady(coordinator))
            val restored = EncryptedClipDraftStore(encryptedDraftRoot())
                .read(clipId, vault.currentSession()!!.keyWrapper())
            assertNotNull("TMP-only source was not published as the primary draft", restored)
            assertEquals(snapshot.original, restored!!.original)
            assertEquals(snapshot.current, restored.current)
            assertEquals(snapshot.selStart, restored.selStart)
            assertEquals(snapshot.selEnd, restored.selEnd)
            assertFalse(tmp.exists())
        } finally {
            tmp.delete()
            deleteMigrationArtifacts(listOf(clipId))
        }
    }

    @Test
    fun corruptLegacyDraftIsPreservedAsVerifiedEncryptedRawRecovery() {
        val vaultDir = tempDir()
        val vault = manager(vaultDir, SoftDeviceProvider())
        assertTrue(setup(vault).ok)
        val clipId = uniqueMigrationClipId()
        val source = File(appLegacyDraftDir(), "draft_$clipId.bin")
        val rawBytes = byteArrayOf(0x41, 0x53, 0x4B, 0x44, 0x01, 0x00, 0x7F, 0x55, 0x22)
        source.writeBytes(rawBytes)
        val recoveryId = migrationRecoveryId(source)
        val coordinator = ClipDraftCoordinator(
            ClipManager.get(context),
            EncryptedClipDraftStore(encryptedDraftRoot()),
            vault
        )

        try {
            assertTrue(awaitMigrationReady(coordinator))
            assertFalse("corrupt plaintext source was not removed after encrypted verification", source.exists())
            val recoveryFile = File(
                File(File(encryptedDraftRoot(), "drafts_enc"), "recovery"),
                "legacy_raw_$recoveryId.enc"
            )
            assertTrue("raw encrypted recovery file was not created", recoveryFile.isFile)
            val recovered = EncryptedClipDraftStore(encryptedDraftRoot())
                .openRawRecovery(recoveryId, clipId, vault.currentSession()!!.keyWrapper())
                .use { it.readBytes() }
            assertArrayEquals("raw recovery bytes changed during encryption/decryption", rawBytes, recovered)
        } finally {
            source.delete()
            deleteMigrationArtifacts(emptyList(), listOf(recoveryId))
        }
    }

    @Test
    fun migrationDoesNotBecomeReadyWhenLegacySourceDeletionIsRefused() {
        val vaultDir = tempDir()
        val vault = manager(vaultDir, SoftDeviceProvider())
        assertTrue(setup(vault).ok)
        val clipId = uniqueMigrationClipId()
        val outside = File(tempDir(), "outside-legacy-source.bin").apply {
            writeBytes(byteArrayOf(0x41, 0x53, 0x4B, 0x44, 0x7F))
        }
        val source = File(appLegacyDraftDir(), "draft_$clipId.bin")
        java.nio.file.Files.createSymbolicLink(source.toPath(), outside.toPath())
        val recoveryId = migrationRecoveryId(source)
        val coordinator = ClipDraftCoordinator(
            ClipManager.get(context),
            EncryptedClipDraftStore(encryptedDraftRoot()),
            vault
        )

        try {
            assertFalse("migration must fail closed when the old source cannot be removed", awaitMigrationReady(coordinator))
            assertTrue("refused legacy source should remain for a safe retry", source.exists())
            assertFalse(coordinator.isMigrationReady())
            assertFalse(coordinator.canCleanOrphanDrafts())

            val recovered = EncryptedClipDraftStore(encryptedDraftRoot())
                .openRawRecovery(recoveryId, clipId, vault.currentSession()!!.keyWrapper())
                .use { it.readBytes() }
            assertArrayEquals(outside.readBytes(), recovered)
        } finally {
            java.nio.file.Files.deleteIfExists(source.toPath())
            outside.delete()
            deleteMigrationArtifacts(emptyList(), listOf(recoveryId))
        }
    }


    @Test
    fun migrationDoesNotBecomeReadyWhenFilesystemRefusesLegacySourceDeletion() {
        val vaultDir = tempDir()
        val vault = manager(vaultDir, SoftDeviceProvider())
        assertTrue(setup(vault).ok)
        val clipId = uniqueMigrationClipId()
        val snapshot = EditSnapshot(clipId, "original", "verified before delete", 2, 9, true)
        val legacyDir = appLegacyDraftDir()
        val source = createLegacySource(clipId, "bin", snapshot)
        val encryptedStore = EncryptedClipDraftStore(encryptedDraftRoot())
        val coordinator = ClipDraftCoordinator(ClipManager.get(context), encryptedStore, vault)

        try {
            // اجعل مجلد المصدر للقراءة والتنفيذ فقط؛ يستطيع الترحيل قراءة BIN وكتابة النسخة
            // المشفرة في مجلدها المنفصل، لكن unlink للمصدر يجب أن يفشل فعليًا.
            assertTrue("could not change legacy directory permissions", legacyDir.setWritable(false, false))
            assertFalse("legacy directory unexpectedly remained writable", legacyDir.canWrite())

            assertFalse(
                "migration must remain not-ready after the filesystem rejects source deletion",
                awaitMigrationReady(coordinator)
            )
            assertTrue("failed source deletion should leave the legacy BIN for retry", source.exists())
            assertFalse(coordinator.isMigrationReady())
            assertFalse(coordinator.canCleanOrphanDrafts())

            val verified = encryptedStore.read(clipId, vault.currentSession()!!.keyWrapper())
            assertNotNull("encrypted primary should already be verified before deletion is attempted", verified)
            assertEquals(snapshot.current, verified!!.current)
        } finally {
            legacyDir.setWritable(true, false)
            source.delete()
            deleteMigrationArtifacts(listOf(clipId))
        }
    }

    @Test
    fun orphanDraftCleanupGateRemainsClosedWhileVaultIsLocked() {
        val vaultDir = tempDir()
        val vault = manager(vaultDir, SoftDeviceProvider())
        assertTrue(setup(vault).ok)
        val coordinator = ClipDraftCoordinator(
            ClipManager.get(context),
            EncryptedClipDraftStore(encryptedDraftRoot()),
            vault
        )

        assertFalse("configured vault must not authorize cleanup before migration", coordinator.canCleanOrphanDrafts())
        assertTrue("empty migration did not reach ready state", awaitMigrationReady(coordinator))
        assertTrue(coordinator.canCleanOrphanDrafts())

        vault.lock()
        assertFalse("locked vault must never authorize orphan cleanup", coordinator.canCleanOrphanDrafts())
    }

    @Test
    fun abandonedEncryptedTempIsReconciledAfterAuthenticatedManagerRecreation() {
        val vaultDir = tempDir()
        val device = SoftDeviceProvider()
        val firstManager = manager(vaultDir, device)
        assertTrue(setup(firstManager).ok)
        val clipId = uniqueMigrationClipId()
        val generation = 4L
        val snapshot = EditSnapshot(clipId, "original", "keep final draft", 5, 10, true)
        val record = ClipDraftRecord.fromSnapshot(snapshot, generation)
        val firstSession = firstManager.currentSession()!!
        val root = encryptedDraftRoot()
        val firstStore = EncryptedClipDraftStore(root)
        val commitGate: ((() -> Unit) -> Boolean) = { commit ->
            firstManager.commitDraftIfCurrent(firstSession, commit)
        }
        val tempFile = try {
            firstStore.write(record, firstSession.keyWrapper(), commitGate)
            val final = File(File(root, "drafts_enc"), "draft_$clipId.enc")
            val bytes = final.readBytes()
            assertTrue("encrypted header unexpectedly short", bytes.size >= 46)
            val fileIdHex = hexBytes(bytes.copyOfRange(30, 46))
            File(File(root, "drafts_enc_tmp"), "draft_${clipId}_${generation}_$fileIdHex.tmp")
                .also { it.writeBytes(bytes) }
        } catch (error: Exception) {
            deleteMigrationArtifacts(listOf(clipId))
            throw error
        }

        try {
            assertTrue(tempFile.isFile)
            firstManager.lock()
            val secondManager = manager(vaultDir, device)
            unlockExistingVault(secondManager)
            val restartedStore = EncryptedClipDraftStore(root)
            val coordinator = ClipDraftCoordinator(ClipManager.get(context), restartedStore, secondManager)

            assertTrue("post-restart encrypted temp reconciliation failed", awaitMigrationReady(coordinator))
            assertFalse("abandoned temp file was not removed", tempFile.exists())
            assertTrue(
                "verified orphan temp was not moved into recovery",
                File(File(File(root, "drafts_enc"), "recovery"), tempFile.name + ".recovered").isFile
            )
            assertFalse(restartedStore.hasPendingTemps())
            assertEquals(record, restartedStore.read(clipId, secondManager.currentSession()!!.keyWrapper()))
        } finally {
            tempFile.delete()
            File(File(File(root, "drafts_enc"), "recovery"), tempFile.name + ".recovered").delete()
            deleteMigrationArtifacts(listOf(clipId))
        }
    }


    @Test
    fun naturalLockFreezesMultipleEditorsVerifiesDraftsAndClearsEachEditorOnMain() {
        val vaultDir = tempDir()
        val vault = manager(vaultDir, SoftDeviceProvider())
        assertTrue(setup(vault).ok)
        val encryptedRoot = tempDir()
        val store = EncryptedClipDraftStore(encryptedRoot)
        val coordinator = ClipDraftCoordinator(ClipManager.get(context), store, vault)
        assertTrue("migration must be ready before a protected editor is registered", awaitMigrationReady(coordinator))

        val firstId = uniqueMigrationClipId()
        val secondId = uniqueMigrationClipId()
        val firstSaved = EditSnapshot(firstId, "first original", "first draft", 1, 6, false)
        val secondSaved = EditSnapshot(secondId, "second original", "second draft", 2, 7, true)
        // يتعطل المحرر الأول أثناء المسح؛ يجب أن يستمر التنظيف إلى المحرر الثاني.
        val firstController = RecordingEditorController(firstSaved, throwOnClear = true)
        val secondController = RecordingEditorController(secondSaved)

        assertTrue(coordinator.register("lock-first", firstId, firstController))
        assertTrue(coordinator.register("lock-second", secondId, secondController))
        assertTrue(coordinator.update("lock-first", firstSaved))
        assertTrue(coordinator.update("lock-second", secondSaved))
        vault.registerLockPreparation(coordinator)
        vault.addLockListener { coordinator.onVaultLocked() }
        val originalSession = vault.currentSession()!!

        val completed = CountDownLatch(1)
        var outcome: VaultOutcome? = null
        vault.lock {
            outcome = it
            completed.countDown()
        }

        try {
            assertTrue("natural vault lock timed out", completed.await(30, TimeUnit.SECONDS))
            assertTrue("natural lock was rejected: ${outcome?.error}", outcome!!.ok)
            assertFalse(originalSession.isOpen)
            assertNull(vault.currentSession())
            assertEquals(1, firstController.freezeCalls.get())
            assertEquals(1, secondController.freezeCalls.get())
            assertTrue(firstController.clearLatch.await(10, TimeUnit.SECONDS))
            assertTrue(secondController.clearLatch.await(10, TimeUnit.SECONDS))
            assertEquals(1, firstController.clearCalls.get())
            assertEquals(1, secondController.clearCalls.get())
            assertTrue("editor freeze/resume/clear callbacks must run on Main", firstController.callbacksOnMain.get())
            assertTrue("editor clear exception must not prevent other callbacks", secondController.callbacksOnMain.get())

            assertTrue(call { vault.unlock("123456".toCharArray(), it) }.ok)
            val wrapper = vault.currentSession()!!.keyWrapper()
            val firstRestored = store.read(firstId, wrapper)
            val secondRestored = store.read(secondId, wrapper)
            assertNotNull(firstRestored)
            assertNotNull(secondRestored)
            assertEquals(firstSaved.current, firstRestored!!.current)
            assertEquals(firstSaved.selStart, firstRestored.selStart)
            assertEquals(firstSaved.selEnd, firstRestored.selEnd)
            assertEquals(secondSaved.current, secondRestored!!.current)
            assertEquals(secondSaved.selStart, secondRestored.selStart)
            assertEquals(secondSaved.selEnd, secondRestored.selEnd)
        } finally {
            encryptedRoot.deleteRecursively()
        }
    }

    @Test
    fun nullOrThrowingEditorFreezeRejectsNaturalLockAndResumesAllEditorsEvenWhenOneResumeThrows() {
        val vaultDir = tempDir()
        val vault = manager(vaultDir, SoftDeviceProvider())
        assertTrue(setup(vault).ok)
        val root = tempDir()
        val coordinator = ClipDraftCoordinator(ClipManager.get(context), EncryptedClipDraftStore(root), vault)
        assertTrue(awaitMigrationReady(coordinator))

        val firstId = uniqueMigrationClipId()
        val secondId = uniqueMigrationClipId()
        val thirdId = uniqueMigrationClipId()
        val firstSnapshot = EditSnapshot(firstId, "o1", "first", 0, 5, false)
        val secondSnapshot = EditSnapshot(secondId, "o2", "second", 0, 6, false)
        val thirdSnapshot = EditSnapshot(thirdId, "o3", "third", 0, 5, false)
        val first = RecordingEditorController(firstSnapshot, throwOnResume = true)
        val second = RecordingEditorController(secondSnapshot, throwOnFreeze = true)
        val third = RecordingEditorController(thirdSnapshot)

        assertTrue(coordinator.register("freeze-first", firstId, first))
        assertTrue(coordinator.register("freeze-second", secondId, second))
        assertTrue(coordinator.register("freeze-third", thirdId, third))
        assertTrue(coordinator.update("freeze-first", firstSnapshot))
        assertTrue(coordinator.update("freeze-second", secondSnapshot))
        assertTrue(coordinator.update("freeze-third", thirdSnapshot))
        vault.registerLockPreparation(coordinator)
        val session = vault.currentSession()!!

        val completed = CountDownLatch(1)
        var outcome: VaultOutcome? = null
        vault.lock {
            outcome = it
            completed.countDown()
        }

        try {
            assertTrue("failed natural lock callback timed out", completed.await(20, TimeUnit.SECONDS))
            assertEquals(VaultError.LOCK_PREPARATION_FAILED, outcome?.error)
            assertSame(session, vault.currentSession())
            assertTrue(session.isOpen)
            assertEquals(1, first.resumeCalls.get())
            assertEquals(1, second.resumeCalls.get())
            assertEquals(1, third.resumeCalls.get())
            assertTrue(first.callbacksOnMain.get())
            assertTrue(second.callbacksOnMain.get())
            assertTrue(third.callbacksOnMain.get())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun encryptedWriteFailureDuringNaturalLockPreservesSessionAndResumesEditor() {
        val vaultDir = tempDir()
        val vault = manager(vaultDir, SoftDeviceProvider())
        assertTrue(setup(vault).ok)
        val root = tempDir()
        val store = EncryptedClipDraftStore(root)
        val coordinator = ClipDraftCoordinator(ClipManager.get(context), store, vault)
        assertTrue(awaitMigrationReady(coordinator))

        val clipId = uniqueMigrationClipId()
        val snapshot = EditSnapshot(clipId, "original", "must remain in editor on failure", 1, 12, true)
        val controller = RecordingEditorController(snapshot)
        assertTrue(coordinator.register("write-failure", clipId, controller))
        assertTrue(coordinator.update("write-failure", snapshot))
        vault.registerLockPreparation(coordinator)
        val session = vault.currentSession()!!

        val encryptedDir = File(root, "drafts_enc")
        assertTrue(encryptedDir.deleteRecursively())
        encryptedDir.writeBytes(byteArrayOf(0x41, 0x53, 0x4B, 0x44))

        val completed = CountDownLatch(1)
        var outcome: VaultOutcome? = null
        vault.lock {
            outcome = it
            completed.countDown()
        }

        try {
            assertTrue("write failure lock callback timed out", completed.await(20, TimeUnit.SECONDS))
            assertEquals(VaultError.LOCK_PREPARATION_FAILED, outcome?.error)
            assertSame(session, vault.currentSession())
            assertTrue(session.isOpen)
            assertEquals(1, controller.resumeCalls.get())
            assertTrue(controller.callbacksOnMain.get())
        } finally {
            root.deleteRecursively()
        }
    }


    @Test
    fun naturalLockClosesRegistrationAndUpdateGateBeforeFreezingEditors() {
        val vaultDir = tempDir()
        val vault = manager(vaultDir, SoftDeviceProvider())
        assertTrue(setup(vault).ok)
        val root = tempDir()
        val store = EncryptedClipDraftStore(root)
        val coordinator = ClipDraftCoordinator(ClipManager.get(context), store, vault)
        assertTrue(awaitMigrationReady(coordinator))

        val clipId = uniqueMigrationClipId()
        val lateClipId = uniqueMigrationClipId()
        val snapshot = EditSnapshot(clipId, "original", "captured before freeze", 2, 8, true)
        val attemptedRegistration = AtomicBoolean(true)
        val attemptedUpdate = AtomicBoolean(true)
        val lateController = RecordingEditorController(
            EditSnapshot(lateClipId, "late original", "must not register", 0, 4, false)
        )
        val controller = RecordingEditorController(snapshot, duringFreeze = {
            attemptedRegistration.set(
                coordinator.register("late-editor-during-lock", lateClipId, lateController)
            )
            attemptedUpdate.set(
                coordinator.update(
                    "primary-editor-during-lock",
                    EditSnapshot(
                        clipId = snapshot.clipId,
                        original = snapshot.original,
                        current = "must not overwrite frozen snapshot",
                        selStart = snapshot.selStart,
                        selEnd = snapshot.selEnd,
                        firstTapDone = snapshot.firstTapDone,
                        hadFocus = snapshot.hadFocus,
                        imeShown = snapshot.imeShown
                    )
                )
            )
        })

        assertTrue(coordinator.register("primary-editor-during-lock", clipId, controller))
        assertTrue(coordinator.update("primary-editor-during-lock", snapshot))
        vault.registerLockPreparation(coordinator)
        vault.addLockListener { coordinator.onVaultLocked() }
        val completed = CountDownLatch(1)
        var outcome: VaultOutcome? = null
        vault.lock {
            outcome = it
            completed.countDown()
        }

        try {
            assertTrue("natural lock callback timed out", completed.await(20, TimeUnit.SECONDS))
            assertTrue("natural lock unexpectedly failed: ${outcome?.error}", outcome!!.ok)
            assertFalse("new editor registration entered during lock preparation", attemptedRegistration.get())
            assertFalse("draft update entered during lock preparation", attemptedUpdate.get())
            assertEquals(1, controller.freezeCalls.get())
            assertTrue(controller.clearLatch.await(10, TimeUnit.SECONDS))
            assertTrue(call { vault.unlock("123456".toCharArray(), it) }.ok)
            val restored = store.read(clipId, vault.currentSession()!!.keyWrapper())
            assertNotNull(restored)
            assertEquals("captured before freeze", restored!!.current)
            assertEquals(2, restored.selStart)
            assertEquals(8, restored.selEnd)
            assertFalse(store.hasDraft(lateClipId))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun naturalLockRejectsNewLegacyPlaintextSourcesAndResumesEveryEditor() {
        val vaultDir = tempDir()
        val vault = manager(vaultDir, SoftDeviceProvider())
        assertTrue(setup(vault).ok)
        val root = tempDir()
        val store = EncryptedClipDraftStore(root)
        val coordinator = ClipDraftCoordinator(ClipManager.get(context), store, vault)
        assertTrue(awaitMigrationReady(coordinator))

        val clipId = uniqueMigrationClipId()
        val snapshot = EditSnapshot(clipId, "original", "keep editable on plaintext race", 1, 7, false)
        val controller = RecordingEditorController(snapshot)
        assertTrue(coordinator.register("plaintext-race", clipId, controller))
        assertTrue(coordinator.update("plaintext-race", snapshot))
        // محاكاة ظهور legacy plaintext بعد READY وقبل طلب القفل.
        val lateLegacy = createLegacySource(clipId, "bin", snapshot)
        vault.registerLockPreparation(coordinator)
        val session = vault.currentSession()!!
        val completed = CountDownLatch(1)
        var outcome: VaultOutcome? = null
        vault.lock {
            outcome = it
            completed.countDown()
        }

        try {
            assertTrue("natural lock callback timed out", completed.await(20, TimeUnit.SECONDS))
            assertEquals(VaultError.LOCK_PREPARATION_FAILED, outcome?.error)
            assertSame(session, vault.currentSession())
            assertTrue(session.isOpen)
            assertEquals(1, controller.resumeCalls.get())
            assertTrue(controller.callbacksOnMain.get())
            assertTrue("late plaintext source must remain untouched on rejected lock", lateLegacy.exists())
            val encrypted = store.read(clipId, session.keyWrapper())
            assertNotNull("verified encrypted draft should be retained despite lock rejection", encrypted)
            assertEquals(snapshot.current, encrypted!!.current)
        } finally {
            lateLegacy.delete()
            root.deleteRecursively()
        }
    }

    @Test
    fun emergencyCloseBetweenEncryptedTempVerificationAndCommitPreservesPreviousFinal() {
        val vaultDir = tempDir()
        val vault = manager(vaultDir, SoftDeviceProvider())
        assertTrue(setup(vault).ok)
        val session = vault.currentSession()!!
        val root = tempDir()
        val store = EncryptedClipDraftStore(root)
        val clipId = uniqueMigrationClipId()
        val approved = ClipDraftRecord.fromSnapshot(
            EditSnapshot(clipId, "original", "last approved final", 0, 18, false),
            1L
        )
        val pending = ClipDraftRecord.fromSnapshot(
            EditSnapshot(clipId, "original", "must not replace approved final", 0, 31, true),
            2L
        )
        store.write(approved, session.keyWrapper()) { commit ->
            vault.commitDraftIfCurrent(session, commit)
        }

        val commitGateEntered = CountDownLatch(1)
        val releaseCommitGate = CountDownLatch(1)
        val writerDone = CountDownLatch(1)
        val writerFailed = AtomicBoolean(false)
        val writer = Thread {
            try {
                store.write(pending, session.keyWrapper()) { commit ->
                    // يصل التنفيذ هنا بعد كتابة الملف المؤقت وفكّه والتحقق من كل كتل GCM حتى EOF.
                    commitGateEntered.countDown()
                    if (!releaseCommitGate.await(10, TimeUnit.SECONDS)) {
                        throw java.io.IOException("test commit gate timed out")
                    }
                    vault.commitDraftIfCurrent(session, commit)
                }
            } catch (_: Exception) {
                writerFailed.set(true)
            } finally {
                writerDone.countDown()
            }
        }

        try {
            writer.start()
            assertTrue("encrypted write did not reach its commit gate", commitGateEntered.await(10, TimeUnit.SECONDS))
            vault.emergencyClose()
            assertFalse(session.isOpen)
            assertNull(vault.currentSession())

            releaseCommitGate.countDown()
            assertTrue("encrypted writer did not finish after emergency close", writerDone.await(20, TimeUnit.SECONDS))
            assertTrue("the stale encrypted commit should have been rejected", writerFailed.get())
            assertFalse("failed stale write left an unprocessed temp file", store.hasPendingTemps())

            assertTrue(call { vault.unlock("123456".toCharArray(), it) }.ok)
            val finalRecord = store.read(clipId, vault.currentSession()!!.keyWrapper())
            assertEquals("last approved final", finalRecord!!.current)
            assertEquals(1L, finalRecord.generation)
        } finally {
            releaseCommitGate.countDown()
            if (writer.isAlive) writer.join(10_000)
            root.deleteRecursively()
        }
    }

    @Test
    fun encryptedRestoreResultQueuedBeforeEmergencyCloseCannotReturnFound() {
        val vaultDir = tempDir()
        val vault = manager(vaultDir, SoftDeviceProvider())
        assertTrue(setup(vault).ok)
        val session = vault.currentSession()!!
        val root = tempDir()
        val store = EncryptedClipDraftStore(root)
        val clipId = uniqueMigrationClipId()
        val record = ClipDraftRecord.fromSnapshot(
            EditSnapshot(clipId, "original", "async sensitive text", 0, 20, true),
            3L
        )
        store.write(record, session.keyWrapper()) { commit ->
            vault.commitDraftIfCurrent(session, commit)
        }
        val coordinator = ClipDraftCoordinator(ClipManager.get(context), store, vault)

        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val drained = CountDownLatch(1)
        val clipManager = ClipManager.get(context)
        clipManager.executeDraftIo {
            entered.countDown()
            release.await(10, TimeUnit.SECONDS)
        }
        assertTrue("clip-io blocker did not start", entered.await(5, TimeUnit.SECONDS))

        val completed = CountDownLatch(1)
        var restoreResult: ClipDraftCoordinator.RestoreResult? = null
        try {
            coordinator.restoreEncryptedDraft(clipId) {
                restoreResult = it
                completed.countDown()
            }
            vault.emergencyClose()
            assertFalse(session.isOpen)
            release.countDown()
            clipManager.executeDraftIo { drained.countDown() }
            assertTrue("clip-io queue did not drain", drained.await(20, TimeUnit.SECONDS))
            assertTrue("stale restore callback timed out", completed.await(10, TimeUnit.SECONDS))
            assertTrue(
                "a restore from an invalidated session must never return plaintext",
                restoreResult === ClipDraftCoordinator.RestoreResult.Failed
            )
        } finally {
            release.countDown()
            root.deleteRecursively()
        }
    }

    @Test
    fun emergencyCloseClearsEditorsOnMainAndRejectsAQueuedOldDraftWrite() {
        val vaultDir = tempDir()
        val vault = manager(vaultDir, SoftDeviceProvider())
        assertTrue(setup(vault).ok)
        val encryptedRoot = tempDir()
        val store = EncryptedClipDraftStore(encryptedRoot)
        val coordinator = ClipDraftCoordinator(ClipManager.get(context), store, vault)
        assertTrue(awaitMigrationReady(coordinator))

        val clipId = uniqueMigrationClipId()
        val snapshot = EditSnapshot(clipId, "original", "must never commit after emergency close", 3, 12, true)
        val controller = RecordingEditorController(snapshot)
        assertTrue(coordinator.register("emergency-session", clipId, controller))
        assertTrue(coordinator.update("emergency-session", snapshot))
        vault.addLockListener { coordinator.onVaultLocked() }

        // احجز clip-io حتى تبقى عملية الحفظ القديمة مصطفة ولم تصل إلى commit gate بعد.
        val ioEntered = CountDownLatch(1)
        val releaseIo = CountDownLatch(1)
        val queueDrained = CountDownLatch(1)
        val clipManager = ClipManager.get(context)
        clipManager.executeDraftIo {
            ioEntered.countDown()
            releaseIo.await(20, TimeUnit.SECONDS)
        }
        assertTrue("clip-io blocker did not start", ioEntered.await(5, TimeUnit.SECONDS))

        try {
            coordinator.flush("emergency-session")
            vault.emergencyClose()

            assertNull(vault.currentSession())
            assertTrue(controller.clearLatch.await(10, TimeUnit.SECONDS))
            assertEquals(1, controller.clearCalls.get())
            assertTrue("sensitive editor cleanup must run on Main", controller.callbacksOnMain.get())

            // ضع علامة بعد مهمة الحفظ في نفس الطابور، ثم تحقق من رفض commit القديم.
            releaseIo.countDown()
            clipManager.executeDraftIo { queueDrained.countDown() }
            assertTrue("clip-io queue did not drain", queueDrained.await(20, TimeUnit.SECONDS))
            assertFalse("pre-emergency encrypted draft write must not commit", store.hasDraft(clipId))
        } finally {
            releaseIo.countDown()
            encryptedRoot.deleteRecursively()
        }
    }

    @Test
    fun naturalLockWaitsForClipIoAndRejectsEditorRegistrationDuringPreparation() {
        val vaultDir = tempDir()
        val device = SoftDeviceProvider()
        val vault = manager(vaultDir, device)
        assertTrue(setup(vault).ok)
        val encryptedRoot = tempDir()
        val store = EncryptedClipDraftStore(encryptedRoot)
        val clipManager = ClipManager.get(context)
        val coordinator = ClipDraftCoordinator(clipManager, store, vault)
        assertTrue(awaitMigrationReady(coordinator))

        val clipId = uniqueMigrationClipId()
        val queuedSnapshot = EditSnapshot(clipId, "before", "old queued autosave", 1, 5, false)
        val latest = EditSnapshot(clipId, "before", "latest frozen editor value", 2, 10, true)
        val freezeStarted = CountDownLatch(1)
        val controller = RecordingEditorController(latest, duringFreeze = { freezeStarted.countDown() })
        assertTrue(coordinator.register("w3-lock-race", clipId, controller))
        assertTrue(coordinator.update("w3-lock-race", queuedSnapshot))
        vault.registerLockPreparation(coordinator)
        vault.addLockListener { coordinator.onVaultLocked() }
        val originalSession = vault.currentSession()!!

        // احجز clip-io أولًا، ثم ضع Flush عاديًا قبل عمل تحضير القفل في الطابور نفسه.
        val ioEntered = CountDownLatch(1)
        val releaseIo = CountDownLatch(1)
        clipManager.executeDraftIo {
            ioEntered.countDown()
            assertTrue("clip-io blocker timed out", releaseIo.await(20, TimeUnit.SECONDS))
        }
        assertTrue("clip-io blocker did not start", ioEntered.await(5, TimeUnit.SECONDS))
        coordinator.flush("w3-lock-race")

        val lockDone = CountDownLatch(1)
        var outcome: VaultOutcome? = null
        vault.lock {
            outcome = it
            lockDone.countDown()
        }

        try {
            assertTrue("editor was not frozen on Main", freezeStarted.await(10, TimeUnit.SECONDS))
            assertEquals(1, controller.freezeCalls.get())
            assertFalse(
                "a second editor must not register after the lock snapshot has been captured",
                coordinator.register("w3-late-editor", uniqueMigrationClipId(), noOpEditorController())
            )
            assertFalse(
                "updates must be rejected while the editor set is frozen for lock",
                coordinator.update("w3-lock-race", EditSnapshot(
                    clipId = latest.clipId,
                    original = latest.original,
                    current = "late update",
                    selStart = 0,
                    selEnd = 4,
                    firstTapDone = latest.firstTapDone,
                    hadFocus = latest.hadFocus,
                    imeShown = latest.imeShown
                ))
            )
            assertNull("public session is hidden during preparation", vault.currentSession())
            assertTrue("VMK/session must remain open until clip-io verification finishes", originalSession.isOpen)
            assertFalse("natural lock completed while clip-io was deliberately blocked", lockDone.await(150, TimeUnit.MILLISECONDS))
        } finally {
            releaseIo.countDown()
        }

        try {
            assertTrue("natural lock did not finish after clip-io drained", lockDone.await(30, TimeUnit.SECONDS))
            assertTrue("natural lock failed: ${outcome?.error}", outcome!!.ok)
            assertFalse(originalSession.isOpen)
            assertTrue(call { vault.unlock("123456".toCharArray(), it) }.ok)
            val restored = store.read(clipId, vault.currentSession()!!.keyWrapper())
            assertNotNull(restored)
            assertEquals("latest frozen editor value", restored!!.current)
            assertEquals("the frozen snapshot must advance and persist the latest generation", 2L, restored.generation)
            assertEquals(2, restored.selStart)
            assertEquals(10, restored.selEnd)
            assertFalse(store.hasPendingTemps())
        } finally {
            releaseIo.countDown()
            encryptedRoot.deleteRecursively()
        }
    }

    @Test
    fun encryptedDraftGcmReadbackFailureDoesNotCommitOrReplaceLastVerifiedDraft() {
        val vaultDir = tempDir()
        val vault = manager(vaultDir, SoftDeviceProvider())
        assertTrue(setup(vault).ok)
        val root = tempDir()
        val store = EncryptedClipDraftStore(root)
        val session = vault.currentSession()!!
        val clipId = uniqueMigrationClipId()
        val original = ClipDraftRecord.fromSnapshot(
            EditSnapshot(clipId, "original", "trusted final", 0, 12, false), 1L
        )
        val replacement = ClipDraftRecord.fromSnapshot(
            EditSnapshot(clipId, "original", "must fail GCM verification", 1, 25, true), 2L
        )
        val delegate = session.keyWrapper()
        store.write(original, delegate) { commit -> vault.commitDraftIfCurrent(session, commit) }

        val corruptedWrapper = object : KeyWrapper {
            override fun wrap(fileKey: ByteArray, aad: ByteArray): ByteArray =
                delegate.wrap(fileKey, aad)

            override fun unwrap(wrapped: ByteArray, aad: ByteArray): ByteArray =
                delegate.unwrap(wrapped, aad).also { key ->
                    key[0] = (key[0].toInt() xor 0x01).toByte()
                }
        }
        val commitReached = AtomicBoolean(false)
        var failed = false
        try {
            try {
                store.write(replacement, corruptedWrapper) {
                    commitReached.set(true)
                    true
                }
            } catch (_: Exception) {
                failed = true
            }
            assertTrue("corrupted key must fail authenticated read-back", failed)
            assertFalse("commit gate must not run before GCM verification succeeds", commitReached.get())
            assertEquals(original, store.read(clipId, session.keyWrapper()))
            assertFalse("failed verification left an unresolved temp file", store.hasPendingTemps())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun emergencyCloseDuringEncryptedWriteRejectsCommitAndPreservesPreviousFinal() {
        val vaultDir = tempDir()
        val device = SoftDeviceProvider()
        val vault = manager(vaultDir, device)
        assertTrue(setup(vault).ok)
        val root = tempDir()
        val store = EncryptedClipDraftStore(root)
        val session = vault.currentSession()!!
        val clipId = uniqueMigrationClipId()
        val trusted = ClipDraftRecord.fromSnapshot(
            EditSnapshot(clipId, "original", "last committed value", 0, 19, false), 1L
        )
        val pending = ClipDraftRecord.fromSnapshot(
            EditSnapshot(clipId, "original", "late encrypted write", 1, 20, true), 2L
        )
        store.write(trusted, session.keyWrapper()) { commit -> vault.commitDraftIfCurrent(session, commit) }

        val delegate = session.keyWrapper()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val writeDone = CountDownLatch(1)
        val writeSucceeded = AtomicBoolean(false)
        val commitAccepted = AtomicBoolean(false)
        var cachedKey: ByteArray? = null
        var cachedWrapped: ByteArray? = null
        var cachedAad: ByteArray? = null
        val inFlightWrapper = object : KeyWrapper {
            override fun wrap(fileKey: ByteArray, aad: ByteArray): ByteArray {
                val wrapped = delegate.wrap(fileKey, aad)
                cachedKey = fileKey.copyOf()
                cachedWrapped = wrapped.copyOf()
                cachedAad = aad.copyOf()
                entered.countDown()
                if (!release.await(20, TimeUnit.SECONDS)) {
                    throw java.io.IOException("test encryption gate timed out")
                }
                return wrapped
            }

            override fun unwrap(wrapped: ByteArray, aad: ByteArray): ByteArray {
                val key = cachedKey
                if (key != null && cachedWrapped?.contentEquals(wrapped) == true &&
                    cachedAad?.contentEquals(aad) == true
                ) {
                    return key.copyOf()
                }
                return delegate.unwrap(wrapped, aad)
            }
        }

        try {
            ClipManager.get(context).executeDraftIo {
                try {
                    store.write(pending, inFlightWrapper) { commit ->
                        val accepted = vault.commitDraftIfCurrent(session, commit)
                        commitAccepted.set(accepted)
                        accepted
                    }
                    writeSucceeded.set(true)
                } catch (_: Exception) {
                    writeSucceeded.set(false)
                } finally {
                    writeDone.countDown()
                }
            }

            assertTrue("encrypted write never entered its key-wrap phase", entered.await(10, TimeUnit.SECONDS))
            vault.emergencyClose()
            assertNull(vault.currentSession())
            assertFalse("emergency close must wipe the active session immediately", session.isOpen)
            release.countDown()
            assertTrue("in-flight encrypted write did not complete", writeDone.await(20, TimeUnit.SECONDS))
            assertFalse("a pre-emergency write must not finish as a committed draft", writeSucceeded.get())
            assertFalse("a pre-emergency commit must be denied by the session guard", commitAccepted.get())
            assertFalse("failed in-flight write left an active temp file", store.hasPendingTemps())

            assertTrue(call { vault.unlock("123456".toCharArray(), it) }.ok)
            assertEquals(
                "emergency close must preserve the last authenticated final",
                trusted,
                store.read(clipId, vault.currentSession()!!.keyWrapper())
            )
        } finally {
            release.countDown()
            cachedKey?.fill(0)
            cachedWrapped?.fill(0)
            cachedAad?.fill(0)
            root.deleteRecursively()
        }
    }

    @Test
    fun encryptedRestoreQueuedBeforeNaturalLockCannotReturnAStaleFoundResult() {
        val vaultDir = tempDir()
        val vault = manager(vaultDir, SoftDeviceProvider())
        assertTrue(setup(vault).ok)
        val root = tempDir()
        val store = EncryptedClipDraftStore(root)
        val clipManager = ClipManager.get(context)
        val coordinator = ClipDraftCoordinator(clipManager, store, vault)
        assertTrue(awaitMigrationReady(coordinator))
        val session = vault.currentSession()!!
        val clipId = uniqueMigrationClipId()
        val record = ClipDraftRecord.fromSnapshot(
            EditSnapshot(clipId, "before", "do not resurrect after lock", 0, 27, true), 1L
        )
        store.write(record, session.keyWrapper()) { commit ->
            vault.commitDraftIfCurrent(session, commit)
        }

        val ioEntered = CountDownLatch(1)
        val releaseIo = CountDownLatch(1)
        clipManager.executeDraftIo {
            ioEntered.countDown()
            assertTrue("restore test clip-io blocker timed out", releaseIo.await(20, TimeUnit.SECONDS))
        }
        assertTrue("restore test blocker did not start", ioEntered.await(5, TimeUnit.SECONDS))

        val restoreDone = CountDownLatch(1)
        var restoreResult: ClipDraftCoordinator.RestoreResult? = null
        coordinator.restoreEncryptedDraft(clipId) {
            restoreResult = it
            restoreDone.countDown()
        }
        vault.registerLockPreparation(coordinator)
        vault.addLockListener { coordinator.onVaultLocked() }
        val lockDone = CountDownLatch(1)
        var lockOutcome: VaultOutcome? = null
        vault.lock {
            lockOutcome = it
            lockDone.countDown()
        }

        try {
            releaseIo.countDown()
            assertTrue("stale restore callback timed out", restoreDone.await(20, TimeUnit.SECONDS))
            assertTrue("natural lock callback timed out", lockDone.await(30, TimeUnit.SECONDS))
            assertTrue("natural lock failed: ${lockOutcome?.error}", lockOutcome!!.ok)
            assertTrue(
                "restore started under the old session must be rejected after lock preparation begins",
                restoreResult === ClipDraftCoordinator.RestoreResult.Failed
            )
            assertFalse(session.isOpen)
            assertNull(vault.currentSession())
        } finally {
            releaseIo.countDown()
            root.deleteRecursively()
        }
    }

    @Test
    fun encryptedRestoreFoundResultQueuedOnMainIsRejectedAfterEmergencyClose() {
        val vaultDir = tempDir()
        val vault = manager(vaultDir, SoftDeviceProvider())
        assertTrue(setup(vault).ok)
        val root = tempDir()
        val store = EncryptedClipDraftStore(root)
        val clipManager = ClipManager.get(context)
        val coordinator = ClipDraftCoordinator(clipManager, store, vault)
        assertTrue(awaitMigrationReady(coordinator))
        val session = vault.currentSession()!!
        val clipId = uniqueMigrationClipId()
        val record = ClipDraftRecord.fromSnapshot(
            EditSnapshot(clipId, "original", "found before main callback runs", 1, 12, true),
            7L
        )
        store.write(record, session.keyWrapper()) { commit ->
            vault.commitDraftIfCurrent(session, commit)
        }
        vault.addLockListener { coordinator.onVaultLocked() }

        // احجب Main بعد نجاح قراءة الملف وقبل تشغيل callback، مع إبقاء Main queue حية بعد فك الحجب.
        val mainEntered = CountDownLatch(1)
        val releaseMain = CountDownLatch(1)
        val mainBlockTimedOut = AtomicBoolean(false)
        Handler(Looper.getMainLooper()).post {
            mainEntered.countDown()
            if (!releaseMain.await(15, TimeUnit.SECONDS)) mainBlockTimedOut.set(true)
        }
        assertTrue("Main-thread blocker did not start", mainEntered.await(5, TimeUnit.SECONDS))

        val completed = CountDownLatch(1)
        var result: ClipDraftCoordinator.RestoreResult? = null
        val ioDrained = CountDownLatch(1)
        try {
            coordinator.restoreEncryptedDraft(clipId) {
                result = it
                completed.countDown()
            }
            // marker follows the restore task on the same clip-io queue; by now its Found
            // callback is queued on Main, but deliberately cannot run yet.
            clipManager.executeDraftIo { ioDrained.countDown() }
            assertTrue("encrypted restore did not finish on clip-io", ioDrained.await(20, TimeUnit.SECONDS))

            vault.emergencyClose()
            assertFalse("emergency close must wipe the captured session", session.isOpen)
            assertNull(vault.currentSession())
        } finally {
            releaseMain.countDown()
        }

        try {
            assertTrue("queued restore callback did not run after Main was released", completed.await(15, TimeUnit.SECONDS))
            assertFalse("Main-thread blocker timed out before emergency close", mainBlockTimedOut.get())
            assertTrue(
                "a Found result queued before invalidation must be rejected on Main",
                result === ClipDraftCoordinator.RestoreResult.Failed
            )
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun autosaveAlreadyWritingWhenNaturalLockBeginsCannotCommitAfterLeaseStarts() {
        val vault = manager(tempDir(), SoftDeviceProvider())
        assertTrue(setup(vault).ok)
        val root = tempDir()
        val store = EncryptedClipDraftStore(root)
        val clipManager = ClipManager.get(context)
        val coordinator = ClipDraftCoordinator(clipManager, store, vault)
        assertTrue(awaitMigrationReady(coordinator))

        val session = vault.currentSession()!!
        val clipId = uniqueMigrationClipId()
        val latest = EditSnapshot(clipId, "original", "latest editor snapshot", 1, 14, true)
        val freezeStarted = CountDownLatch(1)
        val controller = RecordingEditorController(latest, duringFreeze = { freezeStarted.countDown() })
        assertTrue(coordinator.register("w3-autosave-in-flight", clipId, controller))
        assertTrue(coordinator.update("w3-autosave-in-flight", latest))
        vault.registerLockPreparation(coordinator)
        vault.addLockListener { coordinator.onVaultLocked() }

        val staleRecord = ClipDraftRecord.fromSnapshot(
            EditSnapshot(clipId, "original", "older in-flight autosave", 0, 8, false),
            0L
        )
        val delegate = session.keyWrapper()
        val enteredWrap = CountDownLatch(1)
        val releaseWrap = CountDownLatch(1)
        val writeDone = CountDownLatch(1)
        val staleCommitAccepted = AtomicBoolean(false)
        val staleWriteSucceeded = AtomicBoolean(false)
        val cached = java.util.concurrent.atomic.AtomicReference<Triple<ByteArray, ByteArray, ByteArray>?>(null)
        val inFlightWrapper = object : KeyWrapper {
            override fun wrap(fileKey: ByteArray, aad: ByteArray): ByteArray {
                val wrapped = delegate.wrap(fileKey, aad)
                cached.set(Triple(fileKey.copyOf(), wrapped.copyOf(), aad.copyOf()))
                enteredWrap.countDown()
                if (!releaseWrap.await(20, TimeUnit.SECONDS)) {
                    throw java.io.IOException("autosave test encryption gate timed out")
                }
                return wrapped
            }

            override fun unwrap(wrapped: ByteArray, aad: ByteArray): ByteArray {
                val value = cached.get()
                if (value != null && value.second.contentEquals(wrapped) && value.third.contentEquals(aad)) {
                    return value.first.copyOf()
                }
                return delegate.unwrap(wrapped, aad)
            }
        }

        val lockDone = CountDownLatch(1)
        var lockOutcome: VaultOutcome? = null
        try {
            clipManager.executeDraftIo {
                try {
                    store.write(staleRecord, inFlightWrapper) { commit ->
                        val accepted = vault.commitDraftIfCurrent(session, commit)
                        staleCommitAccepted.set(accepted)
                        accepted
                    }
                    staleWriteSucceeded.set(true)
                } catch (_: Exception) {
                    staleWriteSucceeded.set(false)
                } finally {
                    writeDone.countDown()
                }
            }
            assertTrue("pre-lock autosave did not enter its encrypted write", enteredWrap.await(10, TimeUnit.SECONDS))
            // ضع Flush المنسق خلف الكتابة الجارية على clip-io قبل طلب القفل.
            coordinator.flush("w3-autosave-in-flight")

            vault.lock {
                lockOutcome = it
                lockDone.countDown()
            }

            assertTrue("editor was not frozen while autosave was in flight", freezeStarted.await(10, TimeUnit.SECONDS))
            assertTrue("natural lock must keep VMK alive until the in-flight write is resolved", session.isOpen)
            assertNull("public session must be hidden while lock lease is preparing", vault.currentSession())
        } finally {
            releaseWrap.countDown()
        }

        try {
            assertTrue("in-flight autosave did not finish", writeDone.await(20, TimeUnit.SECONDS))
            assertTrue("natural lock did not finish after queued autosave drained", lockDone.await(30, TimeUnit.SECONDS))
            assertTrue("natural lock failed: ${lockOutcome?.error}", lockOutcome!!.ok)
            assertFalse("stale autosave must not commit under a natural-lock lease", staleCommitAccepted.get())
            assertFalse("stale autosave must not report a successful write", staleWriteSucceeded.get())
            assertFalse("rejected in-flight autosave left a pending temp", store.hasPendingTemps())
            assertFalse(session.isOpen)

            assertTrue(call { vault.unlock("123456".toCharArray(), it) }.ok)
            val restored = store.read(clipId, vault.currentSession()!!.keyWrapper())
            assertNotNull(restored)
            assertEquals("latest editor snapshot", restored!!.current)
            assertEquals(1L, restored.generation)
            assertFalse(store.hasPendingTemps())
        } finally {
            releaseWrap.countDown()
            cached.getAndSet(null)?.let { value ->
                value.first.fill(0)
                value.second.fill(0)
                value.third.fill(0)
            }
            root.deleteRecursively()
        }
    }

    @Test
    fun resetPinDuringEncryptedCoordinatorAutosaveKeepsSessionAndLatestGeneration() {
        val dir = tempDir()
        val device = SoftDeviceProvider()
        val blockNextDeviceOpen = AtomicBoolean(false)
        val resetEnteredDeviceOpen = CountDownLatch(1)
        val releaseDeviceOpen = CountDownLatch(1)
        val blockingDevice = object : DeviceKeyProvider {
            override fun exists(): Boolean = device.exists()
            override fun create() = device.create()
            override fun delete() = device.delete()

            override fun cipher(): EnvelopeCipher {
                val delegate = device.cipher()
                return object : EnvelopeCipher {
                    override fun seal(aad: ByteArray, plain: ByteArray): ByteArray =
                        delegate.seal(aad, plain)

                    override fun open(aad: ByteArray, sealed: ByteArray): ByteArray {
                        if (blockNextDeviceOpen.compareAndSet(true, false)) {
                            resetEnteredDeviceOpen.countDown()
                            if (!releaseDeviceOpen.await(20, TimeUnit.SECONDS)) {
                                throw java.io.IOException("resetPin test device-open gate timed out")
                            }
                        }
                        return delegate.open(aad, sealed)
                    }
                }
            }
        }
        val runVaultOperationsAsync = AtomicBoolean(false)
        val executor = Executor { command ->
            if (runVaultOperationsAsync.get()) {
                Thread(command, "w3-reset-pin-test").start()
            } else {
                command.run()
            }
        }
        val vault = manager(dir, blockingDevice, executor = executor)
        assertTrue(setup(vault).ok)
        val activeSession = vault.currentSession()!!
        val clipManager = ClipManager.get(context)
        val store = EncryptedClipDraftStore(File(dir, "clips"))
        val coordinator = ClipDraftCoordinator(clipManager, store, vault)
        assertTrue(awaitMigrationReady(coordinator))

        val clipId = uniqueMigrationClipId()
        val editorId = "w3-reset-autosave-$clipId"
        val firstText = "before reset autosave"
        val firstSnapshot = EditSnapshot(
            clipId, "original", firstText, 0, firstText.length, true
        )
        val latestText = "new generation during reset"
        val latestSnapshot = EditSnapshot(
            clipId, "original", latestText, 2, latestText.length, true
        )
        val controller = RecordingEditorController(firstSnapshot)
        assertTrue(coordinator.register(editorId, clipId, controller, initialGeneration = 10L))
        assertTrue(coordinator.update(editorId, firstSnapshot))

        val firstFlushDone = CountDownLatch(1)
        val firstFlushSucceeded = AtomicBoolean(false)
        coordinator.flush(editorId) {
            firstFlushSucceeded.set(it)
            firstFlushDone.countDown()
        }
        assertTrue("initial encrypted generation did not flush", firstFlushDone.await(15, TimeUnit.SECONDS))
        assertTrue(firstFlushSucceeded.get())
        val firstRecord = store.read(clipId, activeSession.keyWrapper())
        assertNotNull(firstRecord)
        assertEquals(11L, firstRecord!!.generation)
        assertEquals(firstText, firstRecord.current)

        blockNextDeviceOpen.set(true)
        runVaultOperationsAsync.set(true)
        val resetDone = CountDownLatch(1)
        var resetOutcome: VaultOutcome? = null
        val releaseReset = {
            releaseDeviceOpen.countDown()
        }
        try {
            vault.resetPin("864209".toCharArray()) {
                resetOutcome = it
                resetDone.countDown()
            }
            assertTrue(
                "resetPin did not reach its device-envelope operation",
                resetEnteredDeviceOpen.await(10, TimeUnit.SECONDS)
            )
            assertSame(
                "same-material reset must keep the current session visible while rewrapping",
                activeSession,
                vault.currentSession()
            )

            controller.frozenSnapshot = latestSnapshot
            assertTrue("latest editor generation was rejected during resetPin", coordinator.update(editorId, latestSnapshot))

            // The coordinator's one-second quiet-period autosave is allowed to run while resetPin
            // is held at the device-envelope boundary. Enqueue a clip-io barrier after that
            // deadline so this assertion observes the actual autosave write, not a manual flush.
            val autosaveQueueDrained = CountDownLatch(1)
            Handler(Looper.getMainLooper()).postDelayed(
                { clipManager.executeDraftIo { autosaveQueueDrained.countDown() } },
                1_500L
            )
            assertTrue(
                "scheduled encrypted autosave did not finish while resetPin was in progress",
                autosaveQueueDrained.await(15, TimeUnit.SECONDS)
            )

            val savedDuringReset = store.read(clipId, activeSession.keyWrapper())
            assertNotNull(savedDuringReset)
            assertEquals("autosave should advance exactly one generation", 12L, savedDuringReset!!.generation)
            assertEquals(latestText, savedDuringReset.current)
            assertSame("autosave must not replace the active session during resetPin", activeSession, vault.currentSession())
            assertTrue(activeSession.isOpen)
        } finally {
            releaseReset()
        }

        try {
            assertTrue("resetPin completion timed out", resetDone.await(15, TimeUnit.SECONDS))
            assertTrue("resetPin failed: ${resetOutcome?.error}", resetOutcome!!.ok)
            assertSame("matching resetPin must retain the exact session object", activeSession, vault.currentSession())
            assertTrue(activeSession.isOpen)

            val finalRecord = store.read(clipId, activeSession.keyWrapper())
            assertNotNull(finalRecord)
            assertEquals("resetPin must not reorder or roll back draft generations", 12L, finalRecord!!.generation)
            assertEquals(latestText, finalRecord.current)
        } finally {
            releaseReset()
            dir.deleteRecursively()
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

        val m = manager(tempDir(), KeystoreDeviceKeyProvider(deviceKey()), secure = { DeviceAuth.isDeviceSecure(context) })

        assertEquals(VaultError.NO_SECURE_LOCK_SCREEN, call { m.beginSetup(it) }.error)
        assertFalse(deviceKey().exists())
    }

    @Test
    fun resettingThePinThroughTheRealDeviceKeyKeepsTheVmk() {
        requireLockScreen()

        val dir = tempDir()
        val key = deviceKey()
        val m = manager(dir, KeystoreDeviceKeyProvider(key), secure = { DeviceAuth.isDeviceSecure(context) })

        assertTrue(call { m.beginSetup(it) }.ok)
        authenticateOrSkip(key)

        assertTrue(call { m.completeSetup("123456".toCharArray(), it) }.ok)

        val original = m.currentSession()!!
        val restarted = manager(dir, KeystoreDeviceKeyProvider(key), secure = { true })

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
        val m = manager(dir, KeystoreDeviceKeyProvider(key), secure = { true })

        assertTrue(call { m.beginSetup(it) }.ok)
        authenticateOrSkip(key)

        assertTrue(call { m.completeSetup("123456".toCharArray(), it) }.ok)

        val record = File(dir, "vault.bin").readBytes()
        val restarted = manager(dir, KeystoreDeviceKeyProvider(key), secure = { true })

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
        val m = manager(dir, KeystoreDeviceKeyProvider(key), secure = { true })

        assertTrue(call { m.beginSetup(it) }.ok)
        authenticateOrSkip(key)
        assertTrue(call { m.completeSetup("123456".toCharArray(), it) }.ok)

        shell("locksettings clear --old $testPin")
        lockScreenSetByTest = false
        assumeTrue("the lock screen could not be removed on this image", !DeviceAuth.isDeviceSecure(context))

        val restarted = manager(dir, KeystoreDeviceKeyProvider(key), secure = { true })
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

    // ---------------- تدوير أغلفة DEK مع Android Keystore الفعلي ----------------

    private data class RecoveryRotationFixture(
        val dir: File,
        val manager: VaultManager,
        val device: KeystoreDeviceKey,
        val recovery: KeystoreClipDekRecoveryKey,
        val storage: SqliteClipStorage,
        val gate: ClipDekRotationGate,
        val coordinator: ClipDekPinRotationCoordinator,
        val vaultId: ByteArray,
        val oldPinWrapKey: ByteArray,
        val clipDeks: Map<Long, ByteArray>,
        val oldWraps: Map<Long, ByteArray>,
        val recordBytes: ByteArray
    )

    private fun recoveryRotationFixture(
        recoveryRewrap: ((ByteArray, ByteArray, ByteArray, Long) -> ByteArray)? = null
    ): RecoveryRotationFixture {
        requireLockScreenStrict()
        val dir = tempDir()
        val device = deviceKey()
        val provider = KeystoreDeviceKeyProvider(device)
        val manager = manager(dir, provider, secure = { DeviceAuth.isDeviceSecure(context) })
        assertTrue(call { manager.beginSetup(it) }.ok)
        authenticateStrict()
        assertTrue(call { manager.completeSetup("123456".toCharArray(), it) }.ok)

        val recovery = recoveryKey()
        recovery.create()
        val recordBytes = File(dir, "vault.bin").readBytes()
        val pinEnvelope = VaultRecord.decode(recordBytes).pinEnvelope
        val parsedPin = VaultEnvelope.parse(pinEnvelope)
        val params = checkNotNull(parsedPin.kdf)
        val oldPinWrapKey = PinKdf(pepper()).deriveWrapKey("123456".toCharArray(), params)
        val vaultId = parsedPin.vaultId.copyOf()
        val storage = SqliteClipStorage(File(dir, "clips.db"))
        val deks = LinkedHashMap<Long, ByteArray>()
        val oldWraps = LinkedHashMap<Long, ByteArray>()

        repeat(3) { index ->
            val dek = ByteArray(ClipDekEnvelope.DEK_BYTES).also(random::nextBytes)
            val fileId = ByteArray(16).also(random::nextBytes)
            val id = storage.reserveCreate(
                System.currentTimeMillis(),
                fileId,
                "synthetic-locked-$index.enc",
                true
            )
            val wrap = recovery.createEnvelope(dek, oldPinWrapKey, vaultId, id)
            assertTrue(storage.activateCreate(id, ByteArray(64) { (index + 1).toByte() }, wrap))
            deks[id] = dek.copyOf()
            oldWraps[id] = wrap.copyOf()
            wrap.fill(0)
        }

        val gate = ClipDekRotationGate()
        val coordinator = ClipDekPinRotationCoordinator(
            storageProvider = { storage },
            gate = gate,
            recoveryRewrap = recoveryRewrap ?: { envelope, newKey, expectedVaultId, clipId ->
                recovery.rewrapPinFromRecovery(envelope, newKey, expectedVaultId, clipId)
            }
        )
        manager.registerPinRotationCoordinator(coordinator)

        return RecoveryRotationFixture(
            dir, manager, device, recovery, storage, gate, coordinator,
            vaultId, oldPinWrapKey, deks, oldWraps, recordBytes
        )
    }

    private fun assertRotationAborted(fixture: RecoveryRotationFixture) {
        assertFalse(fixture.gate.isBlocked())
        assertNull(fixture.storage.readDekRotationRecord())
        assertTrue(fixture.storage.readDekRotationItems().isEmpty())
        for ((id, old) in fixture.oldWraps) {
            assertArrayEquals(old, fixture.storage.readSecureForRotation(id)!!.dekWrap)
            val opened = ClipDekEnvelope.openForPin(
                checkNotNull(fixture.storage.readSecureForRotation(id)!!.dekWrap),
                fixture.oldPinWrapKey,
                fixture.vaultId,
                id
            )
            try {
                assertArrayEquals(fixture.clipDeks.getValue(id), opened)
            } finally {
                opened.fill(0)
            }
        }
    }

    @Test
    fun resetPinRewrapsSeveralLockedClipsThroughAuthenticatedKeystoreRecovery() {
        val fixture = recoveryRotationFixture()
        authenticateStrict()

        val outcome = call { fixture.manager.resetPin("654321".toCharArray(), it) }

        assertTrue("reset failed: ${outcome.error}", outcome.ok)
        assertFalse(fixture.gate.isBlocked())
        assertNull(fixture.storage.readDekRotationRecord())
        val newPinEnvelope = VaultRecord.decode(File(fixture.dir, "vault.bin").readBytes()).pinEnvelope
        val targetParams = checkNotNull(VaultEnvelope.parse(newPinEnvelope).kdf)
        val newPinWrapKey = PinKdf(pepper()).deriveWrapKey("654321".toCharArray(), targetParams)
        try {
            for ((id, dek) in fixture.clipDeks) {
                val wrap = checkNotNull(fixture.storage.readSecureForRotation(id)!!.dekWrap)
                val opened = ClipDekEnvelope.openForPin(wrap, newPinWrapKey, fixture.vaultId, id)
                try {
                    assertArrayEquals(dek, opened)
                } finally {
                    opened.fill(0)
                }
                try {
                    ClipDekEnvelope.openForPin(wrap, fixture.oldPinWrapKey, fixture.vaultId, id).fill(0)
                    fail("a committed clip envelope still accepts the old PIN")
                } catch (expected: VaultException) {
                    assertEquals(VaultError.ENVELOPE_CORRUPT, expected.error)
                }
            }
        } finally {
            newPinWrapKey.fill(0)
        }
    }

    @Test
    fun resetPinAuthenticationExpiryMidGroupKeepsOldVaultRecordAndAllOldClipEnvelopes() {
        val calls = AtomicInteger()
        lateinit var recovery: KeystoreClipDekRecoveryKey
        val fixture = recoveryRotationFixture { envelope, newKey, expectedVaultId, clipId ->
            if (calls.incrementAndGet() == 2) {
                Thread.sleep(32_000L)
            }
            recovery.rewrapPinFromRecovery(envelope, newKey, expectedVaultId, clipId)
        }
        recovery = fixture.recovery
        authenticateStrict()

        val outcome = call { fixture.manager.resetPin("654321".toCharArray(), it) }

        assertEquals(VaultError.AUTH_REQUIRED, outcome.error)
        assertArrayEquals(fixture.recordBytes, File(fixture.dir, "vault.bin").readBytes())
        assertRotationAborted(fixture)
        assertTrue(fixture.manager.isUnlocked())
    }

    @Test
    fun changePinRewrapsSeveralLockedClipsBeforeCommittingTheNewPinEnvelope() {
        val fixture = recoveryRotationFixture()
        val outcome = call { fixture.manager.changePin("123456".toCharArray(), "654321".toCharArray(), it) }

        assertTrue("change PIN failed: ${outcome.error}", outcome.ok)
        assertFalse(fixture.gate.isBlocked())
        assertNull(fixture.storage.readDekRotationRecord())
        val newPinEnvelope = VaultRecord.decode(File(fixture.dir, "vault.bin").readBytes()).pinEnvelope
        val targetParams = checkNotNull(VaultEnvelope.parse(newPinEnvelope).kdf)
        val newPinWrapKey = PinKdf(pepper()).deriveWrapKey("654321".toCharArray(), targetParams)
        try {
            for ((id, dek) in fixture.clipDeks) {
                val wrap = checkNotNull(fixture.storage.readSecureForRotation(id)!!.dekWrap)
                val opened = ClipDekEnvelope.openForPin(wrap, newPinWrapKey, fixture.vaultId, id)
                try {
                    assertArrayEquals(dek, opened)
                } finally {
                    opened.fill(0)
                }
                try {
                    ClipDekEnvelope.openForPin(wrap, fixture.oldPinWrapKey, fixture.vaultId, id).fill(0)
                    fail("a committed clip envelope still accepts the old PIN")
                } catch (expected: VaultException) {
                    assertEquals(VaultError.ENVELOPE_CORRUPT, expected.error)
                }
            }
        } finally {
            newPinWrapKey.fill(0)
        }

        val reopened = manager(fixture.dir, KeystoreDeviceKeyProvider(fixture.device))
        assertTrue(call { reopened.unlock("654321".toCharArray(), it) }.ok)
    }
}
