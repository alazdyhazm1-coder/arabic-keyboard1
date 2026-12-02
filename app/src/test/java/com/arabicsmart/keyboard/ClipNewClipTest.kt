package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.clip.ClipDraftCleaner
import com.arabicsmart.keyboard.clip.ClipDraftStore
import com.arabicsmart.keyboard.clip.ClipEditLogic
import com.arabicsmart.keyboard.clip.ClipLimits
import com.arabicsmart.keyboard.clip.ClipSwitchLogic
import com.arabicsmart.keyboard.clip.EditSnapshot
import com.arabicsmart.keyboard.clip.SaveResult
import com.arabicsmart.keyboard.clip.SwitchPhase
import com.arabicsmart.keyboard.clip.SwitchRequest
import com.arabicsmart.keyboard.clip.UpdateResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** NEW_CLIP (8.1 §9): مفتاح الهدف والمسودة المستقلة وآلة الانتقال ونتيجة الحفظ، دون Android. */
class ClipNewClipTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val NEW = ClipEditLogic.NEW_CLIP_KEY
    private fun request(current: Long, requested: Long, phase: SwitchPhase = SwitchPhase.IDLE) =
        ClipSwitchLogic.onRequest(current, requested, phase, ClipEditLogic.NO_ID, true, false)

    @Test
    fun keyIsNeitherNoIdNorAPossibleSqliteId() {
        assertNotEquals(ClipEditLogic.NO_ID, NEW)
        assertTrue(NEW < 0L)
        assertTrue(ClipEditLogic.isNewClip(NEW))
        assertFalse(ClipEditLogic.isNewClip(1L))
        assertFalse(ClipEditLogic.isNewClip(ClipEditLogic.NO_ID))
    }

    @Test
    fun duplicateNewRequestWhileNewIsOpenChangesNothing() {
        assertEquals(SwitchRequest.NOOP, request(NEW, NEW))
    }

    @Test
    fun existingToNewAndNewToExistingGoThroughTheSameConfirmationMachine() {
        assertEquals(SwitchRequest.BEGIN, request(7L, NEW))
        assertEquals(SwitchRequest.BEGIN, request(NEW, 7L))
    }

    @Test
    fun newRequestIsRejectedWhileSavingOrNotReadyLikeAnyTarget() {
        assertEquals(SwitchRequest.REJECT_SAVING, ClipSwitchLogic.onRequest(7L, NEW, SwitchPhase.IDLE, -1L, true, true))
        assertEquals(SwitchRequest.REJECT_NOT_READY, ClipSwitchLogic.onRequest(7L, NEW, SwitchPhase.IDLE, -1L, false, false))
        assertEquals(SwitchRequest.REJECT_BUSY, request(7L, NEW, SwitchPhase.SAVING_SWITCH))
    }

    @Test
    fun saveResultMappingNeverInventsAnId() {
        assertEquals(UpdateResult.Updated(5L), ClipEditLogic.updateResultOf(SaveResult.Saved(5L)))
        assertEquals(UpdateResult.MergedInto(3L), ClipEditLogic.updateResultOf(SaveResult.Duplicate(3L)))
        assertEquals(UpdateResult.Failed, ClipEditLogic.updateResultOf(SaveResult.Failed))

        val violation = ClipLimits.Violation.values().first()
        assertEquals(UpdateResult.Rejected(violation), ClipEditLogic.updateResultOf(SaveResult.Rejected(violation)))
    }

    @Test
    fun savedAndDuplicateBothObsoleteTheNewDraftButFailuresKeepIt() {
        assertTrue(ClipSwitchLogic.draftObsoleteAfter(ClipEditLogic.updateResultOf(SaveResult.Saved(1L))))
        assertTrue(ClipSwitchLogic.draftObsoleteAfter(ClipEditLogic.updateResultOf(SaveResult.Duplicate(1L))))
        assertFalse(ClipSwitchLogic.draftObsoleteAfter(ClipEditLogic.updateResultOf(SaveResult.Failed)))
    }

    @Test
    fun newDraftUsesItsOwnFileAndNeverTouchesAnExistingClipsDraft() {
        val dir = tmp.newFolder("drafts")
        val store = ClipDraftStore(dir)

        store.write(EditSnapshot(NEW, "", "new text", 3, 3, false))
        store.write(EditSnapshot(12L, "old", "old edited", 1, 1, false))

        assertEquals(2, dir.listFiles()!!.size)

        store.delete(NEW)

        assertTrue(store.read(NEW) is ClipDraftStore.ReadResult.Missing)
        val existing = store.read(12L)
        assertTrue(existing is ClipDraftStore.ReadResult.Valid)
        assertEquals("old edited", (existing as ClipDraftStore.ReadResult.Valid).draft.current)
    }

    @Test
    fun newDraftRoundTripsAndIsNotReadableAsAnotherClipsDraft() {
        val store = ClipDraftStore(tmp.newFolder("d2"))
        store.write(EditSnapshot(NEW, "", "hello", 5, 5, true))

        val read = store.read(NEW)

        assertTrue(read is ClipDraftStore.ReadResult.Valid)
        assertEquals("hello", (read as ClipDraftStore.ReadResult.Valid).draft.current)
        assertTrue(store.read(1L) is ClipDraftStore.ReadResult.Missing)
    }

    // --- تنظيف المسودات اليتيمة ---

    private fun f(name: String, age: Long, now: Long = 1_000_000L) = ClipDraftCleaner.DraftFile(name, now - age)

    @Test
    fun orphanDraftOfDeletedClipIsRemovedAfterGrace() {
        val plan = ClipDraftCleaner.plan(listOf(f("draft_5.bin", 120_000)), setOf(1L, 2L), 1_000_000L)

        assertEquals(listOf("draft_5.bin"), plan)
    }

    @Test
    fun draftOfExistingClipAndRecentDraftsAreKept() {
        val plan = ClipDraftCleaner.plan(
            listOf(f("draft_1.bin", 999_999), f("draft_9.bin", 10_000), f("draft_9.tmp", 10_000)),
            setOf(1L),
            1_000_000L
        )

        assertTrue(plan.isEmpty())
    }

    @Test
    fun newClipDraftIsNeverRemovedByCleanup() {
        val name = "draft_" + NEW + ".bin"

        assertEquals(NEW, ClipDraftCleaner.idOf(name))
        assertTrue(ClipDraftCleaner.plan(listOf(f(name, 9_999_999)), emptySet(), 1_000_000L).isEmpty())
    }

    @Test
    fun foreignFilesAreIgnored() {
        val plan = ClipDraftCleaner.plan(
            listOf(f("notes.txt", 9_999_999), f("draft_x.bin", 9_999_999), f("draft_.bin", 9_999_999)),
            emptySet(),
            1_000_000L
        )

        assertTrue(plan.isEmpty())
        assertEquals(null, ClipDraftCleaner.idOf("draft_x.bin"))
    }

    @Test
    fun tempFilesOfDeletedClipsAreCleanedToo() {
        val plan = ClipDraftCleaner.plan(listOf(f("draft_5.tmp", 120_000)), emptySet(), 1_000_000L)

        assertEquals(listOf("draft_5.tmp"), plan)
    }
}
