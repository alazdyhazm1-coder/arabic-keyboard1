package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.clip.ClipAccessDeniedException
import com.arabicsmart.keyboard.clip.ClipMigrationBatchRunner
import com.arabicsmart.keyboard.clip.ClipMigrationCompactionReport
import com.arabicsmart.keyboard.clip.ClipMigrationOperations
import com.arabicsmart.keyboard.clip.ClipLimits
import com.arabicsmart.keyboard.clip.MigrateResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ClipMigrationBatchRunnerTest {

    private class FakeOperations(
        private val candidates: List<Long>,
        private val results: Map<Long, MigrateResult>
    ) : ClipMigrationOperations {
        var sessionOpen = true
        val calls = ArrayList<Long>()
        var compactCalls = 0
        var afterMigration: ((Long) -> Unit)? = null

        override fun migrationSessionOpen(): Boolean = sessionOpen

        override fun legacyMigrationCandidates(): List<Long> = candidates

        override fun migrateLegacyOne(id: Long): MigrateResult {
            calls.add(id)
            afterMigration?.invoke(id)
            return results[id] ?: MigrateResult.NotMigratable
        }

        override fun compactAfterMigration(): ClipMigrationCompactionReport {
            compactCalls++
            return ClipMigrationCompactionReport(
                journalMode = "delete",
                vacuumAttempted = true,
                vacuumSucceeded = true,
                checkpointBeforeSucceeded = null,
                checkpointAfterSucceeded = null,
                blockedByTransaction = false,
                secureDeleteEnabled = true,
                databaseBytes = 10,
                journalBytes = 0,
                walBytes = 0,
                shmBytes = 0
            )
        }
    }

    @Test
    fun candidatesAreProcessedSequentiallyAndRejectedClipsDoNotStopThePass() {
        val operations = FakeOperations(
            listOf(1L, 2L, 3L, 4L),
            mapOf(
                1L to MigrateResult.Migrated,
                2L to MigrateResult.Rejected(ClipLimits.Violation.TOO_MANY_LINES),
                3L to MigrateResult.NotMigratable,
                4L to MigrateResult.Migrated
            )
        )

        val report = ClipMigrationBatchRunner.run(operations)

        assertEquals(listOf(1L, 2L, 3L, 4L), operations.calls)
        assertEquals(4, report.candidateCount)
        assertEquals(2, report.migratedCount)
        assertEquals(1, report.rejectedCount)
        assertEquals(1, report.skippedCount)
        assertNull(report.failedId)
        assertFalse(report.stoppedByLock)
        assertEquals(1, operations.compactCalls)
        assertTrue(report.compaction!!.vacuumSucceeded)
    }

    @Test
    fun aLockBetweenClipsStopsTheBatchBeforeTheNextCandidate() {
        val operations = FakeOperations(
            listOf(1L, 2L, 3L),
            mapOf(1L to MigrateResult.Migrated, 2L to MigrateResult.Migrated, 3L to MigrateResult.Migrated)
        )
        operations.afterMigration = { operations.sessionOpen = false }

        val report = ClipMigrationBatchRunner.run(operations)

        assertEquals(listOf(1L), operations.calls)
        assertEquals(1, report.migratedCount)
        assertTrue(report.stoppedByLock)
        assertEquals(ClipAccessDeniedException.Reason.NO_SESSION, report.deniedReason)
        assertEquals(1, operations.compactCalls)
    }

    @Test
    fun aStorageFailureStopsTheBatchAndDoesNotTouchLaterCandidates() {
        val operations = FakeOperations(
            listOf(10L, 11L, 12L),
            mapOf(10L to MigrateResult.Failed, 11L to MigrateResult.Migrated, 12L to MigrateResult.Migrated)
        )

        val report = ClipMigrationBatchRunner.run(operations)

        assertEquals(listOf(10L), operations.calls)
        assertEquals(10L, report.failedId)
        assertEquals(0, report.migratedCount)
        assertEquals(0, operations.compactCalls)
    }

    @Test
    fun aDeniedSessionStopsTheBatchAndNoCompactionRunsWithoutMigration() {
        val operations = FakeOperations(
            listOf(5L, 6L),
            mapOf(5L to MigrateResult.Denied(ClipAccessDeniedException.Reason.NO_SESSION), 6L to MigrateResult.Migrated)
        )

        val report = ClipMigrationBatchRunner.run(operations)

        assertEquals(listOf(5L), operations.calls)
        assertTrue(report.stoppedByLock)
        assertEquals(0, operations.compactCalls)
    }

    @Test
    fun closedSessionPreventsEvenTheCandidateQuery() {
        val operations = FakeOperations(listOf(1L), emptyMap())
        operations.sessionOpen = false

        val report = ClipMigrationBatchRunner.run(operations)

        assertTrue(operations.calls.isEmpty())
        assertEquals(0, report.candidateCount)
        assertTrue(report.stoppedByLock)
        assertEquals(0, operations.compactCalls)
    }
}
