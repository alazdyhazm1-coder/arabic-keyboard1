package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.clip.ClipMeta
import com.arabicsmart.keyboard.clip.ClipOrdering
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ClipOrderingTest {

    private fun meta(id: Long, pinned: Boolean = false, pinPos: Int = 0, updated: Long = 0L) =
        ClipMeta(id, 0L, updated, pinned, pinPos, 1, 1, 1L, "p", "f$id")

    private fun ids(list: List<ClipMeta>) = list.map { it.id }

    @Test
    fun pinnedComeFirstInTheirManualOrder() {
        val items = listOf(
            meta(1, updated = 50),
            meta(2, pinned = true, pinPos = 1),
            meta(3, pinned = true, pinPos = 0),
            meta(4, updated = 90)
        )

        assertEquals(listOf(3L, 2L, 4L, 1L), ids(ClipOrdering.sorted(items)))
    }

    @Test
    fun unpinnedAreNewestFirstWithStableTies() {
        val items = listOf(
            meta(1, updated = 10),
            meta(2, updated = 10),
            meta(3, updated = 20)
        )

        assertEquals(listOf(3L, 2L, 1L), ids(ClipOrdering.sorted(items)))
    }

    @Test
    fun newCopyDoesNotMovePinnedClips() {
        val items = listOf(
            meta(1, pinned = true, pinPos = 0, updated = 1),
            meta(2, updated = 999)
        )

        assertEquals(listOf(1L, 2L), ids(ClipOrdering.sorted(items)))
    }

    @Test
    fun nextPinPosIsAfterTheLastPinned() {
        assertEquals(0, ClipOrdering.nextPinPos(listOf(meta(1))))
        assertEquals(
            4,
            ClipOrdering.nextPinPos(listOf(meta(1, true, 3), meta(2, true, 1), meta(3)))
        )
    }

    @Test
    fun movePinnedSwapsNeighboursAndRenumbers() {
        val items = listOf(
            meta(1, true, 0),
            meta(2, true, 5),
            meta(3, true, 9),
            meta(4)
        )

        val up = ClipOrdering.movePinned(items, 3L, true)

        assertEquals(listOf(1L to 0, 3L to 1, 2L to 2), up)

        val down = ClipOrdering.movePinned(items, 1L, false)

        assertEquals(listOf(2L to 0, 1L to 1, 3L to 2), down)
    }

    @Test
    fun movePinnedRefusesEdgesAndUnpinned() {
        val items = listOf(meta(1, true, 0), meta(2, true, 1), meta(3))

        assertNull(ClipOrdering.movePinned(items, 1L, true))
        assertNull(ClipOrdering.movePinned(items, 2L, false))
        assertNull(ClipOrdering.movePinned(items, 3L, true))
        assertNull(ClipOrdering.movePinned(items, 99L, true))
    }
}
