package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.ime.ImeWindowSecurityPolicy
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * فحوص بنيوية لحماية أسطح الحافظة الباقية من لقطة Recents.
 * لا تثبت هذه الفحوص سلوك نافذة IME الفعلي؛ اختبار الهاتف مستقل.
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
    fun imeSecurityUsesOnlyTheRemainingPanelAndExclusiveSurfaces() {
        val sync = section(service, "private fun syncClipboardWindowSecurity() {", "private fun closeExclusiveAndSync()")

        assertTrue(sync.contains("getWindow().window"))
        assertTrue(sync.contains("keyboardView"))
        assertTrue(sync.contains("isPanelOpen()"))
        assertTrue(sync.contains("isExclusiveOpen()"))
        assertTrue(sync.contains("imeWindow.addFlags(WindowManager.LayoutParams.FLAG_SECURE)"))
        assertTrue(sync.contains("imeWindow.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)"))
        assertFalse(sync.contains("isOverlayOpen"))
        assertFalse(service.contains("private var clipboardWindowSecure"))
        assertFalse(service.contains("private var secureClipboardWindow"))
    }

    @Test
    fun clipboardPanelAllowsCaptureWhileExclusiveSensitiveSurfacesRemainSecure() {
        // القائمة وحدها مفتوحة: يسمح بالتقاط الشاشة.
        assertFalse(ImeWindowSecurityPolicy.requiresSecureFlag(
            clipboardPanelVisible = true, panelOpen = true, exclusiveOpen = false
        ))
        // البطاقة الكبيرة والشريط المنبثق طبقتان داخل الحافظة نفسها، فلا يفعّلان FLAG_SECURE.
        val cardOverlaySecure = ImeWindowSecurityPolicy.requiresSecureFlag(
            clipboardPanelVisible = true, panelOpen = true, exclusiveOpen = false
        )
        val optionsBarSecure = ImeWindowSecurityPolicy.requiresSecureFlag(
            clipboardPanelVisible = true, panelOpen = true, exclusiveOpen = false
        )
        assertFalse(cardOverlaySecure)
        assertFalse(optionsBarSecure)
        // لوحة أخرى غير الحافظة تبقى محمية.
        assertTrue(ImeWindowSecurityPolicy.requiresSecureFlag(
            clipboardPanelVisible = false, panelOpen = true, exclusiveOpen = false
        ))
        // PIN وتأكيد المشاركة سطحان حصريان حسّاسان.
        val pinSecure = ImeWindowSecurityPolicy.requiresSecureFlag(
            clipboardPanelVisible = true, panelOpen = true, exclusiveOpen = true
        )
        val shareConfirmationSecure = ImeWindowSecurityPolicy.requiresSecureFlag(
            clipboardPanelVisible = true, panelOpen = true, exclusiveOpen = true
        )
        assertTrue(pinSecure)
        assertTrue(shareConfirmationSecure)
        // لا توجد لوحة ولا سطح حصري.
        assertFalse(ImeWindowSecurityPolicy.requiresSecureFlag(
            clipboardPanelVisible = false, panelOpen = false, exclusiveOpen = false
        ))

        val sync = section(service, "private fun syncClipboardWindowSecurity() {", "private fun closeExclusiveAndSync()")
        assertTrue(sync.contains("ImeWindowSecurityPolicy.requiresSecureFlag("))
        assertTrue(sync.contains("imeWindow.addFlags(WindowManager.LayoutParams.FLAG_SECURE)"))
        assertTrue(sync.contains("imeWindow.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)"))
        assertTrue(sync.contains("clipboardPanel?.let"))
        assertTrue(sync.contains("panel.view.parent === keyboard"))
        assertTrue(sync.contains("panel.view.visibility == View.VISIBLE"))
    }

    @Test
    fun windowShownAlwaysResynchronizesSecurityFromCurrentSurfaceState() {
        val shown = section(service, "override fun onWindowShown()", "override fun onDestroy()")
        assertTrue(shown.contains("super.onWindowShown()"))
        assertTrue(shown.contains("syncClipboardWindowSecurity()"))
    }

    @Test
    fun listPinAndShareSurfacesSynchronizeAfterTransitions() {
        val list = section(service, "private fun showClipList()", "private fun closeClipPanels()")
        val close = section(service, "private fun closeClipPanels()", "private fun openEditScreen(")
        val pin = section(service, "private fun showVaultPin(", "private fun beginDeviceVerifiedReset(")
        val share = section(service, "private fun requestShare(", "private fun startShare(")

        assertTrue(list.contains("view.showPanel(panel.view)"))
        assertTrue(list.contains("syncClipboardWindowSecurity()"))
        assertTrue(close.contains("keyboardView?.closeExclusive()"))
        assertTrue(close.contains("keyboardView?.closePanel()"))
        assertFalse(close.contains("closeOverlay"))
        assertTrue(close.contains("syncClipboardWindowSecurity()"))
        assertTrue(pin.contains("keyboard.showExclusive(panel.view)"))
        assertTrue(pin.contains("syncClipboardWindowSecurity()"))
        assertTrue(share.contains("view.showExclusive(panel.view)"))
        assertTrue(share.contains("syncClipboardWindowSecurity()"))
        assertTrue(share.contains("view.closeExclusive()"))
    }

    @Test
    fun pinCancellationSuccessAndVaultLockAllResynchronizeSecurity() {
        val pin = section(service, "private fun showVaultPin(", "private fun beginDeviceVerifiedReset(")
        val pinOperation = section(service, "private fun submitPendingClipPin(", "private fun requestClipboardAccess(")
        val reset = section(service, "private fun beginDeviceVerifiedReset(", "private fun showClipList()")
        val vaultLock = section(service, "private val vaultLockListener:", "private var inputToken")

        assertTrue(pin.contains("closeExclusiveAndSync()"))
        assertTrue(pin.contains("override fun onBack()"))
        assertTrue(pinOperation.contains("closeExclusiveAndSync()"))
        assertTrue(reset.contains("closeExclusiveAndSync()"))
        assertTrue(vaultLock.contains("closeExclusiveAndSync()"))
    }

    @Test
    fun inputViewHideAndShareReturnDoNotClearProtectionWhileASurfaceRemains() {
        val finish = section(service, "override fun onFinishInputView(", "override fun onWindowShown()")
        val start = section(service, "override fun onStartInputView(", "/** الأقواس تعمل فقط")
        val pinCleanup = section(start, "if (pendingClipPinAction != null)", "// لا تستعاد عند العودة")
        val cancel = section(service, "private fun requestShare(", "private fun startShare(")
        val abort = section(service, "private fun abortShare(", "private fun pasteClip(")

        assertTrue(finish.contains("syncClipboardWindowSecurity()"))
        assertTrue(finish.contains("closeExclusiveAndSync()"))
        val pinClose = pinCleanup.indexOf("keyboardView?.closeExclusive()")
        val pinSync = pinCleanup.indexOf("syncClipboardWindowSecurity()", pinClose)
        assertTrue(pinClose >= 0)
        assertTrue(pinSync > pinClose)
        assertTrue(start.contains("closeExclusiveAndSync()"))
        assertTrue(cancel.contains("if (shareFlow.cancel())"))
        assertTrue(cancel.contains("view.closeExclusive()"))
        assertTrue(cancel.contains("syncClipboardWindowSecurity()"))
        assertTrue(abort.contains("keyboardView?.closeExclusive()"))
        assertTrue(abort.contains("syncClipboardWindowSecurity()"))
    }

    @Test
    fun existingProtectionActivitySecureFlagRemainsPresent() {
        assertTrue(protection.contains("window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)"))
    }
}
