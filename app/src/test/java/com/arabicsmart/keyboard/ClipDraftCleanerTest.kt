package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.clip.ClipDraftCleaner
import com.arabicsmart.keyboard.clip.ClipEditLogic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClipDraftCleanerTest {

    @Test
    fun cleanupHonorsGracePeriodAndKeepsNewClipDrafts() {
        val now = 1_000_000L
        val files = listOf(
            ClipDraftCleaner.DraftFile("draft_11.bin", now - 120_000L),
            ClipDraftCleaner.DraftFile("draft_12.tmp", now - 10_000L),
            ClipDraftCleaner.DraftFile("draft_${ClipEditLogic.NEW_CLIP_KEY}.bin", now - 120_000L),
            ClipDraftCleaner.DraftFile("not-a-draft.bin", now - 500_000L)
        )

        val planned = ClipDraftCleaner.plan(files, emptySet(), now, graceMs = 60_000L)

        assertEquals(listOf("draft_11.bin"), planned)
        assertFalse(planned.contains("draft_${ClipEditLogic.NEW_CLIP_KEY}.bin"))
    }

    @Test
    fun cleanupRetainsDraftsForExistingRows() {
        val now = 2_000_000L
        val files = listOf(
            ClipDraftCleaner.DraftFile("draft_21.bin", now - 120_000L),
            ClipDraftCleaner.DraftFile("draft_22.tmp", now - 120_000L)
        )

        val planned = ClipDraftCleaner.plan(files, setOf(21L, 22L), now, graceMs = 60_000L)

        assertTrue(planned.isEmpty())
    }
}
