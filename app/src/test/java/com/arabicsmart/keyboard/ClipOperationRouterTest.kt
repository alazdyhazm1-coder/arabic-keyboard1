package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.clip.ClipAccessAuthority
import com.arabicsmart.keyboard.clip.ClipAccessDeniedException
import com.arabicsmart.keyboard.clip.ClipAccessOperation
import com.arabicsmart.keyboard.clip.ClipOperationStart
import com.arabicsmart.keyboard.clip.ClipDekEnvelope
import com.arabicsmart.keyboard.clip.ClipDekRecoveryKeyProvider
import com.arabicsmart.keyboard.clip.ClipStreams
import com.arabicsmart.keyboard.clip.ClipMetaCodec
import com.arabicsmart.keyboard.clip.ClipAction
import com.arabicsmart.keyboard.clip.ClipBodyFiles
import com.arabicsmart.keyboard.clip.ClipHasher
import com.arabicsmart.keyboard.clip.ClipLimits
import com.arabicsmart.keyboard.clip.ClipOperationRouter
import com.arabicsmart.keyboard.clip.ClipShareDelivery
import com.arabicsmart.keyboard.clip.PendingShareFileOwnership
import com.arabicsmart.keyboard.clip.PasteSession
import com.arabicsmart.keyboard.clip.ClipRepository
import com.arabicsmart.keyboard.clip.ClipVaultGate
import com.arabicsmart.keyboard.clip.ClipVaultAccessGuard
import com.arabicsmart.keyboard.clip.EncryptedBodyFiles
import com.arabicsmart.keyboard.clip.NewRow
import com.arabicsmart.keyboard.clip.SaveResult
import com.arabicsmart.keyboard.clip.SecureClipRepository
import com.arabicsmart.keyboard.clip.SecurePoints
import com.arabicsmart.keyboard.clip.StepHook
import com.arabicsmart.keyboard.clip.StorageState
import com.arabicsmart.keyboard.clip.UpdateResult
import com.arabicsmart.keyboard.vault.PinAttemptGuard
import com.arabicsmart.keyboard.vault.VaultCore
import com.arabicsmart.keyboard.vault.VaultError
import com.arabicsmart.keyboard.vault.VaultException
import com.arabicsmart.keyboard.vault.VaultSession
import com.arabicsmart.keyboard.vault.VaultSessionAccessToken
import java.io.File
import java.io.IOException
import java.security.SecureRandom
import java.security.KeyPairGenerator
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 8.2-B2-2 — منفّذ التوجيه [ClipOperationRouter]: توجيه LEGACY/ACTIVE/PENDING وحالة الخزنة، عدم وجود
 * رجوع إلى plaintext، حجب ACTIVE بلا جلسة، التعديل الذري وترحيل المقطع الواحد، الحذف المختلط، المصالحة.
 * JVM بتخزين وهمي في الذاكرة وملفات حقيقية (سلامة SQLite الفعلية في اختبارات Instrumentation).
 */
class ClipOperationRouterTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val random = SecureRandom()

    private fun newSession(): VaultSession = VaultCore(
        MemoryVaultStore(),
        SoftHmacKey().also { it.create() },
        PinAttemptGuard(MemoryAttemptStorage(), SoftHmacKey(VaultError.KEY_MISSING), FakeClock()),
        random,
        100_000
    ).setup("123456".toCharArray(), SoftDeviceCipher())

    private val session: VaultSession by lazy { newSession() }

    private class FakeGate : ClipVaultGate {
        data class Snapshot(val session: VaultSession?, val revision: Long)

        val sessionLock = Any()
        private var currentSession: VaultSession? = null
        private var revision = 0L

        @Volatile
        var onSessionChanged: ((VaultSession?, Long) -> Unit)? = null

        var started = false
        val pinWrapKey = ByteArray(32) { (it * 7 + 3).toByte() }
        var pinProofCalls = 0
        var beforePinProofCallback: (() -> Unit)? = null

        var current: VaultSession?
            get() = synchronized(sessionLock) { currentSession }
            set(value) = synchronized(sessionLock) {
                currentSession = value
                revision = Math.addExact(revision, 1L)
                // Keep the guard update under the same monitor as the session replacement.
                onSessionChanged?.invoke(value, revision)
            }

        fun snapshot(): Snapshot = synchronized(sessionLock) {
            Snapshot(currentSession?.takeIf { it.isOpen }, revision)
        }

        override fun encryptionStarted(): Boolean = started

        override fun session(): VaultSession? = snapshot().session

        override fun <T> withVerifiedPinWrapKey(
            pin: CharArray,
            block: (vaultId: ByteArray, pinWrapKey: ByteArray) -> T
        ): T {
            pinProofCalls++
            val active = snapshot().session
                ?: throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NO_SESSION)
            if (!pin.contentEquals("123456".toCharArray())) {
                throw VaultException(VaultError.WRONG_PIN, "wrong PIN")
            }
            val vaultIdCopy = active.vaultId.copyOf()
            val keyCopy = pinWrapKey.copyOf()
            return try {
                beforePinProofCallback?.invoke()
                block(vaultIdCopy, keyCopy)
            } finally {
                vaultIdCopy.fill(0)
                keyCopy.fill(0)
            }
        }
    }

    /**
     * Session-aware guard for this fixture. Every gate replacement advances the guard epoch;
     * capture and effect execution both compare the token against the same current gate snapshot.
     */
    private class FakeVaultGuard(private val gate: FakeGate) : ClipVaultAccessGuard {
        private val lock = gate.sessionLock
        private var epoch = 0L
        private var currentSession: VaultSession? = null
        private var observedGateRevision = -1L

        init {
            gate.onSessionChanged = { session, revision ->
                synchronized(lock) {
                    currentSession = session
                    observedGateRevision = revision
                    epoch = Math.addExact(epoch, 1L)
                }
            }
        }

        override fun capture(session: VaultSession?): VaultSessionAccessToken = synchronized(lock) {
            val snapshot = gate.snapshot()
            val active = snapshot.session
            if (snapshot.revision != observedGateRevision ||
                active == null ||
                !active.isOpen ||
                currentSession !== active ||
                session == null ||
                session !== active
            ) {
                throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NO_SESSION)
            }
            VaultSessionAccessToken(epoch, active.accessIdentity)
        }

        private fun isCurrentLocked(token: VaultSessionAccessToken): Boolean {
            val snapshot = gate.snapshot()
            val active = snapshot.session
            return snapshot.revision == observedGateRevision &&
                active != null &&
                active.isOpen &&
                currentSession === active &&
                epoch == token.epoch &&
                active.accessIdentity === token.sessionIdentity
        }

        override fun matches(token: VaultSessionAccessToken): Boolean? = synchronized(lock) {
            isCurrentLocked(token)
        }

        override fun <T> withCurrent(
            token: VaultSessionAccessToken,
            requireOpenSession: Boolean,
            block: () -> T
        ): T = synchronized(lock) {
            if (!isCurrentLocked(token)) {
                throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NO_SESSION)
            }
            val active = currentSession
                ?: throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NO_SESSION)
            if (requireOpenSession) active.withOpen(block) else block()
        }
    }

    private class FakeRecoveryKeyProvider : ClipDekRecoveryKeyProvider {
        var present = false
        var createCalls = 0
        var corruptEnvelope = false
        private val publicKey by lazy {
            KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair().public
        }

        override fun exists(): Boolean = present

        override fun create() {
            if (present) throw VaultException(VaultError.ALREADY_INITIALIZED, "already exists")
            createCalls++
            present = true
        }

        override fun createEnvelope(
            dek: ByteArray,
            pinWrapKey: ByteArray,
            vaultId: ByteArray,
            clipId: Long
        ): ByteArray {
            if (corruptEnvelope) return byteArrayOf(1, 2, 3)
            return ClipDekEnvelope.create(dek, pinWrapKey, publicKey, vaultId, clipId)
        }
    }

    private inner class Fixture(hook: StepHook = StepHook.NONE) {
        val root: File = tmp.newFolder()
        var now: Long = System.currentTimeMillis()
        val storage = PreviewMemorySecureStorage()
        val bodies = ClipBodyFiles(root)
        val enc = EncryptedBodyFiles(root)
        val gate = FakeGate()
        val vaultGuard = FakeVaultGuard(gate)
        val authority = ClipAccessAuthority({ now }, vaultGuard, storage)
        val hasher = ClipHasher(ByteArray(32) { 3 })
        val legacy = ClipRepository(storage, bodies, { hasher.hash(it) }, { now }, authority, enc)
        val secure = SecureClipRepository(storage, storage, bodies, enc, authority, { hasher.hash(it) }, { now }, random, hook)
        val recovery = FakeRecoveryKeyProvider()
        val router = ClipOperationRouter(storage, legacy, secure, bodies, gate, recovery)

        fun start(withSession: Boolean = true) {
            gate.started = true
            // Setting current notifies FakeVaultGuard and advances its session epoch.
            gate.current = if (withSession) session else null
        }

        fun legacyClip(text: String): Long = saved(router.saveFromEditor(text))

        fun encFiles(): List<File> = File(root, "enc").listFiles()?.toList() ?: emptyList()

        fun tmpFiles(): List<File> = File(root, "enc_tmp").listFiles()?.toList() ?: emptyList()

        fun legacyBodyNames(): List<String> = bodies.listFiles()!!.filter { !it.temp }.map { it.name }
    }

    private fun saved(r: SaveResult): Long {
        assertTrue("expected Saved but was $r", r is SaveResult.Saved)

        return (r as SaveResult.Saved).id
    }

    private fun denied(block: () -> Unit): ClipAccessDeniedException.Reason {
        try {
            block()
        } catch (e: ClipAccessDeniedException) {
            return e.reason
        }

        fail("expected ClipAccessDeniedException")
        throw IllegalStateException()
    }

    private fun assertFailedUnlockPreservesLockedSnapshot(
        f: Fixture,
        id: Long,
        beforeMeta: com.arabicsmart.keyboard.clip.ClipMeta,
        beforeSecure: com.arabicsmart.keyboard.clip.SecureRow,
        oldBodyBytes: ByteArray,
        oldBodyFiles: Set<String>
    ) {
        assertTrue("the pre-transition snapshot is an individually locked ACTIVE row", beforeMeta.locked)
        assertEquals(beforeMeta, f.storage.get(id))
        val afterSecure = f.storage.readSecure(id)!!
        try {
            assertArrayEquals(beforeSecure.fileId!!, afterSecure.fileId!!)
            assertArrayEquals(beforeSecure.metaBlob!!, afterSecure.metaBlob!!)
            assertArrayEquals(beforeSecure.dekWrap!!, afterSecure.dekWrap!!)
            assertArrayEquals(beforeSecure.previewBlob!!, afterSecure.previewBlob!!)
        } finally {
            afterSecure.fileId?.fill(0)
            afterSecure.metaBlob?.fill(0)
            afterSecure.dekWrap?.fill(0)
            afterSecure.previewBlob?.fill(0)
        }
        val oldBody = File(f.root, "enc/" + beforeMeta.bodyFile)
        assertTrue("failed unlock must preserve the original body file", oldBody.isFile)
        val actualBodyBytes = oldBody.readBytes()
        try {
            assertArrayEquals(oldBodyBytes, actualBodyBytes)
        } finally {
            actualBodyBytes.fill(0)
        }
        assertEquals(oldBodyFiles, f.encFiles().map { it.name }.toSet())
        assertTrue(f.tmpFiles().isEmpty())
    }

    private fun issued(result: ClipOperationStart): ClipOperationStart.Issued {
        assertTrue("expected ClipOperationStart.Issued but was $result", result is ClipOperationStart.Issued)
        return result as ClipOperationStart.Issued
    }

    private fun ioHook(point: String) = StepHook { p ->
        if (p == point) {
            throw IOException("injected failure at $p")
        }
    }

    private fun crashHook(point: String) = StepHook { p ->
        if (p == point) {
            throw SimulatedCrash(p)
        }
    }

    private fun closeSessionHook(point: String) = StepHook { p ->
        if (p == point) {
            session.close()
        }
    }

    // ---------------- قبل تهيئة الخزنة: السلوك السابق ----------------

    @Test
    fun beforeTheVaultEverythingBehavesAsTheLegacyRepository() {
        val f = Fixture()
        val id = f.legacyClip("alpha")
        val meta = f.storage.get(id)!!

        assertEquals(StorageState.LEGACY_PLAINTEXT, meta.storageState)
        assertEquals("alpha", f.router.readText(id))
        assertTrue(f.encFiles().isEmpty())
        assertEquals(1, f.legacyBodyNames().size)

        assertEquals(UpdateResult.Updated(id), f.router.updateText(id, "beta"))
        assertEquals("beta", f.router.readText(id))
        assertEquals(ClipAction.EDIT, f.storage.get(id)!!.lastAction)
        assertEquals(f.legacy.snapshot().items, f.router.snapshot().items)
        assertEquals(f.legacy.snapshot().usedBytes, f.router.snapshot().usedBytes)

        assertTrue(f.router.setPinned(id, true))
        assertTrue(f.router.recordAction(id, ClipAction.COPY))
        assertTrue(f.encFiles().isEmpty())
    }

    @Test
    fun beforeTheVaultCaptureSavesThroughTheLegacyPathAndRecordsCopy() {
        val f = Fixture()
        val id = saved(f.router.saveCaptured("captured"))

        assertEquals(ClipAction.COPY, f.storage.get(id)!!.lastAction)
        assertEquals(StorageState.LEGACY_PLAINTEXT, f.storage.get(id)!!.storageState)
        assertTrue(f.encFiles().isEmpty())
    }

    @Test
    fun beforeTheVaultDeletesUseTheLegacyPathAndRemoveTheBodies() {
        val f = Fixture()
        val a = f.legacyClip("one")
        val b = f.legacyClip("two")

        f.router.delete(a)

        assertNull(f.storage.get(a))
        assertEquals(1, f.legacyBodyNames().size)
        assertEquals(listOf(b), f.router.deleteUnpinnedIds())
        assertTrue(f.legacyBodyNames().isEmpty())
    }

    // ---------------- بعد تهيئة الخزنة: الكتابة الجديدة مشفرة فقط ----------------

    @Test
    fun afterTheVaultStartsNewClipsAreActiveEncryptedAndNoPlaintextFileIsCreated() {
        val f = Fixture()

        f.start()

        val id = saved(f.router.saveFromEditor("secret-marker-one"))
        val meta = f.storage.get(id)!!

        assertEquals(StorageState.ACTIVE, meta.storageState)
        assertEquals(ClipAction.EDIT, meta.lastAction)
        assertTrue("no UTF-8 body may appear in the legacy folder", f.legacyBodyNames().isEmpty())
        assertEquals(1, f.encFiles().size)
        assertTrue(f.tmpFiles().isEmpty())
        assertFalse(anyFileContains(f.root, "secret-marker-one"))
        assertEquals("secret-marker-one", f.router.readText(id))

        val captured = saved(f.router.saveCaptured("secret-marker-two"))

        assertEquals(StorageState.ACTIVE, f.storage.get(captured)!!.storageState)
        assertEquals(ClipAction.COPY, f.storage.get(captured)!!.lastAction)
        assertFalse(anyFileContains(f.root, "secret-marker-two"))
    }

    @Test
    fun afterTheVaultStartsWithoutASessionWritesAreDeniedAndNothingIsWritten() {
        val f = Fixture()

        f.start(withSession = false)

        assertEquals(SaveResult.Denied(ClipAccessDeniedException.Reason.NO_SESSION), f.router.saveFromEditor("never stored"))
        assertEquals(SaveResult.Denied(ClipAccessDeniedException.Reason.NO_SESSION), f.router.saveCaptured("never stored"))
        assertTrue(f.storage.allIncludingHidden().isEmpty())
        assertTrue(f.legacyBodyNames().isEmpty())
        assertTrue(f.encFiles().isEmpty())
        assertFalse(anyFileContains(f.root, "never stored"))
    }

    @Test
    fun theVaultStaysStartedEvenIfTheSessionIsClosedLaterAndWritesStillNeverFallBackToPlaintext() {
        val f = Fixture()

        f.start()

        val id = saved(f.router.saveFromEditor("kept"))

        session.close()

        assertEquals(SaveResult.Denied(ClipAccessDeniedException.Reason.NO_SESSION), f.router.saveFromEditor("after lock"))
        assertFalse(anyFileContains(f.root, "after lock"))
        assertEquals(1, f.storage.all().size)
        assertEquals(StorageState.ACTIVE, f.storage.get(id)!!.storageState)
    }

    // ---------------- القراءة والفتح ----------------

    @Test
    fun activeClipsCannotBeDeletedPinnedOrMarkedAfterTheVaultLocks() {
        val f = Fixture()
        f.start()
        val id = saved(f.router.saveFromEditor("locked active clip"))
        val original = f.storage.get(id)!!
        val session = f.gate.current

        f.gate.current = null

        assertFalse(f.router.setPinned(id, true))
        assertFalse(f.router.recordAction(id, ClipAction.SHARE))
        assertEquals(ClipAccessDeniedException.Reason.NO_SESSION, denied { f.router.deleteManyIds(listOf(id)) })
        assertEquals(ClipAccessDeniedException.Reason.NO_SESSION, denied { f.router.deleteUnpinnedIds() })
        assertEquals(ClipAccessDeniedException.Reason.NO_SESSION, denied { f.router.clearAll() })
        assertEquals(ClipAccessDeniedException.Reason.NO_SESSION, denied { f.router.delete(id) })
        assertEquals(original, f.storage.get(id))
        assertEquals(1, f.storage.all().size)
        assertEquals(1, f.encFiles().size)
        assertTrue(f.enc.exists(original.bodyFile))

        f.gate.current = session
        assertEquals("locked active clip", f.router.readText(id))
    }

    @Test
    fun activeReadsAndOpenGoThroughTheSessionAndAreDeniedWithoutOne() {
        val f = Fixture()

        f.start()

        val id = saved(f.router.saveFromEditor("line one\nline two"))

        assertEquals("line one\nline two", f.router.readText(id))

        f.router.openBody(id)!!.use { source ->
            assertEquals("line one\nline two".toByteArray().size.toLong(), source.length)
        }

        assertEquals("line one\nline two", f.router.meta(id)!!.let { f.router.readText(it.id) })

        f.gate.current = null

        assertEquals(ClipAccessDeniedException.Reason.NO_SESSION, denied { f.router.readText(id) })
        assertEquals(ClipAccessDeniedException.Reason.NO_SESSION, denied { f.router.openBody(id) })
        assertEquals(ClipAccessDeniedException.Reason.NO_SESSION, denied { f.router.meta(id) })
    }

    @Test
    fun aSessionClosedMidReadStopsTheStream() {
        val f = Fixture()

        f.start()

        val id = saved(f.router.saveFromEditor("x".repeat(40_000)))
        val source = f.router.openBody(id)!!

        session.close()

        try {
            val buffer = ByteArray(16)

            source.read(0L, buffer, 0, buffer.size)
            fail("a closed session must not keep serving content")
        } catch (e: Exception) {
            // المتوقع: رفض مغلق.
        } finally {
            source.close()
        }
    }

    @Test
    fun theLegacyRepositoryCannotReadOrEditAnActiveBody() {
        val f = Fixture()

        f.start()

        val id = saved(f.router.saveFromEditor("only via secure"))

        assertNull(f.legacy.readText(id))
        assertNull(f.legacy.openBody(id))
        assertEquals(UpdateResult.Failed, f.legacy.updateText(id, "tamper"))
        assertEquals("only via secure", f.router.readText(id))
        assertEquals(1, f.encFiles().size)
    }

    @Test
    fun activeRowsNeverExposeAPreviewFromTheLegacyColumns() {
        val f = Fixture()

        f.start()

        val id = saved(f.router.saveFromEditor("preview must stay encrypted"))
        val row = f.storage.get(id)!!

        assertEquals("", row.preview)
        assertEquals(0, row.charCount)
        assertEquals(0L, row.byteCount)
        assertTrue(f.legacy.snapshot().items.all { it.preview.isEmpty() })

        f.gate.current = null

        assertTrue(f.router.snapshot().items.isEmpty())
    }

    @Test
    fun lockingAnActiveClipRoutesThroughVerifiedPinAndStoresANewIndependentDek() {
        val f = Fixture()
        f.start()
        val text = "router lock secret marker\nثان"
        val id = saved(f.router.saveFromEditor(text))
        val before = f.storage.get(id)!!

        val pin = "123456".toCharArray()
        assertTrue(f.router.lockClip(id, pin))

        val after = f.storage.get(id)!!
        val row = f.storage.readSecure(id)!!
        assertTrue(after.locked)
        assertEquals(StorageState.ACTIVE, after.storageState)
        assertEquals(before.id, after.id)
        assertEquals(before.createdAt, after.createdAt)
        assertEquals(before.updatedAt, after.updatedAt)
        assertEquals(before.pinned, after.pinned)
        assertEquals(before.pinPos, after.pinPos)
        assertEquals(ClipAction.LOCK, after.lastAction)
        assertTrue("locking must record a newer recency stamp", after.lastActionAt > before.lastActionAt)
        assertTrue(f.recovery.present)
        assertEquals(1, f.recovery.createCalls)
        assertEquals(1, f.gate.pinProofCalls)
        assertTrue(pin.all { it == '\u0000' })
        assertFalse(anyFileContains(f.root, text))
        assertEquals(
            ClipAccessDeniedException.Reason.NO_GRANT,
            denied { f.router.readText(id) }
        )

        val dek = ClipDekEnvelope.openForPin(row.dekWrap!!, f.gate.pinWrapKey, session.vaultId, id)
        try {
            f.authority.keysForNew(id, session, dek).use { fresh ->
                f.enc.open(after.bodyFile, id, fresh.wrapper).use { source ->
                    val bytes = ClipStreams.readRange(source, 0L, source.length) { false }!!
                    assertEquals(text, String(bytes, Charsets.UTF_8))
                    bytes.fill(0)
                }
                ClipMetaCodec.open(row.metaBlob!!, fresh.metaKey, id, row.fileId!!)
            }
            try {
                f.enc.open(after.bodyFile, id, session.keyWrapper()).use { source ->
                    ClipStreams.readRange(source, 0L, source.length) { false }
                }
                fail("the old VMK wrapper must not open the locked body")
            } catch (_: Exception) {
                // expected
            }
        } finally {
            dek.fill(0)
            row.fileId?.fill(0)
            row.metaBlob?.fill(0)
            row.dekWrap?.fill(0)
        }
    }

    @Test
    fun pinningLockedActiveClipChangesOnlyMetadataAndNeverGrantsBodyAccess() {
        val f = Fixture()
        f.start()
        val id = saved(f.router.saveFromEditor("metadata-only pin"))
        assertTrue(f.router.lockClip(id, "123456".toCharArray()))
        val before = f.storage.get(id)!!
        val beforeSecure = f.storage.readSecure(id)!!
        val oldFileId = beforeSecure.fileId!!.copyOf()
        val oldMetaBlob = beforeSecure.metaBlob!!.copyOf()
        val oldWrap = beforeSecure.dekWrap!!.copyOf()
        val oldPreview = beforeSecure.previewBlob!!.copyOf()

        try {
            assertTrue(f.router.setPinned(id, true))
            val pinned = f.storage.get(id)!!
            val pinnedSecure = f.storage.readSecure(id)!!
            assertTrue(pinned.locked)
            assertTrue(pinned.pinned)
            assertEquals(before.bodyFile, pinned.bodyFile)
            assertTrue(oldFileId.contentEquals(pinnedSecure.fileId))
            assertTrue(oldMetaBlob.contentEquals(pinnedSecure.metaBlob))
            assertTrue(oldWrap.contentEquals(pinnedSecure.dekWrap))
            assertTrue(oldPreview.contentEquals(pinnedSecure.previewBlob))
            assertEquals(
                ClipAccessDeniedException.Reason.NO_GRANT,
                denied { f.router.readText(id) }
            )

            assertTrue(f.router.setPinned(id, false))
            assertFalse(f.storage.get(id)!!.pinned)
            assertTrue(f.storage.get(id)!!.locked)
            assertEquals(
                ClipAccessDeniedException.Reason.NO_GRANT,
                denied { f.router.readText(id) }
            )
            pinnedSecure.fileId?.fill(0); pinnedSecure.metaBlob?.fill(0)
            pinnedSecure.dekWrap?.fill(0); pinnedSecure.previewBlob?.fill(0)
        } finally {
            oldFileId.fill(0); oldMetaBlob.fill(0); oldWrap.fill(0); oldPreview.fill(0)
            beforeSecure.fileId?.fill(0); beforeSecure.metaBlob?.fill(0)
            beforeSecure.dekWrap?.fill(0); beforeSecure.previewBlob?.fill(0)
        }
    }

    @Test
    fun unlockSuccessPermanentlyReencryptsBodyAndMetadataUnderVmk() {
        val f = Fixture()
        f.start()
        val text = "durable unlock"
        val id = saved(f.router.saveFromEditor(text))
        assertTrue(f.router.lockClip(id, "123456".toCharArray()))
        val lockedRow = f.storage.get(id)!!
        val oldSecure = f.storage.readSecure(id)!!
        val oldFileId = oldSecure.fileId!!.copyOf()
        val oldMeta = oldSecure.metaBlob!!.copyOf()
        val oldWrap = oldSecure.dekWrap!!.copyOf()
        val oldBody = lockedRow.bodyFile
        val recoveryCalls = f.recovery.createCalls
        val pin = "123456".toCharArray()
        try {
            assertTrue(f.router.unlockClip(id, pin))
            assertTrue(pin.all { it == '\u0000' })
            val unlocked = f.storage.get(id)!!
            val currentSecure = f.storage.readSecure(id)!!
            assertFalse(unlocked.locked)
            assertEquals(ClipAction.UNLOCK, unlocked.lastAction)
            assertNotEquals(oldBody, unlocked.bodyFile)
            assertEquals(text, f.router.readText(id))
            assertFalse(oldFileId.contentEquals(currentSecure.fileId!!))
            assertFalse(oldMeta.contentEquals(currentSecure.metaBlob!!))
            assertNull(currentSecure.dekWrap)
            assertNotNull(currentSecure.previewBlob)
            assertEquals(recoveryCalls, f.recovery.createCalls)
            val snapshot = f.router.snapshot().items.first { it.id == id }
            assertFalse(snapshot.locked)
            assertEquals(text, snapshot.preview)
            currentSecure.fileId?.fill(0)
            currentSecure.metaBlob?.fill(0)
            currentSecure.previewBlob?.fill(0)
        } finally {
            pin.fill('\u0000')
            oldFileId.fill(0); oldMeta.fill(0); oldWrap.fill(0)
            oldSecure.fileId?.fill(0); oldSecure.metaBlob?.fill(0)
            oldSecure.dekWrap?.fill(0); oldSecure.previewBlob?.fill(0)
        }
    }

    @Test
    fun lockedActiveClipShowsEncryptedPreviewButBodyRemainsDeniedUntilPermanentUnlock() {
        val f = Fixture()
        f.start()
        val text = "protected snapshot preview"
        val id = saved(f.router.saveFromEditor(text))
        assertTrue(f.router.lockClip(id, "123456".toCharArray()))

        val locked = f.router.snapshot().items.first { it.id == id }
        assertTrue(locked.locked)
        assertEquals(text, locked.preview)
        assertEquals(0, locked.lineCount)
        assertEquals(text.codePointCount(0, text.length), locked.charCount)
        assertEquals(0L, locked.byteCount)
        assertEquals(
            ClipAccessDeniedException.Reason.NO_GRANT,
            denied { f.router.readText(id) }
        )
        val deniedStart = f.router.beginAuthorizedOperation(id, ClipAccessOperation.PUBLISH_TEXT)
        assertTrue(deniedStart is ClipOperationStart.Denied)

        val beforeSecure = f.storage.readSecure(id)!!
        val oldFileId = beforeSecure.fileId!!.copyOf()
        val pin = "123456".toCharArray()
        try {
            assertTrue(f.router.unlockClip(id, pin))
            assertTrue(pin.all { it == '\u0000' })
            val current = f.storage.get(id)!!
            val afterSecure = f.storage.readSecure(id)!!
            assertFalse(current.locked)
            assertFalse(oldFileId.contentEquals(afterSecure.fileId!!))
            assertNull(afterSecure.dekWrap)
            assertEquals(text, f.router.readText(id))
            afterSecure.fileId?.fill(0); afterSecure.metaBlob?.fill(0)
            afterSecure.previewBlob?.fill(0)
        } finally {
            pin.fill('\u0000')
            oldFileId.fill(0)
            beforeSecure.fileId?.fill(0); beforeSecure.metaBlob?.fill(0)
            beforeSecure.dekWrap?.fill(0); beforeSecure.previewBlob?.fill(0)
        }
    }

    @Test
    fun previewProjectionNeverGrantsBodyAccessAndIsHiddenWhenVaultSessionCloses() {
        val f = Fixture()
        f.start()
        val text = "preview projection is not a body grant"
        val id = saved(f.router.saveFromEditor(text))
        assertTrue(f.router.lockClip(id, "123456".toCharArray()))
        assertEquals(text, f.router.snapshot().items.first { it.id == id }.preview)
        assertEquals(
            ClipAccessDeniedException.Reason.NO_GRANT,
            denied { f.router.readText(id) }
        )
        f.gate.current = null
        val hidden = f.router.snapshot().items.first { it.id == id }
        assertTrue(hidden.locked)
        assertEquals("", hidden.preview)
        assertEquals(
            ClipAccessDeniedException.Reason.NO_SESSION,
            denied { f.router.readText(id) }
        )
    }

    @Test
    fun lockAndUnlockInvalidateOldPublicationTicketsAndOnlyFreshUnlockedTicketsPublish() {
        val f = Fixture()
        f.start()
        val id = saved(f.router.saveFromEditor("ticket invalidation"))
        val oldTicket = issued(f.router.beginAuthorizedOperation(id, ClipAccessOperation.PUBLISH_TEXT))
        assertTrue(f.router.lockClip(id, "123456".toCharArray()))
        var oldPublished = false
        assertEquals(
            ClipAccessDeniedException.Reason.NOT_READY,
            denied {
                f.router.withAuthorizedEffect(oldTicket.context, id, ClipAccessOperation.PUBLISH_TEXT) {
                    oldPublished = true
                }
            }
        )
        assertFalse(oldPublished)
        assertEquals(
            ClipAccessDeniedException.Reason.NO_GRANT,
            denied { f.router.readText(id) }
        )

        assertTrue(f.router.unlockClip(id, "123456".toCharArray()))
        assertFalse(f.storage.get(id)!!.locked)
        assertEquals("ticket invalidation", f.router.readText(id))
        val fresh = issued(f.router.beginAuthorizedOperation(id, ClipAccessOperation.PUBLISH_TEXT))
        var freshPublished = false
        f.router.withAuthorizedEffect(fresh.context, id, ClipAccessOperation.PUBLISH_TEXT) {
            freshPublished = true
        }
        assertTrue(freshPublished)
    }

    @Test
    fun wrongPinDoesNotCreateGrantOrChangeLockedRowAndWipesPin() {
        val f = Fixture()
        f.start()
        val id = saved(f.router.saveFromEditor("wrong PIN unlock"))
        assertTrue(f.router.lockClip(id, "123456".toCharArray()))
        val before = f.storage.get(id)!!
        val oldSecure = f.storage.readSecure(id)!!
        val oldWrap = oldSecure.dekWrap!!.copyOf()
        val pin = "000000".toCharArray()
        try {
            f.router.unlockClip(id, pin)
            fail("wrong PIN must be rejected")
        } catch (error: VaultException) {
            assertEquals(VaultError.WRONG_PIN, error.error)
        }
        assertEquals(before, f.storage.get(id))
        assertArrayEquals(oldWrap, f.storage.readSecure(id)!!.dekWrap!!)
        assertTrue(pin.all { it == '\u0000' })
        oldSecure.fileId?.fill(0); oldSecure.metaBlob?.fill(0); oldSecure.dekWrap?.fill(0)
        oldWrap.fill(0)
    }

    @Test
    fun unlockRejectsLegacyBeforePinAndMissingWrapWithoutGrant() {
        val f = Fixture()
        val legacy = f.legacyClip("legacy remains closed")
        f.start()
        val legacyPin = "123456".toCharArray()
        assertFalse(f.router.unlockClip(legacy, legacyPin))
        assertEquals(0, f.gate.pinProofCalls)
        assertTrue(legacyPin.all { it == '\u0000' })
        val id = saved(f.router.saveFromEditor("missing wrap"))
        assertTrue(f.router.lockClip(id, "123456".toCharArray()))
        assertTrue(f.storage.setLockedAndWrap(id, locked = true, dekWrap = null))
        val missingPin = "123456".toCharArray()
        assertFalse(f.router.unlockClip(id, missingPin))
        assertEquals(2, f.gate.pinProofCalls)
        assertTrue(missingPin.all { it == '\u0000' })
    }

    @Test
    fun emergencySessionCloseBetweenContextAndPinCallbackRejectsUnlockWithoutChangingTheLockedClip() {
        val f = Fixture()
        f.start()
        val id = saved(f.router.saveFromEditor("session race"))
        assertTrue(f.router.lockClip(id, "123456".toCharArray()))
        val beforeMeta = f.storage.get(id)!!
        val beforeSecure = f.storage.readSecure(id)!!
        val oldBodyBytes = File(f.root, "enc/" + beforeMeta.bodyFile).readBytes()
        val oldBodyFiles = f.encFiles().map { it.name }.toSet()
        val pin = "123456".toCharArray()
        f.gate.beforePinProofCallback = { session.close() }
        try {
            assertFalse(f.router.unlockClip(id, pin))
            assertTrue(pin.all { it == '\u0000' })
            assertFailedUnlockPreservesLockedSnapshot(f, id, beforeMeta, beforeSecure, oldBodyBytes, oldBodyFiles)
        } finally {
            pin.fill('\u0000')
            beforeSecure.fileId?.fill(0)
            beforeSecure.metaBlob?.fill(0)
            beforeSecure.dekWrap?.fill(0)
            beforeSecure.previewBlob?.fill(0)
            oldBodyBytes.fill(0)
        }
    }

    @Test
    fun replacedVaultSessionAfterUnlockContextCaptureRejectsUnlockWithoutChangingTheLockedClip() {
        val f = Fixture()
        f.start()
        val id = saved(f.router.saveFromEditor("session replacement"))
        assertTrue(f.router.lockClip(id, "123456".toCharArray()))
        val beforeMeta = f.storage.get(id)!!
        val beforeSecure = f.storage.readSecure(id)!!
        val oldBodyBytes = File(f.root, "enc/" + beforeMeta.bodyFile).readBytes()
        val oldBodyFiles = f.encFiles().map { it.name }.toSet()
        val pin = "123456".toCharArray()
        f.gate.beforePinProofCallback = { f.gate.current = newSession() }
        try {
            assertFalse(f.router.unlockClip(id, pin))
            assertTrue(pin.all { it == '\u0000' })
            assertFailedUnlockPreservesLockedSnapshot(f, id, beforeMeta, beforeSecure, oldBodyBytes, oldBodyFiles)
        } finally {
            pin.fill('\u0000')
            beforeSecure.fileId?.fill(0)
            beforeSecure.metaBlob?.fill(0)
            beforeSecure.dekWrap?.fill(0)
            beforeSecure.previewBlob?.fill(0)
            oldBodyBytes.fill(0)
        }
    }

    @Test
    fun permanentLockTransitionClosesPreviouslyIssuedVmkClipKeys() {
        val f = Fixture()
        f.start()
        val id = saved(f.router.saveFromEditor("key revocation on permanent lock"))
        val oldKeys = f.authority.openKeys(f.storage.get(id)!!, session)
        assertTrue(oldKeys.isValid())
        assertTrue(f.router.lockClip(id, "123456".toCharArray()))
        assertFalse(oldKeys.isValid())
        try {
            oldKeys.wrapper.wrap(ByteArray(32) { 1 }, "aad".toByteArray())
            fail("permanent lock must close existing VMK keys for this clip")
        } catch (_: Exception) {
            // expected
        }
    }

    @Test
    fun unlockRequiresCurrentOpenSessionBeforePinProof() {
        val f = Fixture()
        f.start()
        val id = saved(f.router.saveFromEditor("session required"))
        assertTrue(f.router.lockClip(id, "123456".toCharArray()))
        f.gate.current = null
        val pin = "123456".toCharArray()
        assertEquals(
            ClipAccessDeniedException.Reason.NO_SESSION,
            denied { f.router.unlockClip(id, pin) }
        )
        assertEquals(1, f.gate.pinProofCalls)
        assertTrue(pin.all { it == '\u0000' })
    }

    @Test
    fun lockRequiresSessionBeforePinAndRejectsLegacyWithoutCallingPinProof() {
        val f = Fixture()
        val legacy = f.legacyClip("legacy cannot be locked")
        f.start(withSession = false)
        val pin = "123456".toCharArray()
        assertEquals(
            ClipAccessDeniedException.Reason.NO_SESSION,
            denied { f.router.lockClip(legacy, pin) }
        )
        assertEquals(0, f.gate.pinProofCalls)
        assertTrue(pin.all { it == '\u0000' })

        f.start()
        val legacyPin = "123456".toCharArray()
        assertFalse(f.router.lockClip(legacy, legacyPin))
        assertEquals(0, f.gate.pinProofCalls)
        assertTrue(legacyPin.all { it == '\u0000' })
    }

    @Test
    fun missingRecoveryAliasIsNotRecreatedWhenLockedClipsAlreadyDependOnIt() {
        val f = Fixture()
        f.start()
        val lockedDek = ByteArray(32) { 8 }
        val locked = f.secure.createClip(
            "existing locked", session,
            com.arabicsmart.keyboard.clip.LockMaterial(lockedDek, ByteArray(60) { 2 })
        )
        assertTrue(locked is com.arabicsmart.keyboard.clip.SecureSaveResult.Saved)
        val target = saved(f.router.saveFromEditor("new target"))
        val pin = "123456".toCharArray()

        try {
            f.router.lockClip(target, pin)
            fail("missing key with dependent locked clips must be rejected")
        } catch (error: VaultException) {
            assertEquals(VaultError.KEY_MISSING, error.error)
        }
        assertEquals(0, f.recovery.createCalls)
        assertFalse(f.storage.get(target)!!.locked)
        assertTrue(pin.all { it == '\u0000' })
    }

    @Test
    fun anExistingButInvalidRecoveryAliasIsNeverSilentlyReplaced() {
        val f = Fixture()
        f.start()
        val target = saved(f.router.saveFromEditor("target with damaged alias"))
        f.recovery.present = true
        f.recovery.corruptEnvelope = true
        val pin = "123456".toCharArray()

        try {
            f.router.lockClip(target, pin)
            fail("corrupt existing alias output must be rejected")
        } catch (error: VaultException) {
            assertEquals(VaultError.ENVELOPE_CORRUPT, error.error)
        }
        assertEquals(0, f.recovery.createCalls)
        assertFalse(f.storage.get(target)!!.locked)
        assertTrue(f.enc.exists(f.storage.get(target)!!.bodyFile))
        assertTrue(f.tmpFiles().isEmpty())
        assertTrue(pin.all { it == '\u0000' })
    }

    @Test
    fun wrongPinDoesNotCreateOrLockAndTheSuppliedPinBufferIsWiped() {
        val f = Fixture()
        f.start()
        val id = saved(f.router.saveFromEditor("wrong PIN should not lock"))
        val before = f.storage.get(id)!!
        val pin = "000000".toCharArray()
        try {
            f.router.lockClip(id, pin)
            fail("wrong PIN must be rejected")
        } catch (error: VaultException) {
            assertEquals(VaultError.WRONG_PIN, error.error)
        }
        assertEquals(before, f.storage.get(id))
        assertFalse(f.recovery.present)
        assertEquals(0, f.recovery.createCalls)
        assertTrue(pin.all { it == '\u0000' })
    }

    // ---------------- العرض ----------------

    @Test
    fun snapshotMixesLegacyAndActiveAndHidesActiveWithoutASession() {
        val f = Fixture()
        val old = f.legacyClip("old legacy")

        f.start()

        val fresh = saved(f.router.saveFromEditor("new\nactive\nclip"))
        val withSession = f.router.snapshot()

        assertEquals(setOf(old, fresh), withSession.items.map { it.id }.toSet())
        assertTrue(withSession.items.first { it.id == fresh }.preview.startsWith("new"))
        assertEquals(3, withSession.items.first { it.id == fresh }.lineCount)
        assertEquals(fresh, withSession.recentId)

        f.gate.current = null

        val withoutSession = f.router.snapshot()
        assertTrue(withoutSession.items.isEmpty())
        assertEquals(withSession.usedBytes, withoutSession.usedBytes)
        assertEquals(ClipAccessDeniedException.Reason.NO_SESSION, denied { f.router.readText(old) })
        assertNotNull(f.storage.get(old))
        assertEquals(listOf(f.storage.get(old)!!.bodyFile), f.legacyBodyNames())
    }

    // ---------------- التعديل ----------------

    @Test
    fun editingAnActiveClipKeepsIdentityPinOrderAndTimestamps() {
        val f = Fixture()

        f.start()

        val id = saved(f.router.saveFromEditor("before"))

        assertTrue(f.router.setPinned(id, true))

        val before = f.storage.get(id)!!
        val oldFile = before.bodyFile

        f.now += 5_000

        assertEquals(UpdateResult.Updated(id), f.router.updateText(id, "after the edit"))

        val after = f.storage.get(id)!!

        assertEquals(before.id, after.id)
        assertEquals(before.createdAt, after.createdAt)
        assertEquals(before.updatedAt, after.updatedAt)
        assertTrue(after.pinned)
        assertEquals(before.pinPos, after.pinPos)
        assertEquals(StorageState.ACTIVE, after.storageState)
        assertEquals(ClipAction.EDIT, after.lastAction)
        assertNotEquals(oldFile, after.bodyFile)
        assertNotEquals(before.fileIdHex, after.fileIdHex)
        assertFalse(f.enc.exists(oldFile))
        assertEquals(1, f.encFiles().size)
        assertEquals("after the edit", f.router.readText(id))
        assertEquals("after the edit", f.router.snapshot().items.single().preview)
        assertFalse(anyFileContains(f.root, "after the edit"))
    }

    @Test
    fun lockingDuringNewClipCreationPreventsActivationAndCleansThePendingRecord() {
        val f = Fixture(closeSessionHook(SecurePoints.AFTER_VERIFY))
        f.start()

        assertEquals(
            SaveResult.Denied(ClipAccessDeniedException.Reason.NO_SESSION),
            f.router.saveFromEditor("must not activate after lock")
        )
        assertTrue(f.storage.allIncludingHidden().isEmpty())
        assertTrue(f.encFiles().isEmpty())
        assertTrue(f.tmpFiles().isEmpty())
        assertFalse(anyFileContains(f.root, "must not activate after lock"))
    }

    @Test
    fun aFailureBeforeTheSwapKeepsTheOldBodyAndCleansTheNewFile() {
        val f = Fixture(ioHook(SecurePoints.UPD_AFTER_VERIFY))

        f.start()

        val id = saved(f.router.saveFromEditor("original"))
        val before = f.storage.get(id)!!

        assertEquals(UpdateResult.Failed, f.router.updateText(id, "replacement"))

        assertEquals("original", f.router.readText(id))
        assertEquals(before.bodyFile, f.storage.get(id)!!.bodyFile)
        assertEquals(1, f.encFiles().size)
        assertTrue(f.tmpFiles().isEmpty())
    }

    @Test
    fun lockingDuringSingleLegacyMigrationRestoresTheOriginalLegacyClip() {
        val f = Fixture(closeSessionHook(SecurePoints.MIG_AFTER_VERIFY))
        val id = f.legacyClip("legacy source remains")
        val original = f.storage.get(id)!!
        f.start()

        assertEquals(
            UpdateResult.Denied(ClipAccessDeniedException.Reason.NO_SESSION),
            f.router.updateText(id, "edited while locking")
        )

        val after = f.storage.get(id)!!
        assertEquals(StorageState.LEGACY_PLAINTEXT, after.storageState)
        assertEquals(original.bodyFile, after.bodyFile)
        assertEquals(ClipAccessDeniedException.Reason.NO_SESSION, denied { f.router.readText(id) })
        assertEquals(listOf(original.bodyFile), f.legacyBodyNames())
        assertTrue(f.encFiles().isEmpty())
        assertTrue(f.tmpFiles().isEmpty())
    }

    @Test
    fun lockingDuringEncryptedEditKeepsTheOldBodyAndRejectsTheNewOne() {
        val f = Fixture(closeSessionHook(SecurePoints.UPD_AFTER_VERIFY))
        f.start()
        val id = saved(f.router.saveFromEditor("before concurrent lock"))
        val before = f.storage.get(id)!!

        assertEquals(
            UpdateResult.Denied(ClipAccessDeniedException.Reason.NO_SESSION),
            f.router.updateText(id, "must not replace after lock")
        )

        // لا نقرأ بعد القفل؛ نثبت أن سجل المصدر وملفه القديم بقيا كما هما، وأن القراءة أصبحت مرفوضة.
        assertEquals(ClipAccessDeniedException.Reason.NO_SESSION, denied { f.router.readText(id) })
        assertEquals(before.bodyFile, f.storage.get(id)!!.bodyFile)
        assertTrue(f.enc.exists(before.bodyFile))
        assertEquals(1, f.encFiles().size)
        assertTrue(f.tmpFiles().isEmpty())
        assertFalse(anyFileContains(f.root, "must not replace after lock"))
    }

    @Test
    fun aCrashAfterTheNewFileIsCommittedLeavesTheOldBodyAuthoritativeAndReconcileCleansTheOrphan() {
        val f = Fixture(crashHook(SecurePoints.UPD_AFTER_COMMIT))

        f.start()

        val id = saved(f.router.saveFromEditor("original"))

        try {
            f.router.updateText(id, "replacement")
            fail("expected a simulated crash")
        } catch (e: SimulatedCrash) {
            // المتوقع.
        }

        assertEquals("original", f.router.readText(id))
        assertEquals(2, f.encFiles().size)

        f.now += 120_000
        f.router.reconcile()

        assertEquals(1, f.encFiles().size)
        assertEquals("original", f.router.readText(id))
    }

    @Test
    fun editingTheSameTextWritesNothingAndRecordsNoAction() {
        val f = Fixture()

        f.start()

        val id = saved(f.router.saveFromEditor("stable"))
        val before = f.storage.get(id)!!
        val files = f.encFiles().map { it.name }

        assertEquals(UpdateResult.Updated(id), f.router.updateText(id, "stable"))

        val after = f.storage.get(id)!!

        assertEquals(before.bodyFile, after.bodyFile)
        assertEquals(before.lastActionAt, after.lastActionAt)
        assertEquals(files, f.encFiles().map { it.name })
    }

    @Test
    fun editingAnActiveClipIntoAnExistingTextMergesAndRaisesTheExistingClip() {
        val f = Fixture()

        f.start()

        val a = saved(f.router.saveFromEditor("shared text"))
        val b = saved(f.router.saveFromEditor("other text"))

        assertEquals(UpdateResult.MergedInto(a), f.router.updateText(b, "shared text"))

        assertNull(f.storage.get(b))
        assertEquals(1, f.encFiles().size)
        assertEquals("shared text", f.router.readText(a))
        assertEquals(ClipAction.EDIT, f.storage.get(a)!!.lastAction)
    }

    @Test
    fun migrationCandidatesIncludePinnedLegacyAndExcludeLockedOrNonLegacyRows() {
        val f = Fixture()
        val pinned = f.legacyClip("pinned legacy")
        val ordinary = f.legacyClip("ordinary legacy")
        val locked = f.legacyClip("locked legacy")

        f.storage.setPinned(pinned, true, 2)
        f.storage.setLockedAndWrap(locked, true, null)
        f.start()
        val active = saved(f.router.saveFromEditor("active row"))

        assertEquals(listOf(pinned, ordinary), f.router.legacyMigrationCandidates())
        assertFalse(f.router.legacyMigrationCandidates().contains(locked))
        assertFalse(f.router.legacyMigrationCandidates().contains(active))
    }

    @Test
    fun editingALegacyClipAfterTheVaultStartsMigratesOnlyThatClip() {
        val f = Fixture()
        val one = f.legacyClip("one")
        val two = f.legacyClip("two")
        val twoBody = f.storage.get(two)!!.bodyFile

        f.start()

        assertEquals(UpdateResult.Updated(one), f.router.updateText(one, "one edited"))

        assertEquals(StorageState.ACTIVE, f.storage.get(one)!!.storageState)
        assertEquals(StorageState.LEGACY_PLAINTEXT, f.storage.get(two)!!.storageState)
        assertEquals(listOf(twoBody), f.legacyBodyNames())
        assertEquals("one edited", f.router.readText(one))
        assertEquals("two", f.router.readText(two))
        assertEquals(1, f.encFiles().size)
        assertFalse(anyFileContains(f.root, "one edited"))
    }

    @Test
    fun aDeniedMigrationLeavesTheLegacyClipUntouched() {
        val f = Fixture()
        val one = f.legacyClip("one")
        val body = f.storage.get(one)!!.bodyFile

        f.start(withSession = false)

        assertEquals(UpdateResult.Denied(ClipAccessDeniedException.Reason.NO_SESSION), f.router.updateText(one, "changed"))

        assertEquals(StorageState.LEGACY_PLAINTEXT, f.storage.get(one)!!.storageState)
        assertEquals(body, f.storage.get(one)!!.bodyFile)
        assertEquals(ClipAccessDeniedException.Reason.NO_SESSION, denied { f.router.readText(one) })
        assertEquals(listOf(body), f.legacyBodyNames())
        assertTrue(f.encFiles().isEmpty())
        assertTrue(f.storage.allIncludingHidden().all { it.storageState == StorageState.LEGACY_PLAINTEXT })
    }

    @Test
    fun aFailedMigrationKeepsTheLegacySourceAndAllowsAFreshAttempt() {
        val f = Fixture(ioHook(SecurePoints.MIG_AFTER_COMMIT))
        val one = f.legacyClip("one")

        f.start()

        assertEquals(UpdateResult.Failed, f.router.updateText(one, "changed"))

        assertEquals(StorageState.LEGACY_PLAINTEXT, f.storage.get(one)!!.storageState)
        assertEquals("one", f.router.readText(one))
        assertTrue(f.encFiles().isEmpty())
        assertTrue(f.tmpFiles().isEmpty())
    }

    @Test
    fun editingALegacyClipWithIdenticalTextNeverMigrates() {
        val f = Fixture()
        val one = f.legacyClip("one")
        val action = f.storage.get(one)!!.lastActionAt

        f.start()

        assertEquals(UpdateResult.Updated(one), f.router.updateText(one, "one"))

        assertEquals(StorageState.LEGACY_PLAINTEXT, f.storage.get(one)!!.storageState)
        assertEquals(action, f.storage.get(one)!!.lastActionAt)
        assertTrue(f.encFiles().isEmpty())
    }

    @Test
    fun oversizedEditsAreRejectedWithoutMigratingOrWritingAnything() {
        val f = Fixture()
        val legacyId = f.legacyClip("small")
        val tooManyLines = "x\n".repeat(ClipLimits.MAX_LINES + 1)

        f.start()

        val active = saved(f.router.saveFromEditor("active small"))

        assertEquals(UpdateResult.Rejected(ClipLimits.Violation.TOO_MANY_LINES), f.router.updateText(legacyId, tooManyLines))
        assertEquals(UpdateResult.Rejected(ClipLimits.Violation.TOO_MANY_LINES), f.router.updateText(active, tooManyLines))

        assertEquals(StorageState.LEGACY_PLAINTEXT, f.storage.get(legacyId)!!.storageState)
        assertEquals("small", f.router.readText(legacyId))
        assertEquals("active small", f.router.readText(active))
        assertEquals(1, f.encFiles().size)
    }

    // ---------------- التكرار والحدود ----------------

    @Test
    fun duplicateDetectionVerifiesTheActualTextAcrossLegacyAndActive() {
        val f = Fixture()
        val legacyId = f.legacyClip("same")

        f.start()

        assertEquals(SaveResult.Duplicate(legacyId), f.router.saveFromEditor("same"))
        assertEquals(1, f.storage.all().size)
        assertTrue(f.encFiles().isEmpty())

        val active = saved(f.router.saveFromEditor("fresh"))

        assertEquals(SaveResult.Duplicate(active), f.router.saveCaptured("fresh"))
        assertEquals(2, f.storage.all().size)
    }

    @Test
    fun aMatchingLegacyHashWithDifferentTextIsNotADuplicate() {
        val f = Fixture()

        val temp = f.bodies.writeTemp("completely different body")
        val name = f.bodies.newFinalName()

        f.bodies.commitTemp(temp, name)
        f.storage.insert(NewRow(f.now, f.now, 1, 24, 24L, f.hasher.hash("target"), "completely different body", name, ""))

        f.start()

        val id = saved(f.router.saveFromEditor("target"))

        assertEquals(StorageState.ACTIVE, f.storage.get(id)!!.storageState)
        assertEquals(2, f.storage.all().size)
    }

    @Test
    fun theClipCountLimitIsUnchangedAndNothingIsDeletedAutomatically() {
        val f = Fixture()

        for (i in 1..ClipLimits.MAX_CLIPS) {
            f.storage.insert(NewRow(f.now, f.now, 1, 1, 1L, "h$i", "p$i", "file$i.txt", ""))
        }

        f.start()

        assertEquals(SaveResult.Rejected(ClipLimits.Violation.TOO_MANY_CLIPS), f.router.saveFromEditor("one too many"))
        assertEquals(ClipLimits.MAX_CLIPS, f.storage.count())
        assertTrue(f.encFiles().isEmpty())
    }

    // ---------------- التنظيم والحذف على مزيج LEGACY/ACTIVE ----------------

    @Test
    fun pinUnpinAndRecordActionWorkOnMixedClipsWithoutMixingPinAndRecency() {
        val f = Fixture()
        val legacyId = f.legacyClip("legacy clip")

        f.start()

        val active = saved(f.router.saveFromEditor("active clip"))

        assertTrue(f.router.setPinned(legacyId, true))
        assertTrue(f.router.setPinned(active, true))
        assertEquals(2, f.router.snapshot().pinnedCount)
        assertTrue(f.storage.get(legacyId)!!.pinned && f.storage.get(active)!!.pinned)

        assertTrue(f.router.recordAction(legacyId, ClipAction.COPY))
        assertEquals(legacyId, f.router.snapshot().recentId)
        assertEquals(ClipAction.COPY, f.storage.get(legacyId)!!.lastAction)

        assertTrue(f.router.setPinned(active, false))
        assertFalse(f.storage.get(active)!!.pinned)
        assertEquals(1, f.router.snapshot().pinnedCount)
        assertFalse(f.router.recordAction(9_999L, ClipAction.COPY))
        assertFalse(f.router.setPinned(9_999L, true))
    }

    @Test
    fun mixedDeletesKeepPinnedClipsAndRemoveOnlyTheirOwnFiles() {
        val f = Fixture()
        val legacyPlain = f.legacyClip("legacy plain")
        val legacyPinned = f.legacyClip("legacy pinned")

        f.start()

        val activePlain = saved(f.router.saveFromEditor("active plain"))
        val activePinned = saved(f.router.saveFromEditor("active pinned"))

        assertTrue(f.router.setPinned(legacyPinned, true))
        assertTrue(f.router.setPinned(activePinned, true))

        assertEquals(setOf(legacyPlain, activePlain), f.router.deleteUnpinnedIds().toSet())
        assertEquals(setOf(legacyPinned, activePinned), f.storage.all().map { it.id }.toSet())
        assertEquals(1, f.legacyBodyNames().size)
        assertEquals(1, f.encFiles().size)

        assertEquals(listOf(activePinned), f.router.deleteManyIds(listOf(activePinned)))
        assertTrue(f.encFiles().isEmpty())

        f.router.clearAll()

        assertTrue(f.storage.all().isEmpty())
        assertTrue(f.legacyBodyNames().isEmpty())
        assertTrue(f.encFiles().isEmpty())
    }

    // ---------------- PENDING والمصالحة ----------------

    @Test
    fun pendingRowsAreHiddenAndUntouchedByOrdinaryOperations() {
        val f = Fixture()
        val id = f.legacyClip("migrating")
        val row = f.storage.get(id)!!

        f.start()

        assertTrue(f.storage.beginMigration(id, ByteArray(16) { 5 }, row.bodyFile, "dest.enc"))
        assertEquals(StorageState.PENDING, f.storage.get(id)!!.storageState)

        assertTrue(f.router.snapshot().items.isEmpty())
        assertEquals(ClipAccessDeniedException.Reason.NOT_READY, denied { f.router.readText(id) })
        assertEquals(ClipAccessDeniedException.Reason.NOT_READY, denied { f.router.openBody(id) })
        assertEquals(ClipAccessDeniedException.Reason.NOT_READY, denied { f.router.meta(id) })
        assertEquals(UpdateResult.Failed, f.router.updateText(id, "x"))
        assertFalse(f.router.setPinned(id, true))
        assertFalse(f.router.recordAction(id, ClipAction.COPY))

        f.router.delete(id)

        assertTrue(f.router.deleteManyIds(listOf(id)).isEmpty())
        assertTrue(f.router.deleteUnpinnedIds().isEmpty())

        f.router.clearAll()

        assertNotNull(f.storage.getIncludingHidden(id))
        assertEquals(StorageState.PENDING, f.storage.getIncludingHidden(id)!!.storageState)
        assertEquals(listOf(row.bodyFile), f.legacyBodyNames())
    }

    @Test
    fun stalePublicationAndCopyTicketsNeverRunTheirProtectedEffects() {
        val f = Fixture()
        f.start()
        val id = saved(f.router.saveFromEditor("before"))

        val publication = issued(f.router.beginAuthorizedOperation(id, ClipAccessOperation.PUBLISH_TEXT))
        assertEquals(UpdateResult.Updated(id), f.router.updateText(id, "after"))

        var published = 0
        try {
            f.router.withAuthorizedEffect(publication.context, id, ClipAccessOperation.PUBLISH_TEXT) {
                published++
            }
            fail("a publication ticket issued before a body replacement must be rejected")
        } catch (error: ClipAccessDeniedException) {
            assertEquals(ClipAccessDeniedException.Reason.NOT_READY, error.reason)
        }
        assertEquals(0, published)

        val copy = issued(f.router.beginAuthorizedOperation(id, ClipAccessOperation.COPY))
        f.router.delete(id)

        var clipboardWrites = 0
        try {
            f.router.withAuthorizedEffect(copy.context, id, ClipAccessOperation.COPY) {
                clipboardWrites++
            }
            fail("a copy ticket issued before deletion must be rejected")
        } catch (error: ClipAccessDeniedException) {
            assertEquals(ClipAccessDeniedException.Reason.NOT_READY, error.reason)
        }
        assertEquals(0, clipboardWrites)
        assertFalse(f.router.recordAction(id, ClipAction.COPY))
    }

    @Test
    fun successfulCopyEffectRunsOnceAndActionIsRecordedAfterward() {
        val f = Fixture()
        f.start()
        val id = saved(f.router.saveFromEditor("copy me"))
        val copy = issued(f.router.beginAuthorizedOperation(id, ClipAccessOperation.COPY))

        var clipboardWrites = 0
        val copied = f.router.withAuthorizedEffect(copy.context, id, ClipAccessOperation.COPY) {
            clipboardWrites++
            true
        }

        assertTrue(copied)
        assertEquals(1, clipboardWrites)
        assertTrue(f.router.recordAction(id, ClipAction.COPY))
        assertEquals(ClipAction.COPY, f.storage.get(id)!!.lastAction)
    }


    @Test
    fun pasteContextIsRevalidatedBetweenChunksAndFailedPasteIsNotRecorded() {
        val f = Fixture()
        f.start()
        val id = saved(f.router.saveFromEditor("paste source"))
        val paste = issued(f.router.beginAuthorizedOperation(id, ClipAccessOperation.PASTE))

        var committedChunks = 0
        f.router.withAuthorizedEffect(paste.context, id, ClipAccessOperation.PASTE) {
            committedChunks++
        }
        assertEquals(1, committedChunks)

        assertEquals(UpdateResult.Updated(id), f.router.updateText(id, "replacement invalidates paste"))
        try {
            f.router.withAuthorizedEffect(paste.context, id, ClipAccessOperation.PASTE) {
                committedChunks++
            }
            fail("the original PASTE context must be revalidated before the next chunk")
        } catch (error: ClipAccessDeniedException) {
            assertEquals(ClipAccessDeniedException.Reason.NOT_READY, error.reason)
        }

        assertEquals(1, committedChunks)
        assertEquals(ClipAction.EDIT, f.storage.get(id)!!.lastAction)
    }

    @Test
    fun pasteRecordsActionOnceOnlyAfterEveryAuthorizedChunkCompletes() {
        val f = Fixture()
        f.start()
        val id = saved(f.router.saveFromEditor("paste source"))
        val paste = issued(f.router.beginAuthorizedOperation(id, ClipAccessOperation.PASTE))
        val session = PasteSession(listOf("first", "second", "third"), 1)
        var committedChunks = 0
        var actionRecords = 0

        while (session.step(1) {
            f.router.withAuthorizedEffect(paste.context, id, ClipAccessOperation.PASTE) {
                committedChunks++
                true
            }
        }) {
            assertEquals(0, actionRecords)
        }

        assertEquals(PasteSession.State.COMPLETED, session.state)
        assertEquals(3, committedChunks)
        assertEquals(ClipAction.EDIT, f.storage.get(id)!!.lastAction)

        if (session.state == PasteSession.State.COMPLETED) {
            actionRecords++
            assertTrue(f.router.recordAction(id, ClipAction.PASTE))
        }

        assertEquals(1, actionRecords)
        assertEquals(ClipAction.PASTE, f.storage.get(id)!!.lastAction)
    }

    @Test
    fun pasteStopsWhenTheVaultSessionClosesBetweenChunks() {
        val f = Fixture()
        f.start()
        val id = saved(f.router.saveFromEditor("paste source"))
        val paste = issued(f.router.beginAuthorizedOperation(id, ClipAccessOperation.PASTE))

        var committedChunks = 0
        f.router.withAuthorizedEffect(paste.context, id, ClipAccessOperation.PASTE) {
            committedChunks++
        }
        f.gate.current!!.close()

        try {
            f.router.withAuthorizedEffect(paste.context, id, ClipAccessOperation.PASTE) {
                committedChunks++
            }
            fail("a closed vault session must reject the next chunk")
        } catch (error: ClipAccessDeniedException) {
            assertEquals(ClipAccessDeniedException.Reason.NO_SESSION, error.reason)
        }

        assertEquals(1, committedChunks)
        assertEquals(ClipAction.EDIT, f.storage.get(id)!!.lastAction)
    }

    @Test
    fun shareDeliveryLaunchesInsideTheOriginalTicketAndRecordsOnlyAfterLaunch() {
        val f = Fixture()
        f.start()
        val id = saved(f.router.saveFromEditor("share source"))
        val share = issued(f.router.beginAuthorizedOperation(id, ClipAccessOperation.SHARE))
        val events = ArrayList<String>()

        val delivered = ClipShareDelivery.deliver(
            share.context,
            id,
            { context, clipId, operation, effect ->
                f.router.withAuthorizedEffect(context, clipId, operation, effect)
            },
            { events.add("startActivity") },
            {
                events.add("record")
                assertTrue(f.router.recordAction(id, ClipAction.SHARE))
            }
        )

        assertTrue(delivered)
        assertEquals(listOf("startActivity", "record"), events)
        assertEquals(ClipAction.SHARE, f.storage.get(id)!!.lastAction)
    }

    @Test
    fun shareDeliveryRejectsARevokedTicketBeforeStartingOrRecording() {
        val f = Fixture()
        f.start()
        val id = saved(f.router.saveFromEditor("share before revoke"))
        val share = issued(f.router.beginAuthorizedOperation(id, ClipAccessOperation.SHARE))
        assertEquals(UpdateResult.Updated(id), f.router.updateText(id, "share after revoke"))
        val events = ArrayList<String>()

        val delivered = ClipShareDelivery.deliver(
            share.context,
            id,
            { context, clipId, operation, effect ->
                f.router.withAuthorizedEffect(context, clipId, operation, effect)
            },
            { events.add("startActivity") },
            {
                events.add("record")
                f.router.recordAction(id, ClipAction.SHARE)
            }
        )

        assertFalse(delivered)
        assertTrue(events.isEmpty())
        assertEquals(ClipAction.EDIT, f.storage.get(id)!!.lastAction)
    }

    @Test
    fun shareDeliveryDoesNotRecordWhenStartActivityThrows() {
        val f = Fixture()
        f.start()
        val id = saved(f.router.saveFromEditor("share launch failure"))
        val share = issued(f.router.beginAuthorizedOperation(id, ClipAccessOperation.SHARE))
        val events = ArrayList<String>()

        val delivered = ClipShareDelivery.deliver(
            share.context,
            id,
            { context, clipId, operation, effect ->
                f.router.withAuthorizedEffect(context, clipId, operation, effect)
            },
            {
                events.add("startActivity")
                throw IllegalStateException("launch failed")
            },
            {
                events.add("record")
                f.router.recordAction(id, ClipAction.SHARE)
            }
        )

        assertFalse(delivered)
        assertEquals(listOf("startActivity"), events)
        assertEquals(ClipAction.EDIT, f.storage.get(id)!!.lastAction)
    }

    @Test
    fun shareDeliveryStaysSuccessfulWhenRecordingThrowsAndKeepsTheHandedOffFile() {
        val f = Fixture()
        f.start()
        val id = saved(f.router.saveFromEditor("share source"))
        val share = issued(f.router.beginAuthorizedOperation(id, ClipAccessOperation.SHARE))
        val events = ArrayList<String>()
        val handedOffFile = File(f.root, "shared.txt").apply { writeText("shared text") }
        val pendingFiles = PendingShareFileOwnership().also { it.track(handedOffFile) }

        val delivered = ClipShareDelivery.deliver(
            share.context,
            id,
            { context, clipId, operation, effect ->
                f.router.withAuthorizedEffect(context, clipId, operation, effect)
            },
            { events.add("startActivity") },
            {
                events.add("record")
                throw IllegalStateException("recording failed after launch")
            }
        )

        if (delivered) {
            pendingFiles.markLaunched(handedOffFile)
        } else if (pendingFiles.takeForDiscard(handedOffFile)) {
            handedOffFile.delete()
        }

        assertTrue(delivered)
        assertEquals(listOf("startActivity", "record"), events)
        assertFalse(pendingFiles.takeForDiscard(handedOffFile))
        assertTrue(handedOffFile.isFile)
        assertEquals(ClipAction.EDIT, f.storage.get(id)!!.lastAction)
    }

    @Test
    fun reconcileDefersWithoutASessionAndCompletesAnInterruptedCreateWithOne() {
        val f = Fixture(crashHook(SecurePoints.AFTER_TEMP_WRITE))

        f.start()

        try {
            f.router.saveFromEditor("interrupted create")
            fail("expected a simulated crash")
        } catch (e: SimulatedCrash) {
            // المتوقع.
        }

        val id = f.storage.allIncludingHidden().single().id

        assertEquals(StorageState.PENDING, f.storage.getIncludingHidden(id)!!.storageState)
        assertTrue(f.router.snapshot().items.isEmpty())

        f.now += 120_000
        f.gate.current = null
        f.router.reconcile()

        assertEquals(StorageState.PENDING, f.storage.getIncludingHidden(id)!!.storageState)

        f.gate.current = session
        f.router.reconcile()

        assertEquals(StorageState.ACTIVE, f.storage.get(id)!!.storageState)
        assertEquals("interrupted create", f.router.readText(id))
    }

    @Test
    fun initializedVaultHidesLegacySnapshotAndRejectsLegacyReadsWithoutSession() {
        val f = Fixture()
        val id = f.legacyClip("legacy-session-secret")
        f.start(withSession = false)
        val snapshot = f.router.snapshot()
        assertTrue(snapshot.items.isEmpty())
        assertEquals(ClipAccessDeniedException.Reason.NO_SESSION, denied { f.router.meta(id) })
        assertEquals(ClipAccessDeniedException.Reason.NO_SESSION, denied { f.router.readText(id) })
        assertEquals(StorageState.LEGACY_PLAINTEXT, f.storage.get(id)!!.storageState)
        assertEquals(listOf(f.storage.get(id)!!.bodyFile), f.legacyBodyNames())
    }

    @Test
    fun mixedSnapshotDoesNotExposeLegacyRowsWhenVaultSessionIsGone() {
        val f = Fixture()
        val legacyId = f.legacyClip("legacy-mixed-secret")
        f.start()
        saved(f.router.saveFromEditor("active-mixed-secret"))
        f.gate.current = null
        val snapshot = f.router.snapshot()
        assertTrue(snapshot.items.isEmpty())
        assertNotNull(f.storage.get(legacyId))
        assertEquals(listOf(f.storage.get(legacyId)!!.bodyFile), f.legacyBodyNames())
    }

    @Test
    fun legacyBodySourceRechecksTheOriginalSessionBeforeEveryRead() {
        val f = Fixture()
        val id = f.legacyClip("legacy-body-secret")
        f.start()
        val source = f.router.openBody(id)!!
        val buffer = ByteArray(4)
        assertTrue(source.length > 0L)
        f.gate.current = null
        assertEquals(ClipAccessDeniedException.Reason.NO_SESSION, denied {
            source.read(0L, buffer, 0, buffer.size)
        })
        source.close()
    }

    @Test
    fun legacyMutationsAndDeletesAreRejectedWithoutSessionAndRecoverWithANewSession() {
        val f = Fixture()
        val id = f.legacyClip("legacy-mutation-secret")
        f.start()
        val original = f.storage.get(id)!!
        f.gate.current = null
        assertFalse(f.router.setPinned(id, true))
        assertFalse(f.router.setPinned(id, false))
        assertFalse(f.router.recordAction(id, ClipAction.SHARE))
        assertEquals(ClipAccessDeniedException.Reason.NO_SESSION, denied { f.router.delete(id) })
        assertEquals(ClipAccessDeniedException.Reason.NO_SESSION, denied {
            f.router.deleteManyIds(listOf(id))
        })
        assertEquals(ClipAccessDeniedException.Reason.NO_SESSION, denied {
            f.router.deleteUnpinnedIds()
        })
        assertEquals(ClipAccessDeniedException.Reason.NO_SESSION, denied {
            f.router.clearAll()
        })
        val unchanged = f.storage.get(id)!!
        assertEquals(original.pinned, unchanged.pinned)
        assertEquals(original.pinPos, unchanged.pinPos)
        assertEquals(original.lastAction, unchanged.lastAction)
        assertEquals(original.lastActionAt, unchanged.lastActionAt)
        assertNotNull(f.storage.get(id))
        f.gate.current = session
        assertEquals("legacy-mutation-secret", f.router.readText(id))
        assertTrue(f.router.setPinned(id, true))
        assertTrue(f.router.recordAction(id, ClipAction.SHARE))
    }

    @Test
    fun legacyPasteTicketCannotRunAfterItsVaultSessionIsReplaced() {
        val f = Fixture()
        val id = f.legacyClip("legacy-ticket-secret")
        f.start()
        val issued = issued(f.router.beginAuthorizedOperation(id, ClipAccessOperation.PASTE))
        var effects = 0
        f.gate.current = null
        assertEquals(ClipAccessDeniedException.Reason.NO_SESSION, denied {
            f.router.withAuthorizedEffect(issued.context, id, ClipAccessOperation.PASTE) { effects++ }
        })
        assertEquals(0, effects)
    }

}
