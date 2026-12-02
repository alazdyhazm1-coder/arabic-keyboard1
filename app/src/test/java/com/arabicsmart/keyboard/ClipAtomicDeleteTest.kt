package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.clip.ClipRepository
import com.arabicsmart.keyboard.clip.SaveResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** حذف غير المثبتة والمحدد ذريًا (8.1 §10): كلها أو لا شيء، وتنظيف بعد النجاح فقط. */
class ClipAtomicDeleteTest {

    private val storage = ActStorage()
    private val bodies = ActBodies()
    private val repo = ClipRepository(storage, bodies, { "h:$it" }, { 1_000L })

    private fun saved(text: String) = (repo.save(text) as SaveResult.Saved).id

    @Test
    fun deleteUnpinnedRemovesOnlyUnpinnedRowsAndTheirBodies() {
        val pinned = saved("pinned one")
        val a = saved("a")
        val b = saved("b")
        repo.setPinned(pinned, true)

        val ids = repo.deleteUnpinnedIds()

        assertEquals(setOf(a, b), ids.toSet())
        assertEquals(listOf(pinned), storage.rows.map { it.id })
        assertEquals(1, bodies.bodies.size)
        assertEquals(2, bodies.deletedBodies.size)
    }

    @Test
    fun pinnedClipsAndTheirDraftIdsNeverAppearInTheDeletedList() {
        val p1 = saved("p1")
        val p2 = saved("p2")
        saved("u")
        repo.setPinned(p1, true)
        repo.setPinned(p2, true)

        val ids = repo.deleteUnpinnedIds()

        assertFalse(p1 in ids)
        assertFalse(p2 in ids)
        assertEquals(2, storage.rows.size)
    }

    @Test
    fun failureInsideTheTransactionDeletesNoRowAndNoFile() {
        saved("a")
        saved("b")
        saved("c")
        val before = storage.rows.map { it.id }
        val filesBefore = LinkedHashMap(bodies.bodies)
        storage.failDeleteMany = true

        try {
            repo.deleteUnpinnedIds()
            fail("كان يجب أن تفشل المعاملة")
        } catch (e: IllegalStateException) {
            // المتوقع.
        }

        assertEquals(before, storage.rows.map { it.id })
        assertEquals(filesBefore, bodies.bodies)
        assertTrue(bodies.deletedBodies.isEmpty())
    }

    @Test
    fun bodyCleanupFailureAfterCommitDoesNotRestoreRows() {
        saved("a")
        saved("b")
        bodies.failBodyDelete = true

        val ids = repo.deleteUnpinnedIds()

        assertEquals(2, ids.size)
        assertTrue(storage.rows.isEmpty())
        assertEquals(2, bodies.bodies.size) // أجسام يتيمة تنظفها reconcile لاحقًا.
    }

    @Test
    fun deleteManyIsAlsoAtomicAndIgnoresUnknownIds() {
        val a = saved("a")
        val b = saved("b")

        val ids = repo.deleteManyIds(listOf(a, a, 404L))

        assertEquals(listOf(a), ids)
        assertEquals(listOf(b), storage.rows.map { it.id })
    }

    @Test
    fun deleteUnpinnedCountStaysCompatibleAndEmptyIsHarmless() {
        saved("a")
        saved("b")

        assertEquals(2, repo.deleteUnpinned())
        assertEquals(0, repo.deleteUnpinned())
        assertTrue(repo.deleteUnpinnedIds().isEmpty())
    }

    @Test
    fun deleteDoesNotRecordAnyAction() {
        val a = saved("a")
        saved("b")

        repo.deleteManyIds(listOf(a))

        assertEquals(0L, storage.maxActionAt())
    }

    @Test
    fun rowIdsReflectsCurrentRows() {
        val a = saved("a")
        val b = saved("b")
        repo.deleteManyIds(listOf(a))

        assertEquals(setOf(b), repo.rowIds())
    }
}
