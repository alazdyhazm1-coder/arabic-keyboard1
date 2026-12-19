package com.arabicsmart.keyboard.clip

import android.content.Context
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
import java.io.File
import java.io.IOException
import java.security.SecureRandom
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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

    private val pepperAlias = "askb_b22_pepper"
    private val attemptsAlias = "askb_b22_attempts"

    @Before
    fun cleanAliases() {
        KeystoreHmacKey(pepperAlias, VaultError.PEPPER_MISSING).delete()
        KeystoreHmacKey(attemptsAlias, VaultError.KEY_MISSING).delete()
    }

    @After
    fun cleanUp() {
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

    private class Gate(var started: Boolean, var current: VaultSession?) : ClipVaultGate {
        override fun encryptionStarted(): Boolean = started
        override fun session(): VaultSession? = current?.takeIf { it.isOpen }
    }

    private class Env(val root: File, val gate: Gate, random: SecureRandom, hook: StepHook = StepHook.NONE) {
        var now = System.currentTimeMillis()
        val dbFile = File(root, "clips.db")
        val storage = SqliteClipStorage(dbFile)
        val bodies = ClipBodyFiles(root)
        val enc = EncryptedBodyFiles(root)
        val authority = ClipAccessAuthority({ now }, null, storage)
        val hasher = ClipHasher(ByteArray(32) { 3 })
        val legacy = ClipRepository(storage, bodies, { hasher.hash(it) }, { now }, authority, enc)
        val secure = SecureClipRepository(storage, storage, bodies, enc, authority, { hasher.hash(it) }, { now }, random, hook)
        val router = ClipOperationRouter(storage, legacy, secure, bodies, gate, authority)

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
}
