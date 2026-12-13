package com.arabicsmart.keyboard.clip

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ClipDraftPathsInstrumentedTest {
    @Test
    fun allDraftDirectoriesAreInsideTheNoBackupClipRoot() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = ClipPaths.root(context).canonicalFile
        val legacy = File(root, "drafts")
        val encrypted = File(root, "drafts_enc")
        val temporary = File(root, "drafts_enc_tmp")

        legacy.mkdirs()
        EncryptedClipDraftStore(root)

        assertTrue(ClipPaths.isInside(context.noBackupFilesDir, root))
        assertTrue(ClipPaths.isInside(root, legacy))
        assertTrue(ClipPaths.isInside(root, encrypted))
        assertTrue(ClipPaths.isInside(root, temporary))
        assertTrue(legacy.isDirectory)
        assertTrue(encrypted.isDirectory)
        assertTrue(temporary.isDirectory)
    }
}
