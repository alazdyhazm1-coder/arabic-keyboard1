package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.ime.ImeWindowSecurityPolicy
import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** فحوص سياسة Recents؛ لا تستبدل الاختبار البصري الفعلي لنافذة IME على الهاتف. */
class ClipRecentsProtectionTest {
    private val sourceRoot = "src/main/java/com/arabicsmart/keyboard/keyboard/"
    private val service get() = File(sourceRoot + "ime/ArabicImeService.kt").readText(Charsets.UTF_8)
    private val editor get() = File(sourceRoot + "settings/ClipEditActivity.kt").readText(Charsets.UTF_8)
    private val protection get() = File(sourceRoot + "settings/ProtectionActivity.kt").readText(Charsets.UTF_8)

    @Test
    fun allClipboardAndImeSurfacesRequireSecureFlag() {
        assertTrue(ImeWindowSecurityPolicy.requiresSecureFlag(true, true, false)) // القائمة والمعلومات والإدارة
        assertTrue(ImeWindowSecurityPolicy.requiresSecureFlag(true, true, true)) // البطاقة والخيارات وPIN/المشاركة
        assertTrue(ImeWindowSecurityPolicy.requiresSecureFlag(false, true, false)) // لوحة IME حساسة أخرى
        assertTrue(ImeWindowSecurityPolicy.requiresSecureFlag(false, false, true)) // سطح حصري
        assertFalse(ImeWindowSecurityPolicy.requiresSecureFlag(false, false, false))
    }

    @Test
    fun serviceAppliesFlagToTheActualImeWindowBeforeShowingClipboardSurfaces() {
        assertTrue(service.contains("getWindow().window"))
        assertTrue(service.contains("ImeWindowSecurityPolicy.applyToWindow("))
        assertTrue(service.contains("clipboardPanelVisible = true, panelOpen = true, exclusiveOpen = false"))
        assertTrue(service.contains("exclusiveOpen = true"))
        assertTrue(service.contains("imeWindow.addFlags(WindowManager.LayoutParams.FLAG_SECURE)"))
        assertTrue(service.contains("imeWindow.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)"))
    }

    @Test
    fun screenOffReceiverIsDynamicAndUnregistered() {
        assertTrue(service.contains("Intent.ACTION_SCREEN_OFF"))
        assertTrue(service.contains("registerReceiver(screenOffReceiver, filter, Context.RECEIVER_NOT_EXPORTED)"))
        assertTrue(service.contains("unregisterReceiver(screenOffReceiver)"))
        assertTrue(service.contains("ClipboardPinPolicy.AFTER_SCREEN_LOCK"))
        assertTrue(service.contains("blockAccessUntilLock"))
        assertTrue(service.contains("isAccessBlockedUntilLock"))
    }

    @Test
    fun editorAndProtectionActivitiesKeepTheirOwnSecureFlags() {
        assertTrue(editor.contains("WindowManager.LayoutParams.FLAG_SECURE"))
        assertTrue(protection.contains("WindowManager.LayoutParams.FLAG_SECURE"))
    }
}
