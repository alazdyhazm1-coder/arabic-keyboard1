package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.clip.ClipboardPinEntryPolicy
import com.arabicsmart.keyboard.clip.ClipboardPinPolicy
import com.arabicsmart.keyboard.ime.ImeWindowSecurityPolicy
import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** اختبارات سياسة Recents وحدود ربطها؛ لا تستبدل التحقق البصري على الهاتف. */
class ClipRecentsProtectionTest {
    private val sourceRoot = "src/main/java/com/arabicsmart/keyboard/keyboard/"
    private val service get() = File(sourceRoot + "ime/ArabicImeService.kt").readText(Charsets.UTF_8)
    private val editor get() = File(sourceRoot + "settings/ClipEditActivity.kt").readText(Charsets.UTF_8)
    private val protection get() = File(sourceRoot + "settings/ProtectionActivity.kt").readText(Charsets.UTF_8)

    @Test
    fun debugAndReleaseClipboardCapturePolicyKeepsExclusiveSurfacesSecure() {
        assertFalse(ImeWindowSecurityPolicy.requiresSecureFlag(true, true, false, allowClipboardCapture = true))
        assertTrue(ImeWindowSecurityPolicy.requiresSecureFlag(true, true, false, allowClipboardCapture = false))
        assertTrue(ImeWindowSecurityPolicy.requiresSecureFlag(true, true, true, allowClipboardCapture = true))
        assertTrue(ImeWindowSecurityPolicy.requiresSecureFlag(false, false, true, allowClipboardCapture = true))
        assertTrue(ImeWindowSecurityPolicy.requiresSecureFlag(false, true, false, allowClipboardCapture = true))
        assertFalse(ImeWindowSecurityPolicy.requiresSecureFlag(false, false, false, allowClipboardCapture = false))
    }

    @Test
    fun serviceAppliesDebugAwarePolicyToTheActualImeWindow() {
        assertTrue(service.contains("getWindow().window"))
        assertTrue(service.contains("ImeWindowSecurityPolicy.requiresSecureFlag("))
        assertTrue(service.contains("applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE"))
        assertTrue(service.contains("allowClipboardCapture = allowClipboardCapture"))
        assertTrue(service.contains("imeWindow.addFlags(WindowManager.LayoutParams.FLAG_SECURE)"))
        assertTrue(service.contains("imeWindow.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)"))
        assertTrue(service.contains("keyboard?.isPanelOpen() == true"))
        assertTrue(service.contains("keyboard?.isExclusiveOpen() == true"))
    }

    @Test
    fun screenOffReceiverUsesThePolicyModelAndItsActiveClipboardState() {
        assertTrue(service.contains("Intent.ACTION_SCREEN_OFF"))
        assertTrue(service.contains("registerReceiver(screenOffReceiver, filter, Context.RECEIVER_NOT_EXPORTED)"))
        assertTrue(service.contains("unregisterReceiver(screenOffReceiver)"))
        assertTrue(service.contains("ClipboardPinEntryPolicy.shouldRelockOnScreenOff("))
        val handlerStart = service.indexOf("private fun handleSystemScreenOff()")
        val handlerEnd = service.indexOf("private fun closeExclusiveAndSync()", handlerStart)
        assertTrue(handlerStart >= 0 && handlerEnd > handlerStart)
        val handler = service.substring(handlerStart, handlerEnd)
        assertTrue(handler.contains("clipManager.pinPolicyStore.load()"))
        assertTrue(handler.contains("clipboardSectionActive"))
        assertTrue(handler.contains("VaultImeBridge.blockAccessUntilLock(this, preserveOnFailure = true)"))
        assertTrue(handler.contains("VaultImeBridge.lock(this)"))
        assertTrue(handler.contains("VaultImeBridge.isAccessBlockedUntilLock(this)"))

        assertTrue(ClipboardPinEntryPolicy.shouldRelockOnScreenOff(ClipboardPinPolicy.AFTER_SCREEN_LOCK, true))
        assertFalse(ClipboardPinEntryPolicy.shouldRelockOnScreenOff(ClipboardPinPolicy.AFTER_SCREEN_LOCK, false))
        assertFalse(ClipboardPinEntryPolicy.shouldRelockOnScreenOff(ClipboardPinPolicy.ONE_TIME, true))
        assertFalse(ClipboardPinEntryPolicy.shouldRelockOnScreenOff(ClipboardPinPolicy.EVERY_ENTRY, true))
        assertFalse(ClipboardPinEntryPolicy.shouldRelockOnScreenOff(null, true))
    }

    @Test
    fun editorAndProtectionActivitiesKeepTheirOwnSecureFlags() {
        assertTrue(editor.contains("WindowManager.LayoutParams.FLAG_SECURE"))
        assertTrue(protection.contains("WindowManager.LayoutParams.FLAG_SECURE"))
    }
}
