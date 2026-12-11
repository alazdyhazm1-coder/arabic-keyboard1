package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.clip.BodyFormat
import com.arabicsmart.keyboard.clip.ClipMeta
import com.arabicsmart.keyboard.clip.ClipReconciler
import com.arabicsmart.keyboard.clip.ClipReconcilerV3
import com.arabicsmart.keyboard.clip.EncryptedFileInfo
import com.arabicsmart.keyboard.clip.EncryptedHeaderInfo
import com.arabicsmart.keyboard.clip.PendingKind
import com.arabicsmart.keyboard.clip.StorageState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 8.2-B1 — مخطط المصالحة النقي (بلا I/O): كل حالات التخزين ونقاط الانقطاع، وعدم حذف ما لا يُفهم. */
class ClipReconcilerV3Test {

    private val now = 10_000_000L
    private val old = now - 1_000_000L
    private val young = now - 1_000L

    private fun row(
        id: Long,
        state: Int = StorageState.LEGACY_PLAINTEXT,
        kind: Int = PendingKind.NONE,
        body: String = "c$id.txt",
        format: Int = BodyFormat.LEGACY_UTF8,
        fileId: String? = null,
        src: String? = null,
        dest: String? = null,
        created: Long = old,
        locked: Boolean = false
    ) = ClipMeta(
        id = id, createdAt = created, updatedAt = created, pinned = false, pinPos = 0,
        lineCount = 0, charCount = 0, byteCount = 0L, preview = "", bodyFile = body,
        storageState = state, pendingKind = kind, formatVersion = format, fileIdHex = fileId,
        locked = locked, pendingSource = src, pendingDest = dest
    )

    private fun legacy(name: String, modified: Long = old, temp: Boolean = false) =
        ClipReconciler.FileInfo(name, modified, temp)

    private fun enc(name: String, modified: Long = old, temp: Boolean = false) = EncryptedFileInfo(name, modified, temp)

    private fun header(id: Long, fileId: String, consistent: Boolean = true) = EncryptedHeaderInfo(id, fileId, 10L, consistent)

    private fun plan(
        rows: List<ClipMeta>,
        legacyFiles: List<ClipReconciler.FileInfo> = emptyList(),
        encFiles: List<EncryptedFileInfo> = emptyList(),
        headers: Map<String, EncryptedHeaderInfo> = emptyMap()
    ) = ClipReconcilerV3.plan(rows, legacyFiles, encFiles, { name, _ -> headers[name] }, now)

    @Test
    fun legacyRowsWithTheirFilesAreUntouchedAndNeverBecomeActive() {
        val p = plan(listOf(row(1)), listOf(legacy("c1.txt")))

        assertTrue(p.legacyRowsToDelete.isEmpty())
        assertTrue(p.needsKey.isEmpty())
        assertTrue(p.findings.isEmpty())
    }

    @Test
    fun aLegacyRowWhoseLegacyFileIsMissingIsDeletedAsBefore() {
        assertEquals(listOf(1L), plan(listOf(row(1))).legacyRowsToDelete)
    }

    @Test
    fun anActiveRowWithAValidFileProducesNoActionAndItsFileIsNeverAnOrphan() {
        val r = row(1, StorageState.ACTIVE, body = "e1.enc", format = BodyFormat.ENCRYPTED_V1, fileId = "aa")
        val p = plan(listOf(r), encFiles = listOf(enc("e1.enc")), headers = mapOf("e1.enc" to header(1, "aa")))

        assertTrue(p.encFilesToDelete.isEmpty())
        assertTrue(p.findings.isEmpty())
        assertTrue(p.legacyRowsToDelete.isEmpty())
    }

    @Test
    fun anActiveRowIsNeverDeletedWhateverIsWrongWithItsFile() {
        val r = { id: Long, fid: String -> row(id, StorageState.ACTIVE, body = "e$id.enc", format = BodyFormat.ENCRYPTED_V1, fileId = fid) }

        val missing = plan(listOf(r(1, "aa")))
        assertEquals(ClipReconcilerV3.Finding.Kind.ACTIVE_MISSING_FILE, missing.findings.single().kind)
        assertTrue(missing.legacyRowsToDelete.isEmpty() && missing.deletePendingCreates.isEmpty())

        val files = listOf(enc("e1.enc"))

        for (bad in listOf(null, header(2, "aa"), header(1, "bb"), header(1, "aa", consistent = false))) {
            val headers = if (bad == null) emptyMap<String, EncryptedHeaderInfo>() else mapOf("e1.enc" to bad)
            val p = plan(listOf(r(1, "aa")), encFiles = files, headers = headers)

            assertEquals(ClipReconcilerV3.Finding.Kind.ACTIVE_CORRUPT, p.findings.single().kind)
            assertTrue(p.encFilesToDelete.isEmpty())
            assertTrue(p.legacyRowsToDelete.isEmpty())
        }
    }

    @Test
    fun aPendingCreateWithNoFilesIsDeletedOnlyAfterTheGracePeriod() {
        val pending = { created: Long ->
            row(1, StorageState.PENDING, PendingKind.CREATE, body = "e1.enc", format = BodyFormat.ENCRYPTED_V1, dest = "e1.enc", created = created)
        }

        assertEquals(listOf(1L), plan(listOf(pending(old))).deletePendingCreates)
        assertTrue(plan(listOf(pending(young))).deletePendingCreates.isEmpty())
    }

    @Test
    fun aPendingCreateWithAFileOrATempNeedsAKeyAndIsNeverDeleted() {
        val r = row(1, StorageState.PENDING, PendingKind.CREATE, body = "e1.enc", format = BodyFormat.ENCRYPTED_V1, fileId = "aa", dest = "e1.enc")

        val withFile = plan(listOf(r), encFiles = listOf(enc("e1.enc")), headers = mapOf("e1.enc" to header(1, "aa")))
        val withTemp = plan(listOf(r), encFiles = listOf(enc("e1.enc", temp = true)))

        assertEquals(listOf(1L), withFile.needsKey)
        assertEquals(listOf(1L), withTemp.needsKey)
        assertTrue(withFile.deletePendingCreates.isEmpty() && withTemp.deletePendingCreates.isEmpty())
        // ملف الوجهة والمؤقت محميان من حذف اليتامى لأن السجل المعلق يشير إليهما.
        assertTrue(withFile.encFilesToDelete.isEmpty())
        assertTrue(withTemp.encTempsToDelete.isEmpty())
    }

    @Test
    fun aPendingMigrationWithoutItsLegacySourceIsNeverAbortedEvenWhenNoDestinationExists() {
        val pending = row(
            41,
            StorageState.PENDING,
            PendingKind.MIGRATE,
            body = "c41.txt",
            src = "c41.txt",
            dest = "e41.enc",
            fileId = "ab"
        )

        val result = plan(listOf(pending), legacyFiles = emptyList(), encFiles = emptyList())

        assertTrue(result.abortMigrations.isEmpty())
        assertTrue(result.needsKey.isEmpty())
        assertEquals(ClipReconcilerV3.Finding.Kind.PENDING_CORRUPT, result.findings.single().kind)
        assertEquals("c41.txt", result.findings.single().name)
    }

    @Test
    fun aPendingMigrationKeepsItsLegacySourceAndAbortsOnlyWithoutAnyDestination() {
        val r = row(1, StorageState.PENDING, PendingKind.MIGRATE, body = "c1.txt", src = "c1.txt", dest = "e1.enc", fileId = "aa")
        val withSource = listOf(legacy("c1.txt"))

        val none = plan(listOf(r), withSource)

        assertEquals(listOf(1L), none.abortMigrations)
        assertTrue(none.legacyFilesToDelete.isEmpty())
        assertTrue(none.legacyRowsToDelete.isEmpty())

        val withDest = plan(listOf(r), withSource, listOf(enc("e1.enc")), mapOf("e1.enc" to header(1, "aa")))

        assertTrue(withDest.abortMigrations.isEmpty())
        assertEquals(listOf(1L), withDest.needsKey)

        val youngRow = r.copy(createdAt = young)

        assertTrue(plan(listOf(youngRow), withSource).abortMigrations.isEmpty())
    }

    @Test
    fun aLegacySourceReferencedByAPendingMigrationIsNeverAnOrphan() {
        val r = row(1, StorageState.PENDING, PendingKind.MIGRATE, body = "c1.txt", src = "c1.txt", dest = "e1.enc", fileId = "aa")
        val p = plan(listOf(r), listOf(legacy("c1.txt", modified = old)))

        assertTrue(p.legacyFilesToDelete.isEmpty())
    }

    @Test
    fun aStaleLegacyFileAfterAnActivatedMigrationIsCleanedOnlyWhenOldAndUnreferenced() {
        val active = row(1, StorageState.ACTIVE, body = "e1.enc", format = BodyFormat.ENCRYPTED_V1, fileId = "aa")
        val encs = listOf(enc("e1.enc"))
        val headers = mapOf("e1.enc" to header(1, "aa"))

        assertEquals(listOf("c1.txt"), plan(listOf(active), listOf(legacy("c1.txt")), encs, headers).legacyFilesToDelete)
        assertTrue(plan(listOf(active), listOf(legacy("c1.txt", young)), encs, headers).legacyFilesToDelete.isEmpty())
    }

    @Test
    fun orphanEncryptedFilesFollowTheSafeRules() {
        val p = plan(
            rows = emptyList(),
            encFiles = listOf(
                enc("valid-old.enc"),
                enc("valid-young.enc", young),
                enc("garbage.enc"),
                enc("t1.enc", temp = true),
                enc("t2.enc", young, temp = true)
            ),
            headers = mapOf("valid-old.enc" to header(9, "cc"), "valid-young.enc" to header(9, "dd"))
        )

        assertEquals(listOf("valid-old.enc"), p.encFilesToDelete)
        assertEquals(listOf("t1.enc"), p.encTempsToDelete)
        assertEquals(ClipReconcilerV3.Finding.Kind.UNKNOWN_ENCRYPTED_FILE, p.findings.single().kind)
        assertEquals("garbage.enc", p.findings.single().name)
    }

    @Test
    fun anUnknownPendingKindIsReportedAndNothingIsDeleted() {
        val r = row(1, StorageState.PENDING, kind = 9, body = "e1.enc", format = BodyFormat.ENCRYPTED_V1, dest = "e1.enc")
        val p = plan(listOf(r))

        assertEquals(ClipReconcilerV3.Finding.Kind.PENDING_CORRUPT, p.findings.single().kind)
        assertTrue(p.deletePendingCreates.isEmpty() && p.abortMigrations.isEmpty() && p.legacyRowsToDelete.isEmpty())
    }

    @Test
    fun anUnknownStorageStateIsReportedAndNeverDeleted() {
        val r = row(1, state = 7)
        val p = plan(listOf(r))

        assertEquals(1, p.findings.size)
        assertTrue(p.legacyRowsToDelete.isEmpty())
    }

    @Test
    fun lockedAndUnlockedRowsAreTreatedIdenticallyByTheStructuralPlan() {
        fun active(locked: Boolean) = row(
            1, StorageState.ACTIVE, body = "e1.enc", format = BodyFormat.ENCRYPTED_V1, fileId = "aa", locked = locked
        )

        for (locked in listOf(false, true)) {
            val p = plan(listOf(active(locked)), encFiles = listOf(enc("e1.enc")), headers = mapOf("e1.enc" to header(1, "aa")))

            assertTrue(p.findings.isEmpty())
            assertTrue(p.encFilesToDelete.isEmpty())
        }
    }

    @Test
    fun hasV3RowsDetectsEverythingExceptPureLegacy() {
        assertFalse(ClipReconcilerV3.hasV3Rows(listOf(row(1), row(2))))
        assertTrue(ClipReconcilerV3.hasV3Rows(listOf(row(1), row(2, StorageState.ACTIVE, format = BodyFormat.ENCRYPTED_V1))))
        assertTrue(ClipReconcilerV3.hasV3Rows(listOf(row(1, StorageState.PENDING, PendingKind.MIGRATE))))
        assertFalse(ClipReconcilerV3.hasV3Rows(emptyList()))
    }
}
