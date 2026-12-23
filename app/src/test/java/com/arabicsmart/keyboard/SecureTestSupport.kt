package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.clip.BodyFormat
import com.arabicsmart.keyboard.clip.ClipAction
import com.arabicsmart.keyboard.clip.ClipMeta
import com.arabicsmart.keyboard.clip.ClipMigrationCompactionReport
import com.arabicsmart.keyboard.clip.ClipMigrationDatabaseState
import com.arabicsmart.keyboard.clip.ClipMigrationMaintenance
import com.arabicsmart.keyboard.clip.ClipStorage
import com.arabicsmart.keyboard.clip.ContentUpdate
import com.arabicsmart.keyboard.clip.NewRow
import com.arabicsmart.keyboard.clip.PendingKind
import com.arabicsmart.keyboard.clip.SecureRow
import com.arabicsmart.keyboard.clip.SecureRowStorage
import com.arabicsmart.keyboard.clip.StorageState
import java.io.File

/** تخزين وهمي في الذاكرة يحاكي دلالات SQLite للمخطط 3 (إخفاء PENDING/إنشاء وشروط الانتقال). */
class MemorySecureStorage : ClipStorage, SecureRowStorage, ClipMigrationMaintenance {

    private class Row(
        var meta: ClipMeta,
        var legacyHash: String,
        var fileId: ByteArray?,
        var metaBlob: ByteArray?,
        var dekWrap: ByteArray?
    )

    private val rows = LinkedHashMap<Long, Row>()
    private var nextId = 1L
    var migrationDatabaseState = ClipMigrationDatabaseState(secureDeleteEnabled = true, journalMode = "delete")

    private fun hidden(m: ClipMeta) = m.storageState == StorageState.PENDING && m.pendingKind == PendingKind.CREATE

    private fun hex(bytes: ByteArray) = bytes.joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }

    override fun count(): Int = all().size

    override fun totalBytes(): Long = all().sumOf { it.byteCount }

    override fun all(): List<ClipMeta> = rows.values.map { it.meta }.filter { !hidden(it) }

    override fun allIncludingHidden(): List<ClipMeta> = rows.values.map { it.meta }

    override fun get(id: Long): ClipMeta? = rows[id]?.meta?.takeIf { !hidden(it) }

    override fun getIncludingHidden(id: Long): ClipMeta? = rows[id]?.meta

    override fun findByHash(hash: String): ClipMeta? =
        rows.values.firstOrNull { it.legacyHash == hash && !hidden(it.meta) }?.meta

    override fun findAllByHash(hash: String): List<ClipMeta> =
        rows.values.filter { it.legacyHash == hash && !hidden(it.meta) }.map { it.meta }

    override fun insert(row: NewRow): Long {
        val id = nextId++

        rows[id] = Row(
            ClipMeta(
                id = id,
                createdAt = row.createdAt,
                updatedAt = row.updatedAt,
                pinned = false,
                pinPos = 0,
                lineCount = row.lineCount,
                charCount = row.charCount,
                byteCount = row.byteCount,
                preview = row.preview,
                bodyFile = row.bodyFile,
                previewTail = row.previewTail
            ),
            row.hash,
            null,
            null,
            null
        )

        return id
    }

    override fun touch(id: Long, now: Long) {
        rows[id]?.let { it.meta = it.meta.copy(updatedAt = now) }
    }

    override fun setPinned(id: Long, pinned: Boolean, pinPos: Int) {
        rows[id]?.let { it.meta = it.meta.copy(pinned = pinned, pinPos = pinPos) }
    }

    override fun setPinPositions(positions: List<Pair<Long, Int>>) {
        for ((id, pos) in positions) {
            rows[id]?.let { it.meta = it.meta.copy(pinPos = pos) }
        }
    }

    override fun delete(id: Long) {
        rows.remove(id)
    }

    override fun updateContent(id: Long, update: ContentUpdate): Boolean {
        val row = rows[id] ?: return false

        row.meta = row.meta.copy(
            lineCount = update.lineCount,
            charCount = update.charCount,
            byteCount = update.byteCount,
            preview = update.preview,
            bodyFile = update.bodyFile,
            previewTail = update.previewTail
        )
        row.legacyHash = update.hash

        return true
    }

    override fun deleteAll() {
        rows.clear()
    }

    override fun recordAction(id: Long, action: Int, at: Long): Boolean {
        val row = rows[id] ?: return false

        row.meta = row.meta.copy(lastAction = action, lastActionAt = at)

        return true
    }

    override fun maxActionAt(): Long = rows.values.maxOfOrNull { it.meta.lastActionAt } ?: 0L

    override fun setPreviewTails(tails: List<Pair<Long, String>>) {
        for ((id, tail) in tails) {
            rows[id]?.let { it.meta = it.meta.copy(previewTail = tail) }
        }
    }

    override fun deleteMany(ids: Collection<Long>) {
        for (id in ids) {
            rows.remove(id)
        }
    }

    override fun <T> inTransaction(block: () -> T): T = block()

    override fun prepareForLegacyMigration(): ClipMigrationDatabaseState = migrationDatabaseState

    override fun compactAfterMigration(): ClipMigrationCompactionReport =
        ClipMigrationCompactionReport(
            journalMode = "delete",
            vacuumAttempted = true,
            vacuumSucceeded = true,
            checkpointBeforeSucceeded = null,
            checkpointAfterSucceeded = null,
            blockedByTransaction = false,
            secureDeleteEnabled = true,
            databaseBytes = 0L,
            journalBytes = 0L,
            walBytes = 0L,
            shmBytes = 0L
        )

    // ---------------- SecureRowStorage ----------------

    override fun reserveCreate(now: Long, fileId: ByteArray, destName: String, locked: Boolean): Long {
        val id = nextId++

        rows[id] = Row(
            ClipMeta(
                id = id,
                createdAt = now,
                updatedAt = now,
                pinned = false,
                pinPos = 0,
                lineCount = 0,
                charCount = 0,
                byteCount = 0L,
                preview = "",
                bodyFile = destName,
                lastAction = ClipAction.NONE,
                lastActionAt = 0L,
                previewTail = "",
                storageState = StorageState.PENDING,
                pendingKind = PendingKind.CREATE,
                formatVersion = BodyFormat.ENCRYPTED_V1,
                fileIdHex = hex(fileId),
                locked = locked,
                pendingSource = null,
                pendingDest = destName
            ),
            "",
            fileId.copyOf(),
            null,
            null
        )

        return id
    }

    override fun activateCreate(id: Long, metaBlob: ByteArray, dekWrap: ByteArray?): Boolean {
        val row = rows[id] ?: return false

        if (row.meta.storageState != StorageState.PENDING || row.meta.pendingKind != PendingKind.CREATE) {
            return false
        }

        row.meta = row.meta.copy(storageState = StorageState.ACTIVE, pendingKind = PendingKind.NONE, pendingDest = null)
        row.metaBlob = metaBlob.copyOf()
        row.dekWrap = dekWrap?.copyOf()

        return true
    }

    override fun beginMigration(id: Long, fileId: ByteArray, srcName: String, destName: String): Boolean {
        val row = rows[id] ?: return false

        if (row.meta.storageState != StorageState.LEGACY_PLAINTEXT || row.meta.locked) {
            return false
        }

        row.meta = row.meta.copy(
            storageState = StorageState.PENDING,
            pendingKind = PendingKind.MIGRATE,
            fileIdHex = hex(fileId),
            pendingSource = srcName,
            pendingDest = destName
        )
        row.fileId = fileId.copyOf()

        return true
    }

    override fun activateMigration(id: Long, metaBlob: ByteArray): Boolean {
        val row = rows[id] ?: return false
        val dest = row.meta.pendingDest

        if (row.meta.storageState != StorageState.PENDING || row.meta.pendingKind != PendingKind.MIGRATE || dest == null || row.meta.locked) {
            return false
        }

        row.meta = row.meta.copy(
            storageState = StorageState.ACTIVE,
            pendingKind = PendingKind.NONE,
            formatVersion = BodyFormat.ENCRYPTED_V1,
            bodyFile = dest,
            lineCount = 0,
            charCount = 0,
            byteCount = 0L,
            preview = "",
            previewTail = "",
            pendingSource = null,
            pendingDest = null
        )
        row.legacyHash = ""
        row.metaBlob = metaBlob.copyOf()

        return true
    }

    override fun abortMigration(id: Long): Boolean {
        val row = rows[id] ?: return false

        if (row.meta.storageState != StorageState.PENDING || row.meta.pendingKind != PendingKind.MIGRATE) {
            return false
        }

        row.meta = row.meta.copy(
            storageState = StorageState.LEGACY_PLAINTEXT,
            pendingKind = PendingKind.NONE,
            fileIdHex = null,
            pendingSource = null,
            pendingDest = null
        )
        row.fileId = null

        return true
    }

    override fun deletePendingCreate(id: Long): Boolean {
        val row = rows[id] ?: return false

        if (row.meta.storageState != StorageState.PENDING || row.meta.pendingKind != PendingKind.CREATE) {
            return false
        }

        rows.remove(id)

        return true
    }

    override fun readSecure(id: Long): SecureRow? =
        rows[id]?.let { SecureRow(it.fileId?.copyOf(), it.metaBlob?.copyOf(), it.dekWrap?.copyOf()) }

    /** Test-only fixture helper; deliberately not part of SecureRowStorage production contract. */
    fun setLockedAndWrap(id: Long, locked: Boolean, dekWrap: ByteArray?): Boolean {
        val row = rows[id] ?: return false
        row.meta = row.meta.copy(locked = locked)
        row.dekWrap = dekWrap?.copyOf()
        return true
    }

    override fun replaceActiveContent(
        id: Long,
        expectedBodyFile: String,
        newBodyFile: String,
        newFileId: ByteArray,
        metaBlob: ByteArray
    ): Boolean {
        val row = rows[id] ?: return false

        if (row.meta.storageState != StorageState.ACTIVE || row.meta.bodyFile != expectedBodyFile) {
            return false
        }

        row.meta = row.meta.copy(bodyFile = newBodyFile, fileIdHex = hex(newFileId))
        row.fileId = newFileId.copyOf()
        row.metaBlob = metaBlob.copyOf()

        return true
    }

    override fun replaceActiveContentAndLock(
        id: Long,
        expectedBodyFile: String,
        expectedFileId: ByteArray,
        newBodyFile: String,
        newFileId: ByteArray,
        metaBlob: ByteArray,
        dekWrap: ByteArray
    ): Boolean {
        val row = rows[id] ?: return false
        if (row.meta.storageState != StorageState.ACTIVE ||
            row.meta.pendingKind != PendingKind.NONE ||
            row.meta.formatVersion != BodyFormat.ENCRYPTED_V1 ||
            row.meta.locked ||
            row.dekWrap != null ||
            row.meta.bodyFile != expectedBodyFile ||
            row.fileId?.contentEquals(expectedFileId) != true ||
            expectedFileId.size != 16 ||
            newFileId.size != 16 ||
            dekWrap.isEmpty()
        ) return false

        row.meta = row.meta.copy(
            bodyFile = newBodyFile,
            fileIdHex = hex(newFileId),
            locked = true
        )
        row.fileId = newFileId.copyOf()
        row.metaBlob = metaBlob.copyOf()
        row.dekWrap = dekWrap.copyOf()
        return true
    }

    /** Test-only corruption hook for authenticated metadata. */
    fun setMetaBlobForTest(id: Long, blob: ByteArray): Boolean {
        val row = rows[id] ?: return false
        row.metaBlob = blob.copyOf()
        return true
    }
}

/** انقطاع محاكى (Error لا Exception كي لا تلتقطه خطوات التنظيف العادية). */
class SimulatedCrash(point: String) : Error("simulated crash at $point")

fun containsBytes(haystack: ByteArray, needle: ByteArray): Boolean {
    if (needle.isEmpty() || haystack.size < needle.size) {
        return false
    }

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

/** هل يظهر [marker] (UTF-8) في أي ملف تحت [root]؟ */
fun anyFileContains(root: File, marker: String): Boolean {
    val needle = marker.toByteArray(Charsets.UTF_8)

    return root.walkTopDown().filter { it.isFile }.any { containsBytes(it.readBytes(), needle) }
}
