package com.arabicsmart.keyboard.clip

/**
 * سياسة SQLite الخاصة بالترحيل الجماعي. التنفيذ الإنتاجي يجب أن يطبقها على اتصال القاعدة نفسه؛
 * لا يُسمح بتغيير journal_mode أو فتح اتصال موازٍ لتنفيذها.
 */
interface ClipMigrationMaintenance {
    /** يفعّل secure_delete على الاتصال الحالي ثم يعيد قراءة حالته وjournal_mode للتحقق. */
    fun prepareForLegacyMigration(): ClipMigrationDatabaseState?

    /** ضغط آمن بعد انتهاء المرور، خارج أي transaction أو cursor. */
    fun compactAfterMigration(): ClipMigrationCompactionReport?
}

data class ClipMigrationDatabaseState(
    val secureDeleteEnabled: Boolean,
    val journalMode: String
) {
    val safeForMigration: Boolean
        get() = secureDeleteEnabled && journalMode.lowercase() in SAFE_JOURNAL_MODES

    companion object {
        private val SAFE_JOURNAL_MODES = setOf("delete", "truncate", "persist", "wal")
    }
}

/** تقرير قياس فعلي؛ لا يعني نجاح VACUUM أو checkpoint أن كل نسخة plaintext أزيلت من كل وسيط. */
data class ClipMigrationCompactionReport(
    val journalMode: String,
    val vacuumAttempted: Boolean,
    val vacuumSucceeded: Boolean,
    val checkpointBeforeSucceeded: Boolean?,
    val checkpointAfterSucceeded: Boolean?,
    val blockedByTransaction: Boolean,
    val secureDeleteEnabled: Boolean,
    val databaseBytes: Long,
    val journalBytes: Long,
    val walBytes: Long,
    val shmBytes: Long
)

/** النتائج الملخصة لمرور ترحيل واحد؛ لا تحتوي أي نصوص أو مفاتيح. */
data class ClipMigrationBatchReport(
    val candidateCount: Int,
    val migratedCount: Int,
    val rejectedCount: Int,
    val skippedCount: Int,
    val failedId: Long?,
    val stoppedByLock: Boolean,
    val deniedReason: ClipAccessDeniedException.Reason?,
    val compaction: ClipMigrationCompactionReport?
)

/** واجهة صغيرة تسمح باختبار المنسق دون إنشاء بقية واجهات ClipOperations. */
interface ClipMigrationOperations {
    fun migrationSessionOpen(): Boolean
    fun legacyMigrationCandidates(): List<Long>
    fun migrateLegacyOne(id: Long): MigrateResult
    fun compactAfterMigration(): ClipMigrationCompactionReport?
}

/**
 * مرور تسلسلي لمقطع واحد في كل مرة. يعاد فحص الجلسة قبل كل مقطع، وأي فشل I/O أو رفض جلسة
 * يوقف المرور الحالي؛ المقاطع غير المؤهلة تبقى LEGACY ولا تُحذف أو تُقتطع.
 */
object ClipMigrationBatchRunner {

    fun run(operations: ClipMigrationOperations): ClipMigrationBatchReport {
        if (!operations.migrationSessionOpen()) {
            return ClipMigrationBatchReport(
                candidateCount = 0,
                migratedCount = 0,
                rejectedCount = 0,
                skippedCount = 0,
                failedId = null,
                stoppedByLock = true,
                deniedReason = ClipAccessDeniedException.Reason.NO_SESSION,
                compaction = null
            )
        }

        val candidates = try {
            operations.legacyMigrationCandidates()
        } catch (e: Exception) {
            return ClipMigrationBatchReport(0, 0, 0, 0, null, false, null, null)
        }

        var migrated = 0
        var rejected = 0
        var skipped = 0
        var failedId: Long? = null
        var stoppedByLock = false
        var denied: ClipAccessDeniedException.Reason? = null

        for (id in candidates) {
            if (!operations.migrationSessionOpen()) {
                stoppedByLock = true
                denied = ClipAccessDeniedException.Reason.NO_SESSION
                break
            }

            val result = try {
                operations.migrateLegacyOne(id)
            } catch (e: Exception) {
                MigrateResult.Failed
            }

            when (result) {
                MigrateResult.Migrated -> migrated++
                is MigrateResult.Rejected -> rejected++
                MigrateResult.NotMigratable -> skipped++
                is MigrateResult.Denied -> {
                    stoppedByLock = result.reason == ClipAccessDeniedException.Reason.NO_SESSION
                    denied = result.reason
                    break
                }
                MigrateResult.Failed -> {
                    failedId = id
                    break
                }
            }
        }

        val compaction = if (migrated > 0) {
            try {
                operations.compactAfterMigration()
            } catch (e: Exception) {
                null
            }
        } else {
            null
        }

        return ClipMigrationBatchReport(
            candidateCount = candidates.size,
            migratedCount = migrated,
            rejectedCount = rejected,
            skippedCount = skipped,
            failedId = failedId,
            stoppedByLock = stoppedByLock,
            deniedReason = denied,
            compaction = compaction
        )
    }
}
