package com.arabicsmart.keyboard

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * فحوص ثابتة للمصدر تحمي قرار التصميم في R4: عارض كبير داخل نافذة الإدخال نفسها بلا وضع ملء
 * الشاشة الرسمي ولا واجهة الاستخراج، ولا أي اتصال بـInputConnection. (لا تشغّل Android.)
 */
class ViewerOverlayConfigTest {

    private val root = "src/main/java/com/arabicsmart/keyboard/keyboard/"

    private fun read(path: String): String = File(path).readText(Charsets.UTF_8)

    private val service get() = read(root + "ime/ArabicImeService.kt")
    private val panel get() = read(root + "clip/ClipViewerPanel.kt")
    private val keyboardView get() = read(root + "KeyboardView.kt")

    @Test
    fun serviceDoesNotUseTheImeFullscreenOrExtractMachinery() {
        val s = service

        assertFalse(s.contains("onEvaluateFullscreenMode"))
        assertFalse(s.contains("updateFullscreenMode"))
        assertFalse(s.contains("onCreateExtractTextView"))
        assertFalse(s.contains("onUpdateExtractingViews"))
        assertFalse(s.contains("onUpdateExtractingVisibility"))
        assertFalse(s.contains("setExtractView"))
        assertFalse(s.contains("ExtractEditText"))
    }

    @Test
    fun viewerIsShownAsAnOverlayAndOnlyTheListUsesShowPanel() {
        val s = service

        assertTrue(s.contains("view.showOverlay(panel.view)"))
        assertEquals(1, Regex("view\\.showPanel\\(panel\\.view\\)").findAll(s).count())
        assertTrue(s.contains("view.closeOverlay()"))
        assertTrue(s.contains("keyboardView?.closeOverlay()"))
    }

    @Test
    fun insetsKeepTheHostAppSizeAndMakeTheWholeOverlayTouchable() {
        val s = service

        assertTrue(s.contains("override fun onComputeInsets"))
        assertTrue(s.contains("ViewerOverlay.insets("))
        assertTrue(s.contains("TOUCHABLE_INSETS_FRAME"))
        // التعديل مشروط بوجود العارض فقط؛ لا تغيير للسلوك الافتراضي عداه.
        assertTrue(s.contains("if (above > 0)"))
    }

    @Test
    fun viewerNeverTouchesTheInputConnectionOrReadsTheWholeBody() {
        val p = panel

        assertFalse(p.contains("InputConnection"))
        assertFalse(p.contains("commitText"))
        assertFalse(p.contains("sendKeyEvent"))
        assertFalse(p.contains("ExtractEditText"))
        assertFalse(Regex("repo\\.readText").containsMatchIn(p))
        assertFalse(p.contains("currentInputConnection"))
    }

    @Test
    fun viewerHasTheRtlBackArrowAndNoSaveButton() {
        val p = panel

        assertTrue(p.contains("→  رجوع"))
        assertFalse(p.contains("\"حفظ\""))
    }

    @Test
    fun keyboardViewExposesTheOverlayAsTheFirstChild() {
        val k = keyboardView

        assertTrue(k.contains("fun showOverlay"))
        assertTrue(k.contains("fun closeOverlay"))
        assertTrue(k.contains("fun aboveKeyboardPx"))
        assertTrue(k.contains("addView(host, 0,"))
    }

    @Test
    fun noPermissionOrActivityWasAddedForTheOverlay() {
        val manifest = read("src/main/AndroidManifest.xml")

        assertFalse(manifest.contains("android.permission.INTERNET"))
        // 4 بعد إضافة ProtectionActivity في 8.2-B2-1 (لا Activity أُضيفت للتراكب نفسه).
        assertEquals(4, Regex("<activity").findAll(manifest).count())
        assertEquals(1, Regex("<provider").findAll(manifest).count())
    }

    @Test
    fun noteInputTokenIsNotTouchedByTheViewerFlow() {
        val p = panel

        assertFalse(p.contains("inputToken"))
    }
}
