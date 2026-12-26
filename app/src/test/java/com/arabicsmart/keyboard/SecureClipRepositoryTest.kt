package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.clip.UnicodeText
import com.arabicsmart.keyboard.clip.NewRow
import com.arabicsmart.keyboard.clip.ClipLimits
import com.arabicsmart.keyboard.clip.ClipMeta
import com.arabicsmart.keyboard.clip.BodyFormat
import com.arabicsmart.keyboard.clip.ClipAccessAuthority
import com.arabicsmart.keyboard.vault.VaultSessionAccessToken
import com.arabicsmart.keyboard.clip.ClipVaultAccessGuard
import com.arabicsmart.keyboard.clip.ClipAccessOperation
import com.arabicsmart.keyboard.clip.ClipDekEnvelope
import com.arabicsmart.keyboard.clip.ClipOperationStart
import com.arabicsmart.keyboard.clip.ClipStreams
import com.arabicsmart.keyboard.clip.SecureContentHasher
import com.arabicsmart.keyboard.clip.Utf8
import com.arabicsmart.keyboard.clip.ClipAccessDeniedException
import com.arabicsmart.keyboard.clip.ClipAction
import com.arabicsmart.keyboard.clip.ClipOrdering
import com.arabicsmart.keyboard.clip.ClipBodyFiles
import com.arabicsmart.keyboard.clip.ClipHasher
import com.arabicsmart.keyboard.clip.ClipMetaCodec
import com.arabicsmart.keyboard.clip.ClipReconcilerV3
import com.arabicsmart.keyboard.clip.ClipRepository
import com.arabicsmart.keyboard.clip.DeleteReport
import com.arabicsmart.keyboard.clip.EncryptedBodyFiles
import com.arabicsmart.keyboard.clip.LockMaterial
import com.arabicsmart.keyboard.clip.MigrateResult
import com.arabicsmart.keyboard.clip.PendingKind
import com.arabicsmart.keyboard.clip.SaveResult
import com.arabicsmart.keyboard.clip.SecureClipRepository
import com.arabicsmart.keyboard.clip.SecureClipView
import com.arabicsmart.keyboard.clip.SecurePoints
import com.arabicsmart.keyboard.clip.SecureSaveResult
import com.arabicsmart.keyboard.clip.SecureUpdateResult
import com.arabicsmart.keyboard.clip.StepHook
import com.arabicsmart.keyboard.clip.StorageState
import com.arabicsmart.keyboard.clip.UpdateResult
import com.arabicsmart.keyboard.vault.KeyPurpose
import com.arabicsmart.keyboard.vault.PinAttemptGuard
import com.arabicsmart.keyboard.vault.VaultCore
import com.arabicsmart.keyboard.vault.VaultError
import com.arabicsmart.keyboard.vault.VaultSession
import com.arabicsmart.keyboard.vault.purposeKey
import java.io.File
import java.io.IOException
import java.security.SecureRandom
import java.security.KeyPairGenerator
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 8.2-B1 — المستودع المشفر: تسلسل D3، الحالات، حجب البيانات الوصفية، التفويض المركزي (D2-A)،
 * المصالحة والتعافي من الانقطاع. اختبارات JVM بتخزين وهمي في الذاكرة وملفات حقيقية؛ سلامة SQLite
 * الفعلية على Android تُختبر في اختبارات Instrumentation.
 */
private class FakeClipVaultAccessGuard : ClipVaultAccessGuard {
    var current: VaultSession? = null
    var epoch: Long = 1L

    override fun capture(session: VaultSession?): VaultSessionAccessToken {
        val active = current
        if (session != null && active !== session) {
            throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NO_SESSION)
        }
        return VaultSessionAccessToken(epoch, active?.accessIdentity)
    }

    override fun matches(token: VaultSessionAccessToken): Boolean? =
        epoch == token.epoch && current?.accessIdentity === token.sessionIdentity

    override fun <T> withCurrent(
        token: VaultSessionAccessToken,
        requireOpenSession: Boolean,
        block: () -> T
    ): T {
        if (matches(token) != true) {
            throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NO_SESSION)
        }
        val active = current
        if (active != null) return active.withOpen(block)
        if (requireOpenSession) {
            throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NO_SESSION)
        }
        return block()
    }
}


/** ذاكرة اختبارية تحتفظ بعمود إسقاط المعاينة المشفر وتنفّذ عمليات انتقاله الذرية. */
internal class PreviewMemorySecureStorage(
    private val backing: MemorySecureStorage = MemorySecureStorage()
) : com.arabicsmart.keyboard.clip.ClipStorage by backing,
    com.arabicsmart.keyboard.clip.SecureRowStorage by backing,
    com.arabicsmart.keyboard.clip.ClipMigrationMaintenance by backing {

    private val previews = HashMap<Long, ByteArray>()

    override fun allIncludingHidden(): List<ClipMeta> =
        backing.allIncludingHidden()

    override fun getIncludingHidden(id: Long): ClipMeta? =
        backing.getIncludingHidden(id)

    var migrationDatabaseState: com.arabicsmart.keyboard.clip.ClipMigrationDatabaseState
        get() = backing.migrationDatabaseState
        set(value) {
            backing.migrationDatabaseState = value
        }

    fun setLockedAndWrap(
        id: Long,
        locked: Boolean,
        dekWrap: ByteArray?
    ): Boolean = backing.setLockedAndWrap(id, locked, dekWrap)

    fun setMetaBlobForTest(id: Long, blob: ByteArray): Boolean =
        backing.setMetaBlobForTest(id, blob)

    override fun readSecure(id: Long): com.arabicsmart.keyboard.clip.SecureRow? {
        val row = backing.readSecure(id) ?: return null
        return com.arabicsmart.keyboard.clip.SecureRow(row.fileId, row.metaBlob, row.dekWrap, previews[id]?.copyOf())
    }

    override fun activateCreateWithPreview(
        id: Long, metaBlob: ByteArray, dekWrap: ByteArray?, previewBlob: ByteArray
    ): Boolean {
        val ok = backing.activateCreate(id, metaBlob, dekWrap)
        if (ok) previews[id] = previewBlob.copyOf()
        return ok
    }

    override fun activateMigrationWithPreview(id: Long, metaBlob: ByteArray, previewBlob: ByteArray): Boolean {
        val ok = backing.activateMigration(id, metaBlob)
        if (ok) previews[id] = previewBlob.copyOf()
        return ok
    }

    override fun replaceActiveContentWithPreview(
        id: Long, expectedBodyFile: String, newBodyFile: String, newFileId: ByteArray,
        metaBlob: ByteArray, previewBlob: ByteArray
    ): Boolean {
        val ok = backing.replaceActiveContent(id, expectedBodyFile, newBodyFile, newFileId, metaBlob)
        if (ok) previews[id] = previewBlob.copyOf()
        return ok
    }

    override fun replaceActiveContentAndLockWithPreview(
        id: Long, expectedBodyFile: String, expectedFileId: ByteArray, newBodyFile: String,
        newFileId: ByteArray, metaBlob: ByteArray, dekWrap: ByteArray,
        previewBlob: ByteArray, actionAt: Long
    ): Boolean {
        val ok = backing.replaceActiveContentAndLock(id, expectedBodyFile, expectedFileId, newBodyFile, newFileId, metaBlob, dekWrap)
        if (ok) {
            previews[id] = previewBlob.copyOf()
            backing.recordAction(id, com.arabicsmart.keyboard.clip.ClipAction.LOCK, actionAt)
        }
        return ok
    }

    override fun replaceActiveContentAndUnlock(
        id: Long, expectedBodyFile: String, expectedFileId: ByteArray, newBodyFile: String,
        newFileId: ByteArray, metaBlob: ByteArray, previewBlob: ByteArray, actionAt: Long
    ): Boolean {
        val before = backing.getIncludingHidden(id) ?: return false
        val secure = backing.readSecure(id) ?: return false
        try {
            if (!before.locked || before.bodyFile != expectedBodyFile ||
                secure.fileId?.contentEquals(expectedFileId) != true || secure.dekWrap == null
            ) return false
            val ok = backing.replaceActiveContent(id, expectedBodyFile, newBodyFile, newFileId, metaBlob)
            if (ok && backing.setLockedAndWrap(id, false, null)) {
                previews[id] = previewBlob.copyOf()
                backing.recordAction(id, com.arabicsmart.keyboard.clip.ClipAction.UNLOCK, actionAt)
                return true
            }
            return false
        } finally {
            secure.fileId?.fill(0)
            secure.metaBlob?.fill(0)
            secure.dekWrap?.fill(0)
            secure.previewBlob?.fill(0)
        }
    }

    override fun updatePreviewBlob(id: Long, expectedFileId: ByteArray, previewBlob: ByteArray): Boolean {
        val meta = backing.getIncludingHidden(id) ?: return false
        val secure = backing.readSecure(id) ?: return false
        if (meta.storageState != com.arabicsmart.keyboard.clip.StorageState.ACTIVE || meta.locked ||
            secure.fileId?.contentEquals(expectedFileId) != true || previews.containsKey(id)
        ) return false
        previews[id] = previewBlob.copyOf()
        return true
    }
}

class SecureClipRepositoryTest {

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

    private inner class Fixture {
        val root: File = tmp.newFolder()
        var now: Long = System.currentTimeMillis()
        val storage = PreviewMemorySecureStorage()
        val legacyBodies = ClipBodyFiles(root)
        val enc = EncryptedBodyFiles(root)
        val guard = FakeClipVaultAccessGuard().also { it.current = session }
        val authority = ClipAccessAuthority({ now }, guard, storage)


        private val hasher = ClipHasher(ByteArray(32) { 3 })
        val legacyRepo = ClipRepository(storage, legacyBodies, { hasher.hash(it) }, { now }, authority, enc)

        fun secure(hook: StepHook = StepHook.NONE) = SecureClipRepository(
            storage, storage, legacyBodies, enc, authority, { hasher.hash(it) }, { now }, random, hook
        )

        fun legacyClip(text: String): Long = (legacyRepo.save(text) as SaveResult.Saved).id

        fun encFiles(): List<File> = File(root, "enc").listFiles()?.toList() ?: emptyList()

        fun tmpFiles(): List<File> = File(root, "enc_tmp").listFiles()?.toList() ?: emptyList()
    }

    private fun saved(r: SecureSaveResult): Long {
        assertTrue("expected Saved but was $r", r is SecureSaveResult.Saved)

        return (r as SecureSaveResult.Saved).id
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

    private fun failsIo(block: () -> Unit) {
        try {
            block()
            fail("expected IOException")
        } catch (e: IOException) {
            // المتوقع.
        }
    }

    private fun crashAt(point: String) = StepHook { p ->
        if (p == point) {
            throw SimulatedCrash(p)
        }
    }

    private fun crashDuring(block: () -> Unit) {
        try {
            block()
            fail("expected a simulated crash")
        } catch (e: SimulatedCrash) {
            // المتوقع.
        }
    }

    private fun key32() = ByteArray(32).also { random.nextBytes(it) }

    private fun guardedSecure(
        f: Fixture,
        activeSession: VaultSession
    ): Pair<SecureClipRepository, ClipAccessAuthority> {
        val guard = FakeClipVaultAccessGuard().also { it.current = activeSession }
        val authority = ClipAccessAuthority({ f.now }, guard, f.storage)
        val hasher = ClipHasher(ByteArray(32) { 3 })
        val repository = SecureClipRepository(
            f.storage, f.storage, f.legacyBodies, f.enc, authority,
            { hasher.hash(it) }, { f.now }, random
        )
        return repository to authority
    }

    private data class UnlockFixture(
        val repository: SecureClipRepository,
        val authority: ClipAccessAuthority,
        val id: Long,
        val pinWrapKey: ByteArray
    )

    private data class UnlockFailureSnapshot(
        val meta: ClipMeta,
        val fileId: ByteArray?,
        val metaBlob: ByteArray?,
        val dekWrap: ByteArray?,
        val previewBlob: ByteArray?,
        val bodyDigest: ByteArray,
        val finalFiles: Set<String>
    )

    private fun lockedFixtureForUnlock(f: Fixture, live: VaultSession, text: String): UnlockFixture {
        val (repository, authority) = guardedSecure(f, live)
        val id = saved(repository.createClip(text, live))
        val editTicket = repository.beginAuthorizedOperation(
            id, ClipAccessOperation.EDIT, live
        ) as ClipOperationStart.Issued
        val dek = key32()
        val pinWrapKey = key32()
        val wrap = ClipDekEnvelope.create(
            dek,
            pinWrapKey,
            KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair().public,
            live.vaultId,
            id
        )
        try {
            assertTrue(repository.lockActiveClip(id, live, editTicket.context, LockMaterial(dek, wrap)))
        } finally {
            dek.fill(0)
            wrap.fill(0)
        }
        return UnlockFixture(repository, authority, id, pinWrapKey)
    }

    private fun snapshotUnlockFailure(f: Fixture, id: Long): UnlockFailureSnapshot {
        val meta = f.storage.get(id)!!.copy()
        val row = f.storage.readSecure(id)!!
        val snapshot = UnlockFailureSnapshot(
            meta = meta,
            fileId = row.fileId?.copyOf(),
            metaBlob = row.metaBlob?.copyOf(),
            dekWrap = row.dekWrap?.copyOf(),
            previewBlob = row.previewBlob?.copyOf(),
            bodyDigest = java.security.MessageDigest.getInstance("SHA-256")
                .digest(File(f.root, "enc/${meta.bodyFile}").readBytes()),
            finalFiles = f.encFiles().map { it.name }.toSet()
        )
        row.fileId?.fill(0)
        row.metaBlob?.fill(0)
        row.dekWrap?.fill(0)
        row.previewBlob?.fill(0)
        return snapshot
    }

    private fun assertUnlockFailureSnapshot(f: Fixture, id: Long, expected: UnlockFailureSnapshot) {
        assertEquals("complete ClipMeta row changed", expected.meta, f.storage.get(id))
        val row = f.storage.readSecure(id)!!
        fun sameBytes(left: ByteArray?, right: ByteArray?): Boolean =
            if (left == null) right == null else right != null && left.contentEquals(right)
        try {
            assertTrue("file_id changed", sameBytes(expected.fileId, row.fileId))
            assertTrue("meta_blob changed", sameBytes(expected.metaBlob, row.metaBlob))
            assertTrue("dek_wrap changed", sameBytes(expected.dekWrap, row.dekWrap))
            assertTrue("preview_blob changed", sameBytes(expected.previewBlob, row.previewBlob))
        } finally {
            row.fileId?.fill(0)
            row.metaBlob?.fill(0)
            row.dekWrap?.fill(0)
            row.previewBlob?.fill(0)
        }
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest(File(f.root, "enc/${expected.meta.bodyFile}").readBytes())
        assertTrue("old body bytes changed", expected.bodyDigest.contentEquals(digest))
        assertEquals("new final body files remain", expected.finalFiles, f.encFiles().map { it.name }.toSet())
        assertTrue("temporary body files remain", f.tmpFiles().isEmpty())
        assertTrue("old body disappeared", f.enc.exists(expected.meta.bodyFile))
    }

    private fun wipeUnlockFailureSnapshot(snapshot: UnlockFailureSnapshot) {
        snapshot.fileId?.fill(0)
        snapshot.metaBlob?.fill(0)
        snapshot.dekWrap?.fill(0)
        snapshot.previewBlob?.fill(0)
        snapshot.bodyDigest.fill(0)
    }

    private fun validDekWrap(dek: ByteArray, activeSession: VaultSession, clipId: Long): ByteArray {
        val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val pinWrapKey = key32()
        return try {
            ClipDekEnvelope.create(dek, pinWrapKey, pair.public, activeSession.vaultId, clipId)
        } finally {
            pinWrapKey.fill(0)
        }
    }

    @Test
    fun unlockFailuresAtPreCommitFileStepsPreserveTheWholeLockedRowAndNeverGrantAccess() {
        val f = Fixture()
        val live = newSession()
        val prepared = lockedFixtureForUnlock(f, live, "unit unlock failure snapshot")
        val snapshot = snapshotUnlockFailure(f, prepared.id)
        val points = listOf(
            SecurePoints.UNLOCK_AFTER_TEMP_WRITE,
            SecurePoints.UNLOCK_AFTER_COMMIT,
            SecurePoints.UNLOCK_AFTER_VERIFY
        )

        try {
            for (point in points) {
                val repository = SecureClipRepository(
                    f.storage, f.storage, f.legacyBodies, f.enc, prepared.authority,
                    { ClipHasher(ByteArray(32) { 3 }).hash(it) }, { f.now }, random,
                    StepHook { reached ->
                        if (reached == point) throw IllegalStateException("injected $point")
                    }
                )
                val context = repository.beginUnlockContext(prepared.id, live)
                    ?: throw AssertionError("unlock context missing at $point")
                val vaultId = live.vaultId.copyOf()
                try {
                    assertFalse(
                        "failure at $point must leave the clip locked",
                        repository.unlockClip(prepared.id, context, live, vaultId, prepared.pinWrapKey)
                    )
                } finally {
                    vaultId.fill(0)
                }

                assertUnlockFailureSnapshot(f, prepared.id, snapshot)
                try {
                    repository.readText(prepared.id, live)
                    fail("failed unlock must not authorize a body read")
                } catch (error: ClipAccessDeniedException) {
                    assertEquals(ClipAccessDeniedException.Reason.NO_GRANT, error.reason)
                }
            }
        } finally {
            prepared.pinWrapKey.fill(0)
            wipeUnlockFailureSnapshot(snapshot)
            live.close()
        }
    }

    // ---------------- الإنشاء والعرض ----------------



    @Test
    fun secureMergeInvalidatesOnlyTheDeletedClipsTicket() {
        val f = Fixture()
        val activeSession = session
        val guard = FakeClipVaultAccessGuard().also { it.current = activeSession }
        val authority = ClipAccessAuthority({ f.now }, guard, f.storage)
        val hash = ClipHasher(ByteArray(32) { 3 })
        val secure = SecureClipRepository(
            f.storage, f.storage, f.legacyBodies, f.enc, authority,
            { hash.hash(it) }, { f.now }, random
        )
        val edited = saved(secure.createClip("encrypted edited", activeSession))
        val target = saved(secure.createClip("encrypted target", activeSession))
        val editedTicket = authority.issueTicket(edited, ClipAccessOperation.PUBLISH_TEXT, activeSession)!!
        val targetTicket = authority.issueTicket(target, ClipAccessOperation.PUBLISH_TEXT, session)!!

        assertEquals(
            SecureUpdateResult.MergedInto(target),
            secure.updateText(edited, "encrypted target", activeSession)
        )

        denied {
            authority.withAuthorizedEffect(editedTicket, edited, ClipAccessOperation.PUBLISH_TEXT) {}
        }
        var targetRan = false
        authority.withAuthorizedEffect(targetTicket, target, ClipAccessOperation.PUBLISH_TEXT) {
            targetRan = true
        }
        assertTrue(targetRan)
    }


    @Test
    fun secureClearAllInvalidatesEveryDeletedLegacyTicket() {
        val f = Fixture()
        val a = f.legacyClip("clear-a")
        val b = f.legacyClip("clear-b")
        val aTicket = f.authority.issueTicket(a, ClipAccessOperation.PUBLISH_TEXT)!!
        val bTicket = f.authority.issueTicket(b, ClipAccessOperation.PUBLISH_TEXT)!!

        val report = f.secure().clearAll()

        assertEquals(setOf(a, b), report.deleted.toSet())
        assertNull(f.storage.get(a))
        assertNull(f.storage.get(b))
        denied { f.authority.withAuthorizedEffect(aTicket, a, ClipAccessOperation.PUBLISH_TEXT) {} }
        denied { f.authority.withAuthorizedEffect(bTicket, b, ClipAccessOperation.PUBLISH_TEXT) {} }
    }

    @Test
    fun secureDeleteManyInvalidatesLegacyTicketBeforeCleaningTheBody() {
        val f = Fixture()
        val id = f.legacyClip("secure-delete-legacy")
        val ticket = f.authority.issueTicket(id, ClipAccessOperation.PUBLISH_TEXT)!!

        val report = f.secure().deleteMany(listOf(id))

        assertEquals(listOf(id), report.deleted)
        assertNull(f.storage.get(id))
        denied {
            f.authority.withAuthorizedEffect(ticket, id, ClipAccessOperation.PUBLISH_TEXT) {}
        }
        assertTrue(f.legacyBodies.listFiles()!!.none { it.name.endsWith(".txt") })
    }

    @Test
    fun aCreatedClipIsActiveEncryptedAndShowsDecryptedMetadataOnlyInTheList() {
        val f = Fixture()
        val text = "نص سري MARKER-ONE\nسطر ثانٍ"
        val id = saved(f.secure().createClip(text, session))
        val meta = f.storage.get(id)!!

        assertEquals(StorageState.ACTIVE, meta.storageState)
        assertEquals(PendingKind.NONE, meta.pendingKind)
        assertEquals(BodyFormat.ENCRYPTED_V1, meta.formatVersion)
        assertEquals(32, meta.fileIdHex!!.length)
        assertFalse(meta.locked)

        // الأعمدة الصريحة محايدة، والمحتوى الحساس لا يوجد إلا داخل الـblob المشفر.
        assertEquals("", meta.preview)
        assertEquals(0, meta.charCount)
        assertEquals(0, meta.lineCount)
        assertEquals(0L, meta.byteCount)
        assertEquals("", meta.previewTail)

        val view = f.secure().list(session).single()

        assertEquals(SecureClipView.Status.VISIBLE, view.status)
        assertTrue(view.content!!.preview.contains("MARKER-ONE"))
        assertEquals(text.codePointCount(0, text.length), view.content!!.charCount)
        assertEquals(2, view.content!!.lineCount)
        assertEquals(64, view.content!!.contentHash.length)
    }

    @Test
    fun noPlaintextExistsOnDiskOrInTheStoredBlobs() {
        val f = Fixture()
        val id = saved(f.secure().createClip("MARKER-DISK-777 نص", session))
        val secure = f.storage.readSecure(id)!!

        assertFalse(anyFileContains(f.root, "MARKER-DISK-777"))
        assertFalse(containsBytes(secure.metaBlob!!, "MARKER-DISK-777".toByteArray()))
        assertTrue(f.legacyBodies.listFiles()!!.isEmpty())
        assertEquals(1, f.encFiles().size)
        assertTrue(f.tmpFiles().isEmpty())
    }

    @Test
    fun aPendingRecordIsNeverVisibleBeforeActivation() {
        val f = Fixture()
        val seen = ArrayList<Triple<String, Int, Int>>()

        val hook = StepHook { p -> seen.add(Triple(p, f.storage.all().size, f.storage.allIncludingHidden().size)) }

        saved(f.secure(hook).createClip("hidden until active", session))

        assertEquals(SecurePoints.CREATE_POINTS, seen.map { it.first })

        for ((point, visible, total) in seen) {
            assertEquals(1, total)
            assertEquals(point, if (point == SecurePoints.AFTER_ACTIVATE) 1 else 0, visible)
        }
    }

    @Test
    fun theBodyIsReadFromTheRecordedEncryptedFormatWithRangeReads() {
        val f = Fixture()
        val text = "سطر١\r\nline two\nثالث 😀\nlast"
        val utf8 = text.toByteArray(Charsets.UTF_8)
        val id = saved(f.secure().createClip(text, session))
        val repo = f.secure()

        assertEquals(text, repo.readText(id, session))

        repo.openBody(id, session)!!.use { source ->
            assertEquals(utf8.size.toLong(), source.length)
            assertEquals(4, f.storage.get(id)!!.lineCount)

            val start = 1L
            val end = 9L
            assertTrue(start >= 0L)
            assertTrue(end > start)
            assertTrue(end <= source.length)

            val range = ClipStreams.readRange(source, start, end) { false }!!
            assertArrayEquals(
                utf8.copyOfRange(start.toInt(), end.toInt()),
                range
            )
        }
    }

    @Test
    fun legacyRowsKeepReadingThroughTheLegacyFormatWithoutAnySession() {
        val f = Fixture()
        val id = f.legacyClip("نص قديم صريح")

        assertEquals("نص قديم صريح", f.secure().readText(id, null))
        assertEquals(StorageState.LEGACY_PLAINTEXT, f.storage.get(id)!!.storageState)

        val view = f.secure().list(null).single()

        assertEquals(SecureClipView.Status.VISIBLE, view.status)
    }

    @Test
    fun pendingMigrationCannotReadTheLegacySourceThroughEitherRepository() {
        val f = Fixture()
        val text = "PENDING-MIGRATE-LEGACY-SOURCE"
        val id = f.legacyClip(text)
        val before = f.storage.get(id)!!
        assertEquals(text, f.legacyBodies.readText(before.bodyFile))

        assertTrue(f.storage.inTransaction {
            f.storage.beginMigration(
                id,
                ByteArray(16) { (it + 1).toByte() },
                before.bodyFile,
                f.enc.newFileName()
            )
        })
        val pending = f.storage.get(id)!!
        assertEquals(StorageState.PENDING, pending.storageState)
        assertFalse(f.authority.isAllowed(pending, null))
        assertEquals(text, f.legacyBodies.readText(pending.bodyFile))

        assertEquals(
            ClipAccessDeniedException.Reason.NOT_READY,
            denied { f.authority.requireAccess(pending, null) }
        )
        assertEquals(
            ClipAccessDeniedException.Reason.NOT_READY,
            denied { f.secure().openBody(id, null) }
        )
        assertEquals(
            ClipAccessDeniedException.Reason.NOT_READY,
            denied { f.secure().readText(id, null) }
        )
        assertEquals(
            ClipAccessDeniedException.Reason.NOT_READY,
            denied { f.legacyRepo.openBody(id) }
        )
        assertEquals(
            ClipAccessDeniedException.Reason.NOT_READY,
            denied { f.legacyRepo.readText(id) }
        )

        // مصدر LEGACY يظل موجودًا للتعافي، لكنه لا يعود قابلًا للقراءة عبر المستودعين.
        assertEquals(text, f.legacyBodies.readText(before.bodyFile))
    }

    @Test
    fun duplicateDetectionWorksAmongAccessibleClipsAndAcrossFormats() {
        val f = Fixture()
        val repo = f.secure()
        val a = saved(repo.createClip("same text", session))

        assertEquals(SecureSaveResult.Duplicate(a), repo.createClip("same text", session))

        val b = saved(repo.createClip("different text", session))

        assertTrue(a != b)

        val legacy = f.legacyClip("legacy dup")

        assertEquals(SecureSaveResult.Duplicate(legacy), repo.createClip("legacy dup", session))
    }

    @Test
    fun aFailedFileWriteCleansUpTheReservedRecordAndFiles() {
        val f = Fixture()
        val repo = f.secure(StepHook { p ->
            if (p == SecurePoints.AFTER_TEMP_WRITE) {
                throw IllegalStateException("simulated failure")
            }
        })

        assertEquals(SecureSaveResult.Failed, repo.createClip("will fail", session))
        assertEquals(0, f.storage.allIncludingHidden().size)
        assertTrue(f.encFiles().isEmpty())
        assertTrue(f.tmpFiles().isEmpty())
    }

    @Test
    fun aFailedVerificationNeverActivatesAndLeavesNothingBehind() {
        val f = Fixture()
        val repo = f.secure(StepHook { p ->
            if (p == SecurePoints.AFTER_COMMIT) {
                val file = f.encFiles().single()
                val bytes = file.readBytes()
                bytes[bytes.size - 5] = (bytes[bytes.size - 5].toInt() xor 1).toByte()
                file.writeBytes(bytes)
            }
        })

        assertEquals(SecureSaveResult.Failed, repo.createClip("corrupt after write", session))
        assertEquals(0, f.storage.allIncludingHidden().size)
        assertTrue(f.encFiles().isEmpty())
    }

    // ---------------- الجلسة ----------------

    @Test
    fun withoutASessionNothingIsCreatedReadOrDecrypted() {
        val f = Fixture()
        val id = saved(f.secure().createClip("needs a session", session))

        assertEquals(
            SecureSaveResult.Denied(ClipAccessDeniedException.Reason.NO_SESSION),
            f.secure().createClip("x", null)
        )

        val view = f.secure().list(null).single()

        assertEquals(SecureClipView.Status.HIDDEN_NO_SESSION, view.status)
        assertNull(view.content)
        assertEquals(ClipAccessDeniedException.Reason.NO_SESSION, denied { f.secure().readText(id, null) })
        assertEquals(ClipAccessDeniedException.Reason.NO_SESSION, denied { f.secure().openBody(id, null) })
    }

    @Test
    fun aClosedSessionIsRefusedAndAnOpenSourceStopsReading() {
        val f = Fixture()
        val own = newSession()
        val (repository, _) = guardedSecure(f, own)
        val id = saved(repository.createClip("x".repeat(40_000), own))
        val source = repository.openBody(id, own)!!

        source.read(0L, ByteArray(10), 0, 10)

        own.close()

        failsIo { source.read(20_000L, ByteArray(10), 0, 10) }
        source.close()
        assertEquals(ClipAccessDeniedException.Reason.NO_SESSION, denied { repository.readText(id, own) })
        assertEquals(SecureClipView.Status.HIDDEN_NO_SESSION, repository.list(own).single().status)
    }

    // ---------------- القفل الفردي والتفويض المركزي (D2-A) ----------------

    private fun lockMaterial(dek: ByteArray) = LockMaterial(dek, ByteArray(60) { 9 })

    @Test
    fun anEncryptedClipIsNeverReadOrRewrittenThroughTheLegacyPath() {
        val f = Fixture()
        val id = saved(f.secure().createClip("encrypted body", session))

        assertNull(f.legacyRepo.readText(id))
        assertNull(f.legacyRepo.openBody(id))
        assertEquals(UpdateResult.Failed, f.legacyRepo.updateText(id, "x"))
        assertEquals("encrypted body", f.secure().readText(id, session))
    }

    @Test
    fun lockingAnActiveClipReencryptsBodyAndMetadataWithAnIndependentDekAndPreservesRowIdentity() {
        val f = Fixture()
        val live = newSession()
        val (repo, authority) = guardedSecure(f, live)
        val text = "LOCK-C1-G2-A-marker\nسطر ثان 😀"
        val id = saved(repo.createClip(text, live))
        f.storage.setPinned(id, true, 3)
        f.storage.recordAction(id, ClipAction.EDIT, 7_777L)
        val before = f.storage.get(id)!!
        val oldBody = before.bodyFile
        val oldSecure = f.storage.readSecure(id)!!
        val context = (repo.beginAuthorizedOperation(id, ClipAccessOperation.EDIT, live) as ClipOperationStart.Issued).context
        val dek = key32()
        val wrap = validDekWrap(dek, live, id)

        assertTrue(repo.lockActiveClip(id, live, context, LockMaterial(dek, wrap)))

        val after = f.storage.get(id)!!
        val newSecure = f.storage.readSecure(id)!!
        assertTrue(after.locked)
        try {
            context.withAuthorizedEffect(authority, id, ClipAccessOperation.EDIT) {
                fail("the pre-lock access ticket must be stale after the generation change")
            }
            fail("the pre-lock access ticket must not authorize an effect after locking")
        } catch (_: ClipAccessDeniedException) {
            // expected: committing the lock changes the clip authorization generation.
        }
        assertEquals(StorageState.ACTIVE, after.storageState)
        assertEquals(PendingKind.NONE, after.pendingKind)
        assertEquals(BodyFormat.ENCRYPTED_V1, after.formatVersion)
        assertEquals(before.id, after.id)
        assertEquals(before.createdAt, after.createdAt)
        assertEquals(before.updatedAt, after.updatedAt)
        assertEquals(before.pinned, after.pinned)
        assertEquals(before.pinPos, after.pinPos)
        assertEquals(ClipAction.LOCK, after.lastAction)
        assertEquals(ClipOrdering.nextActionStamp(7_777L, f.now), after.lastActionAt)
        assertNotNull(newSecure.previewBlob)
        assertNotEquals(oldBody, after.bodyFile)
        assertNotEquals(before.fileIdHex, after.fileIdHex)
        assertTrue(wrap.contentEquals(newSecure.dekWrap))
        assertFalse(f.enc.exists(oldBody))
        assertEquals(1, f.encFiles().size)
        assertFalse(anyFileContains(f.root, text))

        try {
            f.enc.open(after.bodyFile, id, live.keyWrapper()).use { source ->
                ClipStreams.readRange(source, 0L, source.length) { false }
            }
            fail("the old VMK wrapper must not open the re-encrypted body")
        } catch (_: Exception) {
            // expected
        }
        val oldMetaKey = live.purposeKey(KeyPurpose.METADATA)
        try {
            ClipMetaCodec.open(newSecure.metaBlob!!, oldMetaKey, id, newSecure.fileId!!)
            fail("the old VMK metadata key must not open the new metadata")
        } catch (_: Exception) {
            // expected
        } finally {
            oldMetaKey.fill(0)
        }

        authority.keysForNew(id, live, dek).use { fresh ->
            f.enc.open(after.bodyFile, id, fresh.wrapper).use { source ->
                val bytes = ClipStreams.readRange(source, 0L, source.length) { false }!!
                assertEquals(text, Utf8.decodeStrict(bytes, 0, bytes.size))
                bytes.fill(0)
            }
            val metadata = ClipMetaCodec.open(newSecure.metaBlob!!, fresh.metaKey, id, newSecure.fileId!!)
            assertEquals(ClipLimits.statsOf(text).bytes, metadata.byteCount)
            assertEquals(SecureContentHasher.hash(fresh.hashKey, text), metadata.contentHash)
        }

        oldSecure.fileId?.fill(0)
        oldSecure.metaBlob?.fill(0)
        oldSecure.dekWrap?.fill(0)
        oldSecure.previewBlob?.fill(0)
        newSecure.fileId?.fill(0)
        newSecure.metaBlob?.fill(0)
        newSecure.dekWrap?.fill(0)
        newSecure.previewBlob?.fill(0)
        dek.fill(0)
        wrap.fill(0)
        live.close()
    }

    @Test
    fun lockRejectsLegacyAlreadyLockedAndWrongClipDekEnvelopeIdentityWithoutWritingFiles() {
        val f = Fixture()
        val live = newSession()
        val (repo, _) = guardedSecure(f, live)
        val legacy = f.legacyClip("legacy remains legacy")
        val alreadyLockedDek = key32()
        val alreadyLocked = saved(repo.createClip("already locked", live, lockMaterial(alreadyLockedDek)))
        val active = saved(repo.createClip("active target", live))
        val activeContext = (repo.beginAuthorizedOperation(active, ClipAccessOperation.EDIT, live) as ClipOperationStart.Issued).context
        assertFalse(repo.lockActiveClip(legacy, live, activeContext, LockMaterial(key32(), byteArrayOf(1))))
        assertFalse(repo.lockActiveClip(alreadyLocked, live, activeContext, LockMaterial(key32(), byteArrayOf(1))))

        val wrongDek = key32()
        val wrongWrap = validDekWrap(wrongDek, live, active + 100)
        val before = f.storage.get(active)!!
        val oldFiles = f.encFiles().map { it.name }.toSet()
        assertFalse(repo.lockActiveClip(active, live, activeContext, LockMaterial(wrongDek, wrongWrap)))
        assertEquals(before, f.storage.get(active))
        assertEquals(oldFiles, f.encFiles().map { it.name }.toSet())
        assertTrue(f.tmpFiles().isEmpty())
        live.close()
    }

    @Test
    fun staleEditTicketAndOrdinaryFailureDoNotReplaceTheOldRowOrBody() {
        val f = Fixture()
        val live = newSession()
        val (repo, authority) = guardedSecure(f, live)
        val id = saved(repo.createClip("stale authorization", live))
        val context = (repo.beginAuthorizedOperation(id, ClipAccessOperation.EDIT, live) as ClipOperationStart.Issued).context
        authority.withStorageMutation { changed -> changed(id) }
        val dek = key32()
        val wrap = validDekWrap(dek, live, id)
        assertFalse(repo.lockActiveClip(id, live, context, LockMaterial(dek, wrap)))
        assertFalse(f.storage.get(id)!!.locked)
        assertEquals("stale authorization", repo.readText(id, live))
        assertTrue(f.tmpFiles().isEmpty())
        live.close()

        val f2 = Fixture()
        val live2 = newSession()
        val (repo2, authority2) = guardedSecure(f2, live2)
        val second = saved(repo2.createClip("ordinary failure", live2))
        val ctx2 = (repo2.beginAuthorizedOperation(second, ClipAccessOperation.EDIT, live2) as ClipOperationStart.Issued).context
        val dek2 = key32()
        val wrap2 = validDekWrap(dek2, live2, second)
        val oldName = f2.storage.get(second)!!.bodyFile
        val failing = SecureClipRepository(
            f2.storage, f2.storage, f2.legacyBodies, f2.enc, authority2,
            { ClipHasher(ByteArray(32) { 3 }).hash(it) }, { f2.now }, random,
            StepHook { point -> if (point == SecurePoints.LOCK_AFTER_META) throw IllegalStateException("fail before row swap") }
        )
        assertFalse(failing.lockActiveClip(second, live2, ctx2, LockMaterial(dek2, wrap2)))
        assertFalse(f2.storage.get(second)!!.locked)
        assertEquals("ordinary failure", repo2.readText(second, live2))
        assertTrue(f2.enc.exists(oldName))
        assertTrue(f2.tmpFiles().isEmpty())
        assertEquals(listOf(oldName), f2.encFiles().map { it.name })
        live2.close()
    }

    @Test
    fun aSessionClosedAtTheLockCommitBarrierIsRejectedUsingRealThreadSynchronization() {
        val f = Fixture()
        val live = newSession()
        val (repo, authority) = guardedSecure(f, live)
        val id = saved(repo.createClip("close-session-race", live))
        val context = (repo.beginAuthorizedOperation(id, ClipAccessOperation.EDIT, live) as ClipOperationStart.Issued).context
        val dek = key32()
        val wrap = validDekWrap(dek, live, id)
        val reached = CountDownLatch(1)
        val release = CountDownLatch(1)
        val failure = AtomicReference<Throwable?>(null)
        val result = AtomicReference<Boolean?>(null)
        val racing = SecureClipRepository(
            f.storage, f.storage, f.legacyBodies, f.enc, authority,
            { ClipHasher(ByteArray(32) { 3 }).hash(it) }, { f.now }, random,
            StepHook { point ->
                if (point == SecurePoints.LOCK_AFTER_META) {
                    reached.countDown()
                    if (!release.await(10, TimeUnit.SECONDS)) throw AssertionError("lock barrier timed out")
                }
            }
        )
        val oldName = f.storage.get(id)!!.bodyFile
        val worker = Thread({
            try {
                result.set(racing.lockActiveClip(id, live, context, LockMaterial(dek, wrap)))
            } catch (error: Throwable) {
                failure.set(error)
            }
        }, "clip-lock-session-race")
        worker.start()
        assertTrue("worker must reach metadata barrier", reached.await(10, TimeUnit.SECONDS))
        live.close()
        release.countDown()
        worker.join(10_000L)
        assertFalse("worker must terminate", worker.isAlive)
        failure.get()?.let { throw AssertionError("lock worker failed", it) }
        assertEquals(false, result.get())
        assertFalse(f.storage.get(id)!!.locked)
        assertEquals(oldName, f.storage.get(id)!!.bodyFile)
        assertTrue(f.enc.exists(oldName))
        assertTrue(f.tmpFiles().isEmpty())
    }

    @Test
    fun crashesAtLockStepsNeverLoseTheOldBodyAndNeverUndoACommittedLock() {
        for (point in SecurePoints.LOCK_POINTS) {
            val f = Fixture()
            val live = newSession()
            val (repo, authority) = guardedSecure(f, live)
            val text = "crash marker $point"
            val id = saved(repo.createClip(text, live))
            val context = (repo.beginAuthorizedOperation(id, ClipAccessOperation.EDIT, live) as ClipOperationStart.Issued).context
            val oldName = f.storage.get(id)!!.bodyFile
            val dek = key32()
            val wrap = validDekWrap(dek, live, id)
            val crashRepo = SecureClipRepository(
                f.storage, f.storage, f.legacyBodies, f.enc, authority,
                { ClipHasher(ByteArray(32) { 3 }).hash(it) }, { f.now }, random, crashAt(point)
            )
            crashDuring { crashRepo.lockActiveClip(id, live, context, LockMaterial(dek, wrap)) }
            val after = f.storage.get(id)!!
            assertTrue("old body must remain after $point", f.enc.exists(oldName))
            if (point == SecurePoints.LOCK_AFTER_SWAP) {
                assertTrue("committed lock must remain committed", after.locked)
                authority.keysForNew(id, live, dek).use { fresh ->
                    f.enc.open(after.bodyFile, id, fresh.wrapper).use { source ->
                        val bytes = ClipStreams.readRange(source, 0L, source.length) { false }!!
                        assertEquals(text, Utf8.decodeStrict(bytes, 0, bytes.size))
                        bytes.fill(0)
                    }
                }
            } else {
                assertFalse("pre-commit crash must not lock the row", after.locked)
                assertEquals(oldName, after.bodyFile)
                assertEquals(text, repo.readText(id, live))
            }
            dek.fill(0)
            wrap.fill(0)
            live.close()
        }
    }

    @Test
    fun lockRejectsCorruptOldMetadataAndCorruptEncryptedBodyWithoutChangingTheRow() {
        run {
            val f = Fixture()
            val live = newSession()
            val (repo, _) = guardedSecure(f, live)
            val id = saved(repo.createClip("metadata corruption marker", live))
            val before = f.storage.get(id)!!
            val context = (repo.beginAuthorizedOperation(id, ClipAccessOperation.EDIT, live) as ClipOperationStart.Issued).context
            val row = f.storage.readSecure(id)!!
            val corrupt = row.metaBlob!!.copyOf().also { it[it.lastIndex] = (it.last().toInt() xor 1).toByte() }
            assertTrue(f.storage.setMetaBlobForTest(id, corrupt))
            val dek = key32()
            val wrap = validDekWrap(dek, live, id)
            assertFalse(repo.lockActiveClip(id, live, context, LockMaterial(dek, wrap)))
            assertEquals(before, f.storage.get(id))
            assertFalse(f.storage.get(id)!!.locked)
            assertTrue(f.enc.exists(before.bodyFile))
            assertEquals(1, f.encFiles().size)
            assertTrue(f.tmpFiles().isEmpty())
            row.fileId?.fill(0)
            row.metaBlob?.fill(0)
            corrupt.fill(0)
            dek.fill(0)
            wrap.fill(0)
            live.close()
        }

        run {
            val f = Fixture()
            val live = newSession()
            val (repo, _) = guardedSecure(f, live)
            val id = saved(repo.createClip("body corruption marker", live))
            val before = f.storage.get(id)!!
            val context = (repo.beginAuthorizedOperation(id, ClipAccessOperation.EDIT, live) as ClipOperationStart.Issued).context
            val body = File(File(f.root, "enc"), before.bodyFile)
            val corrupted = body.readBytes().also { bytes ->
                val index = bytes.lastIndex
                bytes[index] = (bytes[index].toInt() xor 1).toByte()
            }
            body.writeBytes(corrupted)
            val dek = key32()
            val wrap = validDekWrap(dek, live, id)
            assertFalse(repo.lockActiveClip(id, live, context, LockMaterial(dek, wrap)))
            assertEquals(before, f.storage.get(id))
            assertFalse(f.storage.get(id)!!.locked)
            assertTrue(f.enc.exists(before.bodyFile))
            assertTrue(f.tmpFiles().isEmpty())
            corrupted.fill(0)
            dek.fill(0)
            wrap.fill(0)
            live.close()
        }
    }

    @Test
    fun lockStrictlyRejectsInvalidUtf8EvenWhenTheReplacementBodyIsAuthenticated() {
        val f = Fixture()
        val live = newSession()
        val (repo, _) = guardedSecure(f, live)
        val id = saved(repo.createClip("valid body before test", live))
        val before = f.storage.get(id)!!
        val secure = f.storage.readSecure(id)!!
        val fileId = secure.fileId!!
        val blob = secure.metaBlob!!
        val replacement = f.enc.newFileName()
        val invalidUtf8 = byteArrayOf(0xC3.toByte(), 0x28)
        f.enc.writeTemp(replacement, id, fileId, invalidUtf8, live.keyWrapper())
        f.enc.commit(replacement)
        assertTrue(f.storage.replaceActiveContent(id, before.bodyFile, replacement, fileId, blob))
        f.enc.delete(before.bodyFile)

        val changed = f.storage.get(id)!!
        val context = (repo.beginAuthorizedOperation(id, ClipAccessOperation.EDIT, live) as ClipOperationStart.Issued).context
        val dek = key32()
        val wrap = validDekWrap(dek, live, id)
        assertFalse(repo.lockActiveClip(id, live, context, LockMaterial(dek, wrap)))
        assertEquals(changed, f.storage.get(id))
        assertFalse(f.storage.get(id)!!.locked)
        assertTrue(f.enc.exists(replacement))
        assertTrue(f.tmpFiles().isEmpty())

        fileId.fill(0)
        blob.fill(0)
        invalidUtf8.fill(0)
        dek.fill(0)
        wrap.fill(0)
        live.close()
    }

    // ---------------- الانقطاع أثناء الإنشاء ----------------

    @Test
    fun createCrashAtEveryPointIsRecoveredByReconcileWithoutDataLoss() {
        for (point in SecurePoints.CREATE_POINTS) {
            val f = Fixture()
            val text = "نص بعد انقطاع عند $point"

            crashDuring { f.secure(crashAt(point)).createClip(text, session) }

            if (point != SecurePoints.AFTER_ACTIVATE) {
                assertEquals(point, 0, f.storage.all().size)
            }

            f.now += 120_000L

            val report = f.secure().reconcile(session)!!

            if (point == SecurePoints.AFTER_RESERVE) {
                // لا ملف ولا مؤقت: يُحذف السجل المعلق فقط.
                assertEquals(point, 0, f.storage.allIncludingHidden().size)
                assertTrue(report.plan.deletePendingCreates.isNotEmpty())
            } else {
                val view = f.storage.get(f.storage.all().single().id)!!

                assertEquals(point, StorageState.ACTIVE, view.storageState)
                assertEquals(point, text, f.secure().readText(view.id, session))
                assertTrue(point, f.tmpFiles().isEmpty())
                assertEquals(point, 1, f.encFiles().size)
            }
        }
    }

    @Test
    fun reconcileWithoutASessionNeverDeletesPendingDataThatNeedsAKey() {
        for (point in listOf(
            SecurePoints.AFTER_TEMP_WRITE,
            SecurePoints.AFTER_COMMIT,
            SecurePoints.AFTER_VERIFY,
            SecurePoints.AFTER_META
        )) {
            val f = Fixture()

            crashDuring { f.secure(crashAt(point)).createClip("keep me $point", session) }

            f.now += 120_000L

            val report = f.secure().reconcile(null)!!

            assertEquals(point, 1, f.storage.allIncludingHidden().size)
            assertEquals(point, 0, f.storage.all().size)
            assertTrue(point, f.encFiles().size + f.tmpFiles().size >= 1)
            assertEquals(point, 1, report.deferred.size)

            // ثم تُستكمل عند توفر الجلسة.
            f.secure().reconcile(session)

            assertEquals(point, 1, f.storage.all().size)
        }
    }

    @Test
    fun aYoungPendingRecordIsNotDeletedWithinTheGracePeriod() {
        val f = Fixture()

        crashDuring { f.secure(crashAt(SecurePoints.AFTER_RESERVE)).createClip("young", session) }

        f.secure().reconcile(session)

        assertEquals(1, f.storage.allIncludingHidden().size)
    }

    @Test
    fun aCorruptPendingFileIsNeitherActivatedNorDeletedNorReplaced() {
        val f = Fixture()

        crashDuring { f.secure(crashAt(SecurePoints.AFTER_COMMIT)).createClip("corrupt pending", session) }

        val file = f.encFiles().single()
        val bytes = file.readBytes()
        bytes[bytes.size - 3] = (bytes[bytes.size - 3].toInt() xor 1).toByte()
        file.writeBytes(bytes)
        f.now += 120_000L

        val report = f.secure().reconcile(session)!!

        assertEquals(1, report.corrupt.size)
        assertEquals(0, f.storage.all().size)
        assertEquals(1, f.storage.allIncludingHidden().size)
        assertEquals(1, f.encFiles().size)
    }

    // ---------------- ترحيل مقطع واحد وانقطاعه ----------------

    @Test
    fun migratingOneClipMovesItToTheEncryptedFormatAndDeletesTheSourceOnlyAfterwards() {
        val f = Fixture()
        val text = "مقطع قديم 😀\nline"
        val id = f.legacyClip(text)
        val oldName = f.storage.get(id)!!.bodyFile

        assertEquals(MigrateResult.Migrated, f.secure().migrateOne(id, session))

        val meta = f.storage.get(id)!!

        assertEquals(StorageState.ACTIVE, meta.storageState)
        assertEquals(BodyFormat.ENCRYPTED_V1, meta.formatVersion)
        assertTrue(meta.bodyFile != oldName)
        assertEquals("", meta.preview)
        assertEquals(text, f.secure().readText(id, session))
        assertNull(f.legacyBodies.readText(oldName))
        assertFalse(anyFileContains(f.root, "مقطع قديم"))
    }

    @Test
    fun migrationFailsClosedWhenSecureDeleteCannotBeVerified() {
        val f = Fixture()
        val id = f.legacyClip("do not modify without secure_delete")
        val oldName = f.storage.get(id)!!.bodyFile
        f.storage.migrationDatabaseState = com.arabicsmart.keyboard.clip.ClipMigrationDatabaseState(
            secureDeleteEnabled = false,
            journalMode = "delete"
        )

        assertEquals(MigrateResult.Failed, f.secure().migrateOne(id, session))
        assertEquals(StorageState.LEGACY_PLAINTEXT, f.storage.get(id)!!.storageState)
        assertEquals("do not modify without secure_delete", f.legacyBodies.readText(oldName))
        assertTrue(f.encFiles().isEmpty())
    }

    @Test
    fun migrationFailsClosedForAnUnsupportedJournalModeWithoutChangingIt() {
        val f = Fixture()
        val id = f.legacyClip("unsupported journal mode")
        val oldName = f.storage.get(id)!!.bodyFile
        f.storage.migrationDatabaseState = com.arabicsmart.keyboard.clip.ClipMigrationDatabaseState(
            secureDeleteEnabled = true,
            journalMode = "off"
        )

        assertEquals(MigrateResult.Failed, f.secure().migrateOne(id, session))
        assertEquals(StorageState.LEGACY_PLAINTEXT, f.storage.get(id)!!.storageState)
        assertEquals("unsupported journal mode", f.legacyBodies.readText(oldName))
        assertTrue(f.encFiles().isEmpty())
    }

    @Test
    fun lockingDuringOneClipAbortsThatClipAndPreservesTheLegacySource() {
        val f = Fixture()
        val liveSession = newSession()
        val id = f.legacyClip("preserve while locking")
        val oldName = f.storage.get(id)!!.bodyFile
        val repo = f.secure(StepHook { point ->
            if (point == SecurePoints.MIG_AFTER_VERIFY) liveSession.close()
        })

        assertEquals(
            MigrateResult.Denied(ClipAccessDeniedException.Reason.NO_SESSION),
            repo.migrateOne(id, liveSession)
        )
        assertEquals(StorageState.LEGACY_PLAINTEXT, f.storage.get(id)!!.storageState)
        assertEquals("preserve while locking", f.legacyBodies.readText(oldName))
        assertTrue(f.encFiles().isEmpty())
        assertTrue(f.tmpFiles().isEmpty())
    }

    @Test
    fun migrationRefusesWithoutASessionAndForNonLegacyRows() {
        val f = Fixture()
        val id = f.legacyClip("legacy")

        assertEquals(
            MigrateResult.Denied(ClipAccessDeniedException.Reason.NO_SESSION),
            f.secure().migrateOne(id, null)
        )
        assertEquals(StorageState.LEGACY_PLAINTEXT, f.storage.get(id)!!.storageState)

        f.secure().migrateOne(id, session)

        assertEquals(MigrateResult.NotMigratable, f.secure().migrateOne(id, session))
        assertEquals(MigrateResult.NotMigratable, f.secure().migrateOne(9999L, session))
    }

    @Test
    fun aMigrationInterruptedAtAnyPointKeepsTheDataAndReconcileFinishesOrAbortsSafely() {
        for (point in SecurePoints.MIGRATE_POINTS) {
            val f = Fixture()
            val text = "قديم عند $point"
            val id = f.legacyClip(text)
            val oldName = f.storage.get(id)!!.bodyFile

            crashDuring { f.secure(crashAt(point)).migrateOne(id, session) }

            // في كل لحظة يبقى المقطع مرئيًا ومقروءًا (من المصدر القديم أو المشفر).
            assertNotNull(point, f.storage.get(id))

            f.now += 120_000L
            f.secure().reconcile(session)

            val meta = f.storage.get(id)!!

            if (point == SecurePoints.MIG_AFTER_BEGIN) {
                assertEquals(point, StorageState.LEGACY_PLAINTEXT, meta.storageState)
                assertEquals(point, text, f.legacyRepo.readText(id))
                assertTrue(point, f.encFiles().isEmpty())
            } else {
                assertEquals(point, StorageState.ACTIVE, meta.storageState)
                assertEquals(point, text, f.secure().readText(id, session))
                assertNull(point, f.legacyBodies.readText(oldName))
            }

            assertTrue(point, f.tmpFiles().isEmpty())
        }
    }

    @Test
    fun aFailedMigrationVerificationKeepsTheOriginalSourceAndStateLegacy() {
        val f = Fixture()
        val text = "must survive a failed migration"
        val id = f.legacyClip(text)

        val repo = f.secure(StepHook { p ->
            if (p == SecurePoints.MIG_AFTER_COMMIT) {
                val file = f.encFiles().single()
                val bytes = file.readBytes()
                bytes[bytes.size - 4] = (bytes[bytes.size - 4].toInt() xor 1).toByte()
                file.writeBytes(bytes)
            }
        })

        assertEquals(MigrateResult.Failed, repo.migrateOne(id, session))
        assertEquals(StorageState.LEGACY_PLAINTEXT, f.storage.get(id)!!.storageState)
        assertEquals(text, f.legacyRepo.readText(id))
        assertTrue(f.encFiles().isEmpty())
        assertTrue(f.tmpFiles().isEmpty())
    }

    @Test
    fun aCrashedMigrationWithACorruptDestinationAbortsAndKeepsTheSource() {
        val f = Fixture()
        val text = "source stays when the destination is corrupt"
        val id = f.legacyClip(text)

        crashDuring { f.secure(crashAt(SecurePoints.MIG_AFTER_COMMIT)).migrateOne(id, session) }

        val file = f.encFiles().single()
        val bytes = file.readBytes()
        bytes[bytes.size - 4] = (bytes[bytes.size - 4].toInt() xor 1).toByte()
        file.writeBytes(bytes)
        f.now += 120_000L

        val report = f.secure().reconcile(session)!!

        assertEquals(listOf(id), report.aborted)
        assertEquals(StorageState.LEGACY_PLAINTEXT, f.storage.get(id)!!.storageState)
        assertEquals(text, f.legacyRepo.readText(id))
        assertTrue(f.encFiles().isEmpty())
    }

    @Test
    fun aPendingMigrationWithMissingSourceIsNotPromotedEvenWhenDestinationDecrypts() {
        val f = Fixture()
        val text = "source must be present for complete comparison"
        val id = f.legacyClip(text)
        val oldName = f.storage.get(id)!!.bodyFile

        crashDuring { f.secure(crashAt(SecurePoints.MIG_AFTER_COMMIT)).migrateOne(id, session) }
        f.legacyBodies.deleteBody(oldName)
        f.now += 120_000L

        val report = f.secure().reconcile(session)!!
        val pending = f.storage.getIncludingHidden(id)!!

        assertTrue(report.corrupt.contains(id))
        assertEquals(StorageState.PENDING, pending.storageState)
        assertEquals(PendingKind.MIGRATE, pending.pendingKind)
        assertTrue(f.encFiles().isNotEmpty())
        assertNull(f.legacyBodies.readText(oldName))
    }

    @Test
    fun aLockedPendingMigrationIsDeferredWithoutAbortingOrDeletingItsSource() {
        val f = Fixture()
        val id = f.legacyClip("locked pending source")
        val oldName = f.storage.get(id)!!.bodyFile
        val fileId = ByteArray(16) { (it + 3).toByte() }
        val destination = f.enc.newFileName()

        assertTrue(f.storage.inTransaction {
            f.storage.beginMigration(id, fileId, oldName, destination)
        })
        assertTrue(f.storage.setLockedAndWrap(id, true, ByteArray(48) { 7 }))
        f.now += 120_000L

        val report = f.secure().reconcile(session)!!
        val pending = f.storage.getIncludingHidden(id)!!

        assertTrue(report.deferred.contains(id))
        assertTrue(report.aborted.isEmpty())
        assertEquals(StorageState.PENDING, pending.storageState)
        assertEquals(PendingKind.MIGRATE, pending.pendingKind)
        assertEquals("locked pending source", f.legacyBodies.readText(oldName))
        assertTrue(f.encFiles().isEmpty())
    }

    @Test
    fun pendingMigrationComparesExactBytesInsteadOfReplacementDecodedText() {
        val f = Fixture()
        val id = f.legacyClip("temporary source")
        val oldName = f.storage.get(id)!!.bodyFile
        val sourceBytes = byteArrayOf(0xFF.toByte(), 0x28)
        val destinationBytes = byteArrayOf(0xC3.toByte(), 0x28)
        val fileId = ByteArray(16) { (it + 1).toByte() }
        val destination = f.enc.newFileName()

        // هذان التسلسلان غير صالحين UTF-8 لكن فكهما الاعتيادي قد ينتج النص البديل نفسه.
        // نضع السجل في PENDING يدويًا لمحاكاة انقطاع قديم بين الكتابة والمصالحة.
        assertTrue(f.storage.inTransaction {
            f.storage.beginMigration(id, fileId, oldName, destination)
        })
        f.legacyBodies.openSource(oldName)!!.close()
        File(f.root, "bodies/$oldName").writeBytes(sourceBytes)

        f.authority.keysForNew(id, session, null).use { keys ->
            f.enc.writeTemp(destination, id, fileId, destinationBytes, keys.wrapper)
            f.enc.commit(destination)
        }

        f.now += 120_000L
        val report = f.secure().reconcile(session)!!

        // فك UTF-8 الاعتيادي قد يساوي النص البديل نفسه، لكن HMAC المصدر لم يعد صالحًا؛
        // لذلك لا يجوز إجهاض PENDING أو حذف الوجهة أو إعلان LEGACY بالاستناد إلى نص تالف.
        assertTrue(report.corrupt.contains(id))
        assertTrue(report.aborted.isEmpty())
        assertEquals(StorageState.PENDING, f.storage.getIncludingHidden(id)!!.storageState)
        assertEquals(PendingKind.MIGRATE, f.storage.getIncludingHidden(id)!!.pendingKind)
        assertTrue(File(f.root, "bodies/$oldName").readBytes().contentEquals(sourceBytes))
        assertEquals(1, f.encFiles().size)
    }

    @Test
    fun migrationRejectsReadableLegacyBodyWhoseStoredHashDoesNotMatch() {
        val f = Fixture()
        val id = f.legacyClip("original trusted body")
        val oldName = f.storage.get(id)!!.bodyFile
        // نفس عدد البايتات حتى يصل الاختبار إلى فحص HMAC لا إلى فحص byte_count فقط.
        val corrupted = "X".repeat("original trusted body".length).toByteArray(Charsets.UTF_8)
        File(f.root, "bodies/$oldName").writeBytes(corrupted)

        assertEquals(MigrateResult.Failed, f.secure().migrateOne(id, session))
        assertEquals(StorageState.LEGACY_PLAINTEXT, f.storage.get(id)!!.storageState)
        assertTrue(File(f.root, "bodies/$oldName").readBytes().contentEquals(corrupted))
        assertTrue(f.encFiles().isEmpty())
        assertTrue(f.tmpFiles().isEmpty())
    }

    @Test
    fun migrationPreservesAllUserMetadataAndArabicUnicodeExactly() {
        val f = Fixture()
        val text = "العَرَبِيَّة\nسطر ثانٍ 👨‍👩‍👧‍👦 🌍‍🚀 — علاماتٌ وتشكيل"
        val id = f.legacyClip(text)
        f.storage.setPinned(id, true, 3)
        f.storage.recordAction(id, ClipAction.COPY, 77_777L)
        f.storage.touch(id, 88_888L)
        val before = f.storage.get(id)!!

        assertEquals(MigrateResult.Migrated, f.secure().migrateOne(id, session))
        val after = f.storage.get(id)!!

        assertEquals(StorageState.ACTIVE, after.storageState)
        assertEquals(before.id, after.id)
        assertEquals(before.createdAt, after.createdAt)
        assertEquals(before.updatedAt, after.updatedAt)
        assertEquals(before.pinned, after.pinned)
        assertEquals(before.pinPos, after.pinPos)
        assertEquals(before.lastAction, after.lastAction)
        assertEquals(before.lastActionAt, after.lastActionAt)
        assertEquals(text, f.secure().readText(id, session))
    }

    @Test
    fun migrationRejectsAnOversizedLegacyClipWithoutChangingItsSource() {
        val f = Fixture()
        val text = "x\n".repeat(ClipLimits.MAX_LINES + 1)
        val stats = ClipLimits.statsOf(text)
        val temp = f.legacyBodies.writeTemp(text)
        val body = f.legacyBodies.newFinalName()
        f.legacyBodies.commitTemp(temp, body)
        val hash = ClipHasher(ByteArray(32) { 3 }).hash(text)
        val id = f.storage.insert(
            NewRow(
                createdAt = f.now,
                updatedAt = f.now,
                lineCount = stats.lines,
                charCount = stats.codePoints,
                byteCount = stats.bytes,
                hash = hash,
                preview = UnicodeText.preview(text),
                bodyFile = body,
                previewTail = null
            )
        )

        assertEquals(MigrateResult.Rejected(ClipLimits.Violation.TOO_MANY_LINES), f.secure().migrateOne(id, session))
        assertEquals(StorageState.LEGACY_PLAINTEXT, f.storage.get(id)!!.storageState)
        assertEquals(text, f.legacyBodies.readText(body))
        assertTrue(f.encFiles().isEmpty())
        assertTrue(f.tmpFiles().isEmpty())
    }

    // ---------------- سلامة المصالحة ----------------

    @Test
    fun keylessReconcileNeverDeletesValidActiveRowsOrTheirEncryptedFiles() {
        val f = Fixture()
        val id = saved(f.secure().createClip("keep me forever", session))
        val legacyId = f.legacyClip("legacy keeps too")

        f.now += 10_000_000L
        f.legacyRepo.reconcile()

        assertNotNull(f.storage.get(id))
        assertNotNull(f.storage.get(legacyId))
        assertEquals(1, f.encFiles().size)
        assertEquals("keep me forever", f.secure().readText(id, session))
        assertEquals("legacy keeps too", f.legacyRepo.readText(legacyId))
    }

    @Test
    fun withoutTheEncryptedFileListingReconcileDeletesNothingWhenV3RowsExist() {
        val f = Fixture()
        val id = saved(f.secure().createClip("no listing", session))
        val noEnc = ClipRepository(f.storage, f.legacyBodies, { "h" }, { f.now + 10_000_000L }, f.authority, null)

        noEnc.reconcile()

        assertNotNull(f.storage.get(id))
        assertEquals(1, f.encFiles().size)
    }

    @Test
    fun anActiveRowWithAMissingOrCorruptFileIsReportedNeverDeleted() {
        val f = Fixture()
        val missing = saved(f.secure().createClip("will lose file", session))
        val corrupt = saved(f.secure().createClip("will corrupt header", session))

        val files = f.encFiles()
        val missingName = f.storage.get(missing)!!.bodyFile
        File(File(f.root, "enc"), missingName).delete()

        val corruptFile = files.first { it.name == f.storage.get(corrupt)!!.bodyFile }
        val bytes = corruptFile.readBytes()
        bytes[24] = (bytes[24].toInt() xor 1).toByte() // clipId داخل الترويسة
        corruptFile.writeBytes(bytes)

        f.now += 10_000_000L

        val report = f.secure().reconcile(session)!!
        val kinds = report.plan.findings.associate { it.id to it.kind }

        assertEquals(ClipReconcilerV3.Finding.Kind.ACTIVE_MISSING_FILE, kinds[missing])
        assertEquals(ClipReconcilerV3.Finding.Kind.ACTIVE_CORRUPT, kinds[corrupt])
        assertNotNull(f.storage.get(missing))
        assertNotNull(f.storage.get(corrupt))
        assertTrue(corruptFile.exists())
    }

    @Test
    fun orphanValidEncryptedFilesAreDeletedOnlyAfterTheGraceAndUnknownFilesAreKept() {
        val f = Fixture()
        val id = saved(f.secure().createClip("owner", session))
        val source = f.encFiles().single()
        val dir = File(f.root, "enc")

        val oldOrphan = File(dir, "orphan-old.enc").also { source.copyTo(it) }
        val youngOrphan = File(dir, "orphan-young.enc").also { source.copyTo(it) }
        val unknown = File(dir, "unknown.enc").also { it.writeBytes(ByteArray(200) { 5 }) }
        val oldTemp = File(File(f.root, "enc_tmp"), "stale.enc.tmp").also { it.writeBytes(ByteArray(10)) }

        oldOrphan.setLastModified(f.now - 1_000_000L)
        unknown.setLastModified(f.now - 1_000_000L)
        oldTemp.setLastModified(f.now - 1_000_000L)
        youngOrphan.setLastModified(f.now)

        val report = f.secure().reconcile(session)!!

        assertFalse(oldOrphan.exists())
        assertTrue(youngOrphan.exists())
        assertTrue(unknown.exists())
        assertFalse(oldTemp.exists())
        assertTrue(source.exists())
        assertNotNull(f.storage.get(id))
        assertTrue(report.plan.findings.any { it.kind == ClipReconcilerV3.Finding.Kind.UNKNOWN_ENCRYPTED_FILE })
    }

    @Test
    fun aLegacyOrphanIsStillCleanedAndNothingTouchesTheEncryptedDirectoryByTheLegacyPath() {
        val f = Fixture()
        val id = saved(f.secure().createClip("owner", session))
        val keep = f.legacyClip("legacy")
        val orphan = f.legacyBodies.newFinalName()
        val temp = f.legacyBodies.writeTemp("orphan body")

        f.legacyBodies.commitTemp(temp, orphan)
        File(File(f.root, "bodies"), orphan).setLastModified(f.now - 1_000_000L)
        f.now += 1_000L

        f.legacyRepo.reconcile()

        assertNull(f.legacyBodies.readText(orphan))
        assertNotNull(f.storage.get(id))
        assertNotNull(f.storage.get(keep))
        assertEquals(1, f.encFiles().size)
    }
}
