package com.arabicsmart.keyboard.clip

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.arabicsmart.keyboard.vault.AesGcmEnvelopeCipher
import com.arabicsmart.keyboard.vault.EnvelopeCipher
import com.arabicsmart.keyboard.vault.FileAttemptStorage
import com.arabicsmart.keyboard.vault.FileVaultStore
import com.arabicsmart.keyboard.vault.KeystoreHmacKey
import com.arabicsmart.keyboard.vault.PinAttemptGuard
import com.arabicsmart.keyboard.vault.VaultCore
import com.arabicsmart.keyboard.vault.VaultError
import com.arabicsmart.keyboard.vault.VaultSession
import com.arabicsmart.keyboard.vault.VaultSessionAccessToken
import java.io.File
import java.security.SecureRandom
import java.security.KeyPairGenerator
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 8.2-B1 — اختبارات SQLite الفعلية على Android (API 29 وAPI 30 في CI): إنشاء المخطط 5، الترقية 4→5 بإضافة إسقاط معاينة فقط، وسلسلة الترقية السابقة حتى v5
 * (وسلسلة 1→2→3→4→5)، الاحتفاظ بكل الصفوف والقيم، التراجع الذري عند الفشل، الاستئناف، انتقالات PENDING/ACTIVE،
 * إخفاء PENDING، وعدم ظهور البيانات الحساسة صراحةً في ملف القاعدة لمقطع مشفر جديد.
 * لا تعتمد على Python ولا على التخزين الوهمي.
 */
@RunWith(AndroidJUnit4::class)
class SqliteSecureStorageInstrumentedTest {

    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val random = SecureRandom()
    private val created = ArrayList<File>()

    private val pepperAlias = "askb_b1_pepper"
    private val attemptsAlias = "askb_b1_attempts"

    private class V2Row(
        val id: Long,
        val created: Long,
        val updated: Long,
        val pinned: Int,
        val pinPos: Int,
        val lines: Int,
        val chars: Int,
        val bytes: Long,
        val hash: String,
        val preview: String,
        val body: String,
        val lastAction: Int,
        val lastActionAt: Long,
        val tail: String?
    )

    private val v2Rows = listOf(
        V2Row(1, 1000, 2000, 1, 1, 3, 40, 80, "h1", "معاينة أولى 😀", "c1.txt", 1, 5000, "ذيل ١"),
        V2Row(2, 1100, 2100, 0, 0, 1, 5, 5, "h2", "short", "c2.txt", 0, 0, null),
        V2Row(3, 1200, 2200, 1, 2, 9, 900, 1800, "h3", "preview three", "c3.txt", 3, 6000, "")
    )

    @Before
    fun cleanAliases() {
        KeystoreHmacKey(pepperAlias, VaultError.PEPPER_MISSING).delete()
        KeystoreHmacKey(attemptsAlias, VaultError.KEY_MISSING).delete()
    }

    @After
    fun cleanUp() {
        KeystoreHmacKey(pepperAlias, VaultError.PEPPER_MISSING).delete()
        KeystoreHmacKey(attemptsAlias, VaultError.KEY_MISSING).delete()

        for (f in created) {
            f.deleteRecursively()
        }
    }

    private fun dir(): File = File(context.cacheDir, "b1-${System.nanoTime()}").also {
        it.mkdirs()
        created.add(it)
    }

    private fun raw(file: File): SQLiteDatabase =
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY)

    private fun version(file: File): Int = raw(file).use { it.version }

    private fun columns(file: File): Set<String> = raw(file).use { db ->
        db.rawQuery("PRAGMA table_info(clips)", null).use { c ->
            val names = HashSet<String>()

            while (c.moveToNext()) {
                names.add(c.getString(c.getColumnIndexOrThrow("name")))
            }

            names
        }
    }

    private fun createV2(file: File) {
        val db = SQLiteDatabase.openOrCreateDatabase(file, null)

        try {
            db.execSQL(ClipSchema.CREATE_TABLE_V2)
            db.execSQL(ClipSchema.CREATE_ORDER_INDEX)
            db.execSQL(ClipSchema.CREATE_HASH_INDEX)

            for (r in v2Rows) {
                val cv = ContentValues()
                cv.put("id", r.id)
                cv.put("created_at", r.created)
                cv.put("updated_at", r.updated)
                cv.put("pinned", r.pinned)
                cv.put("pin_pos", r.pinPos)
                cv.put("line_count", r.lines)
                cv.put("char_count", r.chars)
                cv.put("byte_count", r.bytes)
                cv.put("content_hash", r.hash)
                cv.put("preview", r.preview)
                cv.put("body_file", r.body)
                cv.put("last_action", r.lastAction)
                cv.put("last_action_at", r.lastActionAt)

                if (r.tail == null) cv.putNull("preview_tail") else cv.put("preview_tail", r.tail)

                db.insertOrThrow("clips", null, cv)
            }

            db.version = ClipSchema.VERSION_2
        } finally {
            db.close()
        }
    }

    /** يبني قاعدة ممثلة للإصدار 3 مع الاحتفاظ بسجلات الإصدار 2 القديمة. */
    private fun createV3(file: File) {
        createV2(file)
        val db = SQLiteDatabase.openOrCreateDatabase(file, null)
        db.beginTransaction()
        try {
            for (statement in ClipSchema.UPGRADE_2_TO_3) {
                db.execSQL(statement)
            }
            db.version = ClipSchema.VERSION_3
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
            db.close()
        }
    }

    /** يبني قاعدة الإصدار 4 كما كانت قبل إضافة الإسقاط المشفر المستقل. */
    private fun createV4(file: File) {
        createV3(file)
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            db.beginTransaction()
            try {
                for (statement in ClipSchema.UPGRADE_3_TO_4) db.execSQL(statement)
                db.version = ClipSchema.VERSION_4
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        }
    }

    /** يفتح الاتصالين بعد حاجز واحد؛ أي استثناء من أي خيط يعاد رميه في خيط الاختبار. */
    private fun openTwoConcurrently(file: File): List<SqliteClipStorage> {
        val ready = CountDownLatch(2)
        val start = CountDownLatch(1)
        val done = CountDownLatch(2)
        val opened = arrayOfNulls<SqliteClipStorage>(2)
        val failure = AtomicReference<Throwable?>(null)

        repeat(2) { index ->
            Thread({
                ready.countDown()
                try {
                    if (!start.await(10, TimeUnit.SECONDS)) {
                        throw AssertionError("timed out waiting for concurrent SQLite open")
                    }
                    opened[index] = SqliteClipStorage(file)
                } catch (error: Throwable) {
                    failure.compareAndSet(null, error)
                } finally {
                    done.countDown()
                }
            }, "sqlite-open-$index").start()
        }

        val bothReady = ready.await(10, TimeUnit.SECONDS)
        start.countDown()
        val bothFinished = done.await(60, TimeUnit.SECONDS)
        assertTrue("both SQLite openers must reach the start barrier", bothReady)
        assertTrue("both SQLite openers must finish", bothFinished)
        failure.get()?.let { throw AssertionError("concurrent SQLite open failed", it) }
        return listOf(checkNotNull(opened[0]), checkNotNull(opened[1]))
    }

    private fun tableNames(file: File): Set<String> = raw(file).use { db ->
        db.rawQuery("SELECT name FROM sqlite_master WHERE type = 'table'", null).use { cursor ->
            buildSet {
                while (cursor.moveToNext()) add(cursor.getString(0))
            }
        }
    }

    private fun assertV2RowsPreserved(storage: SqliteClipStorage) {
        val rows = storage.all().associateBy { it.id }

        assertEquals(v2Rows.size, rows.size)

        for (r in v2Rows) {
            val m = rows[r.id]!!

            assertEquals(r.created, m.createdAt)
            assertEquals(r.updated, m.updatedAt)
            assertEquals(r.pinned == 1, m.pinned)
            assertEquals(r.pinPos, m.pinPos)
            assertEquals(r.lines, m.lineCount)
            assertEquals(r.chars, m.charCount)
            assertEquals(r.bytes, m.byteCount)
            assertEquals(r.preview, m.preview)
            assertEquals(r.body, m.bodyFile)
            assertEquals(r.lastAction, m.lastAction)
            assertEquals(r.lastActionAt, m.lastActionAt)
            assertEquals(r.tail, m.previewTail)

            // القيم الافتراضية للمخطط 3 = «قديم صريح».
            assertEquals(StorageState.LEGACY_PLAINTEXT, m.storageState)
            assertEquals(PendingKind.NONE, m.pendingKind)
            assertEquals(BodyFormat.LEGACY_UTF8, m.formatVersion)
            assertNull(m.fileIdHex)
            assertFalse(m.locked)
            assertNull(m.pendingSource)
            assertNull(m.pendingDest)

            assertEquals(r.id, storage.findByHash(r.hash)!!.id)
        }
    }

    private val v3Columns = setOf(
        "storage_state", "pending_kind", "format_version", "file_id", "meta_blob",
        "locked", "dek_wrap", "pending_src", "pending_dest"
    )

    // ---------------- إنشاء وترقية ----------------

    @Test
    fun aNewDatabaseIsCreatedDirectlyAtVersion5WithAllColumnsAndRotationTables() {
        val file = File(dir(), "clips.db")

        SqliteClipStorage(file)

        assertEquals(5, version(file))
        assertTrue(columns(file).containsAll(v3Columns + "preview_blob"))
        assertTrue(columns(file).containsAll(setOf("content_hash", "preview", "preview_tail", "line_count", "preview_blob")) )
        raw(file).use { db ->
            val names = db.rawQuery(
                "SELECT name FROM sqlite_master WHERE type = 'table'",
                null
            ).use { cursor ->
                buildSet {
                    while (cursor.moveToNext()) add(cursor.getString(0))
                }
            }
            assertTrue(names.contains("clip_dek_rotation"))
            assertTrue(names.contains("clip_dek_rotation_items"))
        }
    }

    @Test
    fun upgradingVersion2ThroughVersion5KeepsEveryRowAndValue() {
        val file = File(dir(), "clips.db")

        createV2(file)

        assertEquals(2, version(file))

        val storage = SqliteClipStorage(file)

        assertEquals(5, version(file))
        assertTrue(columns(file).containsAll(v3Columns))
        assertV2RowsPreserved(storage)
        raw(file).use { db ->
            db.rawQuery("SELECT COUNT(*) FROM clips WHERE preview_blob IS NOT NULL", null).use { c ->
                assertTrue(c.moveToFirst())
                assertEquals(0, c.getInt(0))
            }
        }

        // الأعمدة القديمة لم تُحذف.
        raw(file).use { db ->
            db.rawQuery("SELECT content_hash FROM clips ORDER BY id", null).use { c ->
                val hashes = ArrayList<String>()

                while (c.moveToNext()) hashes.add(c.getString(0))

                assertEquals(listOf("h1", "h2", "h3"), hashes)
            }
        }
    }

    @Test
    fun theChainFromVersion1UpgradesThroughVersion5WithoutLosingRows() {
        val file = File(dir(), "clips.db")
        val db = SQLiteDatabase.openOrCreateDatabase(file, null)

        try {
            db.execSQL(ClipSchema.CREATE_TABLE_V1)
            db.execSQL(ClipSchema.CREATE_ORDER_INDEX)
            db.execSQL(ClipSchema.CREATE_HASH_INDEX)

            val cv = ContentValues()
            cv.put("created_at", 10L)
            cv.put("updated_at", 20L)
            cv.put("pinned", 1)
            cv.put("pin_pos", 1)
            cv.put("line_count", 2)
            cv.put("char_count", 7)
            cv.put("byte_count", 9L)
            cv.put("content_hash", "legacy-hash")
            cv.put("preview", "قديم جدًا")
            cv.put("body_file", "c9.txt")
            db.insertOrThrow("clips", null, cv)
            db.version = ClipSchema.VERSION_1
        } finally {
            db.close()
        }

        val storage = SqliteClipStorage(file)
        val m = storage.all().single()

        assertEquals(5, version(file))
        assertEquals("قديم جدًا", m.preview)
        assertEquals("c9.txt", m.bodyFile)
        assertEquals(StorageState.LEGACY_PLAINTEXT, m.storageState)
        assertNotNull(storage.findByHash("legacy-hash"))
    }

    @Test
    fun aFailedUpgradeRollsBackAtomicallyAndLeavesVersion2Intact() {
        val file = File(dir(), "clips.db")

        createV2(file)

        // عمود موجود مسبقًا يجعل ALTER الرابع يفشل بعد نجاح الثلاثة الأولى.
        val db = SQLiteDatabase.openOrCreateDatabase(file, null)
        db.execSQL("ALTER TABLE clips ADD COLUMN file_id BLOB NULL")
        db.close()

        try {
            SqliteClipStorage(file)
            fail("the upgrade must fail")
        } catch (e: Exception) {
            // المتوقع.
        }

        assertEquals(2, version(file))

        val cols = columns(file)

        assertFalse(cols.contains("storage_state"))
        assertFalse(cols.contains("pending_kind"))
        assertFalse(cols.contains("format_version"))

        raw(file).use { r ->
            assertEquals(3L, android.database.DatabaseUtils.queryNumEntries(r, "clips"))
        }
    }

    @Test
    fun anInterruptedUpgradeResumesFromTheStartOnNextOpen() {
        val file = File(dir(), "clips.db")

        createV2(file)

        // «انقطاع»: نصف الترقية داخل معاملة لا تُعتمد (تُتراجع).
        val db = SQLiteDatabase.openOrCreateDatabase(file, null)
        db.beginTransaction()

        for (statement in ClipSchema.UPGRADE_2_TO_3.take(5)) {
            db.execSQL(statement)
        }

        db.endTransaction()
        db.close()

        assertEquals(2, version(file))
        assertFalse(columns(file).contains("storage_state"))

        val storage = SqliteClipStorage(file)

        assertEquals(5, version(file))
        assertV2RowsPreserved(storage)
    }

    @Test
    fun migratingVersion4KeepsLockedDekAndLeavesPreviewProjectionNull() {
        val file = File(dir(), "locked-v4.db")
        createV4(file)
        val fileId = ByteArray(16) { (it + 3).toByte() }
        val metaBlob = ByteArray(48) { (it + 7).toByte() }
        val dekWrap = ByteArray(528) { (it + 11).toByte() }
        val values = ContentValues().apply {
            put("created_at", 1_000L)
            put("updated_at", 1_100L)
            put("pinned", 0)
            put("pin_pos", 0)
            put("line_count", 0)
            put("char_count", 0)
            put("byte_count", 0L)
            put("content_hash", "")
            put("preview", "")
            put("body_file", "locked-v4.enc")
            put("last_action", ClipAction.LOCK)
            put("last_action_at", 1_101L)
            put("preview_tail", "")
            put("storage_state", StorageState.ACTIVE)
            put("pending_kind", PendingKind.NONE)
            put("format_version", BodyFormat.ENCRYPTED_V1)
            put("file_id", fileId)
            put("meta_blob", metaBlob)
            put("locked", 1)
            put("dek_wrap", dekWrap)
        }
        val id = SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            db.insertOrThrow("clips", null, values)
        }

        val storage = SqliteClipStorage(file)
        assertEquals(ClipSchema.VERSION_5, version(file))
        val meta = storage.get(id)!!
        val secure = storage.readSecure(id)!!
        assertEquals(StorageState.ACTIVE, meta.storageState)
        assertTrue(meta.locked)
        assertEquals("locked-v4.enc", meta.bodyFile)
        assertNull(secure.previewBlob)
        assertTrue(fileId.contentEquals(secure.fileId))
        assertTrue(metaBlob.contentEquals(secure.metaBlob))
        assertTrue(dekWrap.contentEquals(secure.dekWrap))
        assertEquals(ClipAction.LOCK, meta.lastAction)
        assertEquals(1_101L, meta.lastActionAt)

        secure.fileId?.fill(0)
        secure.metaBlob?.fill(0)
        secure.dekWrap?.fill(0)
        fileId.fill(0)
        metaBlob.fill(0)
        dekWrap.fill(0)
    }

    @Test
    fun openingAnAlreadyUpgradedVersion4DatabaseAddsPreviewColumnAndThenIsAHarmlessNoOp() {
        val file = File(dir(), "clips.db")
        createV4(file)
        assertEquals(ClipSchema.VERSION_4, version(file))
        assertFalse(columns(file).contains("preview_blob"))

        val upgraded = SqliteClipStorage(file)
        assertEquals(ClipSchema.VERSION_5, version(file))
        assertTrue(columns(file).contains("preview_blob"))
        assertEquals(v2Rows.size, upgraded.all().size)
        assertV2RowsPreserved(upgraded)

        fun assertLegacyPreviewProjectionRemainsNull() {
            raw(file).use { db ->
                db.rawQuery("SELECT COUNT(*) FROM clips WHERE preview_blob IS NULL", null).use { cursor ->
                    assertTrue(cursor.moveToFirst())
                    assertEquals(v2Rows.size, cursor.getInt(0))
                }
            }
        }
        assertLegacyPreviewProjectionRemainsNull()

        val reopened = SqliteClipStorage(file)
        assertEquals(ClipSchema.VERSION_5, version(file))
        assertTrue(columns(file).contains("preview_blob"))
        assertEquals(v2Rows.size, reopened.all().size)
        assertV2RowsPreserved(reopened)
        assertLegacyPreviewProjectionRemainsNull()
    }

    @Test
    fun twoConcurrentConnectionsUpgradeVersion3ExactlyOnceAndPreserveLegacyRows() {
        val file = File(dir(), "clips.db")
        createV3(file)
        assertEquals(ClipSchema.VERSION_3, version(file))

        val opened = openTwoConcurrently(file)

        assertEquals(ClipSchema.VERSION_5, version(file))
        assertTrue(tableNames(file).containsAll(setOf(
            "clip_dek_rotation",
            "clip_dek_rotation_items"
        )))
        assertV2RowsPreserved(opened[0])
        assertV2RowsPreserved(opened[1])
    }

    @Test
    fun twoConcurrentConnectionsCreateVersionZeroDatabaseExactlyOnce() {
        val file = File(dir(), "clips.db")
        assertFalse(file.exists())

        val opened = openTwoConcurrently(file)

        assertEquals(ClipSchema.CURRENT_VERSION, version(file))
        assertTrue(columns(file).containsAll(v3Columns))
        assertTrue(tableNames(file).containsAll(setOf(
            "clip_dek_rotation",
            "clip_dek_rotation_items"
        )))
        assertTrue(opened[0].all().isEmpty())
        assertTrue(opened[1].all().isEmpty())
    }

    // ---------------- الحالات والانتقالات على SQLite الفعلي ----------------

    private fun newRow(hash: String = "legacy-h", preview: String = "legacy preview") =
        NewRow(100L, 200L, 3, 30, 60L, hash, preview, "c7.txt", "tail")

    @Test
    fun aReservedCreateIsHiddenEverywhereUntilActivatedAndTheTransitionsAreGuarded() {
        val storage = SqliteClipStorage(File(dir(), "clips.db"))
        val fileId = ByteArray(16) { it.toByte() }
        val id = storage.reserveCreate(1234L, fileId, "e1.enc", false)

        assertEquals(0, storage.all().size)
        assertEquals(0, storage.count())
        assertEquals(0L, storage.totalBytes())
        assertNull(storage.get(id))
        assertNull(storage.findByHash(""))
        assertTrue(storage.findAllByHash("").isEmpty())
        assertEquals(1, storage.allIncludingHidden().size)

        val hidden = storage.getIncludingHidden(id)!!

        assertEquals(StorageState.PENDING, hidden.storageState)
        assertEquals(PendingKind.CREATE, hidden.pendingKind)
        assertEquals(BodyFormat.ENCRYPTED_V1, hidden.formatVersion)
        assertEquals("000102030405060708090a0b0c0d0e0f", hidden.fileIdHex)
        assertEquals("e1.enc", hidden.pendingDest)

        val blob = ByteArray(40) { 7 }

        assertTrue(storage.activateCreate(id, blob, null))
        assertFalse(storage.activateCreate(id, blob, null))
        assertFalse(storage.deletePendingCreate(id))
        assertFalse(storage.abortMigration(id))
        assertFalse(storage.beginMigration(id, fileId, "x", "y"))

        val active = storage.get(id)!!

        assertEquals(StorageState.ACTIVE, active.storageState)
        assertEquals(PendingKind.NONE, active.pendingKind)
        assertNull(active.pendingDest)
        assertEquals(1, storage.count())
        assertTrue(blob.contentEquals(storage.readSecure(id)!!.metaBlob))
    }

    @Test
    fun anUnactivatedReservationCanBeDeletedButAnythingElseCannot() {
        val storage = SqliteClipStorage(File(dir(), "clips.db"))
        val legacyId = storage.insert(newRow())
        val pending = storage.reserveCreate(1L, ByteArray(16), "e2.enc", false)

        assertFalse(storage.deletePendingCreate(legacyId))
        assertNotNull(storage.get(legacyId))
        assertTrue(storage.deletePendingCreate(pending))
        assertEquals(1, storage.allIncludingHidden().size)
    }

    @Test
    fun theExplicitSensitiveColumnsOfAnActiveRowAreNeutral() {
        val file = File(dir(), "clips.db")
        val storage = SqliteClipStorage(file)
        val id = storage.reserveCreate(1L, ByteArray(16) { 1 }, "e3.enc", false)

        storage.activateCreate(id, ByteArray(30) { 3 }, null)

        raw(file).use { db ->
            db.rawQuery(
                "SELECT preview, preview_tail, content_hash, char_count, line_count, byte_count FROM clips WHERE id = ?",
                arrayOf(id.toString())
            ).use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("", c.getString(0))
                assertEquals("", c.getString(1))
                assertEquals("", c.getString(2))
                assertEquals(0, c.getInt(3))
                assertEquals(0, c.getInt(4))
                assertEquals(0L, c.getLong(5))
            }
        }
    }

    @Test
    fun aMigrationKeepsTheLegacyDataVisibleUntilActivationAndAbortRestoresLegacy() {
        val file = File(dir(), "clips.db")
        val storage = SqliteClipStorage(file)
        val id = storage.insert(newRow())
        val fileId = ByteArray(16) { 9 }

        assertTrue(storage.beginMigration(id, fileId, "c7.txt", "e7.enc"))
        assertFalse(storage.beginMigration(id, fileId, "c7.txt", "e7.enc"))

        val pending = storage.get(id)!!

        assertEquals(StorageState.PENDING, pending.storageState)
        assertEquals(PendingKind.MIGRATE, pending.pendingKind)
        assertEquals("legacy preview", pending.preview)
        assertEquals("c7.txt", pending.bodyFile)
        assertEquals("c7.txt", pending.pendingSource)
        assertEquals("e7.enc", pending.pendingDest)
        assertNotNull(storage.findByHash("legacy-h"))

        assertTrue(storage.abortMigration(id))

        val back = storage.get(id)!!

        assertEquals(StorageState.LEGACY_PLAINTEXT, back.storageState)
        assertEquals(PendingKind.NONE, back.pendingKind)
        assertEquals("legacy preview", back.preview)
        assertEquals("c7.txt", back.bodyFile)
        assertNull(back.pendingSource)
        assertNull(back.pendingDest)
        assertNull(back.fileIdHex)
        assertNotNull(storage.findByHash("legacy-h"))
    }

    @Test
    fun activatingAMigrationPointsAtTheEncryptedFileAndWipesTheExplicitColumns() {
        val file = File(dir(), "clips.db")
        val storage = SqliteClipStorage(file)
        val id = storage.insert(newRow())

        storage.beginMigration(id, ByteArray(16) { 4 }, "c7.txt", "e8.enc")

        assertTrue(storage.activateMigration(id, ByteArray(33) { 5 }))
        assertFalse(storage.activateMigration(id, ByteArray(33) { 5 }))
        assertFalse(storage.abortMigration(id))

        val m = storage.get(id)!!

        assertEquals(StorageState.ACTIVE, m.storageState)
        assertEquals(BodyFormat.ENCRYPTED_V1, m.formatVersion)
        assertEquals("e8.enc", m.bodyFile)
        assertEquals("", m.preview)
        assertEquals(0, m.charCount)
        assertNull(m.pendingSource)
        assertNull(m.pendingDest)
        assertNull(storage.findByHash("legacy-h"))
    }

    @Test
    fun aRolledBackTransactionLeavesNoReservation() {
        val storage = SqliteClipStorage(File(dir(), "clips.db"))

        try {
            storage.inTransaction {
                storage.reserveCreate(1L, ByteArray(16), "e9.enc", false)
                throw IllegalStateException("boom")
            }
        } catch (e: IllegalStateException) {
            // المتوقع.
        }

        assertEquals(0, storage.allIncludingHidden().size)
    }

    @Test
    fun setPreviewTailsDoesNotWriteWhenLegacyRowChangesStateOrBecomesLocked() {
        val root = dir()
        val file = File(root, "clips.db")
        val storage = SqliteClipStorage(file)

        fun row(hash: String) = NewRow(
            100L, 200L, 1, 20, 20L, hash, "preview", "$hash.txt", null
        )

        val pendingId = storage.insert(row("pending-after-read"))
        val lockedId = storage.insert(row("locked-after-read"))
        val eligibleId = storage.insert(row("still-legacy"))

        // هذه ذيول حُسبت قبل أن تتغير حالة الصفين الأولين.
        val calculated = listOf(
            pendingId to "stale-pending-tail",
            lockedId to "stale-locked-tail",
            eligibleId to "valid-tail"
        )

        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
            val pending = ContentValues().apply {
                put("storage_state", StorageState.PENDING.toString())
            }
            assertEquals(1, db.update("clips", pending, "id = ?", arrayOf(pendingId.toString())))

            val locked = ContentValues().apply { put("locked", 1) }
            assertEquals(1, db.update("clips", locked, "id = ?", arrayOf(lockedId.toString())))
        }

        storage.setPreviewTails(calculated)

        assertNull(storage.getIncludingHidden(pendingId)!!.previewTail)
        assertNull(storage.get(lockedId)!!.previewTail)
        assertEquals("valid-tail", storage.get(eligibleId)!!.previewTail)
    }

    @Test
    fun activeContentAndLockAreReplacedTogetherAndLockRecencyIsRecorded() {
        val file = File(dir(), "lock-atomic.db")
        val storage = SqliteClipStorage(file)
        val oldFileId = ByteArray(16) { (it + 1).toByte() }
        val id = storage.reserveCreate(11L, oldFileId, "old-body.enc", false)
        val oldMetaBlob = ByteArray(48) { 4 }
        assertTrue(storage.activateCreate(id, oldMetaBlob, null))

        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
            val stable = ContentValues().apply {
                put("created_at", 1_001L)
                put("updated_at", 2_002L)
                put("pinned", 1)
                put("pin_pos", 9)
                put("last_action", 3)
                put("last_action_at", 8_008L)
            }
            assertEquals(1, db.update("clips", stable, "id = ?", arrayOf(id.toString())))
        }
        val before = storage.getIncludingHidden(id)!!
        val newFileId = ByteArray(16) { (it + 33).toByte() }
        val newMetaBlob = ByteArray(64) { 9 }
        val newWrap = ByteArray(528) { 7 }
        val newPreviewBlob = ByteArray(73) { 8 }
        val lockAt = 9_009L

        assertTrue(
            storage.replaceActiveContentAndLockWithPreview(
                id, "old-body.enc", oldFileId, "new-body.enc", newFileId,
                newMetaBlob, newWrap, newPreviewBlob, lockAt
            )
        )

        val after = storage.getIncludingHidden(id)!!
        val secure = storage.readSecure(id)!!
        assertEquals("new-body.enc", after.bodyFile)
        assertEquals(newFileId.joinToString("") { "%02x".format(it.toInt() and 0xFF) }, after.fileIdHex)
        assertTrue(after.locked)
        assertEquals(before.id, after.id)
        assertEquals(before.createdAt, after.createdAt)
        assertEquals(before.updatedAt, after.updatedAt)
        assertEquals(before.pinned, after.pinned)
        assertEquals(before.pinPos, after.pinPos)
        assertEquals(ClipAction.LOCK, after.lastAction)
        assertEquals(lockAt, after.lastActionAt)
        assertTrue(newFileId.contentEquals(secure.fileId))
        assertTrue(newPreviewBlob.contentEquals(secure.previewBlob))
        assertTrue(newMetaBlob.contentEquals(secure.metaBlob))
        assertTrue(newWrap.contentEquals(secure.dekWrap))
        raw(file).use { db ->
            db.rawQuery(
                "SELECT preview, preview_tail, content_hash, char_count, line_count, byte_count FROM clips WHERE id = ?",
                arrayOf(id.toString())
            ).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("", cursor.getString(0))
                assertEquals("", cursor.getString(1))
                assertEquals("", cursor.getString(2))
                assertEquals(0, cursor.getInt(3))
                assertEquals(0, cursor.getInt(4))
                assertEquals(0L, cursor.getLong(5))
            }
        }
        assertFalse(
            storage.replaceActiveContentAndLock(
                id, "old-body.enc", oldFileId, "third.enc",
                ByteArray(16) { 1 }, ByteArray(50) { 2 }, ByteArray(528) { 3 }
            )
        )
        secure.fileId?.fill(0)
        secure.metaBlob?.fill(0)
        secure.dekWrap?.fill(0)
        secure.previewBlob?.fill(0)
        newPreviewBlob.fill(0)
    }

    @Test
    fun activeUnlockTransitionAtomicallyClearsDekWrapAndWritesPreviewAndRecency() {
        val file = File(dir(), "unlock-atomic.db")
        val storage = SqliteClipStorage(file)
        val oldFileId = ByteArray(16) { (it + 1).toByte() }
        val id = storage.reserveCreate(11L, oldFileId, "locked-body.enc", false)
        val oldMeta = ByteArray(48) { 4 }
        assertTrue(storage.activateCreate(id, oldMeta, null))
        val lockedFileId = ByteArray(16) { (it + 33).toByte() }
        val lockedMeta = ByteArray(52) { 5 }
        val wrap = ByteArray(528) { 6 }
        val lockedPreview = ByteArray(65) { 7 }
        assertTrue(
            storage.replaceActiveContentAndLockWithPreview(
                id, "locked-body.enc", oldFileId, "dek-body.enc", lockedFileId,
                lockedMeta, wrap, lockedPreview, 30L
            )
        )

        val oldUnlockPreview = ByteArray(61) { 8 }
        val newVmkFileId = ByteArray(16) { (it + 77).toByte() }
        val unlockedMeta = ByteArray(56) { 9 }
        val newPreview = ByteArray(69) { 10 }
        assertTrue(
            storage.replaceActiveContentAndUnlock(
                id, "dek-body.enc", lockedFileId, "vmk-body.enc",
                newVmkFileId, unlockedMeta, newPreview, 40L
            )
        )
        val meta = storage.getIncludingHidden(id)!!
        val secure = storage.readSecure(id)!!
        assertFalse(meta.locked)
        assertEquals("vmk-body.enc", meta.bodyFile)
        assertEquals(ClipAction.UNLOCK, meta.lastAction)
        assertEquals(40L, meta.lastActionAt)
        assertTrue(newVmkFileId.contentEquals(secure.fileId))
        assertTrue(unlockedMeta.contentEquals(secure.metaBlob))
        assertNull(secure.dekWrap)
        assertTrue(newPreview.contentEquals(secure.previewBlob))
        assertFalse(storage.replaceActiveContentAndUnlock(
            id, "dek-body.enc", lockedFileId, "stale.enc",
            oldFileId, oldMeta, oldUnlockPreview, 50L
        ))
        secure.fileId?.fill(0)
        secure.metaBlob?.fill(0)
        secure.previewBlob?.fill(0)
        oldFileId.fill(0); lockedFileId.fill(0); newVmkFileId.fill(0)
        oldMeta.fill(0); lockedMeta.fill(0); unlockedMeta.fill(0)
        wrap.fill(0); lockedPreview.fill(0); oldUnlockPreview.fill(0); newPreview.fill(0)
    }

    @Test
    fun activeLockTransitionRejectsStaleBodyAndBinaryFileIdAndEveryIneligibleState() {
        fun candidate(name: String): Triple<SqliteClipStorage, Long, File> {
            val file = File(dir(), "$name.db")
            val storage = SqliteClipStorage(file)
            val fileId = ByteArray(16) { (it + 1).toByte() }
            val id = storage.reserveCreate(10L, fileId, "$name-old.enc", false)
            assertTrue(storage.activateCreate(id, ByteArray(40) { 2 }, null))
            return Triple(storage, id, file)
        }

        run {
            val (storage, id, _) = candidate("stale-body")
            val expected = storage.readSecure(id)!!.fileId!!
            assertFalse(
                storage.replaceActiveContentAndLock(
                    id, "wrong-body.enc", expected, "new.enc",
                    ByteArray(16) { 4 }, ByteArray(40) { 5 }, ByteArray(528) { 6 }
                )
            )
            assertFalse(storage.get(id)!!.locked)
            expected.fill(0)
        }
        run {
            val (storage, id, _) = candidate("binary-id")
            val expected = storage.readSecure(id)!!.fileId!!
            val wrong = expected.copyOf().also { it[15] = (it[15].toInt() xor 1).toByte() }
            assertFalse(
                storage.replaceActiveContentAndLock(
                    id, "binary-id-old.enc", wrong, "new.enc",
                    ByteArray(16) { 4 }, ByteArray(40) { 5 }, ByteArray(528) { 6 }
                )
            )
            assertFalse(storage.get(id)!!.locked)
            expected.fill(0)
            wrong.fill(0)
        }
        for (scenario in listOf("locked", "wrapped", "wrong-format", "pending-kind", "pending-state")) {
            val (storage, id, file) = candidate(scenario)
            SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
                val values = ContentValues()
                when (scenario) {
                    "locked" -> values.put("locked", 1)
                    "wrapped" -> values.put("dek_wrap", ByteArray(528) { 1 })
                    "wrong-format" -> values.put("format_version", BodyFormat.LEGACY_UTF8)
                    "pending-kind" -> values.put("pending_kind", PendingKind.MIGRATE)
                    "pending-state" -> values.put("storage_state", StorageState.PENDING)
                }
                assertEquals(1, db.update("clips", values, "id = ?", arrayOf(id.toString())))
            }
            val expected = storage.readSecure(id)!!.fileId!!
            assertFalse(
                storage.replaceActiveContentAndLock(
                    id, "$scenario-old.enc", expected, "new.enc",
                    ByteArray(16) { 4 }, ByteArray(40) { 5 }, ByteArray(528) { 6 }
                )
            )
            assertEquals("$scenario-old.enc", storage.getIncludingHidden(id)!!.bodyFile)
            expected.fill(0)
        }
        val pendingFile = File(dir(), "unactivated-pending.db")
        val pendingStorage = SqliteClipStorage(pendingFile)
        val pendingFileId = ByteArray(16) { 2 }
        val pendingId = pendingStorage.reserveCreate(10L, pendingFileId, "pending.enc", false)
        assertFalse(
            pendingStorage.replaceActiveContentAndLock(
                pendingId, "pending.enc", pendingFileId, "new.enc",
                ByteArray(16) { 4 }, ByteArray(40) { 5 }, ByteArray(528) { 6 }
            )
        )
    }

    @Test
    fun anOuterSqliteRollbackRestoresAllOldLockColumnsTogether() {
        val file = File(dir(), "lock-rollback.db")
        val storage = SqliteClipStorage(file)
        val oldFileId = ByteArray(16) { 4 }
        val id = storage.reserveCreate(10L, oldFileId, "rollback-old.enc", false)
        val oldBlob = ByteArray(40) { 3 }
        assertTrue(storage.activateCreate(id, oldBlob, null))
        val newFileId = ByteArray(16) { 5 }
        val newBlob = ByteArray(48) { 6 }
        val wrap = ByteArray(528) { 7 }

        try {
            storage.inTransaction {
                assertTrue(
                    storage.replaceActiveContentAndLockWithPreview(
                        id, "rollback-old.enc", oldFileId, "rollback-new.enc", newFileId,
                        newBlob, wrap, ByteArray(70) { 8 }, 90L
                    )
                )
                throw IllegalStateException("force outer rollback")
            }
            fail("the surrounding transaction should throw")
        } catch (_: IllegalStateException) {
            // expected
        }

        val after = storage.get(id)!!
        val secure = storage.readSecure(id)!!
        assertEquals("rollback-old.enc", after.bodyFile)
        assertFalse(after.locked)
        assertTrue(oldFileId.contentEquals(secure.fileId))
        assertTrue(oldBlob.contentEquals(secure.metaBlob))
        assertNull(secure.dekWrap)
        secure.fileId?.fill(0)
        secure.metaBlob?.fill(0)
    }

    // ---------------- المستودع المشفر فوق SQLite الفعلي ----------------

    private class SoftDevice : EnvelopeCipher {
        private val key = ByteArray(32).also { SecureRandom().nextBytes(it) }
        override fun seal(aad: ByteArray, plain: ByteArray) = AesGcmEnvelopeCipher(key).seal(aad, plain)
        override fun open(aad: ByteArray, sealed: ByteArray) = AesGcmEnvelopeCipher(key).open(aad, sealed)
    }

    private fun session(root: File): VaultSession = VaultCore(
        FileVaultStore(File(root, "vault.bin")),
        KeystoreHmacKey(pepperAlias, VaultError.PEPPER_MISSING),
        PinAttemptGuard(FileAttemptStorage(File(root, "attempts.bin")), KeystoreHmacKey(attemptsAlias, VaultError.KEY_MISSING)),
        random,
        100_000
    ).setup("123456".toCharArray(), SoftDevice())

    private class Env(val root: File, val session: VaultSession, val random: SecureRandom) {
        var now = System.currentTimeMillis()
        val dbFile = File(root, "clips.db")
        val storage = SqliteClipStorage(dbFile)
        val legacyBodies = ClipBodyFiles(root)
        val enc = EncryptedBodyFiles(root)
        private val vaultGuard = object : ClipVaultAccessGuard {
            private val guardLock = Any()
            private val epoch = 1L

            override fun capture(session: VaultSession?): VaultSessionAccessToken = synchronized(guardLock) {
                val expected = session
                    ?: throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NO_SESSION)
                if (expected !== this@Env.session || !expected.isOpen) {
                    throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NO_SESSION)
                }
                VaultSessionAccessToken(epoch, expected.accessIdentity)
            }

            override fun matches(token: VaultSessionAccessToken): Boolean? = synchronized(guardLock) {
                epoch == token.epoch &&
                    this@Env.session.isOpen &&
                    token.sessionIdentity === this@Env.session.accessIdentity
            }

            override fun <T> withCurrent(
                token: VaultSessionAccessToken,
                requireOpenSession: Boolean,
                block: () -> T
            ): T = synchronized(guardLock) {
                if (matches(token) != true) {
                    throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NO_SESSION)
                }
                if (requireOpenSession) this@Env.session.withOpen(block) else block()
            }
        }
        val authority = ClipAccessAuthority({ now }, vaultGuard, storage)
        val hasher = ClipHasher(ByteArray(32) { 3 })
        val legacyRepo = ClipRepository(storage, legacyBodies, { hasher.hash(it) }, { now }, authority, enc)

        fun secure(hook: StepHook = StepHook.NONE) = SecureClipRepository(
            storage, storage, legacyBodies, enc, authority, { hasher.hash(it) }, { now }, random, hook
        )
    }

    private data class PreparedUnlock(val id: Long, val pinWrapKey: ByteArray)

    private data class UnlockSnapshot(
        val meta: ClipMeta,
        val secure: SecureRow,
        val bodyDigest: ByteArray,
        val finalFiles: Set<String>
    )

    private fun prepareLockedClip(env: Env, text: String): PreparedUnlock {
        val repository = env.secure()
        val saved = repository.createClip(text, env.session)
        assertTrue("clip creation must succeed before lock", saved is SecureSaveResult.Saved)
        val id = (saved as SecureSaveResult.Saved).id
        val ticket = repository.beginAuthorizedOperation(
            id, ClipAccessOperation.EDIT, env.session
        ) as ClipOperationStart.Issued

        val dek = ByteArray(32).also { random.nextBytes(it) }
        val pinWrapKey = ByteArray(32).also { random.nextBytes(it) }
        val wrap = ClipDekEnvelope.create(
            dek,
            pinWrapKey,
            KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair().public,
            env.session.vaultId,
            id
        )
        try {
            assertTrue(
                "the setup lock transition must succeed",
                repository.lockActiveClip(id, env.session, ticket.context, LockMaterial(dek, wrap))
            )
        } finally {
            dek.fill(0)
            wrap.fill(0)
        }
        return PreparedUnlock(id, pinWrapKey)
    }

    private fun bodyDigest(root: File, bodyFile: String): ByteArray {
        val file = File(File(root, "enc"), bodyFile)
        check(file.isFile) { "expected body file to exist: $bodyFile" }
        return java.security.MessageDigest.getInstance("SHA-256").digest(file.readBytes())
    }

    private fun finalBodyNames(root: File): Set<String> =
        File(root, "enc").listFiles()?.filter { it.isFile }?.map { it.name }?.toSet() ?: emptySet()

    private fun copySecureRow(row: SecureRow): SecureRow =
        SecureRow(
            row.fileId?.copyOf(),
            row.metaBlob?.copyOf(),
            row.dekWrap?.copyOf(),
            row.previewBlob?.copyOf()
        )

    private fun wipeSecureRow(row: SecureRow) {
        row.fileId?.fill(0)
        row.metaBlob?.fill(0)
        row.dekWrap?.fill(0)
        row.previewBlob?.fill(0)
    }

    private fun snapshotUnlockState(env: Env, id: Long): UnlockSnapshot {
        val meta = env.storage.get(id)!!.copy()
        val rawSecure = env.storage.readSecure(id)!!
        val secure = copySecureRow(rawSecure)
        wipeSecureRow(rawSecure)
        return UnlockSnapshot(
            meta,
            secure,
            bodyDigest(env.root, meta.bodyFile),
            finalBodyNames(env.root)
        )
    }

    private fun assertSecureRowEquals(expected: SecureRow, actual: SecureRow) {
        fun same(left: ByteArray?, right: ByteArray?): Boolean =
            if (left == null) right == null else right != null && left.contentEquals(right)
        assertTrue("file_id changed", same(expected.fileId, actual.fileId))
        assertTrue("meta_blob changed", same(expected.metaBlob, actual.metaBlob))
        assertTrue("dek_wrap changed", same(expected.dekWrap, actual.dekWrap))
        assertTrue("preview_blob changed", same(expected.previewBlob, actual.previewBlob))
    }

    private fun assertUnlockStateUnchanged(env: Env, id: Long, expected: UnlockSnapshot) {
        assertEquals("the complete ClipMeta row must remain unchanged", expected.meta, env.storage.get(id))
        val actual = env.storage.readSecure(id)!!
        try {
            assertSecureRowEquals(expected.secure, actual)
        } finally {
            wipeSecureRow(actual)
        }
        assertTrue(
            "the original encrypted body bytes must remain unchanged",
            expected.bodyDigest.contentEquals(bodyDigest(env.root, expected.meta.bodyFile))
        )
        assertEquals("no new final body file may remain", expected.finalFiles, finalBodyNames(env.root))
        assertTrue(
            "temporary body files must be removed",
            File(env.root, "enc_tmp").listFiles().isNullOrEmpty()
        )
    }

    private fun assertUnlockBodyAccessDenied(
        repository: SecureClipRepository,
        id: Long,
        session: VaultSession,
        expectedReason: ClipAccessDeniedException.Reason
    ) {
        try {
            repository.readText(id, session)
            fail("a failed unlock must not grant body access")
        } catch (error: ClipAccessDeniedException) {
            assertEquals(expectedReason, error.reason)
        }
    }

    private fun wipeUnlockSnapshot(snapshot: UnlockSnapshot) {
        wipeSecureRow(snapshot.secure)
        snapshot.bodyDigest.fill(0)
    }

    private fun dbBytes(file: File): ByteArray {
        val parts = listOf(file, File(file.path + "-journal"), File(file.path + "-wal"))

        return parts.filter { it.isFile }.map { it.readBytes() }.fold(ByteArray(0)) { a, b -> a + b }
    }

    private fun contains(hay: ByteArray, text: String): Boolean {
        val n = text.toByteArray(Charsets.UTF_8)

        outer@ for (i in 0..hay.size - n.size) {
            for (j in n.indices) {
                if (hay[i + j] != n[j]) continue@outer
            }

            return true
        }

        return false
    }

    @Test
    fun anEncryptedClipLeavesNoPlaintextInTheDatabaseFileOrBodiesAndRoundTrips() {
        val root = dir()
        val env = Env(root, session(root), random)
        val marker = "MARKER-REAL-SQLITE-991"
        val text = "$marker نص حساس\nline 2"
        val result = env.secure().createClip(text, env.session)

        assertTrue(result is SecureSaveResult.Saved)

        val id = (result as SecureSaveResult.Saved).id

        assertEquals(text, env.secure().readText(id, env.session))
        assertEquals(1, env.secure().list(env.session).size)
        assertFalse(contains(dbBytes(env.dbFile), marker))
        assertFalse(root.walkTopDown().filter { it.isFile && it.name != "vault.bin" }.any { contains(it.readBytes(), marker) })
        assertEquals(StorageState.ACTIVE, env.storage.get(id)!!.storageState)
    }

    private class CrashError : Error("simulated crash")

    @Test
    fun anInterruptedCreateOnRealSqliteIsCompletedByReconcileWithTheSession() {
        val root = dir()
        val env = Env(root, session(root), random)

        // انقطاع محاكى بـError مخصص كي لا يلتقطه التنظيف العادي (catch Exception).
        val crash = StepHook { p -> if (p == SecurePoints.AFTER_COMMIT) throw CrashError() }

        var crashed = false

        try {
            env.secure(crash).createClip("recover me على SQLite", env.session)
        } catch (e: CrashError) {
            crashed = true
        }

        assertTrue("the simulated crash must have happened", crashed)
        assertEquals(0, env.storage.all().size)
        assertEquals(1, env.storage.allIncludingHidden().size)

        env.now += 120_000L

        val report = env.secure().reconcile(env.session)!!
        val id = env.storage.all().single().id

        assertEquals(listOf(id), report.activated)
        assertEquals("recover me على SQLite", env.secure().readText(id, env.session))
    }

    @Test
    fun aMigrationOnRealSqliteMovesAClipAndAFailedVerificationKeepsTheLegacySource() {
        val root = dir()
        val env = Env(root, session(root), random)
        val text = "legacy text قديم"
        val id = (env.legacyRepo.save(text) as SaveResult.Saved).id

        val failing = env.secure(StepHook { p ->
            if (p == SecurePoints.MIG_AFTER_COMMIT) {
                val f = File(root, "enc").listFiles()!!.single()
                val b = f.readBytes()
                b[b.size - 4] = (b[b.size - 4].toInt() xor 1).toByte()
                f.writeBytes(b)
            }
        })

        assertEquals(MigrateResult.Failed, failing.migrateOne(id, env.session))
        assertEquals(StorageState.LEGACY_PLAINTEXT, env.storage.get(id)!!.storageState)
        assertEquals(text, env.legacyRepo.readText(id))
        assertEquals(0, File(root, "enc").listFiles()!!.size)

        assertEquals(MigrateResult.Migrated, env.secure().migrateOne(id, env.session))
        assertEquals(StorageState.ACTIVE, env.storage.get(id)!!.storageState)
        assertEquals(text, env.secure().readText(id, env.session))
    }

    @Test
    fun keylessReconcileOnRealSqliteNeverDeletesActiveOrLegacyData() {
        val root = dir()
        val env = Env(root, session(root), random)
        val activeId = (env.secure().createClip("active one", env.session) as SecureSaveResult.Saved).id
        val legacyId = (env.legacyRepo.save("legacy one") as SaveResult.Saved).id

        env.now += 10_000_000L
        env.legacyRepo.reconcile()

        assertNotNull(env.storage.get(activeId))
        assertNotNull(env.storage.get(legacyId))
        assertEquals("active one", env.secure().readText(activeId, env.session))
        assertEquals("legacy one", env.legacyRepo.readText(legacyId))
    }

    @Test
    fun aLockedClipOnRealSqliteShowsOnlyEncryptedPreviewAndNeverGrantsBodyRead() {
        val root = dir()
        val env = Env(root, session(root), random)
        val dek = ByteArray(32).also { random.nextBytes(it) }
        val id = (env.secure().createClip(
            "locked real", env.session, LockMaterial(dek, ByteArray(60) { 2 })
        ) as SecureSaveResult.Saved).id

        try {
            val meta = env.storage.get(id)!!
            val row = env.storage.readSecure(id)!!
            assertTrue(meta.locked)
            assertNotNull(row.previewBlob)
            assertTrue(row.previewBlob!!.isNotEmpty())
            assertFalse(contains(dbBytes(env.dbFile), "locked real"))

            val view = env.secure().list(env.session).first { it.meta.id == id }
            assertEquals(SecureClipView.Status.VISIBLE, view.status)
            assertEquals("locked real", view.content?.preview)
            assertEquals(0, view.content?.lineCount)
            assertEquals(0L, view.content?.byteCount)
            try {
                env.secure().readText(id, env.session)
                fail("an encrypted preview projection must never grant body access")
            } catch (e: ClipAccessDeniedException) {
                assertEquals(ClipAccessDeniedException.Reason.NO_GRANT, e.reason)
            }

            assertNull(env.legacyRepo.readText(id))
            assertFalse(env.legacyRepo.setPinned(id, true))
            env.session.close()
            val hidden = env.secure().list(null).first { it.meta.id == id }
            assertNull(hidden.content)
            row.fileId?.fill(0); row.metaBlob?.fill(0); row.dekWrap?.fill(0); row.previewBlob?.fill(0)
        } finally {
            dek.fill(0)
        }
    }

    @Test
    fun secureRepositoryUnlockOnRealSqliteReencryptsTheCompleteClipAndRecordsRecency() {
        val root = dir()
        val env = Env(root, session(root), random)
        val prepared = prepareLockedClip(env, "complete sqlite unlock\nسطر ثان")
        val repository = env.secure()
        val before = snapshotUnlockState(env, prepared.id)
        val unlockContext = repository.beginUnlockContext(prepared.id, env.session)
            ?: throw AssertionError("locked ACTIVE row must issue an unlock context")
        val vaultId = env.session.vaultId.copyOf()

        try {
            assertTrue(
                repository.unlockClip(prepared.id, unlockContext, env.session, vaultId, prepared.pinWrapKey)
            )

            val unlocked = env.storage.get(prepared.id)!!
            val secure = env.storage.readSecure(prepared.id)!!
            try {
                assertFalse(unlocked.locked)
                assertEquals(ClipAction.UNLOCK, unlocked.lastAction)
                assertTrue("UNLOCK must advance the recency stamp", unlocked.lastActionAt > before.meta.lastActionAt)
                assertEquals(StorageState.ACTIVE, unlocked.storageState)
                assertEquals(PendingKind.NONE, unlocked.pendingKind)
                assertTrue(unlocked.bodyFile != before.meta.bodyFile)
                assertTrue(secure.fileId != null && !before.secure.fileId!!.contentEquals(secure.fileId!!))
                assertNull(secure.dekWrap)
                assertNotNull(secure.previewBlob)
                assertEquals("complete sqlite unlock\nسطر ثان", repository.readText(prepared.id, env.session))
                assertFalse("old body is deleted only after SQLite commits", env.enc.exists(before.meta.bodyFile))
                assertEquals(setOf(unlocked.bodyFile), finalBodyNames(root))
                assertTrue(File(root, "enc_tmp").listFiles().isNullOrEmpty())
            } finally {
                wipeSecureRow(secure)
            }
        } finally {
            vaultId.fill(0)
            prepared.pinWrapKey.fill(0)
            wipeUnlockSnapshot(before)
        }
    }

    @Test
    fun secureRepositoryUnlockFailureBoundariesPreserveEveryRealSqliteValueAndFile() {
        val root = dir()
        val env = Env(root, session(root), random)
        val prepared = prepareLockedClip(env, "sqlite unlock failure marker")
        val before = snapshotUnlockState(env, prepared.id)
        val failurePoints = listOf(
            SecurePoints.UNLOCK_AFTER_TEMP_WRITE,
            SecurePoints.UNLOCK_AFTER_COMMIT,
            SecurePoints.UNLOCK_AFTER_VERIFY
        )

        try {
            for (failurePoint in failurePoints) {
                val repository = env.secure(
                    StepHook { reached ->
                        if (reached == failurePoint) throw IllegalStateException("injected $failurePoint")
                    }
                )
                val unlockContext = repository.beginUnlockContext(prepared.id, env.session)
                    ?: throw AssertionError("locked row must issue a fresh context for $failurePoint")
                val vaultId = env.session.vaultId.copyOf()
                try {
                    assertFalse(
                        "injected failure at $failurePoint must reject the transition",
                        repository.unlockClip(prepared.id, unlockContext, env.session, vaultId, prepared.pinWrapKey)
                    )
                } finally {
                    vaultId.fill(0)
                }

                assertUnlockStateUnchanged(env, prepared.id, before)
                assertUnlockBodyAccessDenied(
                    repository, prepared.id, env.session, ClipAccessDeniedException.Reason.NO_GRANT
                )
            }
        } finally {
            prepared.pinWrapKey.fill(0)
            wipeUnlockSnapshot(before)
        }
    }

    @Test
    fun closingTheVaultSessionAtTheUnlockCommitBarrierRejectsBeforeSqliteReplacement() {
        val root = dir()
        val env = Env(root, session(root), random)
        val prepared = prepareLockedClip(env, "sqlite unlock session race")
        val before = snapshotUnlockState(env, prepared.id)
        val reached = CountDownLatch(1)
        val release = CountDownLatch(1)
        val failure = AtomicReference<Throwable?>(null)
        val result = AtomicReference<Boolean?>(null)
        val repository = env.secure(
            StepHook { point ->
                if (point == SecurePoints.UNLOCK_AFTER_VERIFY) {
                    reached.countDown()
                    if (!release.await(10, TimeUnit.SECONDS)) {
                        throw AssertionError("unlock commit barrier timed out")
                    }
                }
            }
        )
        val unlockContext = repository.beginUnlockContext(prepared.id, env.session)
            ?: throw AssertionError("locked row must issue an unlock context")
        val vaultId = env.session.vaultId.copyOf()
        val worker = Thread({
            try {
                result.set(repository.unlockClip(prepared.id, unlockContext, env.session, vaultId, prepared.pinWrapKey))
            } catch (error: Throwable) {
                failure.set(error)
            }
        }, "sqlite-unlock-session-race")

        try {
            worker.start()
            assertTrue("unlock must reach the pre-SQLite barrier", reached.await(10, TimeUnit.SECONDS))
            env.session.close()
        } finally {
            release.countDown()
            worker.join(10_000L)
            vaultId.fill(0)
        }

        assertFalse("unlock worker must terminate", worker.isAlive)
        failure.get()?.let { throw AssertionError("unlock race worker failed", it) }
        assertEquals(false, result.get())
        assertUnlockStateUnchanged(env, prepared.id, before)
        assertUnlockBodyAccessDenied(
            repository, prepared.id, env.session, ClipAccessDeniedException.Reason.NO_SESSION
        )
        prepared.pinWrapKey.fill(0)
        wipeUnlockSnapshot(before)
    }

    @Test
    fun aRowChangeAtTheUnlockCommitBarrierRejectsBeforeSqliteReplacement() {
        val root = dir()
        val env = Env(root, session(root), random)
        val prepared = prepareLockedClip(env, "sqlite unlock row race")
        val before = snapshotUnlockState(env, prepared.id)
        val reached = CountDownLatch(1)
        val release = CountDownLatch(1)
        val failure = AtomicReference<Throwable?>(null)
        val result = AtomicReference<Boolean?>(null)
        val repository = env.secure(
            StepHook { point ->
                if (point == SecurePoints.UNLOCK_AFTER_VERIFY) {
                    reached.countDown()
                    if (!release.await(10, TimeUnit.SECONDS)) {
                        throw AssertionError("unlock row-change barrier timed out")
                    }
                }
            }
        )
        val unlockContext = repository.beginUnlockContext(prepared.id, env.session)
            ?: throw AssertionError("locked row must issue an unlock context")
        val vaultId = env.session.vaultId.copyOf()
        val worker = Thread({
            try {
                result.set(repository.unlockClip(prepared.id, unlockContext, env.session, vaultId, prepared.pinWrapKey))
            } catch (error: Throwable) {
                failure.set(error)
            }
        }, "sqlite-unlock-row-race")

        try {
            worker.start()
            assertTrue("unlock must reach the pre-SQLite barrier", reached.await(10, TimeUnit.SECONDS))
            env.storage.setPinned(prepared.id, true, 17)
        } finally {
            release.countDown()
            worker.join(10_000L)
            vaultId.fill(0)
        }

        assertFalse("unlock worker must terminate", worker.isAlive)
        failure.get()?.let { throw AssertionError("unlock row-race worker failed", it) }
        assertEquals(false, result.get())
        val expectedAfterConcurrentMutation = before.meta.copy(pinned = true, pinPos = 17)
        assertEquals(expectedAfterConcurrentMutation, env.storage.get(prepared.id))
        val currentSecure = env.storage.readSecure(prepared.id)!!
        try {
            assertSecureRowEquals(before.secure, currentSecure)
        } finally {
            wipeSecureRow(currentSecure)
        }
        assertTrue(
            "the old body must remain byte-for-byte unchanged",
            before.bodyDigest.contentEquals(bodyDigest(root, before.meta.bodyFile))
        )
        assertEquals(before.finalFiles, finalBodyNames(root))
        assertTrue(File(root, "enc_tmp").listFiles().isNullOrEmpty())
        assertUnlockBodyAccessDenied(
            repository, prepared.id, env.session, ClipAccessDeniedException.Reason.NO_GRANT
        )
        prepared.pinWrapKey.fill(0)
        wipeUnlockSnapshot(before)
    }

    @Test
    fun rotationJournalPersistsEncryptedItemsAndAtomicallyPromotesAllActiveLockedRows() {
        val root = dir()
        val env = Env(root, session(root), random)
        val secure = env.secure()
        val oldWraps = LinkedHashMap<Long, ByteArray>()
        val newWraps = LinkedHashMap<Long, ByteArray>()

        repeat(3) { index ->
            val dek = ByteArray(32).also(random::nextBytes)
            val oldWrap = ByteArray(528) { (index + 1).toByte() }
            val id = (secure.createClip("locked-$index", env.session, LockMaterial(dek, oldWrap)) as SecureSaveResult.Saved).id
            oldWraps[id] = oldWrap.copyOf()
            newWraps[id] = ByteArray(528) { (index + 11).toByte() }
        }

        val rows = env.storage.lockedActiveRowsForRotation()
        assertEquals(3, rows.size)
        val journal = ClipDekRotationRecord(
            ClipDekPinRotationCoordinator.PREPARING,
            "a".repeat(64),
            "b".repeat(64),
            rows.size
        )
        env.storage.beginDekRotation(journal)

        for (row in rows) {
            val oldWrap = env.storage.readSecureForRotation(row.id)!!.dekWrap!!
            env.storage.insertDekRotationItem(
                ClipDekRotationItem(
                    row.id,
                    ClipDekPinRotationCoordinator.sha256Hex(oldWrap),
                    newWraps.getValue(row.id)
                )
            )
            oldWrap.fill(0)
        }

        env.storage.markDekRotationReady()
        assertEquals(ClipDekPinRotationCoordinator.READY, env.storage.readDekRotationRecord()!!.state)
        assertEquals(3, env.storage.readDekRotationItems().size)

        env.storage.commitDekRotationAtomically()

        assertNull(env.storage.readDekRotationRecord())
        assertTrue(env.storage.readDekRotationItems().isEmpty())
        for ((id, expected) in newWraps) {
            assertTrue(expected.contentEquals(env.storage.readSecureForRotation(id)!!.dekWrap))
        }
    }

    @Test
    fun failedAtomicRotationCommitRollsBackEveryClipAndKeepsReadyJournal() {
        val root = dir()
        val env = Env(root, session(root), random)
        val secure = env.secure()
        val ids = ArrayList<Long>()
        val oldWraps = LinkedHashMap<Long, ByteArray>()

        repeat(2) { index ->
            val dek = ByteArray(32).also(random::nextBytes)
            val oldWrap = ByteArray(528) { (index + 1).toByte() }
            val id = (secure.createClip("atomic-$index", env.session, LockMaterial(dek, oldWrap)) as SecureSaveResult.Saved).id
            ids.add(id)
            oldWraps[id] = oldWrap
        }

        env.storage.beginDekRotation(
            ClipDekRotationRecord(
                ClipDekPinRotationCoordinator.PREPARING,
                "c".repeat(64),
                "d".repeat(64),
                2
            )
        )
        for ((index, id) in ids.withIndex()) {
            val old = oldWraps.getValue(id)
            env.storage.insertDekRotationItem(
                ClipDekRotationItem(
                    id,
                    if (index == 0) ClipDekPinRotationCoordinator.sha256Hex(old) else "0".repeat(64),
                    ByteArray(528) { (index + 20).toByte() }
                )
            )
        }
        env.storage.markDekRotationReady()

        try {
            env.storage.commitDekRotationAtomically()
            fail("source-wrap mismatch must abort the complete SQLite transaction")
        } catch (_: IllegalStateException) {
            // Expected: SQLite rolls back the first row update after the second row fails validation.
        }

        assertEquals(ClipDekPinRotationCoordinator.READY, env.storage.readDekRotationRecord()!!.state)
        for ((id, old) in oldWraps) {
            assertTrue(old.contentEquals(env.storage.readSecureForRotation(id)!!.dekWrap))
        }
    }
}
