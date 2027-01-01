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
    fun screenOffReceiverUsesThePolicyModelWithoutDependingOnVisibleClipboardUi() {
        assertTrue(service.contains("Intent.ACTION_SCREEN_OFF"))
        assertTrue(service.contains("registerReceiver(screenOffReceiver, filter, Context.RECEIVER_NOT_EXPORTED)"))
        assertTrue(service.contains("unregisterReceiver(screenOffReceiver)"))
        assertTrue(service.contains("ClipboardPinEntryPolicy.shouldRelockOnScreenOff("))

        val handlerStart = service.indexOf("private fun handleSystemScreenOff()")
        val handlerEnd = service.indexOf("private fun closeExclusiveAndSync()", handlerStart)
        assertTrue(handlerStart >= 0 && handlerEnd > handlerStart)
        val handler = service.substring(handlerStart, handlerEnd)

        assertTrue(handler.contains("clipManager.pinPolicyStore.load()"))
        assertFalse(handler.contains("clipboardSectionActive"))
        assertTrue(handler.contains("VaultImeBridge.blockAccessUntilLock(this, preserveOnFailure = true)"))
        assertTrue(handler.contains("hideClipboardForLock()"))
        assertTrue(handler.contains("VaultImeBridge.lock(this)"))
        assertTrue(handler.contains("VaultImeBridge.isAccessBlockedUntilLock(this)"))

        val barrierIndex = handler.indexOf("VaultImeBridge.blockAccessUntilLock(this, preserveOnFailure = true)")
        val hideIndex = handler.indexOf("hideClipboardForLock()")
        val lockIndex = handler.indexOf("VaultImeBridge.lock(this)")
        assertTrue(barrierIndex >= 0)
        assertTrue(hideIndex > barrierIndex)
        assertTrue(lockIndex > hideIndex)

        assertTrue(ClipboardPinEntryPolicy.shouldRelockOnScreenOff(ClipboardPinPolicy.AFTER_SCREEN_LOCK))
        assertFalse(ClipboardPinEntryPolicy.shouldRelockOnScreenOff(ClipboardPinPolicy.ONE_TIME))
        assertFalse(ClipboardPinEntryPolicy.shouldRelockOnScreenOff(ClipboardPinPolicy.EVERY_ENTRY))
        assertFalse(ClipboardPinEntryPolicy.shouldRelockOnScreenOff(null))
    }

    @Test
    fun clipboardOpenRefreshCallbacksAreBoundToTheCurrentRequestToken() {
        assertTrue(service.contains("data class OpenClipboard(val token: ClipboardAccessRequestGate.Token)"))

        val requestStart = service.indexOf("private fun requestClipboardAccess()")
        val requestEnd = service.indexOf("private fun continuePendingClipboardAccess()", requestStart)
        assertTrue(requestStart >= 0 && requestEnd > requestStart)
        val request = service.substring(requestStart, requestEnd)
        assertTrue(request.contains("clipboardAccessRequestGate.begin()"))
        assertTrue(request.contains("PendingVaultAction.OpenClipboard(token)"))
        assertTrue(request.contains("entryPinSatisfiedForRequest = false"))

        val refreshStart = service.indexOf("VaultImeBridge.refresh(this) { outcome ->", requestEnd)
        val refreshEnd = service.indexOf("\n        }\n    }", refreshStart)
        assertTrue(refreshStart >= 0 && refreshEnd > refreshStart)
        val callback = service.substring(refreshStart, refreshEnd)
        val serviceGuard = callback.indexOf("serviceDestroyed")
        val tokenGuard = callback.indexOf("clipboardAccessRequestGate.isCurrent(token)")
        val requestGuard = callback.indexOf("pendingVaultAction !== request")
        val inFlightGuard = callback.indexOf("clipboardAccessCheckInFlightFor !== token")
        val inFlightClear = callback.indexOf("if (clipboardAccessCheckInFlightFor === token)")
        val resultUse = callback.indexOf("outcome.state.phase")
        assertTrue(serviceGuard >= 0 && tokenGuard > serviceGuard)
        assertTrue(requestGuard > tokenGuard)
        assertTrue(inFlightGuard > requestGuard)
        assertTrue(inFlightClear > inFlightGuard)
        assertTrue(resultUse > inFlightClear)
        assertTrue(callback.contains("clipboardAccessCheckInFlightFor = null"))
        assertTrue(service.contains("clipboardAccessCheckInFlightFor === token ||"))

        val invalidatorStart = service.indexOf("private fun invalidateClipboardAccessRequest()")
        val invalidatorEnd = service.indexOf("private fun hideClipboardForLock()", invalidatorStart)
        assertTrue(invalidatorStart >= 0 && invalidatorEnd > invalidatorStart)
        val invalidator = service.substring(invalidatorStart, invalidatorEnd)
        assertTrue(invalidator.contains("clipboardAccessRequestGate.invalidate()"))
        assertTrue(invalidator.contains("clipboardAccessCheckInFlightFor = null"))

        val hideStart = service.indexOf("private fun hideClipboardForLock()")
        val hideEnd = service.indexOf("private fun handleSystemScreenOff()", hideStart)
        val hide = service.substring(hideStart, hideEnd)
        assertTrue(hide.contains("invalidateClipboardAccessRequest()"))

        val closeStart = service.indexOf("private fun closeClipPanels()")
        val closeEnd = service.indexOf("private fun openEditScreen(", closeStart)
        assertTrue(closeStart >= 0 && closeEnd > closeStart)
        val close = service.substring(closeStart, closeEnd)
        assertTrue(close.contains("invalidateClipboardAccessRequest()"))

        val lockListenerStart = service.indexOf("private val vaultLockListener")
        val lockListenerEnd = service.indexOf("private var inputToken", lockListenerStart)
        val lockListener = service.substring(lockListenerStart, lockListenerEnd)
        assertTrue(lockListener.contains("invalidateClipboardAccessRequest()"))

        val screenOffStart = service.indexOf("private fun handleSystemScreenOff()")
        val screenOffEnd = service.indexOf("private fun closeExclusiveAndSync()", screenOffStart)
        val screenOff = service.substring(screenOffStart, screenOffEnd)
        val barrier = screenOff.indexOf("VaultImeBridge.blockAccessUntilLock(this, preserveOnFailure = true)")
        val hideCall = screenOff.indexOf("hideClipboardForLock()")
        val lockCall = screenOff.indexOf("VaultImeBridge.lock(this)")
        assertTrue(barrier >= 0 && hideCall > barrier && lockCall > hideCall)

        val showStart = service.indexOf("private fun showClipList()")
        val showEnd = service.indexOf("private fun closeClipPanels()", showStart)
        val show = service.substring(showStart, showEnd)
        val blockCheck = show.indexOf("VaultImeBridge.isAccessBlockedUntilLock(this)")
        val sessionCheck = show.indexOf("VaultImeBridge.isUnlocked(this)")
        val panelCreate = show.indexOf("val panel = ClipboardPanel(")
        assertTrue(blockCheck >= 0 && sessionCheck > blockCheck && panelCreate > sessionCheck)
        assertTrue(show.indexOf("invalidateClipboardAccessRequest()") > show.indexOf("view.showPanel(panel.view)"))
    }

    @Test
    fun editorAndProtectionActivitiesKeepTheirOwnSecureFlags() {
        assertTrue(editor.contains("WindowManager.LayoutParams.FLAG_SECURE"))
        assertTrue(protection.contains("WindowManager.LayoutParams.FLAG_SECURE"))
    }
}
