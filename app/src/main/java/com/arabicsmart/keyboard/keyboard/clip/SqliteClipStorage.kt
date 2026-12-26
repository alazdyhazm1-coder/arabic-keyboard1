package com.arabicsmart.keyboard.clip

import android.content.ContentValues
import android.database.Cursor
import android.database.DatabaseUtils
import android.database.sqlite.SQLiteDatabase
import java.io.File

/**
 * تخزين البيانات الوصفية في SQLite. تُفتح القاعدة بمسار ملف صريح داخل مجلد الحافظة
 * (SQLiteDatabase.openOrCreateDatabase(File)) فتبقى هي وملف journal بجوارها خارج
 * مجلد databases الافتراضي، وتُدار user_version يدويًا.
 */
class SqliteClipStorage(dbFile: File) : ClipStorage, SecureRowStorage, ClipMigrationMaintenance, ClipDekRotationStorage {

    private val databaseFile = dbFile.absoluteFile
    private val db: SQLiteDatabase = open(databaseFile)

    private fun open(file: File): SQLiteDatabase {
        file.parentFile?.mkdirs()

        val database = SQLiteDatabase.openOrCreateDatabase(file, null)
        try {
            // كل خطوة تحصل على write transaction أولًا، ثم تعيد قراءة user_version
            // على الاتصال الذي امتلك القفل. قد تكون جهة أخرى قد أكملت DDL أثناء الانتظار.
            applyVersionStep(
                database,
                expectedVersion = 0,
                targetVersion = ClipSchema.CURRENT_VERSION,
                statements = listOf(
                    ClipSchema.CREATE_TABLE_CURRENT,
                    ClipSchema.CREATE_ORDER_INDEX,
                    ClipSchema.CREATE_HASH_INDEX,
                    ClipSchema.CREATE_STATE_INDEX
                ) + ClipSchema.CREATE_ROTATION_TABLES
            )
            applyVersionStep(
                database,
                expectedVersion = ClipSchema.VERSION_1,
                targetVersion = ClipSchema.VERSION_2,
                statements = ClipSchema.UPGRADE_1_TO_2
            )
            applyVersionStep(
                database,
                expectedVersion = ClipSchema.VERSION_2,
                targetVersion = ClipSchema.VERSION_3,
                statements = ClipSchema.UPGRADE_2_TO_3
            )
            applyVersionStep(
                database,
                expectedVersion = ClipSchema.VERSION_3,
                targetVersion = ClipSchema.VERSION_4,
                statements = ClipSchema.UPGRADE_3_TO_4
            )
            applyVersionStep(
                database,
                expectedVersion = ClipSchema.VERSION_4,
                targetVersion = ClipSchema.VERSION_5,
                statements = ClipSchema.UPGRADE_4_TO_5
            )

            val finalVersion = database.version
            check(finalVersion == ClipSchema.CURRENT_VERSION) {
                "unsupported clips database version: $finalVersion"
            }
            return database
        } catch (error: Throwable) {
            database.close()
            throw error
        }
    }

    /**
     * ينفذ مرحلة واحدة فقط إذا ظل user_version عند القيمة المتوقعة بعد امتلاك
     * معاملة الكتابة. اتصال آخر قد يكون أكمل المرحلة أثناء انتظار beginTransaction().
     */
    private fun applyVersionStep(
        database: SQLiteDatabase,
        expectedVersion: Int,
        targetVersion: Int,
        statements: List<String>
    ) {
        database.beginTransaction()
        try {
            if (database.version == expectedVersion) {
                for (statement in statements) {
                    database.execSQL(statement)
                }
                database.version = targetVersion
            }
            // المعاملة التي اكتشفت إصدارًا أحدث تُعتمد بلا DDL ولا تغيّر user_version.
            database.setTransactionSuccessful()
        } finally {
            database.endTransaction()
        }
    }

    private fun toMeta(c: Cursor): ClipMeta = ClipMeta(
        id = c.getLong(0),
        createdAt = c.getLong(1),
        updatedAt = c.getLong(2),
        pinned = c.getInt(3) == 1,
        pinPos = c.getInt(4),
        lineCount = c.getInt(5),
        charCount = c.getInt(6),
        byteCount = c.getLong(7),
        preview = c.getString(8),
        bodyFile = c.getString(9),
        lastAction = c.getInt(10),
        lastActionAt = c.getLong(11),
        previewTail = if (c.isNull(12)) null else c.getString(12),
        storageState = c.getInt(13),
        pendingKind = c.getInt(14),
        formatVersion = c.getInt(15),
        fileIdHex = if (c.isNull(16)) null else hex(c.getBlob(16)),
        locked = c.getInt(17) == 1,
        pendingSource = if (c.isNull(18)) null else c.getString(18),
        pendingDest = if (c.isNull(19)) null else c.getString(19)
    )

    override fun count(): Int =
        DatabaseUtils.queryNumEntries(db, "clips", VISIBLE).toInt()

    override fun totalBytes(): Long =
        db.rawQuery("SELECT COALESCE(SUM(byte_count), 0) FROM clips WHERE $VISIBLE", null).use { c ->
            if (c.moveToFirst()) c.getLong(0) else 0L
        }

    override fun all(): List<ClipMeta> =
        db.rawQuery("SELECT $COLUMNS FROM clips WHERE $VISIBLE", null).use { c ->
            val list = ArrayList<ClipMeta>()

            while (c.moveToNext()) {
                list.add(toMeta(c))
            }

            list
        }

    override fun get(id: Long): ClipMeta? =
        db.rawQuery("SELECT $COLUMNS FROM clips WHERE id = ? AND $VISIBLE", arrayOf(id.toString())).use { c ->
            if (c.moveToFirst()) toMeta(c) else null
        }

    override fun findByHash(hash: String): ClipMeta? =
        db.rawQuery(
            "SELECT $COLUMNS FROM clips WHERE content_hash = ? AND $VISIBLE LIMIT 1",
            arrayOf(hash)
        ).use { c ->
            if (c.moveToFirst()) toMeta(c) else null
        }

    override fun findAllByHash(hash: String): List<ClipMeta> =
        db.rawQuery(
            "SELECT $COLUMNS FROM clips WHERE content_hash = ? AND $VISIBLE",
            arrayOf(hash)
        ).use { c ->
            val out = ArrayList<ClipMeta>()

            while (c.moveToNext()) {
                out.add(toMeta(c))
            }

            out
        }

    override fun insert(row: NewRow): Long {
        val values = ContentValues()
        values.put("created_at", row.createdAt)
        values.put("updated_at", row.updatedAt)
        values.put("pinned", 0)
        values.put("pin_pos", 0)
        values.put("line_count", row.lineCount)
        values.put("char_count", row.charCount)
        values.put("byte_count", row.byteCount)
        values.put("content_hash", row.hash)
        values.put("preview", row.preview)
        values.put("body_file", row.bodyFile)
        values.put("last_action", ClipAction.NONE)
        values.put("last_action_at", 0L)
        values.put("preview_tail", row.previewTail)

        return db.insertOrThrow("clips", null, values)
    }

    override fun touch(id: Long, now: Long) {
        val values = ContentValues()
        values.put("updated_at", now)
        db.update("clips", values, "id = ?", arrayOf(id.toString()))
    }

    override fun setPinned(id: Long, pinned: Boolean, pinPos: Int) {
        val values = ContentValues()
        values.put("pinned", if (pinned) 1 else 0)
        values.put("pin_pos", pinPos)
        db.update("clips", values, "id = ?", arrayOf(id.toString()))
    }

    override fun setPinPositions(positions: List<Pair<Long, Int>>) {
        for ((id, pos) in positions) {
            val values = ContentValues()
            values.put("pin_pos", pos)
            db.update("clips", values, "id = ?", arrayOf(id.toString()))
        }
    }

    override fun updateContent(id: Long, update: ContentUpdate): Boolean {
        // أعمدة النص فقط: الهوية وتاريخا الإنشاء والتحديث والتثبيت وموضعه تبقى كما هي.
        val values = ContentValues()
        values.put("line_count", update.lineCount)
        values.put("char_count", update.charCount)
        values.put("byte_count", update.byteCount)
        values.put("content_hash", update.hash)
        values.put("preview", update.preview)
        values.put("body_file", update.bodyFile)
        values.put("preview_tail", update.previewTail)

        return db.update("clips", values, "id = ?", arrayOf(id.toString())) > 0
    }

    override fun delete(id: Long) {
        if (db.inTransaction()) {
            if (!enableAndVerifySecureDeleteOnCurrentTransaction()) {
                throw IllegalStateException("secure_delete is unavailable on the active SQLite connection")
            }
            db.delete("clips", "id = ?", arrayOf(id.toString()))
            return
        }

        inTransaction {
            if (!enableAndVerifySecureDeleteOnCurrentTransaction()) {
                throw IllegalStateException("secure_delete is unavailable on the active SQLite connection")
            }
            db.delete("clips", "id = ?", arrayOf(id.toString()))
        }
    }

    override fun deleteAll() {
        if (!db.inTransaction()) return inTransaction { deleteAll() }
        if (!enableAndVerifySecureDeleteOnCurrentTransaction()) {
            throw IllegalStateException("secure_delete is unavailable on the active SQLite connection")
        }
        db.delete("clips", null, null)
    }

    override fun recordAction(id: Long, action: Int, at: Long): Boolean {
        val values = ContentValues()
        values.put("last_action", action)
        values.put("last_action_at", at)

        return db.update("clips", values, "id = ?", arrayOf(id.toString())) > 0
    }

    override fun maxActionAt(): Long =
        db.rawQuery("SELECT COALESCE(MAX(last_action_at), 0) FROM clips", null).use { c ->
            if (c.moveToFirst()) c.getLong(0) else 0L
        }

    override fun setPreviewTails(tails: List<Pair<Long, String>>) {
        for ((id, tail) in tails) {
            val values = ContentValues()
            values.put("preview_tail", tail)
            // لا تعتمد نتيجة حساب الذيل إن انتقل الصف إلى ACTIVE/PENDING أو تغيّرت معاينته.
            db.update(
                "clips",
                values,
                "id = ? AND storage_state = ? AND locked = 0 AND preview_tail IS NULL",
                arrayOf(id.toString(), StorageState.LEGACY_PLAINTEXT.toString())
            )
        }
    }

    override fun deleteMany(ids: Collection<Long>) {
        if (!db.inTransaction()) return inTransaction { deleteMany(ids) }
        if (!enableAndVerifySecureDeleteOnCurrentTransaction()) {
            throw IllegalStateException("secure_delete is unavailable on the active SQLite connection")
        }
        // يُستدعى داخل inTransaction من المستودع: كلها أو لا شيء.
        for (id in ids) {
            db.delete("clips", "id = ?", arrayOf(id.toString()))
        }
    }

    override fun <T> inTransaction(block: () -> T): T {
        db.beginTransaction()

        try {
            val result = block()
            db.setTransactionSuccessful()

            return result
        } finally {
            db.endTransaction()
        }
    }


    // ---------------- صيانة ترحيل B2-3 ----------------

    /**
     * تُنفَّذ قبل أي تحديث لصف LEGACY_PLAINTEXT. نفعّل secure_delete على هذا الاتصال فقط، ثم
     * نتحقق من القيمة المقروءة وjournal_mode دون تغييره أو تفعيل WAL.
     */
    override fun prepareForLegacyMigration(): ClipMigrationDatabaseState? =
        inspectMigrationDatabaseState(enableSecureDelete = true)

    /**
     * يجبر الفحص والقراءة على اتصال SQLite الأساسي نفسه: معاملة قصيرة تحجز الاتصال، ثم تُغلق
     * قبل أي كتابة ملفات أو عملية VACUUM/checkpoint. لا نغيّر journal_mode في أي مسار.
     */
    private fun inspectMigrationDatabaseState(enableSecureDelete: Boolean): ClipMigrationDatabaseState? {
        if (db.inTransaction()) return null
        return try {
            db.beginTransaction()
            try {
                val secureDelete = if (enableSecureDelete) {
                    enableAndVerifySecureDeleteOnCurrentConnection()
                } else {
                    readSecureDelete()
                }
                if (!secureDelete) return null

                val journalMode = db.rawQuery("PRAGMA journal_mode", null).use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0).orEmpty().lowercase() else ""
                }
                db.setTransactionSuccessful()
                ClipMigrationDatabaseState(secureDelete, journalMode)
            } finally {
                db.endTransaction()
            }
        } catch (e: Exception) {
            null
        }
    }

    /**
     * يُستدعى بعد توقف المرور كله. لا يبدّل نمط السجل؛ وفي WAL لا ينفذ VACUUM إن كان checkpoint
     * مشغولًا. كل الاستعلامات تغلق cursors قبل بدء VACUUM.
     */
    override fun compactAfterMigration(): ClipMigrationCompactionReport? {
        if (db.inTransaction()) return compactionReport(
            journalMode = readJournalMode(),
            vacuumAttempted = false,
            vacuumSucceeded = false,
            checkpointBeforeSucceeded = null,
            checkpointAfterSucceeded = null,
            blockedByTransaction = true,
            secureDeleteEnabled = readSecureDelete()
        )
        val databaseState = inspectMigrationDatabaseState(enableSecureDelete = false) ?: return null
        val mode = databaseState.journalMode
        val secureDelete = databaseState.secureDeleteEnabled

        if (!secureDelete || mode !in setOf("delete", "truncate", "persist", "wal")) {
            return compactionReport(
                mode, false, false, null, null, false, secureDelete
            )
        }

        var checkpointBefore: Boolean? = null
        if (mode == "wal") {
            checkpointBefore = try {
                checkpointTruncate()
            } catch (e: Exception) {
                false
            }
            if (checkpointBefore != true) {
                return compactionReport(
                    mode, false, false, checkpointBefore, null, false, secureDelete
                )
            }
        }

        val vacuumSucceeded = try {
            if (db.inTransaction()) false else {
                db.execSQL("VACUUM")
                true
            }
        } catch (e: Exception) {
            false
        }

        var checkpointAfter: Boolean? = null
        if (mode == "wal" && vacuumSucceeded) {
            checkpointAfter = try {
                checkpointTruncate()
            } catch (e: Exception) {
                false
            }
        }

        return compactionReport(
            mode,
            vacuumAttempted = true,
            vacuumSucceeded = vacuumSucceeded,
            checkpointBeforeSucceeded = checkpointBefore,
            checkpointAfterSucceeded = checkpointAfter,
            blockedByTransaction = false,
            secureDeleteEnabled = secureDelete
        )
    }

    /** يثبت الحذف الآمن على اتصال الكتابة نفسه، ويُستدعى داخل معاملة التعديل فقط. */
    private fun enableAndVerifySecureDeleteOnCurrentTransaction(): Boolean {
        if (!db.inTransaction()) return false
        return enableAndVerifySecureDeleteOnCurrentConnection()
    }

    /**
     * Executes the setting PRAGMA as a result-producing query on the current SQLite connection.
     * Fail closed unless a row is returned and its value confirms secure_delete=1.
     */
    private fun enableAndVerifySecureDeleteOnCurrentConnection(): Boolean = try {
        db.rawQuery("PRAGMA secure_delete=ON", null).use { cursor ->
            cursor.moveToFirst() && cursor.getInt(0) == 1
        }
    } catch (e: Exception) {
        false
    }

    private fun readSecureDelete(): Boolean = db.rawQuery("PRAGMA secure_delete", null).use { cursor ->
        cursor.moveToFirst() && cursor.getInt(0) == 1
    }

    private fun readJournalMode(): String = db.rawQuery("PRAGMA journal_mode", null).use { cursor ->
        if (cursor.moveToFirst()) cursor.getString(0).orEmpty().lowercase() else ""
    }

    private fun checkpointTruncate(): Boolean = db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { cursor ->
        cursor.moveToFirst() && cursor.getInt(0) == 0
    }

    private fun compactionReport(
        journalMode: String,
        vacuumAttempted: Boolean,
        vacuumSucceeded: Boolean,
        checkpointBeforeSucceeded: Boolean?,
        checkpointAfterSucceeded: Boolean?,
        blockedByTransaction: Boolean,
        secureDeleteEnabled: Boolean
    ): ClipMigrationCompactionReport = ClipMigrationCompactionReport(
        journalMode = journalMode,
        vacuumAttempted = vacuumAttempted,
        vacuumSucceeded = vacuumSucceeded,
        checkpointBeforeSucceeded = checkpointBeforeSucceeded,
        checkpointAfterSucceeded = checkpointAfterSucceeded,
        blockedByTransaction = blockedByTransaction,
        secureDeleteEnabled = secureDeleteEnabled,
        databaseBytes = databaseFile.length(),
        journalBytes = File(databaseFile.path + "-journal").length(),
        walBytes = File(databaseFile.path + "-wal").length(),
        shmBytes = File(databaseFile.path + "-shm").length()
    )

    // ---------------- SecureRowStorage (المخطط 3) ----------------

    override fun allIncludingHidden(): List<ClipMeta> =
        db.rawQuery("SELECT $COLUMNS FROM clips", null).use { c ->
            val list = ArrayList<ClipMeta>()

            while (c.moveToNext()) {
                list.add(toMeta(c))
            }

            list
        }

    override fun getIncludingHidden(id: Long): ClipMeta? =
        db.rawQuery("SELECT $COLUMNS FROM clips WHERE id = ?", arrayOf(id.toString())).use { c ->
            if (c.moveToFirst()) toMeta(c) else null
        }

    override fun reserveCreate(now: Long, fileId: ByteArray, destName: String, locked: Boolean): Long {
        val values = ContentValues()
        values.put("created_at", now)
        values.put("updated_at", now)
        values.put("pinned", 0)
        values.put("pin_pos", 0)
        values.put("line_count", 0)
        values.put("char_count", 0)
        values.put("byte_count", 0L)
        values.put("content_hash", "")
        values.put("preview", "")
        values.put("body_file", destName)
        values.put("last_action", ClipAction.NONE)
        values.put("last_action_at", 0L)
        values.put("preview_tail", "")
        values.put("storage_state", StorageState.PENDING)
        values.put("pending_kind", PendingKind.CREATE)
        values.put("format_version", BodyFormat.ENCRYPTED_V1)
        values.put("file_id", fileId)
        values.put("locked", if (locked) 1 else 0)
        values.put("pending_dest", destName)

        return db.insertOrThrow("clips", null, values)
    }

    override fun activateCreate(id: Long, metaBlob: ByteArray, dekWrap: ByteArray?): Boolean =
        activateCreateWithPreview(id, metaBlob, dekWrap, byteArrayOf())

    override fun activateCreateWithPreview(id: Long, metaBlob: ByteArray, dekWrap: ByteArray?, previewBlob: ByteArray): Boolean {
        val values = ContentValues()
        values.put("storage_state", StorageState.ACTIVE)
        values.put("pending_kind", PendingKind.NONE)
        values.put("meta_blob", metaBlob)
        values.put("dek_wrap", dekWrap)
        if (previewBlob.isEmpty()) values.putNull("preview_blob") else values.put("preview_blob", previewBlob)
        values.putNull("pending_dest")

        return db.update(
            "clips",
            values,
            "id = ? AND storage_state = ? AND pending_kind = ?",
            arrayOf(id.toString(), StorageState.PENDING.toString(), PendingKind.CREATE.toString())
        ) > 0
    }

    override fun beginMigration(id: Long, fileId: ByteArray, srcName: String, destName: String): Boolean {
        if (!db.inTransaction()) {
            return inTransaction { beginMigration(id, fileId, srcName, destName) }
        }
        if (!enableAndVerifySecureDeleteOnCurrentTransaction()) return false
        val values = ContentValues()
        values.put("storage_state", StorageState.PENDING)
        values.put("pending_kind", PendingKind.MIGRATE)
        values.put("file_id", fileId)
        values.put("pending_src", srcName)
        values.put("pending_dest", destName)

        return db.update(
            "clips",
            values,
            "id = ? AND storage_state = ? AND locked = 0",
            arrayOf(id.toString(), StorageState.LEGACY_PLAINTEXT.toString())
        ) > 0
    }

    override fun activateMigration(id: Long, metaBlob: ByteArray): Boolean =
        activateMigrationWithPreview(id, metaBlob, byteArrayOf())

    override fun activateMigrationWithPreview(id: Long, metaBlob: ByteArray, previewBlob: ByteArray): Boolean {
        if (!db.inTransaction()) {
            return inTransaction { activateMigrationWithPreview(id, metaBlob, previewBlob) }
        }
        if (!enableAndVerifySecureDeleteOnCurrentTransaction()) return false
        // body_file ← pending_dest قبل تفريغ pending_* (كل التعيينات تقرأ القيم القديمة للصف).
        val sql = "UPDATE clips SET storage_state = 2, pending_kind = 0, format_version = 1, " +
            "body_file = pending_dest, meta_blob = ?, preview_blob = ?, line_count = 0, char_count = 0, byte_count = 0, " +
            "content_hash = '', preview = '', preview_tail = '', pending_src = NULL, pending_dest = NULL " +
            "WHERE id = ? AND storage_state = 1 AND pending_kind = 2 AND pending_dest IS NOT NULL AND locked = 0"

        db.compileStatement(sql).use { statement ->
            statement.bindBlob(1, metaBlob)
            if (previewBlob.isEmpty()) statement.bindNull(2) else statement.bindBlob(2, previewBlob)
            statement.bindLong(3, id)

            return statement.executeUpdateDelete() > 0
        }
    }

    override fun abortMigration(id: Long): Boolean {
        val values = ContentValues()
        values.put("storage_state", StorageState.LEGACY_PLAINTEXT)
        values.put("pending_kind", PendingKind.NONE)
        values.putNull("file_id")
        values.putNull("pending_src")
        values.putNull("pending_dest")

        return db.update(
            "clips",
            values,
            "id = ? AND storage_state = ? AND pending_kind = ?",
            arrayOf(id.toString(), StorageState.PENDING.toString(), PendingKind.MIGRATE.toString())
        ) > 0
    }

    override fun deletePendingCreate(id: Long): Boolean =
        db.delete(
            "clips",
            "id = ? AND storage_state = ? AND pending_kind = ?",
            arrayOf(id.toString(), StorageState.PENDING.toString(), PendingKind.CREATE.toString())
        ) > 0

    override fun readSecure(id: Long): SecureRow? =
        db.rawQuery(
            "SELECT file_id, meta_blob, dek_wrap, preview_blob FROM clips WHERE id = ?",
            arrayOf(id.toString())
        ).use { c ->
            if (c.moveToFirst()) {
                SecureRow(
                    if (c.isNull(0)) null else c.getBlob(0),
                    if (c.isNull(1)) null else c.getBlob(1),
                    if (c.isNull(2)) null else c.getBlob(2),
                    if (c.isNull(3)) null else c.getBlob(3)
                )
            } else {
                null
            }
        }

    // ---------------- تدوير أغلفة DEK (C1-B1) ----------------

    override fun lockedActiveRowsForRotation(): List<ClipMeta> =
        db.rawQuery(
            "SELECT $COLUMNS FROM clips WHERE storage_state = ? AND locked = 1 ORDER BY id",
            arrayOf(StorageState.ACTIVE.toString())
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(toMeta(cursor))
            }
        }

    override fun readSecureForRotation(clipId: Long): SecureRow? = readSecure(clipId)

    override fun readDekRotationRecord(): ClipDekRotationRecord? =
        db.rawQuery(
            "SELECT state, source_pin_sha256, target_pin_sha256, expected_count " +
                "FROM clip_dek_rotation WHERE id = 1",
            null
        ).use { cursor ->
            if (!cursor.moveToFirst()) null else ClipDekRotationRecord(
                state = cursor.getString(0),
                sourcePinSha256 = cursor.getString(1),
                targetPinSha256 = cursor.getString(2),
                expectedCount = cursor.getInt(3)
            )
        }

    override fun readDekRotationItems(): List<ClipDekRotationItem> =
        db.rawQuery(
            "SELECT clip_id, source_wrap_sha256, new_dek_wrap " +
                "FROM clip_dek_rotation_items ORDER BY clip_id",
            null
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    add(
                        ClipDekRotationItem(
                            clipId = cursor.getLong(0),
                            sourceWrapSha256 = cursor.getString(1),
                            newDekWrap = cursor.getBlob(2)
                        )
                    )
                }
            }
        }

    override fun beginDekRotation(record: ClipDekRotationRecord) {
        inTransaction {
            if (readDekRotationRecord() != null) {
                throw IllegalStateException("a DEK rotation journal already exists")
            }
            if (record.state != ClipDekPinRotationCoordinator.PREPARING || record.expectedCount <= 0) {
                throw IllegalArgumentException("invalid initial DEK rotation record")
            }
            db.delete("clip_dek_rotation_items", null, null)
            val values = ContentValues().apply {
                put("id", 1)
                put("state", record.state)
                put("source_pin_sha256", record.sourcePinSha256)
                put("target_pin_sha256", record.targetPinSha256)
                put("expected_count", record.expectedCount)
            }
            db.insertOrThrow("clip_dek_rotation", null, values)
        }
    }

    override fun insertDekRotationItem(item: ClipDekRotationItem) {
        val record = readDekRotationRecord()
            ?: throw IllegalStateException("DEK rotation journal is missing")
        if (record.state != ClipDekPinRotationCoordinator.PREPARING ||
            item.clipId <= 0L || item.sourceWrapSha256.length != 64 || item.newDekWrap.isEmpty()
        ) {
            throw IllegalStateException("invalid DEK rotation item")
        }
        val values = ContentValues().apply {
            put("clip_id", item.clipId)
            put("source_wrap_sha256", item.sourceWrapSha256)
            put("new_dek_wrap", item.newDekWrap)
        }
        db.insertOrThrow("clip_dek_rotation_items", null, values)
    }

    override fun markDekRotationReady() {
        inTransaction {
            val record = readDekRotationRecord()
                ?: throw IllegalStateException("DEK rotation journal is missing")
            if (record.state != ClipDekPinRotationCoordinator.PREPARING) {
                throw IllegalStateException("DEK rotation is not PREPARING")
            }
            val candidates = lockedActiveRowsForRotation().map { it.id }.toSet()
            val items = readDekRotationItems()
            val itemIds = items.map { it.clipId }.toSet()
            if (record.expectedCount != candidates.size || items.size != record.expectedCount ||
                itemIds.size != items.size || itemIds != candidates
            ) {
                throw IllegalStateException("DEK rotation items do not match locked ACTIVE clips")
            }
            val values = ContentValues().apply { put("state", ClipDekPinRotationCoordinator.READY) }
            if (db.update(
                    "clip_dek_rotation",
                    values,
                    "id = 1 AND state = ?",
                    arrayOf(ClipDekPinRotationCoordinator.PREPARING)
                ) != 1
            ) {
                throw IllegalStateException("cannot mark DEK rotation READY")
            }
        }
    }

    override fun abortDekRotation() {
        inTransaction {
            db.delete("clip_dek_rotation_items", null, null)
            db.delete("clip_dek_rotation", "id = 1", null)
        }
    }

    override fun commitDekRotationAtomically() {
        inTransaction {
            val record = readDekRotationRecord()
                ?: throw IllegalStateException("DEK rotation journal is missing")
            if (record.state != ClipDekPinRotationCoordinator.READY) {
                throw IllegalStateException("DEK rotation journal is not READY")
            }
            val candidates = lockedActiveRowsForRotation().map { it.id }.toSet()
            val items = readDekRotationItems()
            val itemIds = items.map { it.clipId }.toSet()
            if (record.expectedCount != candidates.size || items.size != record.expectedCount ||
                itemIds.size != items.size || itemIds != candidates
            ) {
                throw IllegalStateException("DEK rotation journal is incomplete")
            }

            for (item in items) {
                val current = readSecure(item.clipId)?.dekWrap
                    ?: throw IllegalStateException("locked clip DEK wrap disappeared")
                try {
                    val currentHash = ClipDekPinRotationCoordinator.sha256Hex(current)
                    if (currentHash != item.sourceWrapSha256) {
                        throw IllegalStateException("locked clip DEK wrap changed during rotation")
                    }
                    val values = ContentValues().apply { put("dek_wrap", item.newDekWrap) }
                    val changed = db.update(
                        "clips",
                        values,
                        "id = ? AND storage_state = ? AND locked = 1",
                        arrayOf(item.clipId.toString(), StorageState.ACTIVE.toString())
                    )
                    if (changed != 1) {
                        throw IllegalStateException("locked clip disappeared during rotation")
                    }
                } finally {
                    current.fill(0)
                }
            }

            db.delete("clip_dek_rotation_items", null, null)
            if (db.delete("clip_dek_rotation", "id = 1 AND state = ?", arrayOf(
                    ClipDekPinRotationCoordinator.READY
                )) != 1
            ) {
                throw IllegalStateException("cannot delete committed DEK rotation journal")
            }
        }
    }

    override fun replaceActiveContent(
        id: Long,
        expectedBodyFile: String,
        newBodyFile: String,
        newFileId: ByteArray,
        metaBlob: ByteArray
    ): Boolean = replaceActiveContentWithPreview(id, expectedBodyFile, newBodyFile, newFileId, metaBlob, byteArrayOf())

    override fun replaceActiveContentWithPreview(
        id: Long, expectedBodyFile: String, newBodyFile: String, newFileId: ByteArray,
        metaBlob: ByteArray, previewBlob: ByteArray
    ): Boolean {
        if (!db.inTransaction()) return inTransaction {
            replaceActiveContentWithPreview(id, expectedBodyFile, newBodyFile, newFileId, metaBlob, previewBlob)
        }
        if (!enableAndVerifySecureDeleteOnCurrentTransaction()) return false
        val values = ContentValues()
        values.put("body_file", newBodyFile)
        values.put("file_id", newFileId)
        values.put("meta_blob", metaBlob)
        if (previewBlob.isEmpty()) values.putNull("preview_blob") else values.put("preview_blob", previewBlob)

        return db.update(
            "clips",
            values,
            "id = ? AND storage_state = ? AND body_file = ?",
            arrayOf(id.toString(), StorageState.ACTIVE.toString(), expectedBodyFile)
        ) > 0
    }

    /**
     * اعتماد القفل الدائم بعبارة UPDATE واحدة داخل معاملة SQLite واحدة. bindBlob على file_id
     * يضمن مقارنة BLOB الثنائية الفعلية، ولا تُمس أعمدة الهوية أو الترتيب أو التواريخ.
     */
    override fun replaceActiveContentAndLock(
        id: Long, expectedBodyFile: String, expectedFileId: ByteArray, newBodyFile: String,
        newFileId: ByteArray, metaBlob: ByteArray, dekWrap: ByteArray
    ): Boolean = replaceActiveContentAndLockWithPreview(
        id, expectedBodyFile, expectedFileId, newBodyFile, newFileId, metaBlob, dekWrap, byteArrayOf(), 0L
    )

    override fun replaceActiveContentAndLockWithPreview(
        id: Long, expectedBodyFile: String, expectedFileId: ByteArray, newBodyFile: String,
        newFileId: ByteArray, metaBlob: ByteArray, dekWrap: ByteArray, previewBlob: ByteArray,
        actionAt: Long
    ): Boolean {
        if (!db.inTransaction()) {
            return inTransaction {
                replaceActiveContentAndLockWithPreview(
                    id, expectedBodyFile, expectedFileId, newBodyFile, newFileId, metaBlob, dekWrap, previewBlob, actionAt
                )
            }
        }
        if (!enableAndVerifySecureDeleteOnCurrentTransaction()) return false
        if (expectedFileId.size != 16 || newFileId.size != 16 || dekWrap.isEmpty()) return false

        val previewAssignment = if (previewBlob.isEmpty()) "preview_blob = NULL" else "preview_blob = ?"
        val sql = "UPDATE clips SET body_file = ?, file_id = ?, meta_blob = ?, $previewAssignment, locked = 1, dek_wrap = ?, last_action = ?, last_action_at = ? " +
            "WHERE id = ? AND storage_state = ? AND pending_kind = ? AND format_version = ? " +
            "AND locked = 0 AND dek_wrap IS NULL AND body_file = ? AND file_id = ?"
        db.compileStatement(sql).use { statement ->
            statement.bindString(1, newBodyFile)
            statement.bindBlob(2, newFileId)
            statement.bindBlob(3, metaBlob)
            if (!previewBlob.isEmpty()) statement.bindBlob(4, previewBlob)
            val offset = if (previewBlob.isEmpty()) 4 else 5
            statement.bindBlob(offset, dekWrap)
            statement.bindLong(offset + 1, ClipAction.LOCK.toLong())
            statement.bindLong(offset + 2, actionAt)
            statement.bindLong(offset + 3, id)
            statement.bindLong(offset + 4, StorageState.ACTIVE.toLong())
            statement.bindLong(offset + 5, PendingKind.NONE.toLong())
            statement.bindLong(offset + 6, BodyFormat.ENCRYPTED_V1.toLong())
            statement.bindString(offset + 7, expectedBodyFile)
            statement.bindBlob(offset + 8, expectedFileId)
            return statement.executeUpdateDelete() == 1
        }
    }

    override fun replaceActiveContentAndUnlock(
        id: Long, expectedBodyFile: String, expectedFileId: ByteArray, newBodyFile: String,
        newFileId: ByteArray, metaBlob: ByteArray, previewBlob: ByteArray, actionAt: Long
    ): Boolean {
        if (!db.inTransaction()) return inTransaction {
            replaceActiveContentAndUnlock(id, expectedBodyFile, expectedFileId, newBodyFile, newFileId, metaBlob, previewBlob, actionAt)
        }
        if (!enableAndVerifySecureDeleteOnCurrentTransaction()) return false
        if (expectedFileId.size != 16 || newFileId.size != 16) return false
        val previewAssignment = if (previewBlob.isEmpty()) "preview_blob = NULL" else "preview_blob = ?"
        val sql = "UPDATE clips SET body_file = ?, file_id = ?, meta_blob = ?, $previewAssignment, locked = 0, dek_wrap = NULL, last_action = ?, last_action_at = ? " +
            "WHERE id = ? AND storage_state = ? AND pending_kind = ? AND format_version = ? " +
            "AND locked = 1 AND dek_wrap IS NOT NULL AND body_file = ? AND file_id = ?"
        db.compileStatement(sql).use { statement ->
            statement.bindString(1, newBodyFile)
            statement.bindBlob(2, newFileId)
            statement.bindBlob(3, metaBlob)
            if (!previewBlob.isEmpty()) statement.bindBlob(4, previewBlob)
            val offset = if (previewBlob.isEmpty()) 4 else 5
            statement.bindLong(offset, ClipAction.UNLOCK.toLong())
            statement.bindLong(offset + 1, actionAt)
            statement.bindLong(offset + 2, id)
            statement.bindLong(offset + 3, StorageState.ACTIVE.toLong())
            statement.bindLong(offset + 4, PendingKind.NONE.toLong())
            statement.bindLong(offset + 5, BodyFormat.ENCRYPTED_V1.toLong())
            statement.bindString(offset + 6, expectedBodyFile)
            statement.bindBlob(offset + 7, expectedFileId)
            return statement.executeUpdateDelete() == 1
        }
    }

    override fun updatePreviewBlob(id: Long, expectedFileId: ByteArray, previewBlob: ByteArray): Boolean {
        if (expectedFileId.size != 16) return false
        val sql = "UPDATE clips SET preview_blob = ? WHERE id = ? AND storage_state = ? " +
            "AND format_version = ? AND locked = 0 AND file_id = ? AND preview_blob IS NULL"
        db.compileStatement(sql).use { statement ->
            statement.bindBlob(1, previewBlob)
            statement.bindLong(2, id)
            statement.bindLong(3, StorageState.ACTIVE.toLong())
            statement.bindLong(4, BodyFormat.ENCRYPTED_V1.toLong())
            statement.bindBlob(5, expectedFileId)
            return statement.executeUpdateDelete() == 1
        }
    }

    companion object {
        const val SCHEMA_VERSION = ClipSchema.CURRENT_VERSION

        private const val COLUMNS =
            "id, created_at, updated_at, pinned, pin_pos, line_count, " +
                "char_count, byte_count, preview, body_file, " +
                "last_action, last_action_at, preview_tail, " +
                "storage_state, pending_kind, format_version, file_id, locked, pending_src, pending_dest"

        /** السجلات المرئية: كل شيء عدا PENDING/إنشاء (مقطع جديد لم يُعتمد بعد). */
        private const val VISIBLE = "NOT (storage_state = 1 AND pending_kind = 1)"

        private fun hex(bytes: ByteArray): String {
            val sb = StringBuilder(bytes.size * 2)

            for (b in bytes) {
                sb.append((b.toInt() and 0xFF).toString(16).padStart(2, '0'))
            }

            return sb.toString()
        }
    }
}
