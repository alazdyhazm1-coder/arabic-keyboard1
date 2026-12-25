package com.arabicsmart.keyboard

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * فحوص بنيوية لحماية أسطح الحافظة من لقطة Recents.
 * لا تثبت هذه الفحوص صورة المهمة الفعلية أو سلوك نافذة IME على Android؛ اختبار الهاتف مستقل.
 */
class ClipRecentsProtectionTest {

    private val sourceRoot = "src/main/java/com/arabicsmart/keyboard/keyboard/"
    private val service get() = File(sourceRoot + "ime/ArabicImeService.kt").readText(Charsets.UTF_8)
    private val editor get() = File(sourceRoot + "settings/ClipEditActivity.kt").readText(Charsets.UTF_8)
    private val protection get() = File(sourceRoot + "settings/ProtectionActivity.kt").readText(Charsets.UTF_8)

    private fun section(text: String, from: String, to: String): String {
        val start = text.indexOf(from)
        val end = text.indexOf(to, start + from.length)
        assertTrue("section $from", start >= 0 && end > start)
        return text.substring(start, end)
    }

    @Test
    fun clipEditorSetsSecureFlagImmediatelyAfterSuperBeforeBuildingOrLoadingContent() {
        val create = section(editor, "override fun onCreate(savedInstanceState: Bundle?) {", "private fun continueEditorLoad(")
        val superCall = create.indexOf("super.onCreate(savedInstanceState)")
        val secureFlag = create.indexOf("window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)")
        val managerInit = create.indexOf("ClipManager.get(this)")
        val buildUi = create.indexOf("buildUi()")
        val initialLoad = create.indexOf("continueEditorLoad(")
        val afterSuper = create.substring(superCall + "super.onCreate(savedInstanceState)".length).trimStart()

        assertTrue(superCall >= 0)
        assertTrue(afterSuper.startsWith("window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)"))
        assertTrue(secureFlag > superCall)
        assertTrue(managerInit > secureFlag)
        assertTrue(buildUi > secureFlag)
        assertTrue(initialLoad < 0 || initialLoad > secureFlag)
    }

    @Test
    fun imeSecurityUsesTheInputMethodDialogAndLiveKeyboardViewSurfaceState() {
        val sync = section(service, "private fun syncClipboardWindowSecurity() {", "private fun closeExclusiveAndSync()")

        assertTrue(sync.contains("getWindow().window"))
        assertTrue(sync.contains("keyboardView"))
        assertTrue(sync.contains("isPanelOpen()"))
        assertTrue(sync.contains("isOverlayOpen()"))
        assertTrue(sync.contains("isExclusiveOpen()"))
        assertTrue(sync.contains("imeWindow.addFlags(WindowManager.LayoutParams.FLAG_SECURE)"))
        assertTrue(sync.contains("imeWindow.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)"))
        assertFalse(service.contains("private var clipboardWindowSecure"))
        assertFalse(service.contains("private var secureClipboardWindow"))
    }

    @Test
    fun secureFlagIsEnabledForAnySensitiveSurfaceAndClearedOnlyWhenAllAreClosed() {
        val sync = section(service, "private fun syncClipboardWindowSecurity() {", "private fun closeExclusiveAndSync()")
        val condition = sync.indexOf("it.isPanelOpen() || it.isOverlayOpen() || it.isExclusiveOpen()")
        val enable = sync.indexOf("imeWindow.addFlags(WindowManager.LayoutParams.FLAG_SECURE)")
        val clear = sync.indexOf("imeWindow.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)")

        assertTrue(condition >= 0)
        assertTrue(enable > condition)
        assertTrue(clear > enable)
        assertTrue(sync.contains("} else {"))
    }

    @Test
    fun windowShownAlwaysResynchronizesSecurityFromCurrentSurfaceState() {
        val shown = section(service, "override fun onWindowShown()", "override fun onDestroy()")
        assertTrue(shown.contains("super.onWindowShown()"))
        assertTrue(shown.contains("syncClipboardWindowSecurity()"))
    }

    @Test
    fun listViewerPinAndShareSurfaceTransitionsAllSynchronizeTheImeWindow() {
        val list = section(service, "private fun showClipList()", "private fun closeClipPanels()")
        val close = section(service, "private fun closeClipPanels()", "override fun onComputeInsets(")
        val pin = section(service, "private fun showVaultPin(", "private fun beginDeviceVerifiedReset(")
        val share = section(service, "private fun requestShare(", "private fun startShare(")
        val viewer = section(service, "private fun openViewer(", "private fun pasteClip(")

        assertTrue(list.contains("view.showPanel(panel.view)"))
        assertTrue(list.contains("syncClipboardWindowSecurity()"))
        assertTrue(close.contains("keyboardView?.closeExclusive()"))
        assertTrue(close.contains("closeOverlay()"))
        assertTrue(close.contains("closePanel()"))
        assertTrue(close.contains("syncClipboardWindowSecurity()"))
        assertTrue(pin.contains("keyboard.showExclusive(panel.view)"))
        assertTrue(pin.contains("syncClipboardWindowSecurity()"))
        assertTrue(share.contains("view.showExclusive(panel.view)"))
        assertTrue(share.contains("syncClipboardWindowSecurity()"))
        assertTrue(share.contains("closeExclusiveAndSync()"))
        assertTrue(viewer.contains("view.showOverlay(panel.view)"))
        assertTrue(viewer.contains("syncClipboardWindowSecurity()"))
    }

    @Test
    fun pinCancellationSuccessResetAndVaultLockAllResynchronizeAfterRemovingExclusiveSurface() {
        val pin = section(service, "private fun showVaultPin(", "private fun beginDeviceVerifiedReset(")
        val pinOperation = section(service, "private fun submitPendingClipPin(", "private fun requestClipboardAccess(")
        val reset = section(service, "private fun beginDeviceVerifiedReset(", "private fun currentUiMode(")
        val vaultLock = section(service, "private val vaultLockListener:", "private var inputToken")

        val unlockSuccess = pin.indexOf("if (outcome.ok)")
        val successClose = pin.indexOf("closeExclusiveAndSync()", unlockSuccess)
        val back = pin.indexOf("override fun onBack()")
        val backClose = pin.indexOf("closeExclusiveAndSync()", back)

        assertTrue(unlockSuccess >= 0)
        assertTrue(successClose > unlockSuccess)
        assertTrue(back >= 0)
        assertTrue(backClose > back)
        assertTrue(pinOperation.contains("closeExclusiveAndSync()"))
        assertTrue(reset.contains("closeExclusiveAndSync()"))
        assertTrue(vaultLock.contains("closeExclusiveAndSync()"))
    }

    @Test
    fun inputViewHideAndShareReturnDoNotClearProtectionWhileAClipboardSurfaceRemains() {
        val finish = section(service, "override fun onFinishInputView(", "override fun onWindowShown()")
        val start = section(service, "override fun onStartInputView(", "/** الأقواس تعمل فقط")
        val pinCleanup = section(start, "if (pendingClipPinAction != null)", "// العودة من نافذة المشاركة")
        val cancel = section(service, "private fun requestShare(", "private fun startShare(")
        val abort = section(service, "private fun abortShare(", "private fun openViewer(")

        assertTrue(finish.contains("syncClipboardWindowSecurity()"))
        assertTrue(finish.contains("closeExclusiveAndSync()"))
        assertTrue(pinCleanup.contains("keyboardView?.closeExclusive()"))
        val pinClose = pinCleanup.indexOf("keyboardView?.closeExclusive()")
        val pinSync = pinCleanup.indexOf("syncClipboardWindowSecurity()", pinClose)
        assertTrue(pinClose >= 0)
        assertTrue(pinSync > pinClose)
        assertTrue(pinCleanup.substring(pinClose + "keyboardView?.closeExclusive()".length, pinSync).isBlank())
        assertTrue(start.contains("closeExclusiveAndSync()"))

        assertTrue(cancel.contains("if (shareFlow.cancel())"))
        val cancelClose = cancel.indexOf("view.closeExclusive()")
        val cancelSync = cancel.indexOf("syncClipboardWindowSecurity()", cancelClose)
        assertTrue(cancelClose >= 0)
        assertTrue(cancelSync > cancelClose)
        assertTrue(cancel.substring(cancelClose + "view.closeExclusive()".length, cancelSync).isBlank())
        assertFalse(cancel.contains("closeExclusiveAndSync()"))

        val abortClose = abort.indexOf("keyboardView?.closeExclusive()")
        val abortSync = abort.indexOf("syncClipboardWindowSecurity()", abortClose)
        assertTrue(abortClose >= 0)
        assertTrue(abortSync > abortClose)
        assertTrue(abort.substring(abortClose + "keyboardView?.closeExclusive()".length, abortSync).isBlank())
        assertFalse(abort.contains("closeExclusiveAndSync()"))
    }

    @Test
    fun closeClipPanelsClosesEverySensitiveSurfaceBeforeSynchronizingTheImeWindow() {
        val close = section(service, "private fun closeClipPanels()", "private fun disposeViewer()")
        val exclusiveClose = close.indexOf("keyboardView?.closeExclusive()")
        val viewerDispose = close.indexOf("disposeViewer()")
        val overlayClose = close.indexOf("keyboardView?.closeOverlay()")
        val panelClose = close.indexOf("keyboardView?.closePanel()")
        val sync = close.indexOf("syncClipboardWindowSecurity()")

        assertTrue(close.contains("shareEngine.cancel()"))
        assertTrue(close.contains("shareFlow.reset()"))
        assertTrue(exclusiveClose >= 0)
        assertTrue(viewerDispose > exclusiveClose)
        assertTrue(overlayClose > viewerDispose)
        assertTrue(panelClose > overlayClose)
        assertTrue(sync > panelClose)
        assertFalse(close.substring(0, panelClose).contains("syncClipboardWindowSecurity()"))
        assertFalse(close.contains("closeExclusiveAndSync()"))
    }

    @Test
    fun abortShareIsTheOnlyDirectExclusiveCloseInTheShareHandoffFlow() {
        val flow = section(service, "private fun startShare(", "private fun openViewer(")
        val abort = section(service, "private fun abortShare(", "private fun openViewer(")

        assertEquals(1, Regex("closeExclusive\\(\\)").findAll(flow).count())
        assertTrue(abort.contains("keyboardView?.closeExclusive()"))
        val close = abort.indexOf("keyboardView?.closeExclusive()")
        val sync = abort.indexOf("syncClipboardWindowSecurity()", close)
        assertTrue(sync > close)
        assertTrue(abort.substring(close + "keyboardView?.closeExclusive()".length, sync).isBlank())
    }

    @Test
    fun existingProtectionActivitySecureFlagRemainsPresent() {
        assertTrue(protection.contains("window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)"))
    }
}
