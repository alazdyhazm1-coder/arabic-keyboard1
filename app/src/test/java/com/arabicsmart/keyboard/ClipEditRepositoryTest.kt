package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.clip.ClipBodies
import com.arabicsmart.keyboard.clip.ClipLimits
import com.arabicsmart.keyboard.clip.ClipMeta
import com.arabicsmart.keyboard.clip.ClipOrdering
import com.arabicsmart.keyboard.clip.ClipReconciler
import com.arabicsmart.keyboard.clip.ClipRepository
import com.arabicsmart.keyboard.clip.ClipStorage
import com.arabicsmart.keyboard.clip.ContentUpdate
import com.arabicsmart.keyboard.clip.NewRow
import com.arabicsmart.keyboard.clip.SaveResult
import com.arabicsmart.keyboard.clip.UpdateResult
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private class EditFakeStorage : ClipStorage {
    val rows = ArrayList<ClipMeta>()
    val hashes = HashMap<Long, String>()
    var nextId = 1L
    var inserts = 0
    var failUpdate = false

    override fun count(): Int = rows.size
    override fun totalBytes(): Long = rows.sumOf { it.byteCount }
    override fun all(): List<ClipMeta> = rows.toList()
    override fun get(id: Long): ClipMeta? = rows.firstOrNull { it.id == id }

    override fun findByHash(hash: String): ClipMeta? {
        val id = hashes.entries.firstOrNull { it.value == hash }?.key ?: return null
        return get(id)
    }

    override fun insert(row: NewRow): Long {
        inserts++
        val id = nextId++

        rows.add(
            ClipMeta(
                id, row.createdAt, row.updatedAt, false, 0, row.lineCount,
                row.charCount, row.byteCount, row.preview, row.bodyFile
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

    override fun updateContent(id: Long, update: ContentUpdate): Boolean {
        if (failUpdate) throw IllegalStateException("update failed")
        if (rows.none { it.id == id }) return false

        replace(id) {
            it.copy(
                lineCount = update.lineCount,
                charCount = update.charCount,
                byteCount = update.byteCount,
                preview = update.preview,
                bodyFile = update.bodyFile
            )
        }
        hashes[id] = update.hash

        return true
    }

    override fun delete(id: Long) {
        rows.removeAll { it.id == id }
        hashes.remove(id)
    }

    override fun deleteAll() {
        rows.clear()
        hashes.clear()
    }

    override fun <T> inTransaction(block: () -> T): T = block()
}

private class EditFakeBodies : ClipBodies {
    val bodies = LinkedHashMap<String, String>()
    val temps = LinkedHashMap<String, String>()
    var counter = 0
    var failCommit = false

    override fun newFinalName(): String = "e${counter++}.txt"

    override fun writeTemp(text: String): String {
        val name = "t${counter++}.tmp"
        temps[name] = text
        return name
    }

    override fun commitTemp(tempName: String, finalName: String) {
        if (failCommit) throw IOException("rename failed")
        bodies[finalName] = temps.remove(tempName)!!
    }

    override fun deleteBody(name: String) {
        bodies.remove(name)
    }

    override fun deleteTemp(name: String) {
        temps.remove(name)
    }

    override fun readText(name: String): String? = bodies[name]

    override fun listFiles(): List<ClipReconciler.FileInfo>? =
        bodies.keys.map { ClipReconciler.FileInfo(it, 0L, false) }

    override fun extraBytes(): Long = 0L

    override fun deleteAllFiles() {
        bodies.clear()
        temps.clear()
    }
}

class ClipEditRepositoryTest {

    private val storage = EditFakeStorage()
    private val bodies = EditFakeBodies()
    private var now = 1_000L

    private val repo = ClipRepository(storage, bodies, { it }, { now })

    private fun saveClip(text: String): Long {
        now += 1000L
        val result = repo.save(text)
        assertTrue(result is SaveResult.Saved)
        return (result as SaveResult.Saved).id
    }

    @Test
    fun updatingTextChangesContentOnlyAndKeepsTheId() {
        val id = saveClip("old text")
        val before = storage.get(id)!!

        val result = repo.updateText(id, "new text\nline 2")

        assertEquals(UpdateResult.Updated(id), result)

        val after = storage.get(id)!!

        assertEquals(id, after.id)
        assertEquals("new text\nline 2", repo.readText(id))
        assertEquals(2, after.lineCount)
        assertEquals(UnicodeLen.of("new text\nline 2"), after.byteCount)
        assertEquals(before.createdAt, after.createdAt)
    }

    @Test
    fun pinnedStateAndPinPositionAreKept() {
        val a = saveClip("a")
        val b = saveClip("b")
        repo.setPinned(a, true)
        repo.setPinned(b, true)

        val before = storage.get(b)!!

        repo.updateText(b, "b edited")

        val after = storage.get(b)!!

        assertTrue(after.pinned)
        assertEquals(before.pinPos, after.pinPos)
        assertEquals(before.pinned, after.pinned)
    }

    @Test
    fun unpinnedStateStaysUnpinned() {
        val id = saveClip("x")

        repo.updateText(id, "y")

        assertFalse(storage.get(id)!!.pinned)
    }

    @Test
    fun listOrderIsUnchangedByEditingAnyItem() {
        val a = saveClip("first")
        val b = saveClip("second")
        val c = saveClip("third")
        repo.setPinned(b, true)

        val before = ClipOrdering.sorted(storage.all()).map { it.id }

        now += 10_000L
        repo.updateText(a, "first edited")
        repo.updateText(c, "third edited")
        repo.updateText(b, "second edited")

        val after = ClipOrdering.sorted(storage.all()).map { it.id }

        assertEquals(before, after)
    }

    @Test
    fun creationAndUpdateTimestampsAreNotChanged() {
        val id = saveClip("stamp")
        val before = storage.get(id)!!

        now += 99_999L
        repo.updateText(id, "stamp 2")

        val after = storage.get(id)!!

        assertEquals(before.createdAt, after.createdAt)
        assertEquals(before.updatedAt, after.updatedAt)
    }

    @Test
    fun itemIsUpdatedInPlaceNotRecreated() {
        val id = saveClip("one")
        val inserts = storage.inserts
        val count = storage.count()

        repo.updateText(id, "two")

        assertEquals(inserts, storage.inserts)
        assertEquals(count, storage.count())
        assertEquals(id, storage.all().single().id)
    }

    @Test
    fun savesTheTextVerbatimWithoutTrim() {
        val id = saveClip("seed")
        val text = "  \n\tleading and trailing  \r\n\n"

        repo.updateText(id, text)

        assertEquals(text, repo.readText(id))
    }

    @Test
    fun mixedArabicEnglishSymbolsAndNewlinesRoundTrip() {
        val id = saveClip("seed")
        val text = "\u0645\u0631\u062D\u0628\u0627 \u0628\u064E\u0627 hello_world(x) { return 1; }\r\n" +
            "\uD83D\uDE00 \u00A9 \u2603 \u0661\u0662\u0663\n\n\tend "

        repo.updateText(id, text)

        assertEquals(text, repo.readText(id))
    }

    @Test
    fun textEnteredInTwoBatchesIsSavedAsOneText() {
        val id = saveClip("seed")

        // محاكاة الكتابة بلوحتين: دفعة أولى ثم ثانية في حقل واحد، والمحفوظ هو ما في الحقل كاملًا.
        val field = StringBuilder()
        field.append("\u0627\u0644\u062F\u0641\u0639\u0629 \u0627\u0644\u0623\u0648\u0644\u0649\n")
        field.append("second batch: abc \u0645\u062E\u062A\u0644\u0637")

        repo.updateText(id, field.toString())

        assertEquals(field.toString(), repo.readText(id))
    }

    @Test
    fun savingWorksWithoutAnyKeyboardService() {
        // المستودع لا يعرف خدمة لوحة المفاتيح أصلًا: يكفي التخزين والملفات.
        val id = saveClip("a")

        assertTrue(repo.updateText(id, "b") is UpdateResult.Updated)
    }

    @Test
    fun missingItemIsNotFoundAndNothingIsCreated() {
        val result = repo.updateText(999L, "text")

        assertEquals(UpdateResult.NotFound, result)
        assertEquals(0, storage.count())
        assertEquals(0, storage.inserts)
        assertNull(repo.readText(999L))
        assertTrue(bodies.bodies.isEmpty())
    }

    @Test
    fun oldBodyIsReplacedAndNoFileLeaksAfterSuccess() {
        val id = saveClip("old")
        val oldFile = storage.get(id)!!.bodyFile

        repo.updateText(id, "new")

        assertFalse(bodies.bodies.containsKey(oldFile))
        assertEquals(1, bodies.bodies.size)
        assertTrue(bodies.temps.isEmpty())
    }

    @Test
    fun commitFailureKeepsTheOldTextIntact() {
        val id = saveClip("old text")
        bodies.failCommit = true

        val result = repo.updateText(id, "new text")

        assertEquals(UpdateResult.Failed, result)
        assertEquals("old text", repo.readText(id))
        assertEquals(1, bodies.bodies.size)
        assertTrue(bodies.temps.isEmpty())
    }

    @Test
    fun databaseFailureKeepsTheOldTextAndRemovesTheNewBody() {
        val id = saveClip("old text")
        storage.failUpdate = true

        val result = repo.updateText(id, "new text")

        assertEquals(UpdateResult.Failed, result)
        assertEquals("old text", repo.readText(id))
        assertEquals(1, bodies.bodies.size)
    }

    @Test
    fun existingLineLimitIsEnforcedWithoutChangingTheItem() {
        val id = saveClip("old")

        val ok = repo.updateText(id, "\n".repeat(ClipLimits.MAX_LINES - 1))
        assertTrue(ok is UpdateResult.Updated)

        val tooMany = repo.updateText(id, "\n".repeat(ClipLimits.MAX_LINES))

        assertEquals(UpdateResult.Rejected(ClipLimits.Violation.TOO_MANY_LINES), tooMany)
        assertEquals("\n".repeat(ClipLimits.MAX_LINES - 1), repo.readText(id))
    }

    @Test
    fun storageQuotaCountsTheReplacedTextNotBothVersions() {
        val id = saveClip("12345")
        val other = saveClip("other")

        storage.rows[storage.rows.indexOfFirst { it.id == other }] =
            storage.get(other)!!.copy(byteCount = ClipLimits.MAX_TOTAL_BYTES - 20L)

        val used = storage.totalBytes() // = MAX - 15

        // يساوي الحد تمامًا بعد الاستبدال: مسموح.
        val exact = "x".repeat(((ClipLimits.MAX_TOTAL_BYTES - (used - 5L))).toInt())
        assertTrue(repo.updateText(id, exact) is UpdateResult.Updated)

        // بايت واحد زيادة: مرفوض ولا يتغير شيء.
        val over = "x".repeat(exact.length + 1)

        assertEquals(
            UpdateResult.Rejected(ClipLimits.Violation.STORAGE_FULL),
            repo.updateText(id, over)
        )
        assertEquals(exact, repo.readText(id))
    }

    @Test
    fun textIdenticalToAnotherItemIsNotRejectedAndNotMerged() {
        val a = saveClip("same text")
        val b = saveClip("other")

        val result = repo.updateText(b, "same text")

        // سلوك مؤقت بانتظار القرار (مسألة مفتوحة): لا رفض ولا دمج ولا حذف.
        assertEquals(UpdateResult.Updated(b), result)
        assertEquals(2, storage.count())
        assertEquals("same text", repo.readText(a))
        assertEquals("same text", repo.readText(b))
    }

    private object UnicodeLen {
        fun of(text: String): Long = text.toByteArray(Charsets.UTF_8).size.toLong()
    }
}
