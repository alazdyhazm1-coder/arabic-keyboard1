package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.clip.ClipReconciler
import com.arabicsmart.keyboard.clip.ClipReconciler.FileInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ClipReconcilerTest {

    private val now = 10_000_000L
    private val old = 0L

    @Test
    fun rowWithoutFileIsDeleted() {
        val plan = ClipReconciler.plan(
            mapOf(1L to "a.txt", 2L to "b.txt"),
            listOf(FileInfo("a.txt", old, false)),
            now
        )

        assertEquals(listOf(2L), plan.rowsToDelete)
        assertTrue(plan.bodyFilesToDelete.isEmpty())
    }

    @Test
    fun fileWithoutRowIsDeleted() {
        val plan = ClipReconciler.plan(
            mapOf(1L to "a.txt"),
            listOf(FileInfo("a.txt", old, false), FileInfo("orphan.txt", old, false)),
            now
        )

        assertTrue(plan.rowsToDelete.isEmpty())
        assertEquals(listOf("orphan.txt"), plan.bodyFilesToDelete)
    }

    @Test
    fun recentFilesAreLeftAloneBecauseTheSaveMayBeInProgress() {
        val plan = ClipReconciler.plan(
            emptyMap(),
            listOf(
                FileInfo("fresh.txt", now - 5_000L, false),
                FileInfo("fresh.tmp", now - 5_000L, true)
            ),
            now
        )

        assertTrue(plan.bodyFilesToDelete.isEmpty())
        assertTrue(plan.tempFilesToDelete.isEmpty())
    }

    @Test
    fun oldTempFilesAreDeleted() {
        val plan = ClipReconciler.plan(
            emptyMap(),
            listOf(FileInfo("stale.tmp", old, true)),
            now
        )

        assertEquals(listOf("stale.tmp"), plan.tempFilesToDelete)
    }

    @Test
    fun consistentStateNeedsNoChanges() {
        val plan = ClipReconciler.plan(
            mapOf(1L to "a.txt"),
            listOf(FileInfo("a.txt", old, false)),
            now
        )

        assertTrue(plan.rowsToDelete.isEmpty())
        assertTrue(plan.bodyFilesToDelete.isEmpty())
        assertTrue(plan.tempFilesToDelete.isEmpty())
    }
}
