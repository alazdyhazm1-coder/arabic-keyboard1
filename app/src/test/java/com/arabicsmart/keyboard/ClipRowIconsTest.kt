package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.clip.ClipAction
import com.arabicsmart.keyboard.clip.ClipMeta
import com.arabicsmart.keyboard.clip.ClipRowIcons
import com.arabicsmart.keyboard.clip.ClipRowIcons.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** أيقونة الصف (8.1 §4): الدبوس أو آخر إجراء في سطر الحداثة فقط. */
class ClipRowIconsTest {

    private fun meta(id: Long, pinned: Boolean = false, action: Int = ClipAction.NONE, at: Long = 0L) =
        ClipMeta(id, 0L, 0L, pinned, 0, 1, 1, 1L, "p", "f", action, at)

    @Test
    fun recentRowShowsTheRecordedActionForEachActionType() {
        assertEquals(Kind.COPY, ClipRowIcons.kindFor(meta(1, action = ClipAction.COPY, at = 5), 1L))
        assertEquals(Kind.PASTE, ClipRowIcons.kindFor(meta(1, action = ClipAction.PASTE, at = 5), 1L))
        assertEquals(Kind.EDIT, ClipRowIcons.kindFor(meta(1, action = ClipAction.EDIT, at = 5), 1L))
        assertEquals(Kind.SHARE, ClipRowIcons.kindFor(meta(1, action = ClipAction.SHARE, at = 5), 1L))
    }

    @Test
    fun actionReplacesThePinEvenWhenTheClipIsPinned() {
        assertEquals(Kind.COPY, ClipRowIcons.kindFor(meta(1, pinned = true, action = ClipAction.COPY, at = 5), 1L))
    }

    @Test
    fun leavingTheRecentRowBringsThePinBackFromStoredState() {
        val pinned = meta(1, pinned = true, action = ClipAction.COPY, at = 5)
        val plain = meta(2, pinned = false, action = ClipAction.PASTE, at = 4)

        assertEquals(Kind.PIN_ON, ClipRowIcons.kindFor(pinned, 2L))
        assertEquals(Kind.PIN_OFF, ClipRowIcons.kindFor(plain, 1L))
    }

    @Test
    fun noRecentRowMeansPinsOnly() {
        assertEquals(Kind.PIN_ON, ClipRowIcons.kindFor(meta(1, pinned = true), null))
        assertEquals(Kind.PIN_OFF, ClipRowIcons.kindFor(meta(1), null))
    }

    @Test
    fun pinChangeNeverProducesAnActionIcon() {
        // التثبيت ليس إجراء حداثة: مقطع بلا action لا يأخذ أيقونة إجراء ولو كان معرّفه recentId.
        assertEquals(Kind.PIN_ON, ClipRowIcons.kindFor(meta(1, pinned = true), 1L))
    }

    @Test
    fun labelsExistForActionsAndLockTransitions() {
        assertEquals("نسخ", ClipRowIcons.actionLabel(ClipAction.COPY))
        assertEquals("لصق", ClipRowIcons.actionLabel(ClipAction.PASTE))
        assertEquals("تعديل", ClipRowIcons.actionLabel(ClipAction.EDIT))
        assertEquals("مشاركة", ClipRowIcons.actionLabel(ClipAction.SHARE))
        assertEquals("قفل", ClipRowIcons.actionLabel(ClipAction.LOCK))
        assertEquals("فتح قفل", ClipRowIcons.actionLabel(ClipAction.UNLOCK))
        assertNull(ClipRowIcons.actionLabel(ClipAction.NONE))
        assertNull(ClipRowIcons.actionLabel(99))
    }

    // --- خانتان منفصلتان (8.1-ب): آخر إجراء يمين النص، والتثبيت بعده ---

    @Test
    fun pinSlotAlwaysReflectsStoredPinState() {
        assertEquals(Kind.PIN_ON, ClipRowIcons.pinKindFor(meta(1, pinned = true)))
        assertEquals(Kind.PIN_OFF, ClipRowIcons.pinKindFor(meta(1)))
        assertEquals(
            Kind.PIN_ON,
            ClipRowIcons.pinKindFor(meta(1, pinned = true, action = ClipAction.COPY, at = 5))
        )
    }

    @Test
    fun actionSlotShowsPinFamilyMarkersAnywhereButOtherActionsOnlyInTheRecentRow() {
        assertEquals(Kind.PIN_MARK, ClipRowIcons.actionKindFor(meta(1, pinned = true, action = ClipAction.PIN, at = 5), 99L))
        assertEquals(Kind.UNPIN_MARK, ClipRowIcons.actionKindFor(meta(1, action = ClipAction.UNPIN_OLD, at = 5), 99L))
        assertEquals(Kind.UNPIN_MARK, ClipRowIcons.actionKindFor(meta(1, action = ClipAction.UNPIN_RECENT, at = 5), 1L))
        assertEquals(Kind.COPY, ClipRowIcons.actionKindFor(meta(1, action = ClipAction.COPY, at = 5), 1L))
        assertNull(ClipRowIcons.actionKindFor(meta(1, action = ClipAction.COPY, at = 5), 99L))
        assertNull(ClipRowIcons.actionKindFor(meta(1), 1L))
        assertNull(ClipRowIcons.actionKindFor(meta(1, pinned = true), null))
    }

    @Test
    fun lockAndUnlockHaveDistinctActionSlotKindsAndKeepRecentEligibility() {
        assertEquals(
            Kind.LOCK,
            ClipRowIcons.actionKindFor(meta(1, action = ClipAction.LOCK, at = 10), 1L)
        )
        assertEquals(
            Kind.UNLOCK,
            ClipRowIcons.actionKindFor(meta(1, action = ClipAction.UNLOCK, at = 11), 1L)
        )
        assertNull(ClipRowIcons.actionKindFor(meta(1, action = ClipAction.LOCK, at = 10), 99L))
        assertNull(ClipRowIcons.actionKindFor(meta(1, action = ClipAction.UNLOCK, at = 11), 99L))
    }

    @Test
    fun editMarkerAndPinLabels() {
        assertEquals(Kind.EDIT, ClipRowIcons.actionKindFor(meta(2, action = ClipAction.EDIT, at = 9), 2L))
        assertEquals("تثبيت", ClipRowIcons.actionLabel(ClipAction.PIN))
        assertEquals("إلغاء تثبيت", ClipRowIcons.actionLabel(ClipAction.UNPIN_OLD))
        assertEquals("إلغاء تثبيت", ClipRowIcons.actionLabel(ClipAction.UNPIN_RECENT))
    }
}
