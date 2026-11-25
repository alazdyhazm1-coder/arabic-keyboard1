package com.arabicsmart.keyboard

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * فحوص ثابتة لإعدادات FileProvider وصلاحيات المشاركة من ملفات المصدر نفسها
 * (لا تشغّل Android؛ التحقق التشغيلي على الهاتف).
 */
class ShareConfigTest {

    private fun read(path: String): String = File(path).readText(Charsets.UTF_8)

    private val manifest get() = read("src/main/AndroidManifest.xml")
    private val paths get() = read("src/main/res/xml/share_paths.xml")

    private val intents get() =
        read("src/main/java/com/arabicsmart/keyboard/keyboard/clip/ShareIntents.kt")

    private fun providerBlock(): String {
        val match = Regex("<provider[\\s\\S]*?</provider>").find(manifest)
        assertTrue("provider block missing", match != null)
        return match!!.value
    }

    @Test
    fun exactlyOneProviderAndItIsAndroidxFileProvider() {
        assertEquals(1, Regex("<provider").findAll(manifest).count())
        assertTrue(providerBlock().contains("androidx.core.content.FileProvider"))
    }

    @Test
    fun providerIsNotExportedAndGrantsUriPermissions() {
        val block = providerBlock()

        assertTrue(block.contains("android:exported=\"false\""))
        assertTrue(block.contains("android:grantUriPermissions=\"true\""))
        assertTrue(block.contains("\${applicationId}.fileprovider"))
        assertTrue(block.contains("android.support.FILE_PROVIDER_PATHS"))
        assertTrue(block.contains("@xml/share_paths"))
    }

    @Test
    fun authoritySuffixInCodeMatchesManifest() {
        assertTrue(intents.contains("const val AUTHORITY_SUFFIX = \".fileprovider\""))
    }

    @Test
    fun pathsAreLimitedToCacheShareOnly() {
        assertEquals(1, Regex("<cache-path").findAll(paths).count())
        assertTrue(paths.contains("path=\"share/\""))
        assertFalse(paths.contains("<root-path"))
        assertFalse(paths.contains("<external"))
        assertFalse(paths.contains("<files-path"))
        assertFalse(paths.contains("<cache-path name=\"all\""))
        assertEquals(1, Regex("\\spath=\"").findAll(paths).count())
    }

    @Test
    fun noInternetOrStoragePermissionsAreDeclared() {
        assertFalse(manifest.contains("android.permission.INTERNET"))
        assertFalse(manifest.contains("EXTERNAL_STORAGE"))
        assertFalse(manifest.contains("android.permission.MANAGE_EXTERNAL"))
    }

    @Test
    fun noNewActivityWasAdded() {
        assertEquals(2, Regex("<activity").findAll(manifest).count())
    }

    @Test
    fun fileShareGrantsReadOnlyAndSendsContentUri() {
        assertTrue(intents.contains("FLAG_GRANT_READ_URI_PERMISSION"))
        assertFalse(intents.contains("GRANT_WRITE_URI_PERMISSION"))
        assertFalse(intents.contains("GRANT_PERSISTABLE"))
        assertTrue(intents.contains("EXTRA_STREAM"))
        assertTrue(intents.contains("FileProvider.getUriForFile"))
        assertTrue(intents.contains("ClipData.newRawUri"))
    }

    @Test
    fun fileShareNeverPutsTextInExtraText() {
        val start = intents.indexOf("fun fileShare")
        val end = intents.indexOf("private fun chooser")

        assertTrue(start > 0 && end > start)
        assertFalse(intents.substring(start, end).contains("EXTRA_TEXT"))
        assertFalse(intents.substring(start, end).contains("Uri.fromFile"))
    }

    @Test
    fun androidxCoreCandidateIsDeclaredAndNothingElseWasAdded() {
        val gradle = read("build.gradle.kts")

        assertTrue(gradle.contains("implementation(\"androidx.core:core:1.13.1\")"))
        assertEquals(1, Regex("implementation\\(").findAll(gradle).count())
    }

    @Test
    fun clipboardCopiesInTheViewerUseTheOwnLabel() {
        val panel = read("src/main/java/com/arabicsmart/keyboard/keyboard/clip/ClipViewerPanel.kt")

        assertTrue(panel.contains("ClipData.newPlainText(ClipCapture.OWN_LABEL"))
        // لا مسار نسخ آخر يتجاوز التسمية.
        assertEquals(1, Regex("setPrimaryClip").findAll(panel).count())
        assertEquals(1, Regex("newPlainText").findAll(panel).count())
        assertFalse(panel.contains("android.R.id.copy"))
    }
}
