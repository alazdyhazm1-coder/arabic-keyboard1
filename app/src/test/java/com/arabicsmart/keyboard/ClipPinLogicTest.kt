package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.clip.ClipAction
import com.arabicsmart.keyboard.clip.ClipMeta
import com.arabicsmart.keyboard.clip.ClipOrdering
import com.arabicsmart.keyboard.clip.ClipRepository
import com.arabicsmart.keyboard.clip.SaveResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * منطق التثبيت وإلغائه وعلامة «آخر إجراء تثبيت» (قرار 8.1-ب، الحالات 1.2–1.5): مستودع حقيقي بمحاكيات
 * تخزين/أجسام (لا SQLite ولا Android).
 */
class ClipPinLogicTest {

    private val storage = ActStorage()
    private val bodies = ActBodies()
    private var now = 1_000L
    private val repo = ClipRepository(storage, bodies, { "h:$it" }, { now })

    private fun saved(text: String): Long {
        now += 10
        return (repo.save(text) as SaveResult.Saved).id
    }

    private fun order() = repo.snapshot().items.map { it.id }
    private fun meta(id: Long): ClipMeta = storage.get(id)!!
    private fun pinMarkHolders() = storage.rows.filter { ClipAction.isPinFamily(it.lastAction) }.map { it.id }

    private fun assertInvariants() {
        val shown = order()

        assertEquals("لا تكرار", shown.size, shown.toSet().size)
        assertEquals(storage.rows.size, shown.size)
        assertTrue("علامة تثبيت واحدة على الأكثر: " + pinMarkHolders(), pinMarkHolders().size <= 1)
    }

    @Test
    fun pinningMovesTheClipToTheRecentRowWithThePinMarker() {
        val a = saved("a")
        val b = saved("b")
        val c = saved("c")
        val createdBefore = meta(a).createdAt
        now += 10

        assertTrue(repo.setPinned(a, true))

        assertEquals(a, repo.snapshot().recentId)
        assertEquals(a, order().first())
        assertEquals(ClipAction.PIN, meta(a).lastAction)
        assertTrue(meta(a).pinned)
        assertEquals(createdBefore, meta(a).createdAt)
        assertEquals(3, storage.rows.size)
        assertEquals(setOf(a, b, c), order().toSet())
        assertInvariants()
    }

    @Test
    fun unpinningTheRecentRowClipKeepsItInTheRecentRowWithACrossedPin() {
        val a = saved("a")
        saved("b")
        repo.setPinned(a, true)
        now += 10

        repo.setPinned(a, false)

        assertEquals(a, repo.snapshot().recentId)
        assertEquals(a, order().first())
        assertFalse(meta(a).pinned)
        assertEquals(ClipAction.UNPIN_RECENT, meta(a).lastAction)
        assertInvariants()
    }

    @Test
    fun unpinningACopiedRecentClipAlsoKeepsItInTheRecentRow() {
        val a = saved("a")
        repo.setPinned(a, true)
        repo.recordAction(a, ClipAction.COPY)

        repo.setPinned(a, false)

        assertEquals(a, repo.snapshot().recentId)
        assertEquals(ClipAction.UNPIN_RECENT, meta(a).lastAction)
    }

    // سيناريو 1.4 كاملًا: مثبتات P1,P2,A,B وسطر حداثة مستقل R.
    private class Setup(val p1: Long, val p2: Long, val a: Long, val b: Long, val r: Long)

    private fun scenario(): Setup {
        val p1 = saved("p1")
        val p2 = saved("p2")
        val a = saved("a")
        val b = saved("b")
        val r = saved("r")

        for (id in listOf(p1, p2, a, b)) {
            now += 10
            repo.setPinned(id, true)
        }

        now += 10
        repo.recordAction(r, ClipAction.COPY)

        return Setup(p1, p2, a, b, r)
    }

    @Test
    fun scenarioStartRecentRowThenPinnedByPinOrder() {
        val s = scenario()

        assertEquals(s.r, repo.snapshot().recentId)
        assertEquals(listOf(s.r, s.p1, s.p2, s.a, s.b), order())
        assertInvariants()
    }

    @Test
    fun unpinningAnOlderPinnedClipPlacesItFirstAfterThePinnedWithoutEnteringTheRecentRow() {
        val s = scenario()
        now += 10

        repo.setPinned(s.a, false)

        assertEquals(s.r, repo.snapshot().recentId)
        assertEquals(listOf(s.r, s.p1, s.p2, s.b, s.a), order())
        assertFalse(meta(s.a).pinned)
        assertEquals(ClipAction.UNPIN_OLD, meta(s.a).lastAction)
        assertInvariants()
    }

    @Test
    fun secondUnpinMovesTheMarkerAndPushesTheFirstDownOneStep() {
        val s = scenario()
        now += 10
        repo.setPinned(s.a, false)
        now += 10

        repo.setPinned(s.b, false)

        // B أول غير مثبت بعد المثبتات، وA نزل درجة، والعلامة على B وحده.
        assertEquals(listOf(s.r, s.p1, s.p2, s.b, s.a), order())
        assertEquals(ClipAction.UNPIN_OLD, meta(s.b).lastAction)
        assertEquals(ClipAction.NONE, meta(s.a).lastAction)
        assertEquals(listOf(s.b), pinMarkHolders())
        assertEquals(s.r, repo.snapshot().recentId)
        assertInvariants()
    }

    @Test
    fun thirdUnpinRepeatsTheBehaviour() {
        val s = scenario()

        for (id in listOf(s.a, s.b, s.p2)) {
            now += 10
            repo.setPinned(id, false)
        }

        // المثبت الوحيد P1 ثم غير المثبتات: P2 (الأحدث) ثم B ثم A.
        assertEquals(listOf(s.r, s.p1, s.p2, s.b, s.a), order())
        assertEquals(listOf(s.p2), pinMarkHolders())
        assertInvariants()
    }

    @Test
    fun anewPinTakesTheMarkerAwayFromTheUnpinHolderAndBecomesTheRecentRow() {
        val s = scenario()
        now += 10
        repo.setPinned(s.a, false)
        now += 10

        repo.setPinned(s.a, true)

        assertEquals(s.a, repo.snapshot().recentId)
        assertEquals(ClipAction.PIN, meta(s.a).lastAction)
        assertEquals(listOf(s.a), pinMarkHolders())
        assertInvariants()
    }

    @Test
    fun pinMarkerMovesFromThePreviousHolderToTheNewOneAndOnlyOneExists() {
        val x = saved("x")
        val y = saved("y")
        now += 10
        repo.setPinned(x, true)
        now += 10

        repo.setPinned(y, true)

        assertEquals(ClipAction.NONE, meta(x).lastAction)
        assertEquals(ClipAction.PIN, meta(y).lastAction)
        assertEquals(y, repo.snapshot().recentId)
        assertInvariants()
    }

    @Test
    fun pinnedGroupKeepsItsPolicyOrderAfterSequentialPins() {
        val p1 = saved("p1")
        val p2 = saved("p2")
        val p3 = saved("p3")
        repo.setPinned(p1, true)
        repo.setPinned(p2, true)
        repo.setPinned(p3, true)

        assertEquals(listOf(p1, p2, p3), ClipOrdering.sorted(storage.all()).filter { it.pinned }.map { it.id })
        assertEquals(listOf(p3, p1, p2), order())
    }

    @Test
    fun contentIdsAndCreationTimesNeverChangeWhilePinning() {
        val ids = listOf(saved("one"), saved("two"), saved("three"))
        val before = ids.associateWith { Triple(meta(it).createdAt, meta(it).byteCount, repo.readText(it)) }

        for (id in ids) {
            now += 10
            repo.setPinned(id, true)
            now += 10
            repo.setPinned(id, false)
        }

        for (id in ids) {
            assertEquals(before[id], Triple(meta(id).createdAt, meta(id).byteCount, repo.readText(id)))
        }

        assertEquals(ids.toSet(), storage.rows.map { it.id }.toSet())
        assertInvariants()
    }

    @Test
    fun noOpAndMissingClipsTouchNothing() {
        val a = saved("a")
        val before = storage.rows.toList()

        assertTrue(repo.setPinned(a, false))
        assertFalse(repo.setPinned(404L, true))

        assertEquals(before, storage.rows.toList())
        assertNull(repo.snapshot().recentId)
    }

    @Test
    fun otherActionsStillWorkAfterPinMarkers() {
        val a = saved("a")
        val b = saved("b")
        repo.setPinned(a, true)
        now += 10

        repo.recordAction(b, ClipAction.PASTE)

        assertEquals(b, repo.snapshot().recentId)
        assertEquals(ClipAction.PIN, meta(a).lastAction) // العلامة تبقى حتى إجراء تثبيت آخر.
        assertEquals(listOf(b, a), order())
        assertInvariants()
    }

    @Test
    fun updatedAtIsNeverChangedByPinOperations() {
        val a = saved("a")
        val before = meta(a).updatedAt
        now += 5_000

        repo.setPinned(a, true)
        repo.setPinned(a, false)

        assertEquals(before, meta(a).updatedAt)
    }
}
