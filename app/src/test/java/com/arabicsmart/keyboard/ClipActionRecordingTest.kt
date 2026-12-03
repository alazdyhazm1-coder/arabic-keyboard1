package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.clip.ClipAction
import com.arabicsmart.keyboard.clip.ClipBodies
import com.arabicsmart.keyboard.clip.ClipMeta
import com.arabicsmart.keyboard.clip.ClipReconciler
import com.arabicsmart.keyboard.clip.ClipRepository
import com.arabicsmart.keyboard.clip.ClipStorage
import com.arabicsmart.keyboard.clip.ContentUpdate
import com.arabicsmart.keyboard.clip.NewRow
import com.arabicsmart.keyboard.clip.SaveResult
import com.arabicsmart.keyboard.clip.UpdateResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

internal class ActStorage : ClipStorage {
    val rows = ArrayList<ClipMeta>()
    val hashes = HashMap<Long, String>()
    var nextId = 1L

    override fun count() = rows.size
    override fun totalBytes() = rows.sumOf { it.byteCount }
    override fun all() = rows.toList()
    override fun get(id: Long) = rows.firstOrNull { it.id == id }
    override fun findByHash(hash: String) = findAllByHash(hash).firstOrNull()
    override fun findAllByHash(hash: String) = hashes.filter { it.value == hash }.keys.mapNotNull { get(it) }

    override fun insert(row: NewRow): Long {
        val id = nextId++
        rows.add(
            ClipMeta(
                id, row.createdAt, row.updatedAt, false, 0, row.lineCount, row.charCount,
                row.byteCount, row.preview, row.bodyFile, previewTail = row.previewTail
            )
        )
        hashes[id] = row.hash
        return id
    }

    private fun replace(id: Long, f: (ClipMeta) -> ClipMeta) {
        val i = rows.indexOfFirst { it.id == id }
        if (i >= 0) rows[i] = f(rows[i])
    }

    override fun touch(id: Long, now: Long) = replace(id) { it.copy(updatedAt = now) }
    override fun setPinned(id: Long, pinned: Boolean, pinPos: Int) =
        replace(id) { it.copy(pinned = pinned, pinPos = pinPos) }

    override fun setPinPositions(positions: List<Pair<Long, Int>>) {
        for ((id, p) in positions) replace(id) { it.copy(pinPos = p) }
    }

    override fun delete(id: Long) {
        rows.removeAll { it.id == id }
        hashes.remove(id)
    }

    override fun updateContent(id: Long, update: ContentUpdate): Boolean {
        if (rows.none { it.id == id }) return false
        replace(id) {
            it.copy(
                lineCount = update.lineCount, charCount = update.charCount, byteCount = update.byteCount,
                preview = update.preview, bodyFile = update.bodyFile, previewTail = update.previewTail
            )
        }
        hashes[id] = update.hash
        return true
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

    override fun maxActionAt() = rows.maxOfOrNull { it.lastActionAt } ?: 0L

    override fun setPreviewTails(tails: List<Pair<Long, String>>) {
        for ((id, t) in tails) replace(id) { it.copy(previewTail = t) }
    }

    var failDeleteMany = false

    override fun deleteMany(ids: Collection<Long>) {
        for (id in ids) {
            delete(id)

            if (failDeleteMany && rows.size < 99 && id == ids.last()) throw IllegalStateException("injected")
        }
    }

    override fun <T> inTransaction(block: () -> T): T {
        val rowsBefore = ArrayList(rows)
        val hashesBefore = HashMap(hashes)

        try {
            return block()
        } catch (e: RuntimeException) {
            rows.clear()
            rows.addAll(rowsBefore)
            hashes.clear()
            hashes.putAll(hashesBefore)
            throw e
        }
    }
}

internal class ActBodies : ClipBodies {
    val bodies = LinkedHashMap<String, String>()
    val temps = LinkedHashMap<String, String>()
    var counter = 0

    override fun newFinalName() = "c${counter++}.txt"
    override fun writeTemp(text: String): String {
        val n = "t${counter++}.tmp"
        temps[n] = text
        return n
    }

    override fun commitTemp(tempName: String, finalName: String) {
        bodies[finalName] = temps.remove(tempName)!!
    }

    val deletedBodies = ArrayList<String>()
    var failBodyDelete = false

    override fun deleteBody(name: String) {
        if (failBodyDelete) throw java.io.IOException("injected")
        deletedBodies.add(name)
        bodies.remove(name)
    }

    override fun deleteTemp(name: String) {
        temps.remove(name)
    }

    override fun readText(name: String): String? = bodies[name]
    override fun listFiles(): List<ClipReconciler.FileInfo>? = null
    override fun extraBytes() = 0L
    override fun deleteAllFiles() {
        bodies.clear()
    }
}

class ClipActionRecordingTest {

    private val storage = ActStorage()
    private val bodies = ActBodies()
    private var now = 1_000L
    private val repo = ClipRepository(storage, bodies, { "h:$it" }, { now })

    private fun saved(text: String) = (repo.save(text) as SaveResult.Saved).id

    @Test
    fun recordActionSetsActionAndStampWithoutTouchingUpdatedAtOrPin() {
        val id = saved("abc")
        val before = storage.get(id)!!
        now = 5_000L

        assertTrue(repo.recordAction(id, ClipAction.PASTE))

        val after = storage.get(id)!!
        assertEquals(ClipAction.PASTE, after.lastAction)
        assertEquals(5_000L, after.lastActionAt)
        assertEquals(before.updatedAt, after.updatedAt)
        assertEquals(before.pinned, after.pinned)
    }

    @Test
    fun stampsNeverCollideEvenWhenClockIsFrozenOrGoesBack() {
        val a = saved("a")
        val b = saved("b")
        now = 9_000L
        repo.recordAction(a, ClipAction.COPY)
        now = 100L
        repo.recordAction(b, ClipAction.COPY)

        assertEquals(9_001L, storage.get(b)!!.lastActionAt)
        assertEquals(b, repo.snapshot().recentId)
    }

    @Test
    fun invalidActionOrMissingClipIsNotRecorded() {
        val id = saved("a")

        assertFalse(repo.recordAction(id, ClipAction.NONE))
        assertFalse(repo.recordAction(id, 9))
        assertFalse(repo.recordAction(404L, ClipAction.COPY))
        assertEquals(ClipAction.NONE, storage.get(id)!!.lastAction)
    }

    @Test
    fun pinChangeRecordsThePinMarkerAndNeverATextUpdate() {
        // قرار 8.1-ب يحل محل قرار CP5: التثبيت يسجل علامة PIN (انظر ClipPinLogicTest)،
        // ولا يغيّر updated_at ولا created_at.
        val id = saved("a")
        val before = storage.get(id)!!

        repo.setPinned(id, true)

        val after = storage.get(id)!!
        assertEquals(ClipAction.PIN, after.lastAction)
        assertTrue(after.lastActionAt > 0L)
        assertEquals(before.updatedAt, after.updatedAt)
        assertEquals(before.createdAt, after.createdAt)
    }

    @Test
    fun updatedRecordsEditOnSameClip() {
        val id = saved("old")
        now = 2_000L

        assertTrue(repo.updateText(id, "new") is UpdateResult.Updated)
        assertEquals(ClipAction.EDIT, storage.get(id)!!.lastAction)
    }

    @Test
    fun selfSameSaveRecordsNoEditAndChangesNothing() {
        val id = saved("same text")
        val other = saved("other")
        val rowBefore = storage.get(id)!!
        val bodiesBefore = LinkedHashMap(bodies.bodies)
        now = 50_000L

        val r = repo.updateText(id, "same text")

        assertEquals(UpdateResult.Updated(id), r)
        assertEquals(rowBefore, storage.get(id))
        assertEquals(ClipAction.NONE, storage.get(id)!!.lastAction)
        assertEquals(0L, storage.get(id)!!.lastActionAt)
        assertEquals(rowBefore.updatedAt, storage.get(id)!!.updatedAt)
        assertEquals(bodiesBefore, bodies.bodies)
        assertEquals(0L, storage.maxActionAt())
        assertNull(repo.snapshot().recentId)
        assertEquals(ClipAction.NONE, storage.get(other)!!.lastAction)
    }

    @Test
    fun selfSameSaveKeepsAnExistingActionStampUntouched() {
        val id = saved("abc")
        now = 4_000L
        repo.recordAction(id, ClipAction.COPY)
        val before = storage.get(id)!!
        now = 9_000L

        repo.updateText(id, "abc")

        assertEquals(ClipAction.COPY, storage.get(id)!!.lastAction)
        assertEquals(before.lastActionAt, storage.get(id)!!.lastActionAt)
        assertEquals(before, storage.get(id))
    }

    @Test
    fun realChangeAfterSelfSameStillRecordsEdit() {
        val id = saved("v1")

        repo.updateText(id, "v1")
        assertEquals(ClipAction.NONE, storage.get(id)!!.lastAction)

        now = 6_000L
        repo.updateText(id, "v2")

        assertEquals(ClipAction.EDIT, storage.get(id)!!.lastAction)
        assertEquals(6_000L, storage.get(id)!!.lastActionAt)
    }

    @Test
    fun mergedIntoRecordsEditOnSurvivor() {
        val a = saved("same")
        val b = saved("other")
        now = 3_000L

        val r = repo.updateText(b, "same")

        assertTrue(r is UpdateResult.MergedInto)
        assertEquals(a, (r as UpdateResult.MergedInto).existingId)
        assertEquals(ClipAction.EDIT, storage.get(a)!!.lastAction)
        assertNull(storage.get(b))
    }

    @Test
    fun notFoundAndRejectedDoNotRecord() {
        val id = saved("x")

        assertTrue(repo.updateText(404L, "y") is UpdateResult.NotFound)
        assertTrue(repo.updateText(id, "a".repeat(1_000_001)) is UpdateResult.Rejected)
        assertEquals(ClipAction.NONE, storage.get(id)!!.lastAction)
    }

    @Test
    fun saveFromEditorRecordsEditOnCreatedClip() {
        val r = repo.saveFromEditor("fresh")

        assertTrue(r is SaveResult.Saved)
        assertEquals(ClipAction.EDIT, storage.get((r as SaveResult.Saved).id)!!.lastAction)
    }

    @Test
    fun saveFromEditorDuplicateRecordsEditOnExistingAndCreatesNoCopy() {
        val id = saved("dup")
        val r = repo.saveFromEditor("dup")

        assertTrue(r is SaveResult.Duplicate)
        assertEquals(id, (r as SaveResult.Duplicate).id)
        assertEquals(1, storage.count())
        assertEquals(ClipAction.EDIT, storage.get(id)!!.lastAction)
    }

    @Test
    fun saveFromEditorRejectedRecordsNothing() {
        val r = repo.saveFromEditor("a".repeat(1_000_001))

        assertTrue(r is SaveResult.Rejected)
        assertEquals(0, storage.count())
    }

    @Test
    fun snapshotPutsMostRecentFirstAndSharesNoDuplicate() {
        val a = saved("a")
        val b = saved("b")
        repo.setPinned(a, true)
        now = 7_000L
        repo.recordAction(a, ClipAction.SHARE)

        val snap = repo.snapshot()

        assertEquals(a, snap.recentId)
        assertEquals(listOf(a, b), snap.items.map { it.id })
    }
}
