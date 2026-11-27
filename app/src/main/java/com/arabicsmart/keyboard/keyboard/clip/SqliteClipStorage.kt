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
class SqliteClipStorage(dbFile: File) : ClipStorage {

    private val db: SQLiteDatabase = open(dbFile)

    private fun open(file: File): SQLiteDatabase {
        file.parentFile?.mkdirs()

        val database = SQLiteDatabase.openOrCreateDatabase(file, null)

        if (database.version == 0) {
            database.beginTransaction()

            try {
                database.execSQL(CREATE_TABLE)
                database.execSQL(CREATE_ORDER_INDEX)
                database.execSQL(CREATE_HASH_INDEX)
                database.version = SCHEMA_VERSION
                database.setTransactionSuccessful()
            } finally {
                database.endTransaction()
            }
        }

        return database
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
        bodyFile = c.getString(9)
    )

    override fun count(): Int = DatabaseUtils.queryNumEntries(db, "clips").toInt()

    override fun totalBytes(): Long =
        db.rawQuery("SELECT COALESCE(SUM(byte_count), 0) FROM clips", null).use { c ->
            if (c.moveToFirst()) c.getLong(0) else 0L
        }

    override fun all(): List<ClipMeta> =
        db.rawQuery("SELECT $COLUMNS FROM clips", null).use { c ->
            val list = ArrayList<ClipMeta>()

            while (c.moveToNext()) {
                list.add(toMeta(c))
            }

            list
        }

    override fun get(id: Long): ClipMeta? =
        db.rawQuery("SELECT $COLUMNS FROM clips WHERE id = ?", arrayOf(id.toString())).use { c ->
            if (c.moveToFirst()) toMeta(c) else null
        }

    override fun findByHash(hash: String): ClipMeta? =
        db.rawQuery(
            "SELECT $COLUMNS FROM clips WHERE content_hash = ? LIMIT 1",
            arrayOf(hash)
        ).use { c ->
            if (c.moveToFirst()) toMeta(c) else null
        }

    override fun findAllByHash(hash: String): List<ClipMeta> =
        db.rawQuery(
            "SELECT $COLUMNS FROM clips WHERE content_hash = ?",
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

        return db.update("clips", values, "id = ?", arrayOf(id.toString())) > 0
    }

    override fun delete(id: Long) {
        db.delete("clips", "id = ?", arrayOf(id.toString()))
    }

    override fun deleteAll() {
        db.delete("clips", null, null)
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

    companion object {
        const val SCHEMA_VERSION = 1

        private const val COLUMNS =
            "id, created_at, updated_at, pinned, pin_pos, line_count, " +
                "char_count, byte_count, preview, body_file"

        private const val CREATE_TABLE =
            "CREATE TABLE clips (" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT, " +
                "created_at INTEGER NOT NULL, " +
                "updated_at INTEGER NOT NULL, " +
                "pinned INTEGER NOT NULL DEFAULT 0, " +
                "pin_pos INTEGER NOT NULL DEFAULT 0, " +
                "line_count INTEGER NOT NULL, " +
                "char_count INTEGER NOT NULL, " +
                "byte_count INTEGER NOT NULL, " +
                "content_hash TEXT NOT NULL, " +
                "preview TEXT NOT NULL, " +
                "body_file TEXT NOT NULL)"

        private const val CREATE_ORDER_INDEX =
            "CREATE INDEX idx_clips_order ON clips(pinned DESC, pin_pos, updated_at DESC)"

        private const val CREATE_HASH_INDEX =
            "CREATE INDEX idx_clips_hash ON clips(content_hash)"
    }
}
