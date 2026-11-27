package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.clip.ClipMeta
import com.arabicsmart.keyboard.clip.ClipOrdering
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ClipOrderingFrontTest {

    private fun meta(id: Long, updatedAt: Long = 0L, pinned: Boolean = false, pinPos: Int = 0) =
        ClipMeta(id, 0L, updatedAt, pinned, pinPos, 1, 1, 1L, "p", "f$id")

    @Test
    fun pinnedTargetMovesToFrontAndOthersKeepTheirOrder() {
        val items = listOf(
            meta(1, pinned = true, pinPos = 0),
            meta(2, pinned = true, pinPos = 1),
            meta(3, pinned = true, pinPos = 2),
            meta(4, updatedAt = 100L)
        )

        val result = ClipOrdering.pinnedToFront(items, 3L)!!

        assertEquals(listOf(Pair(3L, 0), Pair(1L, 1), Pair(2L, 2)), result)
    }

    @Test
    fun alreadyFirstPinnedStaysFirst() {
        val items = listOf(meta(1, pinned = true, pinPos = 0), meta(2, pinned = true, pinPos = 1))

        assertEquals(listOf(Pair(1L, 0), Pair(2L, 1)), ClipOrdering.pinnedToFront(items, 1L))
    }

    @Test
    fun unpinnedOrMissingTargetGivesNull() {
        val items = listOf(meta(1, pinned = true), meta(2))

        assertNull(ClipOrdering.pinnedToFront(items, 2L))
        assertNull(ClipOrdering.pinnedToFront(items, 99L))
    }

    @Test
    fun gapsInPinPositionsAreRenumberedFromZero() {
        val items = listOf(meta(1, pinned = true, pinPos = 5), meta(2, pinned = true, pinPos = 9))

        assertEquals(listOf(Pair(2L, 0), Pair(1L, 1)), ClipOrdering.pinnedToFront(items, 2L))
    }

    @Test
    fun frontTimestampIsNowWhenNothingIsNewer() {
        val items = listOf(meta(1, updatedAt = 10L), meta(2, updatedAt = 20L))

        assertEquals(1_000L, ClipOrdering.frontUpdatedAt(items, 1L, 1_000L))
    }

    @Test
    fun frontTimestampBeatsAnyNewerUnpinnedItemEvenWhenClockIsBehind() {
        val items = listOf(meta(1, updatedAt = 10L), meta(2, updatedAt = 5_000L))

        assertEquals(5_001L, ClipOrdering.frontUpdatedAt(items, 1L, 1_000L))
    }

    @Test
    fun frontTimestampIgnoresPinnedItemsAndTheTargetItself() {
        val items = listOf(
            meta(1, updatedAt = 9_999L),
            meta(2, updatedAt = 8_000L, pinned = true, pinPos = 0),
            meta(3, updatedAt = 50L)
        )

        assertEquals(1_000L, ClipOrdering.frontUpdatedAt(items, 1L, 1_000L))
    }
}
