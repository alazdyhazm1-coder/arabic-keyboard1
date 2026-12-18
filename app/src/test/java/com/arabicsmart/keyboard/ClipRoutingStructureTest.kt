package com.arabicsmart.keyboard

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 8.2-B2-2 — حدود الربط (فحوص نصية على الكود بعد إزالة التعليقات): لا مسارات جانبية تتجاوز الموجّه. */
class ClipRoutingStructureTest {

    private val root = "src/main/java/com/arabicsmart/keyboard/keyboard/"

    private fun read(path: String): String = File(root + path).readText(Charsets.UTF_8)

    private fun code(path: String): String = stripComments(read(path))

    private fun stripComments(source: String): String {
        val out = StringBuilder(source.length)
        var i = 0
        var depth = 0

        while (i < source.length) {
            val c = source[i]
            val next = if (i + 1 < source.length) source[i + 1] else '\u0000'

            if (depth > 0) {
                if (c == '/' && next == '*') {
                    depth++
                    i += 2
                } else if (c == '*' && next == '/') {
                    depth--
                    i += 2
                } else {
                    i++
                }
            } else if (c == '/' && next == '*') {
                depth = 1
                i += 2
            } else if (c == '/' && next == '/') {
                while (i < source.length && source[i] != '\n') i++
            } else if (c == '"' || c == '\'') {
                out.append(c)
                i++
                while (i < source.length && source[i] != c) {
                    if (source[i] == '\\' && i + 1 < source.length) {
                        out.append(source[i])
                        i++
                    }
                    out.append(source[i])
                    i++
                }
                if (i < source.length) {
                    out.append(c)
                    i++
                }
            } else {
                out.append(c)
                i++
            }
        }
        return out.toString()
    }

    private val repositoryNames = listOf("ClipRepository", "SecureClipRepository", "ClipBodyFiles", "EncryptedBodyFiles")

    @Test
    fun noActivityServiceOrPanelTouchesARepositoryDirectly() {
        val callers = listOf(
            "ime/ArabicImeService.kt",
            "settings/ClipEditActivity.kt",
            "settings/SettingsActivity.kt",
            "settings/ProtectionActivity.kt",
            "clip/ClipboardPanel.kt",
            "clip/ClipViewerPanel.kt",
            "clip/ClipShareEngine.kt",
            "clip/ClipEditSession.kt",
            "clip/ClipCapture.kt",
            "clip/CaptureFlow.kt",
            "clip/ClipManager.kt"
        )
        for (path in callers) {
            val text = code(path)
            for (name in repositoryNames) assertFalse("$path references $name", text.contains(name))
        }
    }

    @Test
    fun theManagerRunsEveryOperationThroughTheRouterOnItsSingleExecutor() {
        val manager = code("clip/ClipManager.kt")
        assertTrue(manager.contains("fun <T> run(work: (ClipOperations) -> T"))
        assertTrue(manager.contains("fun <T> runWithDenial("))
        assertTrue(manager.contains("onVaultStateChanged = {"))
        assertTrue(manager.contains("requestMaintenance()"))
        assertTrue(manager.contains("fun addVaultLockListener(listener: () -> Unit)"))
        assertEquals(1, Regex("Executors\\.newSingleThreadExecutor").findAll(manager).count())
        assertTrue(manager.contains("ClipMigrationBatchRunner.run(current)"))
        assertTrue(manager.contains("maintenanceQueued"))
        assertFalse(manager.contains("SqliteClipStorage"))
        assertFalse(manager.contains("VaultManager"))
        assertFalse(manager.contains("Log."))
        val run = manager.substring(manager.indexOf("fun <T> run("), manager.indexOf("fun recordAction"))
        assertTrue(run.contains("executor.execute"))
        assertTrue(run.indexOf("executor.execute") < run.indexOf("operations()"))
    }

    @Test
    fun theRouterIsBuiltOnlyInTheFactoryAndItsInputsAreTheSingleDatabase() {
        val factory = code("clip/ClipRouterFactory.kt")
        assertTrue(factory.contains("ClipOperationRouter("))
        assertEquals(1, Regex("SqliteClipStorage\\(").findAll(factory).count())
        assertTrue(factory.contains("vault.exists()"))
        assertTrue(factory.contains("vault.currentSession()"))
        for (path in listOf("ime/ArabicImeService.kt", "settings/ClipEditActivity.kt", "clip/ClipManager.kt", "clip/ClipboardPanel.kt")) {
            assertFalse(path, code(path).contains("ClipOperationRouter("))
        }
    }

    @Test
    fun theRouterDecidesFromStorageStateAndTheVaultNotFromThePinToggle() {
        val router = code("clip/ClipOperationRouter.kt")
        assertTrue(router.contains("gate.encryptionStarted()"))
        assertTrue(router.contains("gate.session()"))
        assertFalse(router.contains("ClipSettings"))
        assertFalse(router.contains("settings."))
        assertFalse(router.contains("Log."))
        assertTrue(router.contains("secure.createClip("))
        assertTrue(router.contains("secure.migrateOne("))
        assertTrue(router.contains("StorageState.PENDING"))
    }

    @Test
    fun legacyRepositoryAllowsOnlyLegacyBodiesAndRejectsEncryptedOrPendingRows() {
        val repo = code("clip/ClipRepository.kt")
        val updateStart = repo.indexOf("fun updateText")
        assertTrue("updateText must exist", updateStart >= 0)
        val updateEnd = repo.indexOf("\n    fun ", updateStart + 1).let { if (it < 0) repo.length else it }
        val updateBody = repo.substring(updateStart, updateEnd)
        assertTrue("updateText must reject ACTIVE rows", updateBody.contains("isEncrypted(meta)"))

        for (fn in listOf("fun readText", "fun openBody")) {
            val start = repo.indexOf(fn)
            assertTrue("$fn must exist", start >= 0)
            val end = repo.indexOf("\n    fun ", start + fn.length).let { if (it < 0) repo.length else it }
            val body = repo.substring(start, end)
            assertTrue("$fn must allow only LEGACY_PLAINTEXT", body.contains("meta.storageState != StorageState.LEGACY_PLAINTEXT"))
            assertTrue("$fn must explicitly reject PENDING", body.contains("StorageState.PENDING"))
        }
    }

    @Test
    fun nothingForbiddenWasAddedByThisBatch() {
        val manifest = File("src/main/AndroidManifest.xml").readText(Charsets.UTF_8)
        assertFalse(manifest.contains("INTERNET"))
        assertFalse(manifest.contains("READ_MEDIA"))
        assertFalse(manifest.contains("READ_EXTERNAL_STORAGE"))
        for (path in listOf("clip/ClipOperationRouter.kt", "clip/ClipOperations.kt", "clip/ClipRouterFactory.kt", "clip/SecureClipRepository.kt")) {
            val text = code(path)
            assertFalse(path, text.contains("MediaStore"))
            assertFalse(path, text.contains("ContentObserver"))
            assertFalse(path, text.contains("primaryClip"))
            assertFalse(path, text.contains("ClipboardManager"))
            assertFalse(path, Regex("\\bLog\\.").containsMatchIn(text))
        }
    }
}
