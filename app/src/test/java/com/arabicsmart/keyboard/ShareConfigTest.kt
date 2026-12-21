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

        assertTrue(block.contains("android:exported=\\"false\\""))
        assertTrue(block.contains("android:grantUriPermissions=\\"true\\""))
        assertTrue(block.contains("\\${applicationId}.fileprovider"))
        assertTrue(block.contains("android.support.FILE_PROVIDER_PATHS"))
        assertTrue(block.contains("@xml/share_paths"))
    }

    @Test
    fun authoritySuffixInCodeMatchesManifest() {
        assertTrue(intents.contains("const val AUTHORITY_SUFFIX = \".fileprovider\""))
    }

    @Test
    fun fileProviderExposesOnlyTheOutboundDirectory() {
        assertEquals(1, Regex("<cache-path").findAll(paths).count())
        assertTrue(paths.contains("name=\\"share_outbound\\""))
        assertTrue(paths.contains("path=\\"share/outbound/\\""))
        assertFalse(paths.contains("share/staging/"))
        assertFalse(paths.contains("path=\\"share/\\""))
        assertFalse(paths.contains("<root-path"))
        assertFalse(paths.contains("<external"))
        assertFalse(paths.contains("<files-path"))
        assertFalse(paths.contains("name=\\"all\\""))
        assertEquals(1, Regex("\\spath=\\"").findAll(paths).count())
    }

    @Test
    fun noInternetOrStoragePermissionsAreDeclared() {
        assertFalse(manifest.contains("android.permission.INTERNET"))
        assertFalse(manifest.contains("EXTERNAL_STORAGE"))
        assertFalse(manifest.contains("android.permission.MANAGE_EXTERNAL"))
    }

    @Test
    fun onlyTheEditActivityWasAdded() {
        // SettingsActivity وThemeSettingsActivity وClipEditActivity (شاشة تعديل الحافظة المستقلة)
        // وProtectionActivity (شاشة الخزنة، 8.2-B2-1). التغيير الوحيد هنا: 3 → 4.
        assertEquals(4, Regex("<activity").findAll(manifest).count())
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
    }

    @Test
    fun everyTextViewCopyPathIsRoutedToTheSafeCustomCopy() {
        val panel = read("src/main/java/com/arabicsmart/keyboard/keyboard/clip/ClipViewerPanel.kt")

        // قائمة التحديد، ثم الاختصارات وإمكانية الوصول (onTextContextMenuItem)، ثم السحب والإفلات.
        assertTrue(panel.contains("customSelectionActionModeCallback = SelectionCallback()"))
        assertTrue(panel.contains("override fun onTextContextMenuItem"))
        assertTrue(panel.contains("android.R.id.copy, android.R.id.cut"))
        assertTrue(panel.contains("android.R.id.shareText"))
        assertTrue(panel.contains("override fun performLongClick"))
        assertTrue(panel.contains("textView = ViewerTextView(context) { copySelection() }"))

        // لا يصل نسخ TextView الافتراضي إلا في فرع else لعناصر غير النسخ.
        assertEquals(1, Regex("super\\.onTextContextMenuItem").findAll(panel).count())
        assertFalse(panel.contains("textView.copy"))
    }

    @Test
    fun noTextViewIdSoProcessTextActionsStayDisabled() {
        val panel = read("src/main/java/com/arabicsmart/keyboard/keyboard/clip/ClipViewerPanel.kt")

        assertFalse(panel.contains("textView.id ="))
        assertFalse(panel.contains("setId("))
    }

    @Test
    fun runCallForCopyAllDeclaresTheNullableResultType() {
        val panel = read("src/main/java/com/arabicsmart/keyboard/keyboard/clip/ClipViewerPanel.kt")

        assertTrue(panel.contains("manager.run<CappedText?>"))
        assertFalse(panel.contains("manager.run<CappedText>"))
        assertFalse(panel.contains("!!"))
    }

    @Test
    fun metadataNoticeIsUsedInsteadOfLinesOnlyWarning() {
        val panel = read("src/main/java/com/arabicsmart/keyboard/keyboard/clip/ClipViewerPanel.kt")

        assertTrue(panel.contains("ViewerMessages.metadataNotice("))
        assertFalse(panel.contains("lineMismatch"))
    }

    @Test
    fun shareReturnRestoresAutomaticallyOnlyAfterTheFieldEvidenceMatches() {
        val service = read("src/main/java/com/arabicsmart/keyboard/keyboard/ime/ArabicImeService.kt")

        // R10: لا بطاقة استئناف؛ الاستعادة تلقائية لكن فقط عند تسليم ShareReturn لحالة مطابقة القرائن.
        assertFalse(service.contains("showClipList(restoreState)"))
        assertTrue(service.contains("FieldKey.of("))
        assertTrue(service.contains("shareReturn.consume(key, SystemClock.elapsedRealtime())"))
        assertTrue(service.contains("openViewer(returnState.clipId, returnState)"))
    }
}
