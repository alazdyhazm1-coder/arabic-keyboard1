package com.arabicsmart.keyboard.clip

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.arabicsmart.keyboard.vault.AesGcmEnvelopeCipher
import com.arabicsmart.keyboard.vault.EnvelopeCipher
import com.arabicsmart.keyboard.vault.FileAttemptStorage
import com.arabicsmart.keyboard.vault.FileVaultStore
import com.arabicsmart.keyboard.vault.KeystoreHmacKey
import com.arabicsmart.keyboard.vault.PinAttemptGuard
import com.arabicsmart.keyboard.vault.VaultCore
import com.arabicsmart.keyboard.vault.VaultError
import com.arabicsmart.keyboard.vault.VaultSession
import com.arabicsmart.keyboard.vault.VaultSessionAccessToken
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import java.security.SecureRandom
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 8.2-B2-2 — منفّذ التوجيه فوق SQLite الفعلي وملفات حقيقية وKeystore حقيقي (API 29 وAPI 30 في CI):
 * التعديل الذري لمقطع ACTIVE (حقول الصف)، استبدال الصف المشروط، الاستمرار بعد إعادة فتح القاعدة، المزيج
 * LEGACY/ACTIVE، الحذف، وغياب النص الصريح من ملف القاعدة والأجسام. لا يختبر واجهات المستخدم.
 */
@RunWith(AndroidJUnit4::class)
class ClipOperationRouterInstrumentedTest {

    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val random = SecureRandom()
    private val created = ArrayList<File>()
    private val shareManagers = ArrayList<RouterBackedShareManager>()
    private val shareEngines = ArrayList<ClipShareEngine>()
    private val shareFilesCreated = ArrayList<File>()

    private val pepperAlias = "askb_b22_pepper"
    private val attemptsAlias = "askb_b22_attempts"

    @Before
    fun cleanAliases() {
        KeystoreHmacKey(pepperAlias, VaultError.PEPPER_MISSING).delete()
        KeystoreHmacKey(attemptsAlias, VaultError.KEY_MISSING).delete()
    }

    @After
    fun cleanUp() {
        shareEngines.forEach {
            try { it.dispose() } catch (_: Exception) { }
        }
        shareManagers.forEach {
            try { it.awaitIdle() } catch (_: Exception) { }
        }
        shareFilesCreated.forEach { try { it.delete() } catch (_: Exception) { } }
        shareManagers.forEach { try { it.close() } catch (_: Exception) { } }
        created.forEach { it.deleteRecursively() }
        KeystoreHmacKey(pepperAlias, VaultError.PEPPER_MISSING).delete()
        KeystoreHmacKey(attemptsAlias, VaultError.KEY_MISSING).delete()
    }

    private class SoftDevice : EnvelopeCipher {
        private val key = ByteArray(32).also { SecureRandom().nextBytes(it) }
        override fun seal(aad: ByteArray, plain: ByteArray) = AesGcmEnvelopeCipher(key).seal(aad, plain)
        override fun open(aad: ByteArray, sealed: ByteArray) = AesGcmEnvelopeCipher(key).open(aad, sealed)
    }

    private fun dir(): File = File(context.cacheDir, "router-${System.nanoTime()}").also {
        it.mkdirs()
        created.add(it)
    }

    private fun vaultCore(root: File): VaultCore = VaultCore(
        FileVaultStore(File(root, "vault.bin")),
        KeystoreHmacKey(pepperAlias, VaultError.PEPPER_MISSING),
        PinAttemptGuard(
            FileAttemptStorage(File(root, "attempts.bin")),
            KeystoreHmacKey(attemptsAlias, VaultError.KEY_MISSING)
        ),
        random,
        100_000
    )

    private fun session(root: File, device: SoftDevice = SoftDevice()): VaultSession =
        vaultCore(root).setup("123456".toCharArray(), device)

    private fun reopenSession(root: File): VaultSession =
        vaultCore(root).unlockWithPin("123456".toCharArray())

    private class Gate(var started: Boolean, var current: VaultSession?) :
        ClipVaultGate, ClipVaultAccessGuard {
        private var epoch = 1L

        override fun encryptionStarted(): Boolean = started

        override fun session(): VaultSession? = current?.takeIf { it.isOpen }

        override fun capture(session: VaultSession?): VaultSessionAccessToken =
            synchronized(this) {
                val active = current?.takeIf { it.isOpen }
                if (session != null && active !== session) {
                    throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NO_SESSION)
                }
                VaultSessionAccessToken(epoch, active?.accessIdentity)
            }

        override fun matches(token: VaultSessionAccessToken): Boolean? =
            synchronized(this) {
                if (token.epoch != epoch) return@synchronized false
                val active = current?.takeIf { it.isOpen }
                active?.accessIdentity === token.sessionIdentity
            }

        override fun <T> withCurrent(
            token: VaultSessionAccessToken,
            requireOpenSession: Boolean,
            block: () -> T
        ): T = synchronized(this) {
            if (token.epoch != epoch) {
                throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NO_SESSION)
            }
            val active = current?.takeIf { it.isOpen }
            if (active?.accessIdentity !== token.sessionIdentity ||
                (requireOpenSession && active == null)
            ) {
                throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NO_SESSION)
            }
            if (active != null) active.withOpen(block) else block()
        }
    }

    private class Env(val root: File, val gate: Gate, random: SecureRandom, hook: StepHook = StepHook.NONE) {
        var now = System.currentTimeMillis()
        val dbFile = File(root, "clips.db")
        val storage = SqliteClipStorage(dbFile)
        val bodies = ClipBodyFiles(root)
        val enc = EncryptedBodyFiles(root)
        val authority = ClipAccessAuthority({ now }, gate, storage)
        val hasher = ClipHasher(ByteArray(32) { 3 })
        val legacy = ClipRepository(storage, bodies, { hasher.hash(it) }, { now }, authority, enc)
        val secure = SecureClipRepository(storage, storage, bodies, enc, authority, { hasher.hash(it) }, { now }, random, hook)
        val router = ClipOperationRouter(storage, legacy, secure, bodies, gate)

        fun encFiles(): List<File> = File(root, "enc").listFiles()?.toList() ?: emptyList()
    }

    private fun dbBytes(file: File): ByteArray {
        val parts = listOf(file, File(file.path + "-journal"), File(file.path + "-wal"))

        return parts.filter { it.isFile }.map { it.readBytes() }.fold(ByteArray(0)) { a, b -> a + b }
    }

    private fun contains(hay: ByteArray, text: String): Boolean {
        val n = text.toByteArray(Charsets.UTF_8)

        outer@ for (i in 0..hay.size - n.size) {
            for (j in n.indices) {
                if (hay[i + j] != n[j]) continue@outer
            }

            return true
        }

        return false
    }

    private fun anyFileContains(root: File, text: String): Boolean =
        root.walkTopDown().filter { it.isFile }.any { contains(it.readBytes(), text) }

    private fun saved(r: SaveResult): Long {
        assertTrue("expected Saved but was $r", r is SaveResult.Saved)

        return (r as SaveResult.Saved).id
    }

    // ---------------- التعديل الذري فوق SQLite ----------------

    @Test
    fun editingAnActiveClipKeepsTheRowFieldsAndReplacesOnlyTheFileAndMetadata() {
        val root = dir()
        val env = Env(root, Gate(true, session(root)), random)
        val id = saved(env.router.saveFromEditor("sqlite before"))

        assertTrue(env.router.setPinned(id, true))

        val before = env.storage.get(id)!!
        val beforeSecure = env.storage.readSecure(id)!!

        env.now += 7_000

        assertEquals(UpdateResult.Updated(id), env.router.updateText(id, "sqlite after the edit"))

        val after = env.storage.get(id)!!
        val afterSecure = env.storage.readSecure(id)!!

        assertEquals(before.createdAt, after.createdAt)
        assertEquals(before.updatedAt, after.updatedAt)
        assertTrue(after.pinned)
        assertEquals(before.pinPos, after.pinPos)
        assertEquals(StorageState.ACTIVE, after.storageState)
        assertEquals(ClipAction.EDIT, after.lastAction)
        assertNotEquals(before.bodyFile, after.bodyFile)
        assertFalse(beforeSecure.fileId!!.contentEquals(afterSecure.fileId!!))
        assertFalse(beforeSecure.metaBlob!!.contentEquals(afterSecure.metaBlob!!))
        assertFalse(env.enc.exists(before.bodyFile))
        assertEquals(1, env.encFiles().size)
        assertEquals("sqlite after the edit", env.router.readText(id))

        assertFalse(contains(dbBytes(env.dbFile), "sqlite before"))
        assertFalse(contains(dbBytes(env.dbFile), "sqlite after the edit"))
        assertFalse(anyFileContains(root, "sqlite after the edit"))

        val reopened = Env(root, Gate(true, env.gate.current), random)
        assertEquals("sqlite after the edit", reopened.router.readText(id))
    }

    @Test
    fun replaceActiveContentIsConditionalOnTheStateAndOnTheCurrentFile() {
        val root = dir()
        val env = Env(root, Gate(true, session(root)), random)
        val active = saved(env.router.saveFromEditor("guarded"))
        val before = env.storage.get(active)!!
        val secureBefore = env.storage.readSecure(active)!!

        // ملف متوقع خاطئ: لا استبدال.
        assertFalse(env.storage.replaceActiveContent(active, "not-the-file", "x.enc", ByteArray(16), ByteArray(40)))
        assertEquals(before.bodyFile, env.storage.get(active)!!.bodyFile)
        assertTrue(secureBefore.metaBlob!!.contentEquals(env.storage.readSecure(active)!!.metaBlob!!))

        // مقطع قديم: لا استبدال حتى بملف متوقع صحيح.
        val legacyId = (env.legacy.save("legacy row") as SaveResult.Saved).id
        val legacyBody = env.storage.get(legacyId)!!.bodyFile

        assertFalse(env.storage.replaceActiveContent(legacyId, legacyBody, "y.enc", ByteArray(16), ByteArray(40)))
        assertEquals(legacyBody, env.storage.get(legacyId)!!.bodyFile)
        assertEquals(StorageState.LEGACY_PLAINTEXT, env.storage.get(legacyId)!!.storageState)

        // معرّف غير موجود.
        assertFalse(env.storage.replaceActiveContent(9_999L, "z", "z.enc", ByteArray(16), ByteArray(40)))
    }

    @Test
    fun aFailureBeforeTheSwapLeavesTheDatabaseRowAndTheOldBodyUntouched() {
        val root = dir()
        val gate = Gate(true, session(root))
        val env = Env(root, gate, random, StepHook { p ->
            if (p == SecurePoints.UPD_AFTER_VERIFY) {
                throw IOException("injected")
            }
        })
        val id = saved(env.router.saveFromEditor("stays intact"))
        val before = env.storage.get(id)!!
        val blobBefore = env.storage.readSecure(id)!!.metaBlob!!

        assertEquals(UpdateResult.Failed, env.router.updateText(id, "never applied"))

        assertEquals(before.bodyFile, env.storage.get(id)!!.bodyFile)
        assertTrue(blobBefore.contentEquals(env.storage.readSecure(id)!!.metaBlob!!))
        assertEquals("stays intact", env.router.readText(id))
        assertEquals(1, env.encFiles().size)
    }

    @Test
    fun anInterruptedEditSurvivesReopeningTheDatabaseAndReconcileCleansTheOrphan() {
        val root = dir()
        val gate = Gate(true, session(root))
        val env = Env(root, gate, random, StepHook { p ->
            if (p == SecurePoints.UPD_AFTER_COMMIT) {
                throw SimulatedCrashForTest(p)
            }
        })
        val id = saved(env.router.saveFromEditor("durable original"))

        try {
            env.router.updateText(id, "interrupted replacement")
            fail("expected a simulated crash")
        } catch (e: SimulatedCrashForTest) {
            // المتوقع.
        }

        val reopened = Env(root, gate, random)

        assertEquals("durable original", reopened.router.readText(id))
        assertEquals(2, reopened.encFiles().size)

        reopened.now += 120_000
        reopened.router.reconcile()

        assertEquals(1, reopened.encFiles().size)
        assertEquals("durable original", reopened.router.readText(id))
    }

    // ---------------- المزيج والحذف ----------------

    @Test
    fun mixedLegacyAndActiveFlowOverSqliteKeepsFilesAndRowsConsistent() {
        val root = dir()
        val gate = Gate(false, null)
        val env = Env(root, gate, random)
        val oldOne = saved(env.router.saveFromEditor("legacy one"))
        val oldTwo = saved(env.router.saveFromEditor("legacy two"))

        gate.started = true
        gate.current = session(root)

        val fresh = saved(env.router.saveFromEditor("encrypted fresh"))

        assertEquals(UpdateResult.Updated(oldOne), env.router.updateText(oldOne, "legacy one edited"))

        assertEquals(StorageState.ACTIVE, env.storage.get(oldOne)!!.storageState)
        assertEquals(StorageState.LEGACY_PLAINTEXT, env.storage.get(oldTwo)!!.storageState)
        assertEquals(StorageState.ACTIVE, env.storage.get(fresh)!!.storageState)
        assertEquals("legacy two", env.router.readText(oldTwo))
        assertEquals(3, env.router.snapshot().items.size)
        assertFalse(anyFileContains(root, "legacy one edited"))
        assertFalse(anyFileContains(root, "encrypted fresh"))

        val savedSession = gate.current
        gate.current = null

        // بعد القفل: لا معاينة ولا قراءة/مشاركة/تعديل/حذف/تثبيت للمقاطع ACTIVE غير المقفلة فرديًا.
        assertEquals(listOf(oldTwo), env.router.snapshot().items.map { it.id })
        try {
            env.router.readText(fresh)
            fail("ACTIVE body must not be readable without a vault session")
        } catch (e: ClipAccessDeniedException) {
            assertEquals(ClipAccessDeniedException.Reason.NO_SESSION, e.reason)
        }
        try {
            env.router.openBody(fresh)
            fail("ACTIVE body source must not open without a vault session")
        } catch (e: ClipAccessDeniedException) {
            assertEquals(ClipAccessDeniedException.Reason.NO_SESSION, e.reason)
        }
        assertEquals(UpdateResult.Denied(ClipAccessDeniedException.Reason.NO_SESSION),
            env.router.updateText(fresh, "edit while locked"))
        assertFalse(env.router.setPinned(fresh, true))
        assertFalse(env.router.recordAction(fresh, ClipAction.SHARE))
        assertTrue(env.router.deleteManyIds(listOf(fresh, oldOne)).isEmpty())
        try {
            env.router.delete(fresh)
            fail("ACTIVE clip deletion must be denied without a vault session")
        } catch (e: ClipAccessDeniedException) {
            assertEquals(ClipAccessDeniedException.Reason.NO_SESSION, e.reason)
        }
        assertTrue(env.storage.all().any { it.id == fresh })
        assertTrue(env.storage.all().any { it.id == oldOne })
        assertNull(env.router.deleteManyIds(listOf(9_999L)).firstOrNull())

        // إعادة الفتح تعيد الوصول إلى المحتوى المحفوظ كما كان.
        gate.current = savedSession
        assertEquals("encrypted fresh", env.router.readText(fresh))
        assertEquals("legacy one edited", env.router.readText(oldOne))
        env.router.setPinned(oldTwo, true)

        assertEquals(setOf(oldOne, fresh), env.router.deleteUnpinnedIds().toSet())
        assertEquals(listOf(oldTwo), env.storage.all().map { it.id })
        assertTrue(env.encFiles().isEmpty())
        assertEquals(1, env.bodies.listFiles()!!.count { !it.temp })

        env.router.clearAll()

        assertTrue(env.storage.all().isEmpty())
        assertTrue(env.bodies.listFiles()!!.none { !it.temp })
    }

    @Test
    fun capturedAndEditorClipsPersistAcrossDatabaseReopenAndEncryptedEditIsReadableAgain() {
        val root = dir()
        val device = SoftDevice()
        val initialSession = session(root, device)
        val gate = Gate(true, initialSession)
        val first = Env(root, gate, random)

        val capturedId = saved(first.router.saveCaptured("captured encrypted and durable"))
        val editorId = saved(first.router.saveFromEditor("editor encrypted and durable"))

        assertEquals(StorageState.ACTIVE, first.storage.get(capturedId)!!.storageState)
        assertEquals(StorageState.ACTIVE, first.storage.get(editorId)!!.storageState)
        assertFalse(anyFileContains(root, "captured encrypted and durable"))
        assertFalse(anyFileContains(root, "editor encrypted and durable"))

        // محاكاة فقد الجلسة وإعادة إنشاء اتصال التخزين: تبدأ الخزنة مقفلة ثم تُفتح من سجلها نفسه.
        initialSession.close()
        gate.current = null
        val lockedAfterRestart = Env(root, gate, random)
        try {
            lockedAfterRestart.router.readText(capturedId)
            fail("a restarted vault must begin locked")
        } catch (e: ClipAccessDeniedException) {
            assertEquals(ClipAccessDeniedException.Reason.NO_SESSION, e.reason)
        }

        gate.current = reopenSession(root)
        val reopened = Env(root, gate, random)
        assertEquals("captured encrypted and durable", reopened.router.readText(capturedId))
        assertEquals("editor encrypted and durable", reopened.router.readText(editorId))

        assertEquals(
            UpdateResult.Updated(editorId),
            reopened.router.updateText(editorId, "editor encrypted after reopen")
        )

        val reopenedAgain = Env(root, gate, random)
        assertEquals("captured encrypted and durable", reopenedAgain.router.readText(capturedId))
        assertEquals("editor encrypted after reopen", reopenedAgain.router.readText(editorId))
        assertFalse(anyFileContains(root, "editor encrypted after reopen"))
    }

    @Test
    fun withoutASessionNothingIsWrittenAndNoPlaintextAppearsOnDisk() {
        val root = dir()
        val gate = Gate(true, null)
        val env = Env(root, gate, random)

        assertEquals(
            SaveResult.Denied(ClipAccessDeniedException.Reason.NO_SESSION),
            env.router.saveFromEditor("must not land anywhere")
        )

        assertTrue(env.storage.allIncludingHidden().isEmpty())
        assertFalse(anyFileContains(root, "must not land anywhere"))
        assertFalse(contains(dbBytes(env.dbFile), "must not land anywhere"))
    }

    private class SimulatedCrashForTest(point: String) : Error("simulated crash at $point")
    // ---------------- تكامل محرك المشاركة مع الملف والمستقبِل ----------------

    private class RouterBackedShareManager(
        private val router: ClipOperationRouter
    ) : ClipShareEngineManager {
        private val executor = Executors.newSingleThreadExecutor()
        private val main = Handler(Looper.getMainLooper())

        override fun addVaultLockListener(listener: () -> Unit) { }
        override fun removeVaultLockListener(listener: () -> Unit) { }

        override fun issueClipOperation(
            clipId: Long,
            operation: ClipAccessOperation,
            done: (ClipOperationStart) -> Unit
        ) {
            executor.execute {
                val result = try {
                    (router as ClipAuthorizedOperations).beginAuthorizedOperation(clipId, operation)
                } catch (error: ClipAccessDeniedException) {
                    ClipOperationStart.Denied(error.reason)
                } catch (_: Exception) {
                    ClipOperationStart.Denied(ClipAccessDeniedException.Reason.NOT_READY)
                }
                main.post { done(result) }
            }
        }

        override fun <T> run(work: (ClipOperations) -> T, done: (T?) -> Unit) {
            executor.execute {
                val result: T? = try { work(router) } catch (_: Exception) { null }
                main.post { done(result) }
            }
        }

        fun <T> callOnClipThread(work: (ClipOperations) -> T): T =
            executor.submit<T> { work(router) }.get(20, TimeUnit.SECONDS)

        fun awaitIdle() {
            repeat(3) {
                executor.submit {}.get(20, TimeUnit.SECONDS)
                InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            }
        }

        fun close() {
            executor.shutdownNow()
            executor.awaitTermination(5, TimeUnit.SECONDS)
        }
    }

    private fun makeShareManager(env: Env): RouterBackedShareManager =
        RouterBackedShareManager(env.router).also { shareManagers.add(it) }

    private fun makeShareEngine(
        manager: RouterBackedShareManager,
        dispatch: ((() -> Unit) -> Unit) = { callback -> callback() }
    ): ClipShareEngine =
        ClipShareEngine(context, manager, dispatch).also { shareEngines.add(it) }

    private fun longUnicodeText(): String {
        val text = buildString {
            append("⟦BEGIN-ARABIC-SHARE⟧")
            repeat(17_001) { append("ع😀é") }
            append("⟦END-ARABIC-SHARE⟧")
        }
        assertTrue(text.codePointCount(0, text.length) > 50_000)
        return text
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }

    private fun prepareReady(engine: ClipShareEngine, clipId: Long): ClipShareEngine.Result.Ready {
        val delivered = CountDownLatch(1)
        val result = AtomicReference<ClipShareEngine.Result>()
        engine.prepare(clipId) {
            result.set(it)
            delivered.countDown()
        }
        assertTrue("share preparation callback timed out", delivered.await(30, TimeUnit.SECONDS))
        val value = result.get()
        assertTrue("expected Ready but received $value", value is ClipShareEngine.Result.Ready)
        return value as ClipShareEngine.Result.Ready
    }

    private fun sendIntent(chooser: Intent): Intent {
        @Suppress("DEPRECATION")
        val send = chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
        assertNotNull(send)
        return send!!
    }

    private fun recipientIntent(
        chooser: Intent,
        expectedTarget: Context,
        testContext: Context,
        deferRead: Boolean
    ): Intent {
        val send = sendIntent(chooser)
        return Intent(send).apply {
            component = ComponentName(testContext.packageName, ShareUriRecipientActivity::class.java.name)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            putExtra(ShareUriRecipientActivity.EXTRA_TARGET_PACKAGE, expectedTarget.packageName)
            putExtra(ShareUriRecipientActivity.EXTRA_TARGET_UID, expectedTarget.applicationInfo.uid)
            putExtra(ShareUriRecipientActivity.EXTRA_DEFER_READ, deferRead)
        }
    }

    private fun reportProviderUri(testContext: Context): Uri =
        Uri.parse("content://${testContext.packageName}.share-uri-test-report")

    private fun resetRecipientReport(testContext: Context) {
        val response = context.contentResolver.call(
            reportProviderUri(testContext),
            ShareUriTestReportProvider.METHOD_RESET,
            null,
            null
        )
        assertNotNull("report provider reset failed", response)
    }

    private fun requestRecipientRead(testContext: Context) {
        val response = context.contentResolver.call(
            reportProviderUri(testContext),
            ShareUriTestReportProvider.METHOD_READ_ACTIVE,
            null,
            null
        )
        assertTrue("recipient Activity did not process the URI", response?.getBoolean("read_requested") == true)
    }

    private fun awaitRecipientReport(testContext: Context): android.os.Bundle {
        val response = context.contentResolver.call(
            reportProviderUri(testContext),
            ShareUriTestReportProvider.METHOD_TAKE,
            null,
            null
        )
        assertNotNull("recipient report provider returned no result", response)
        return response!!
    }

    @Test
    fun longEncryptedClipIsStreamedByteForByteIntoOutboundAndLeavesNoStagingFile() {
        val root = dir()
        val env = Env(root, Gate(true, session(root)), random)
        val manager = makeShareManager(env)
        val sourceText = longUnicodeText()
        val clipId = saved(manager.callOnClipThread { it.saveFromEditor(sourceText) })
        val engine = makeShareEngine(manager)

        val result = prepareReady(engine, clipId)
        val expected = sourceText.toByteArray(Charsets.UTF_8)
        val file = result.temporaryFile
        assertNotNull(file)
        shareFilesCreated.add(file!!)

        val shareRoot = File(context.cacheDir, ShareFiles.DIR_NAME)
        val staging = File(shareRoot, ShareFiles.STAGING_DIR_NAME)
        val outbound = File(shareRoot, ShareFiles.OUTBOUND_DIR_NAME)
        val actual = file.readBytes()

        assertTrue("file must be inside share/outbound", ClipPaths.isInside(outbound, file))
        assertEquals(outbound.canonicalFile, file.parentFile!!.canonicalFile)
        assertTrue("staging must be empty", staging.listFiles().isNullOrEmpty())
        assertEquals(expected.size, actual.size)
        assertTrue("UTF-8 bytes differ", expected.contentEquals(actual))
        assertEquals(sha256(expected), sha256(actual))
        assertTrue("missing start marker", String(actual, Charsets.UTF_8).startsWith("⟦BEGIN-ARABIC-SHARE⟧"))
        assertTrue("missing end marker", String(actual, Charsets.UTF_8).endsWith("⟦END-ARABIC-SHARE⟧"))
        assertTrue("outbound must contain the completed share file", outbound.listFiles()?.contains(file) == true)

        engine.discard(result)
        manager.awaitIdle()
        assertFalse("discard should remove the unlaunched outbound file", file.exists())
    }

    @Test
    fun delayedPrepareResultAfterCancelNeverPublishesReadyOrLeavesAnOutboundFile() {
        val root = dir()
        val env = Env(root, Gate(true, session(root)), random)
        val manager = makeShareManager(env)
        val clipId = saved(manager.callOnClipThread { it.saveFromEditor(longUnicodeText()) })
        val outbound = File(File(context.cacheDir, ShareFiles.DIR_NAME), ShareFiles.OUTBOUND_DIR_NAME)
        val priorOutbound = outbound.listFiles()?.toSet().orEmpty()
        val callbackReady = CountDownLatch(1)
        val queuedCallback = AtomicReference<(() -> Unit)?>(null)
        val engine = makeShareEngine(manager) { callback ->
            queuedCallback.set(callback)
            callbackReady.countDown()
        }
        val receivedCount = java.util.concurrent.atomic.AtomicInteger(0)

        engine.prepare(clipId) {
            receivedCount.incrementAndGet()
        }

        assertTrue("result callback was not queued", callbackReady.await(30, TimeUnit.SECONDS))
        val staged = File(File(context.cacheDir, ShareFiles.DIR_NAME), ShareFiles.STAGING_DIR_NAME)
        val completed = outbound.listFiles()?.filterNot { it in priorOutbound }?.singleOrNull()
        assertNotNull("preparation must have completed before callback publication", completed)
        shareFilesCreated.add(completed!!)

        engine.cancel()
        manager.awaitIdle()
        queuedCallback.get()?.invoke()
        manager.awaitIdle()

        assertEquals("stale Result.Ready must not reach the caller", 0, receivedCount.get())
        assertFalse("completed unhanded outbound file must be removed", completed.exists())
        assertTrue("staging must be empty", staged.listFiles().isNullOrEmpty())
        assertTrue(
            "no new outbound file may survive stale callback cleanup",
            outbound.listFiles()?.none { it !in priorOutbound } != false
        )
    }

    @Test
    fun recipientWithDifferentPackageAndUidCanReadButCannotWriteOrPersistTheUriGrant() {
        val root = dir()
        val env = Env(root, Gate(true, session(root)), random)
        val manager = makeShareManager(env)
        val sourceText = longUnicodeText()
        val originalBytes = sourceText.toByteArray(Charsets.UTF_8)
        val clipId = saved(manager.callOnClipThread { it.saveFromEditor(sourceText) })
        val engine = makeShareEngine(manager)
        val ready = prepareReady(engine, clipId)
        val file = ready.temporaryFile!!
        shareFilesCreated.add(file)

        val testContext = InstrumentationRegistry.getInstrumentation().context
        assertNotEquals("recipient must be a different package", context.packageName, testContext.packageName)
        assertNotEquals("recipient must have a different UID", context.applicationInfo.uid, testContext.applicationInfo.uid)

        val chooser = ready.intent
        val send = sendIntent(chooser)
        val uri = send.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
        assertNotNull(uri)
        assertEquals("content", uri!!.scheme)
        assertEquals(uri, send.clipData?.getItemAt(0)?.uri)

        val readFlag = Intent.FLAG_GRANT_READ_URI_PERMISSION
        val forbiddenFlags = Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
        assertTrue("send intent must grant read", send.flags and readFlag != 0)
        assertTrue("chooser must grant read", chooser.flags and readFlag != 0)
        assertEquals(0, send.flags and forbiddenFlags)
        assertEquals(0, chooser.flags and forbiddenFlags)

        val stagingFile = File(
            File(File(context.cacheDir, ShareFiles.DIR_NAME), ShareFiles.STAGING_DIR_NAME),
            "must-not-be-shareable.tmp"
        ).also {
            it.parentFile!!.mkdirs()
            it.writeText("staging is private")
        }
        try {
            FileProvider.getUriForFile(context, ShareIntents.authority(context), stagingFile)
            fail("FileProvider must reject a URI inside share/staging")
        } catch (_: IllegalArgumentException) {
            // Expected: only share/outbound is exposed by the production paths XML.
        } finally {
            stagingFile.delete()
        }

        resetRecipientReport(testContext)
        val recipient = recipientIntent(chooser, context, testContext, deferRead = true)
        val activity = InstrumentationRegistry.getInstrumentation().startActivitySync(recipient)
        assertTrue(activity is ShareUriRecipientActivity)
        requestRecipientRead(testContext)
        val report = awaitRecipientReport(testContext)

        assertTrue(report.getBoolean(ShareUriRecipientActivity.REPORT_DIFFERENT_PACKAGE))
        assertTrue(report.getBoolean(ShareUriRecipientActivity.REPORT_DIFFERENT_UID))
        assertTrue(report.getBoolean(ShareUriRecipientActivity.REPORT_CONTENT_URI))
        assertTrue(report.getBoolean(ShareUriRecipientActivity.REPORT_EXTRA_CLIP_MATCH))
        assertTrue(report.getBoolean(ShareUriRecipientActivity.REPORT_READ_SUCCEEDED))
        assertTrue(report.getBoolean(ShareUriRecipientActivity.REPORT_WRITE_REJECTED))
        assertTrue(report.getBoolean(ShareUriRecipientActivity.REPORT_PERSISTABLE_REJECTED))
        assertTrue(report.getBoolean(ShareUriRecipientActivity.REPORT_INTENT_READ_GRANTED))
        assertTrue(report.getBoolean(ShareUriRecipientActivity.REPORT_NO_WRITE_OR_PERSISTABLE_FLAGS))
        assertEquals(originalBytes.size.toLong(), report.getLong(ShareUriRecipientActivity.REPORT_BYTE_COUNT))
        assertEquals(sha256(originalBytes), report.getString(ShareUriRecipientActivity.REPORT_SHA256))

        engine.discard(ready)
        manager.awaitIdle()
        assertFalse(file.exists())
    }

    @Test
    fun successfulDeliveryTransfersFileOwnershipAcrossCancelAndRecipientCanStillReadIt() {
        val root = dir()
        val env = Env(root, Gate(true, session(root)), random)
        val manager = makeShareManager(env)
        val sourceText = longUnicodeText()
        val originalBytes = sourceText.toByteArray(Charsets.UTF_8)
        val clipId = saved(manager.callOnClipThread { it.saveFromEditor(sourceText) })
        val engine = makeShareEngine(manager)
        val ready = prepareReady(engine, clipId)
        val file = ready.temporaryFile!!
        shareFilesCreated.add(file)

        val testContext = InstrumentationRegistry.getInstrumentation().context
        resetRecipientReport(testContext)
        val recipient = recipientIntent(ready.intent, context, testContext, deferRead = true)
        val authorization = env.router as ClipAuthorizedOperations
        val delivered = ClipShareDelivery.deliver(
            ready.context,
            clipId,
            withAuthorizedEffect = { accessContext, id, operation, block ->
                authorization.withAuthorizedEffect(accessContext, id, operation, block)
            },
            startActivity = {
                val activity = InstrumentationRegistry.getInstrumentation().startActivitySync(recipient)
                assertTrue(activity is ShareUriRecipientActivity)
            },
            recordShare = {
                assertTrue(manager.callOnClipThread { it.recordAction(clipId, ClipAction.SHARE) })
            }
        )
        assertTrue("delivery should succeed", delivered)

        engine.markLaunched(ready)
        engine.cancel()
        manager.awaitIdle()
        assertTrue("successful launch transferred ownership; cancel must not delete file", file.isFile)

        requestRecipientRead(testContext)
        val report = awaitRecipientReport(testContext)
        assertTrue("recipient must retain read access after engine cancellation", report.getBoolean(ShareUriRecipientActivity.REPORT_READ_SUCCEEDED))
        assertEquals(originalBytes.size.toLong(), report.getLong(ShareUriRecipientActivity.REPORT_BYTE_COUNT))
        assertEquals(sha256(originalBytes), report.getString(ShareUriRecipientActivity.REPORT_SHA256))
        assertTrue("local retention policy keeps the outbound file", file.isFile)
    }

}
