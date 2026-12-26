package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.clip.ClipAction
import com.arabicsmart.keyboard.clip.ClipMeta
import com.arabicsmart.keyboard.clip.ClipOrdering
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** المقارن وسطر الحداثة (8.1 §6): منطق نقي. */
class ClipRecencyOrderingTest {

    private fun meta(
        id: Long,
        pinned: Boolean = false,
        pinPos: Int = 0,
        updated: Long = 0L,
        action: Int = ClipAction.NONE,
        at: Long = 0L
    ) = ClipMeta(id, 0L, updated, pinned, pinPos, 1, 1, 1L, "p", "f$id", action, at)

    private fun ids(list: List<ClipMeta>) = list.map { it.id }

    // P1=1, P2=2 مثبتان؛ U1=3, U2=4 غير مثبتين؛ الاستخدام من الأقدم: P1,P2,U1,U2.
    private fun base() = listOf(
        meta(1, pinned = true, pinPos = 0, action = ClipAction.COPY, at = 10),
        meta(2, pinned = true, pinPos = 1, action = ClipAction.COPY, at = 20),
        meta(3, action = ClipAction.COPY, at = 30),
        meta(4, action = ClipAction.COPY, at = 40)
    )

    @Test
    fun referenceScenarioStart() {
        // سطر الحداثة U2، ثم P2,P1، ثم U1.
        assertEquals(listOf(4L, 2L, 1L, 3L), ids(ClipOrdering.display(base())))
    }

    @Test
    fun pasteP1MakesItRecentAndDemotesU2() {
        val items = base().map { if (it.id == 1L) it.copy(lastAction = ClipAction.PASTE, lastActionAt = 50) else it }

        assertEquals(listOf(1L, 2L, 4L, 3L), ids(ClipOrdering.display(items)))
    }

    @Test
    fun copyU1ThenShareP2() {
        var items = base().map { if (it.id == 3L) it.copy(lastActionAt = 50) else it }
        assertEquals(listOf(3L, 2L, 1L, 4L), ids(ClipOrdering.display(items)))

        items = items.map { if (it.id == 2L) it.copy(lastAction = ClipAction.SHARE, lastActionAt = 60) else it }
        assertEquals(listOf(2L, 1L, 3L, 4L), ids(ClipOrdering.display(items)))
    }

    @Test
    fun pinnedAlwaysPrecedeUnpinnedOutsideRecentRow() {
        val ordered = ids(ClipOrdering.display(base()))

        assertEquals(setOf(2L, 1L), ordered.subList(1, 3).toSet())
        assertEquals(3L, ordered[3])
    }

    @Test
    fun noRecentRowWhenNoActionsAndLegacyOrderIsKept() {
        val items = listOf(
            meta(1, updated = 50),
            meta(2, pinned = true, pinPos = 1),
            meta(3, pinned = true, pinPos = 0),
            meta(4, updated = 90)
        )

        assertNull(ClipOrdering.recentId(items))
        assertEquals(listOf(3L, 2L, 4L, 1L), ids(ClipOrdering.display(items)))
    }

    @Test
    fun pinPosBreaksTiesOnlyAndNeverBeatsNewerUse() {
        val items = listOf(
            meta(1, pinned = true, pinPos = 0, action = ClipAction.COPY, at = 5),
            meta(2, pinned = true, pinPos = 9, action = ClipAction.COPY, at = 7),
            meta(3, pinned = true, pinPos = 3),
            meta(4, pinned = true, pinPos = 1)
        )

        // 2 هو سطر الحداثة؛ ثم 1 (إجراء أقدم)، ثم الصفريان بحسب pin_pos: 4 ثم 3.
        assertEquals(listOf(2L, 1L, 4L, 3L), ids(ClipOrdering.display(items)))
    }

    @Test
    fun unpinnedTieFallsBackToUpdatedAtThenIdDescending() {
        val items = listOf(
            meta(1, updated = 10),
            meta(2, updated = 10),
            meta(3, updated = 20)
        )

        assertEquals(listOf(3L, 2L, 1L), ids(ClipOrdering.display(items)))
    }

    @Test
    fun deletingRecentClipRecomputesFromStoredFields() {
        val after = base().filter { it.id != 4L }

        assertEquals(3L, ClipOrdering.recentId(after))
        assertEquals(listOf(3L, 2L, 1L), ids(ClipOrdering.display(after)))
    }

    @Test
    fun recentRowAppearsOnlyOnce() {
        val shown = ids(ClipOrdering.display(base()))

        assertEquals(shown.size, shown.toSet().size)
    }

    @Test
    fun orderingIsDeterministicAcrossShuffles() {
        val expected = ids(ClipOrdering.display(base()))

        repeat(10) {
            assertEquals(expected, ids(ClipOrdering.display(base().shuffled())))
        }
    }

    @Test
    fun actionStampsAreMonotonicEvenIfClockGoesBack() {
        assertEquals(100L, ClipOrdering.nextActionStamp(50, 100))
        assertEquals(51L, ClipOrdering.nextActionStamp(50, 10))
        assertEquals(51L, ClipOrdering.nextActionStamp(50, 50))
        assertEquals(1L, ClipOrdering.nextActionStamp(0, 0))
    }

    @Test
    fun lockAndUnlockTransitionsAreEligibleRecentActions() {
        val lockItems = base().map {
            if (it.id == 2L) it.copy(lastAction = ClipAction.LOCK, lastActionAt = 50L) else it
        }
        assertEquals(2L, ClipOrdering.recentId(lockItems))
        assertEquals(listOf(2L, 1L, 4L, 3L), ids(ClipOrdering.display(lockItems)))

        val unlockItems = base().map {
            if (it.id == 3L) it.copy(lastAction = ClipAction.UNLOCK, lastActionAt = 60L) else it
        }
        assertEquals(3L, ClipOrdering.recentId(unlockItems))
        assertEquals(listOf(3L, 2L, 1L, 4L), ids(ClipOrdering.display(unlockItems)))
        assertTrue(ClipAction.isValid(ClipAction.LOCK))
        assertTrue(ClipAction.isValid(ClipAction.UNLOCK))
        assertTrue(ClipAction.isRecencyEligible(ClipAction.LOCK))
        assertTrue(ClipAction.isRecencyEligible(ClipAction.UNLOCK))
    }

    @Test
    fun unpinOldIsNeverTheRecentRowButUnpinRecentAndPinAre() {
        val items = listOf(
            meta(1, action = ClipAction.COPY, at = 10),
            meta(2, action = ClipAction.UNPIN_OLD, at = 20)
        )

        assertEquals(1L, ClipOrdering.recentId(items))
        assertEquals(listOf(1L, 2L), ids(ClipOrdering.display(items)))

        val recentUnpin = listOf(meta(1, action = ClipAction.COPY, at = 10), meta(2, action = ClipAction.UNPIN_RECENT, at = 20))
        assertEquals(2L, ClipOrdering.recentId(recentUnpin))

        val pin = listOf(meta(1, action = ClipAction.COPY, at = 10), meta(2, pinned = true, action = ClipAction.PIN, at = 20))
        assertEquals(2L, ClipOrdering.recentId(pin))
    }

    @Test
    fun pinStampDoesNotReorderThePinnedGroupButUnpinStampPlacesFirstAmongUnpinned() {
        val pinned = listOf(
            meta(1, pinned = true, pinPos = 0),
            meta(2, pinned = true, pinPos = 1),
            meta(3, pinned = true, pinPos = 2, action = ClipAction.PIN, at = 50)
        )

        assertEquals(listOf(1L, 2L, 3L), ids(ClipOrdering.sorted(pinned)))

        val unpinned = listOf(
            meta(4, updated = 90),
            meta(5, updated = 10, action = ClipAction.UNPIN_OLD, at = 50)
        )

        assertEquals(listOf(5L, 4L), ids(ClipOrdering.sorted(unpinned)))
    }
}
