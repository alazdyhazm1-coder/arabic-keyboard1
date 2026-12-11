package com.arabicsmart.keyboard.clip

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith

/** تحقق على SQLite Android الفعلي من secure_delete وjournal_mode وVACUUM خارج المعاملة. */
@RunWith(AndroidJUnit4::class)
class SqliteClipMigrationMaintenanceInstrumentedTest {

    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val testDirectories = ArrayList<File>()

    @After
    fun cleanUp() {
        testDirectories.forEach { it.deleteRecursively() }
        testDirectories.clear()
    }

    private fun newStorage(): Pair<File, SqliteClipStorage> {
        val dir = File(context.cacheDir, "b2-3-maintenance-${System.nanoTime()}").also {
            it.mkdirs()
            testDirectories.add(it)
        }
        val file = File(dir, "clips.db")
        return file to SqliteClipStorage(file)
    }

    @Test
    fun prepareEnablesAndVerifiesSecureDeleteWithoutChangingJournalMode() {
        val (_, storage) = newStorage()

        val state = storage.prepareForLegacyMigration()

        assertNotNull(state)
        assertTrue(state!!.secureDeleteEnabled)
        assertTrue(state.safeForMigration)

        val report = storage.compactAfterMigration()
        assertNotNull(report)
        assertTrue(report!!.secureDeleteEnabled)
        assertEquals(state.journalMode, report.journalMode)
        assertTrue(report.vacuumAttempted)
        assertTrue(report.vacuumSucceeded)
        if (state.journalMode == "wal") {
            assertEquals(true, report.checkpointBeforeSucceeded)
            assertEquals(true, report.checkpointAfterSucceeded)
        }
        assertFalse(report.blockedByTransaction)
    }

    @Test
    fun vacuumIsNotAttemptedInsideAnOpenTransaction() {
        val (_, storage) = newStorage()
        assertTrue(storage.prepareForLegacyMigration()!!.secureDeleteEnabled)

        val report = storage.inTransaction {
            storage.compactAfterMigration()
        }

        assertNotNull(report)
        assertTrue(report!!.blockedByTransaction)
        assertFalse(report.vacuumAttempted)
        assertFalse(report.vacuumSucceeded)
    }
}
