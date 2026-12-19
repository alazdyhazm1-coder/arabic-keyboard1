package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.clip.ClipAccessAuthority
import com.arabicsmart.keyboard.clip.ClipAccessDeniedException
import com.arabicsmart.keyboard.clip.ClipAccessOperation
import com.arabicsmart.keyboard.clip.ClipBodies
import com.arabicsmart.keyboard.clip.ClipByteSource
import com.arabicsmart.keyboard.clip.ClipLimits
import com.arabicsmart.keyboard.clip.ClipMeta
import com.arabicsmart.keyboard.clip.ClipReconciler
import com.arabicsmart.keyboard.clip.ClipRepository
import com.arabicsmart.keyboard.clip.ClipStorage
import com.arabicsmart.keyboard.clip.NewRow
import com.arabicsmart.keyboard.clip.PendingKind
import com.arabicsmart.keyboard.clip.SaveResult
import com.arabicsmart.keyboard.clip.StorageState
import com.arabicsmart.keyboard.clip.TextChunks
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private class FakeStorage(private val events: MutableList<String>) : ClipStorage {
    val rows = ArrayList<ClipMeta>()
    val hashes = HashMap<Long, String>()
    var nextId = 1L
    var failInsert = false
    var failUpdate = false
    var failDelete = false
    val previewTailUpdateIds = ArrayList<Long>()

    override fun count(): Int = rows.size
    override fun totalBytes(): Long = rows.sumOf { it.byteCount }
    override fun all(): List<ClipMeta> = rows.toList()
    override fun get(id: Long): ClipMeta? = rows.firstOrNull { it.id == id }

    override fun findByHash(hash: String): ClipMeta? {
        val id = hashes.entries.firstOrNull { it.value == hash }?.key ?: return null
        return get(id)
    }

    override fun insert(row: NewRow): Long {
        events.add("insert")

        if (failInsert) {
            throw IllegalStateException("insert failed")
        }

        val id = nextId++

        rows.add(
            ClipMeta(
                id, row.createdAt, row.updatedAt, false, 0, row.lineCount,
                row.charCount, row.byteCount, row.preview, row.bodyFile,
                previewTail = row.previewTail
            )
        )
        hashes[id] = row.hash

        return id
    }

    private fun replace(id: Long, change: (ClipMeta) -> ClipMeta) {
        val i = rows.indexOfFirst { it.id == id }
        if (i >= 0) rows[i] = change(rows[i])
    }

    override fun touch(id: Long, now: Long) = replace(id) { it.copy(updatedAt = now) }

    override fun setPinned(id: Long, pinned: Boolean, pinPos: Int) =
        replace(id) { it.copy(pinned = pinned, pinPos = pinPos) }

    override fun setPinPositions(positions: List<Pair<Long, Int>>) {
        for ((id, pos) in positions) replace(id) { it.copy(pinPos = pos) }
    }

    override fun findAllByHash(hash: String): List<ClipMeta> =
        hashes.filter { it.value == hash }.keys.mapNotNull { get(it) }

    override fun updateContent(id: Long, update: com.arabicsmart.keyboard.clip.ContentUpdate): Boolean {
        if (failUpdate) throw IllegalStateException("update failed")
        if (rows.none { it.id == id }) return false

        replace(id) {
            it.copy(
                lineCount = update.lineCount,
                charCount = update.charCount,
                byteCount = update.byteCount,
                preview = update.preview,
                bodyFile = update.bodyFile,
                previewTail = update.previewTail
            )
        }
        hashes[id] = update.hash

        return true
    }

    override fun delete(id: Long) {
        if (failDelete) throw IllegalStateException("delete failed")
        rows.removeAll { it.id == id }
        hashes.remove(id)
    }

    override fun deleteAll() {
        rows.clear()
        hashes.clear()
    }

    override fun recordAction(id: Long, action: Int, at: Long): Boolean {
        if (rows.none { it.id == id }) return false

        replace(id) { it.copy(lastAction = action, lastActionAt = at) }

        return true
    }

    override fun maxActionAt(): Long = rows.maxOfOrNull { it.lastActionAt } ?: 0L

    override fun setPreviewTails(tails: List<Pair<Long, String>>) {
        for ((id, tail) in tails) {
            val row = get(id) ?: continue
            if (row.storageState == StorageState.LEGACY_PLAINTEXT &&
                !row.locked &&
                row.previewTail == null
            ) {
                previewTailUpdateIds.add(id)
                replace(id) { it.copy(previewTail = tail) }
            }
        }
    }

    override fun deleteMany(ids: Collection<Long>) {
        for (id in ids) delete(id)
    }

    override fun <T> inTransaction(block: () -> T): T = block()
}

private class FakeBodies(private val events: MutableList<String>) : ClipBodies {
    val bodies = LinkedHashMap<String, String>()
    val temps = LinkedHashMap<String, String>()
    var counter = 0
    var failWrite = false
    var failCommit = false
    var listNull = false
    var extra = 0L
    val openSourceNames = ArrayList<String>()

    override fun newFinalName(): String = "c${counter++}.txt"

    override fun writeTemp(text: String): String {
        events.add("writeTemp")

        if (failWrite) {
            throw IOException("write failed")
        }

        val name = "t${counter++}.tmp"
        temps[name] = text

        return name
    }

    override fun commitTemp(tempName: String, finalName: String) {
        events.add("commit")

        if (failCommit) {
            throw IOException("rename failed")
        }

        bodies[finalName] = temps.remove(tempName)!!
    }

    override fun deleteBody(name: String) {
        bodies.remove(name)
    }

    override fun deleteTemp(name: String) {
        temps.remove(name)
    }

    val readTextNames = ArrayList<String>()

    override fun readText(name: String): String? {
        readTextNames.add(name)
        return bodies[name]
    }

    override fun openSource(name: String): ClipByteSource? {
        openSourceNames.add(name)
        val bytes = bodies[name]?.toByteArray(Charsets.UTF_8) ?: return null
        return object : ClipByteSource {
            override val length: Long = bytes.size.toLong()
            override fun read(position: Long, buffer: ByteArray, offset: Int, count: Int): Int {
                if (position >= bytes.size) return -1
                val n = minOf(count, bytes.size - position.toInt())
                System.arraycopy(bytes, position.toInt(), buffer, offset, n)
                return n
            }
            override fun close() {}
        }
    }

    override fun listFiles(): List<ClipReconciler.FileInfo>? {
        if (listNull) return null

        return bodies.keys.map { ClipReconciler.FileInfo(it, 0L, false) } +
            temps.keys.map { ClipReconciler.FileInfo(it, 0L, true) }
    }

    override fun extraBytes(): Long = extra

    override fun deleteAllFiles() {
        bodies.clear()
        temps.clear()
    }
}

class ClipRepositoryTest {

    private val events = ArrayList<String>()
    private val storage = FakeStorage(events)
    private val bodies = FakeBodies(events)
    private var now = 1_000_000L

    private val repo = ClipRepository(
        storage,
        bodies,
        { text -> "h:" + text },
        { now }
    )

    @Test
    fun legacyInsertAdvancesGenerationButDuplicatePinAndLastActionDoNot() {
        val store = FakeStorage(events)
        val files = FakeBodies(events)
        val authority = ClipAccessAuthority({ now }, null, store)
        val securedRepo = ClipRepository(store, files, { text -> "h:$text" }, { now }, authority)

        val id = (securedRepo.save("legacy") as SaveResult.Saved).id
        val ticket = authority.issueTicket(id, ClipAccessOperation.PUBLISH_TEXT)!!

        assertEquals(java.math.BigInteger.ONE, generationOf(authority, id))
        assertTrue(securedRepo.save("legacy") is SaveResult.Duplicate)
        authority.withAuthorizedEffect(ticket, id, ClipAccessOperation.PUBLISH_TEXT) {}

        assertTrue(securedRepo.setPinned(id, true))
        assertTrue(securedRepo.recordAction(id, com.arabicsmart.keyboard.clip.ClipAction.COPY))
        authority.withAuthorizedEffect(ticket, id, ClipAccessOperation.PUBLISH_TEXT) {}
        assertEquals(java.math.BigInteger.ONE, generationOf(authority, id))
    }

    @Test
    fun legacyContentReplacementInvalidatesThePreviousReadTicket() {
        val store = FakeStorage(events)
        val files = FakeBodies(events)
        val authority = ClipAccessAuthority({ now }, null, store)
        val securedRepo = ClipRepository(store, files, { text -> "h:$text" }, { now }, authority)
        val id = (securedRepo.save("before") as SaveResult.Saved).id
        val ticket = authority.issueTicket(id, ClipAccessOperation.PUBLISH_TEXT)!!

        assertEquals(com.arabicsmart.keyboard.clip.UpdateResult.Updated(id), securedRepo.updateText(id, "after"))
        var ran = false
        try {
            authority.withAuthorizedEffect(ticket, id, ClipAccessOperation.PUBLISH_TEXT) { ran = true }
        } catch (_: ClipAccessDeniedException) {
            // Expected: body source generation changed.
        }
        assertFalse(ran)
    }

    @Test
    fun failedContentUpdateAndFailedDeleteDoNotAdvanceGeneration() {
        val store = FakeStorage(events)
        val files = FakeBodies(events)
        val authority = ClipAccessAuthority({ now }, null, store)
        val securedRepo = ClipRepository(store, files, { text -> "h:$text" }, { now }, authority)
        val id = (securedRepo.save("stable") as SaveResult.Saved).id
        val ticket = authority.issueTicket(id, ClipAccessOperation.PUBLISH_TEXT)!!
        val generation = generationOf(authority, id)

        store.failUpdate = true
        assertTrue(securedRepo.updateText(id, "not committed") is com.arabicsmart.keyboard.clip.UpdateResult.Failed)
        store.failUpdate = false
        authority.withAuthorizedEffect(ticket, id, ClipAccessOperation.PUBLISH_TEXT) {}
        assertEquals(generation, generationOf(authority, id))

        store.failDelete = true
        securedRepo.delete(id)
        store.failDelete = false
        authority.withAuthorizedEffect(ticket, id, ClipAccessOperation.PUBLISH_TEXT) {}
        assertEquals(generation, generationOf(authority, id))
    }

    @Test
    fun deletingAndReusingAnIdNeverRevivesTheOldTicket() {
        val store = FakeStorage(events)
        val files = FakeBodies(events)
        val authority = ClipAccessAuthority({ now }, null, store)
        val securedRepo = ClipRepository(store, files, { text -> "h:$text" }, { now }, authority)
        val firstId = (securedRepo.save("first") as SaveResult.Saved).id
        val stale = authority.issueTicket(firstId, ClipAccessOperation.PUBLISH_TEXT)!!

        securedRepo.delete(firstId)
        assertEquals(java.math.BigInteger.TWO, generationOf(authority, firstId))
        store.nextId = firstId
        val reusedId = (securedRepo.save("second") as SaveResult.Saved).id
        assertEquals(firstId, reusedId)
        assertEquals(java.math.BigInteger.valueOf(3L), generationOf(authority, reusedId))

        var ran = false
        try {
            authority.withAuthorizedEffect(stale, reusedId, ClipAccessOperation.PUBLISH_TEXT) { ran = true }
        } catch (_: ClipAccessDeniedException) {
            // The deleted ID retained its generation.
        }
        assertFalse(ran)
    }


    @Test
    fun legacyMergeInvalidatesOnlyTheDeletedRowsTicket() {
        val store = FakeStorage(events)
        val files = FakeBodies(events)
        val authority = ClipAccessAuthority({ now }, null, store)
        val securedRepo = ClipRepository(store, files, { text -> "h:$text" }, { now }, authority)
        val edited = (securedRepo.save("edited") as SaveResult.Saved).id
        val target = (securedRepo.save("target") as SaveResult.Saved).id
        val editedTicket = authority.issueTicket(edited, ClipAccessOperation.PUBLISH_TEXT)!!
        val targetTicket = authority.issueTicket(target, ClipAccessOperation.PUBLISH_TEXT)!!

        assertEquals(
            com.arabicsmart.keyboard.clip.UpdateResult.MergedInto(target),
            securedRepo.updateText(edited, "target")
        )

        var editedRan = false
        try {
            authority.withAuthorizedEffect(editedTicket, edited, ClipAccessOperation.PUBLISH_TEXT) {
                editedRan = true
            }
        } catch (_: ClipAccessDeniedException) {
            // Expected: edited row was deleted.
        }
        assertFalse(editedRan)

        var targetRan = false
        authority.withAuthorizedEffect(targetTicket, target, ClipAccessOperation.PUBLISH_TEXT) {
            targetRan = true
        }
        assertTrue(targetRan)
    }

    @Test
    fun clearAllInvalidatesEveryDeletedLegacyTicket() {
        val store = FakeStorage(events)
        val files = FakeBodies(events)
        val authority = ClipAccessAuthority({ now }, null, store)
        val securedRepo = ClipRepository(store, files, { text -> "h:$text" }, { now }, authority)
        val a = (securedRepo.save("a") as SaveResult.Saved).id
        val b = (securedRepo.save("b") as SaveResult.Saved).id
        val tickets = listOf(a to authority.issueTicket(a, ClipAccessOperation.PUBLISH_TEXT)!!,
            b to authority.issueTicket(b, ClipAccessOperation.PUBLISH_TEXT)!!)

        securedRepo.clearAll()

        for ((id, ticket) in tickets) {
            var ran = false
            try {
                authority.withAuthorizedEffect(ticket, id, ClipAccessOperation.PUBLISH_TEXT) { ran = true }
            } catch (_: ClipAccessDeniedException) {
                // Expected for every deleted row.
            }
            assertFalse(ran)
        }
    }

    @Test
    fun keylessLegacyReconcileDeletionInvalidatesTheDeletedRowsTicket() {
        val store = FakeStorage(events)
        val files = FakeBodies(events)
        val authority = ClipAccessAuthority({ now }, null, store)
        val securedRepo = ClipRepository(store, files, { text -> "h:$text" }, { now }, authority)
        val id = store.insert(NewRow(1L, 1L, 1, 1, 1L, "reconcile-hash", "p", "missing-body.txt"))
        val ticket = authority.issueTicket(id, ClipAccessOperation.PUBLISH_TEXT)!!

        securedRepo.reconcile()

        assertNull(store.get(id))
        var ran = false
        try {
            authority.withAuthorizedEffect(ticket, id, ClipAccessOperation.PUBLISH_TEXT) { ran = true }
        } catch (_: ClipAccessDeniedException) {
            // The keyless legacy row was deleted under the authority boundary.
        }
        assertFalse(ran)
    }

    private fun generationOf(authority: ClipAccessAuthority, id: Long): java.math.BigInteger {
        val field = ClipAccessAuthority::class.java.getDeclaredField("clipGenerations").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val generations = field.get(authority) as Map<Long, java.math.BigInteger>
        return generations[id] ?: java.math.BigInteger.ZERO
    }

    @Test
    fun savingStoresTextMetadataAndFile() {
        val result = repo.save("hello\nworld")

        assertTrue(result is SaveResult.Saved)

        val id = (result as SaveResult.Saved).id
        val meta = storage.get(id)!!

        assertEquals(2, meta.lineCount)
        assertEquals(11, meta.charCount)
        assertEquals(11L, meta.byteCount)
        // المعاينة لا تضغط الأسطر بعد الآن (المتطلب تغيّر صراحة في R3).
        assertEquals("hello\nworld", meta.preview)
        assertEquals("hello\nworld", repo.readText(id))
    }

    @Test
    fun saveOrderIsTempThenRenameThenRecord() {
        repo.save("x")

        assertEquals(listOf("writeTemp", "commit", "insert"), events)
    }

    @Test
    fun failureBeforeRenameLeavesNothingBehind() {
        bodies.failWrite = true

        assertTrue(repo.save("x") is SaveResult.Failed)
        assertEquals(0, storage.rows.size)
        assertTrue(bodies.bodies.isEmpty() && bodies.temps.isEmpty())
    }

    @Test
    fun failedRenameDeletesTheTempFileAndAddsNoRecord() {
        bodies.failCommit = true

        assertTrue(repo.save("x") is SaveResult.Failed)
        assertEquals(0, storage.rows.size)
        assertTrue(bodies.temps.isEmpty())
        assertTrue(bodies.bodies.isEmpty())
    }

    @Test
    fun failedTransactionDeletesTheFinalFile() {
        storage.failInsert = true

        assertTrue(repo.save("x") is SaveResult.Failed)
        assertEquals(0, storage.rows.size)
        assertTrue(bodies.bodies.isEmpty())
        assertTrue(bodies.temps.isEmpty())
    }

    @Test
    fun duplicateAddsNoCopyAndDoesNotChangeUpdatedAt() {
        val first = repo.save("same") as SaveResult.Saved
        repo.save("other")
        val before = storage.get(first.id)!!.updatedAt
        now += 5_000

        val again = repo.save("same")

        assertTrue(again is SaveResult.Duplicate)
        assertEquals(first.id, (again as SaveResult.Duplicate).id)
        assertEquals(2, storage.rows.size)
        assertEquals(before, storage.get(first.id)!!.updatedAt)
        assertEquals(0, storage.get(first.id)!!.lastAction)
    }

    @Test
    fun capturedDuplicateRecordsCopyOnTheExistingClipOnly() {
        val first = repo.save("same") as SaveResult.Saved
        val other = repo.save("other") as SaveResult.Saved
        val before = storage.get(first.id)!!.updatedAt
        now += 5_000

        val again = repo.saveCaptured("same")

        assertTrue(again is SaveResult.Duplicate)
        assertEquals(2, storage.rows.size)
        assertEquals(com.arabicsmart.keyboard.clip.ClipAction.COPY, storage.get(first.id)!!.lastAction)
        assertEquals(now, storage.get(first.id)!!.lastActionAt)
        assertEquals(before, storage.get(first.id)!!.updatedAt)
        assertEquals(0, storage.get(other.id)!!.lastAction)
        assertEquals(first.id, repo.snapshot().recentId)
    }

    @Test
    fun capturedNewClipRecordsCopyAndRejectedRecordsNothing() {
        val saved = repo.saveCaptured("fresh") as SaveResult.Saved

        assertEquals(com.arabicsmart.keyboard.clip.ClipAction.COPY, storage.get(saved.id)!!.lastAction)

        val rejected = repo.saveCaptured("a".repeat(1_000_001))

        assertTrue(rejected is SaveResult.Rejected)
        assertEquals(1, storage.rows.size)
    }

    @Test
    fun duplicateOfPinnedClipKeepsItsPlace() {
        val first = repo.save("same") as SaveResult.Saved
        repo.setPinned(first.id, true)
        val before = storage.get(first.id)!!.updatedAt
        now += 5_000

        repo.save("same")

        assertEquals(before, storage.get(first.id)!!.updatedAt)
    }

    @Test
    fun overLineLimitIsRejectedWithoutTouchingAnything() {
        val result = repo.save("\n".repeat(10_000))

        assertEquals(SaveResult.Rejected(ClipLimits.Violation.TOO_MANY_LINES), result)
        assertTrue(events.isEmpty())
    }

    @Test
    fun the301stClipIsRejectedAndNothingIsDeleted() {
        val ids = (1..300).map { (repo.save("clip $it") as SaveResult.Saved).id }

        val result = repo.save("one more")

        assertEquals(SaveResult.Rejected(ClipLimits.Violation.TOO_MANY_CLIPS), result)
        assertEquals(300, storage.rows.size)
        assertEquals(ids, storage.rows.map { it.id })
        assertEquals(300, bodies.bodies.size)
    }

    @Test
    fun storageCapRejectsWithoutDeleting() {
        storage.insert(
            NewRow(0, 0, 1, 1, ClipLimits.MAX_TOTAL_BYTES - 5, "big", "p", "big.txt")
        )
        bodies.bodies["big.txt"] = "x"

        val result = repo.save("123456")

        assertEquals(SaveResult.Rejected(ClipLimits.Violation.STORAGE_FULL), result)
        assertEquals(1, storage.rows.size)
        assertTrue(repo.save("12345") is SaveResult.Saved)
    }

    @Test
    fun snapshotKeepsQuotaSpaceAndExtraSpaceApart() {
        repo.save("abc")
        bodies.extra = 1234L

        val snap = repo.snapshot()

        assertEquals(3L, snap.usedBytes)
        assertEquals(1234L, snap.extraBytes)
    }

    @Test
    fun deleteRemovesRecordAndFile() {
        val id = (repo.save("gone") as SaveResult.Saved).id

        repo.delete(id)

        assertNull(storage.get(id))
        assertTrue(bodies.bodies.isEmpty())
    }

    @Test
    fun deleteUnpinnedKeepsPinnedClips() {
        val a = (repo.save("a") as SaveResult.Saved).id
        repo.save("b")
        repo.save("c")
        repo.setPinned(a, true)

        assertEquals(2, repo.deleteUnpinned())
        assertEquals(listOf(a), storage.rows.map { it.id })
        assertEquals(1, bodies.bodies.size)
    }

    @Test
    fun clearAllRemovesEverythingIncludingPinned() {
        val a = (repo.save("a") as SaveResult.Saved).id
        repo.setPinned(a, true)

        repo.clearAll()

        assertTrue(storage.rows.isEmpty())
        assertTrue(bodies.bodies.isEmpty())
    }

    @Test
    fun reconcileRemovesOrphansOnBothSides() {
        val kept = (repo.save("kept") as SaveResult.Saved).id

        storage.insert(NewRow(0, 0, 1, 1, 1, "h-missing", "p", "missing.txt"))
        bodies.bodies["orphan.txt"] = "x"
        bodies.temps["stale.tmp"] = "y"

        repo.reconcile()

        assertEquals(listOf(kept), storage.rows.map { it.id })
        assertFalse(bodies.bodies.containsKey("orphan.txt"))
        assertTrue(bodies.temps.isEmpty())
    }

    @Test
    fun reconcileDoesNothingWhenTheFolderCannotBeListed() {
        repo.save("kept")
        storage.insert(NewRow(0, 0, 1, 1, 1, "h-missing", "p", "missing.txt"))
        bodies.listNull = true

        repo.reconcile()

        assertEquals(2, storage.rows.size)
    }

    @Test
    fun backfillPreviewTailsReadsAndWritesOnlyUnlockedLegacyRows() {
        val legacyText = "L".repeat(220)
        val legacyId = (repo.save(legacyText) as SaveResult.Saved).id
        val legacy = storage.get(legacyId)!!
        storage.rows[storage.rows.indexOfFirst { it.id == legacyId }] =
            legacy.copy(previewTail = null)

        val pendingId = 9001L
        val pendingBody = "pending-migration.txt"
        bodies.bodies[pendingBody] = "P".repeat(220)
        storage.rows.add(
            ClipMeta(
                id = pendingId,
                createdAt = 1L,
                updatedAt = 1L,
                pinned = false,
                pinPos = 0,
                lineCount = 1,
                charCount = 220,
                byteCount = 220L,
                preview = "[…]",
                bodyFile = pendingBody,
                previewTail = null,
                storageState = StorageState.PENDING,
                pendingKind = PendingKind.MIGRATE,
                pendingSource = pendingBody,
                pendingDest = "pending.enc"
            )
        )

        val activeId = 9002L
        val activeBody = "active-legacy-name.txt"
        bodies.bodies[activeBody] = "A".repeat(220)
        storage.rows.add(
            ClipMeta(
                id = activeId,
                createdAt = 1L,
                updatedAt = 1L,
                pinned = false,
                pinPos = 0,
                lineCount = 1,
                charCount = 220,
                byteCount = 220L,
                preview = "[…]",
                bodyFile = activeBody,
                previewTail = null,
                storageState = StorageState.ACTIVE
            )
        )

        val lockedLegacyId = 9003L
        val lockedBody = "locked-legacy.txt"
        bodies.bodies[lockedBody] = "K".repeat(220)
        storage.rows.add(
            ClipMeta(
                id = lockedLegacyId,
                createdAt = 1L,
                updatedAt = 1L,
                pinned = false,
                pinPos = 0,
                lineCount = 1,
                charCount = 220,
                byteCount = 220L,
                preview = "[…]",
                bodyFile = lockedBody,
                previewTail = null,
                locked = true
            )
        )

        assertEquals(1, repo.backfillPreviewTails())
        assertEquals(listOf(legacy.bodyFile), bodies.openSourceNames)
        assertEquals(listOf(legacyId), storage.previewTailUpdateIds)
        assertTrue(storage.get(legacyId)!!.previewTail?.isNotEmpty() == true)
        assertNull(storage.get(pendingId)!!.previewTail)
        assertNull(storage.get(activeId)!!.previewTail)
        assertNull(storage.get(lockedLegacyId)!!.previewTail)
    }

    @Test
    fun storedAndPastedTextKeepsEveryWhitespaceExactly() {
        val text = "   \n\n    def f():\n        return 1\r\n\t\t  \n"
        val id = (repo.save(text) as SaveResult.Saved).id

        assertEquals(text, repo.readText(id))

        val plan = TextChunks.plan(repo.readText(id)!!)

        assertTrue(plan is TextChunks.ChunkPlan.Ready)
        assertEquals(text, (plan as TextChunks.ChunkPlan.Ready).chunks.joinToString(""))
    }

    @Test
    fun previewOfAHugeBlankPrefixIsMarkedAndTheTextIsUntouched() {
        val text = "\n".repeat(2_000) + "x = 1\n    y = 2"
        val id = (repo.save(text) as SaveResult.Saved).id

        assertEquals("\u2026x = 1\n    y = 2", storage.get(id)!!.preview)
        assertEquals(text, repo.readText(id))
    }

    @Test
    fun hugeClusterTextIsStoredAndPastedUntouchedWhilePreviewIsBounded() {
        val text = "a" + "\u064E".repeat(5_000) + " end"
        val id = (repo.save(text) as SaveResult.Saved).id

        assertEquals(text, repo.readText(id))
        assertEquals("\u005B\u2026\u005D end", storage.get(id)!!.preview)

        val plan = TextChunks.plan(repo.readText(id)!!)

        assertTrue(plan is TextChunks.ChunkPlan.Ready)
        assertEquals(text, (plan as TextChunks.ChunkPlan.Ready).chunks.joinToString(""))
    }

    @Test
    fun updateTextRejectsPendingWithoutReadingOrReplacingItsMigrationFiles() {
        val pendingId = 9101L
        val source = "migration-source.txt"
        val destination = "migration-target.enc"
        bodies.bodies[source] = "old plaintext source"
        storage.rows.add(
            ClipMeta(
                id = pendingId, createdAt = 1L, updatedAt = 1L,
                pinned = false, pinPos = 0, lineCount = 1,
                charCount = 20, byteCount = 20L, preview = "old",
                bodyFile = source, storageState = StorageState.PENDING,
                pendingKind = PendingKind.MIGRATE,
                pendingSource = source, pendingDest = destination
            )
        )

        assertEquals(
            com.arabicsmart.keyboard.clip.UpdateResult.Failed,
            repo.updateText(pendingId, "replacement")
        )
        assertEquals(source, storage.get(pendingId)!!.bodyFile)
        assertEquals(destination, storage.get(pendingId)!!.pendingDest)
        assertEquals("old plaintext source", bodies.bodies[source])
        assertTrue(bodies.readTextNames.isEmpty())
        assertEquals(0, bodies.bodies.keys.count { it.startsWith("c") })
    }

    @Test
    fun deleteRejectsPendingAndPreservesItsMigrationSource() {
        val pendingId = 9102L
        val source = "pending-delete-source.txt"
        bodies.bodies[source] = "source bytes"
        storage.rows.add(
            ClipMeta(
                id = pendingId, createdAt = 1L, updatedAt = 1L,
                pinned = false, pinPos = 0, lineCount = 1,
                charCount = 12, byteCount = 12L, preview = "source",
                bodyFile = source, storageState = StorageState.PENDING,
                pendingKind = PendingKind.MIGRATE,
                pendingSource = source, pendingDest = "pending-delete-target.enc"
            )
        )

        repo.delete(pendingId)

        assertEquals(pendingId, storage.get(pendingId)!!.id)
        assertEquals("source bytes", bodies.bodies[source])
    }

    @Test
    fun deleteManyReportSkipsPendingAndPreservesItsMigrationSource() {
        val pendingId = 9103L
        val source = "pending-many-source.txt"
        bodies.bodies[source] = "source bytes"
        storage.rows.add(
            ClipMeta(
                id = pendingId, createdAt = 1L, updatedAt = 1L,
                pinned = false, pinPos = 0, lineCount = 1,
                charCount = 12, byteCount = 12L, preview = "source",
                bodyFile = source, storageState = StorageState.PENDING,
                pendingKind = PendingKind.MIGRATE,
                pendingSource = source, pendingDest = "pending-many-target.enc"
            )
        )

        val report = repo.deleteManyReport(listOf(pendingId))

        assertTrue(report.deleted.isEmpty())
        assertEquals(0, report.skippedLocked)
        assertEquals(pendingId, storage.get(pendingId)!!.id)
        assertEquals("source bytes", bodies.bodies[source])
    }

    @Test
    fun duplicateComparisonNeverReadsActiveEncryptedCandidateBody() {
        val legacyId = (repo.save("original") as SaveResult.Saved).id
        val activeId = 9105L
        val activeBody = "active-duplicate-candidate.enc"
        val replacement = "replacement text"
        bodies.bodies[activeBody] = replacement
        storage.rows.add(
            ClipMeta(
                id = activeId, createdAt = 1L, updatedAt = 1L,
                pinned = false, pinPos = 0, lineCount = 1,
                charCount = replacement.length,
                byteCount = replacement.toByteArray(Charsets.UTF_8).size.toLong(),
                preview = replacement, bodyFile = activeBody,
                storageState = StorageState.ACTIVE
            )
        )
        storage.hashes[activeId] = "h:$replacement"

        val result = repo.updateText(legacyId, replacement)

        assertEquals(
            com.arabicsmart.keyboard.clip.UpdateResult.Updated(legacyId),
            result
        )
        assertFalse(bodies.readTextNames.contains(activeBody))
        assertEquals(activeBody, storage.get(activeId)!!.bodyFile)
    }

    @Test
    fun duplicateComparisonNeverReadsPendingMigrationCandidateBody() {
        val legacyId = (repo.save("original") as SaveResult.Saved).id
        val pendingId = 9104L
        val pendingBody = "pending-duplicate-source.txt"
        val replacement = "replacement text"
        bodies.bodies[pendingBody] = replacement
        storage.rows.add(
            ClipMeta(
                id = pendingId, createdAt = 1L, updatedAt = 1L,
                pinned = false, pinPos = 0, lineCount = 1,
                charCount = replacement.length,
                byteCount = replacement.toByteArray(Charsets.UTF_8).size.toLong(),
                preview = replacement, bodyFile = pendingBody,
                storageState = StorageState.PENDING,
                pendingKind = PendingKind.MIGRATE,
                pendingSource = pendingBody, pendingDest = "pending-duplicate-target.enc"
            )
        )
        storage.hashes[pendingId] = "h:$replacement"

        val result = repo.updateText(legacyId, replacement)

        assertEquals(com.arabicsmart.keyboard.clip.UpdateResult.Updated(legacyId), result)
        assertFalse(bodies.readTextNames.contains(pendingBody))
        assertEquals(replacement, bodies.bodies[storage.get(legacyId)!!.bodyFile])
        assertEquals(pendingBody, storage.get(pendingId)!!.bodyFile)
    }
}
