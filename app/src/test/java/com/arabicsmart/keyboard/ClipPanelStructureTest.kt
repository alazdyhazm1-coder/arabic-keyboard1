package com.arabicsmart.keyboard

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** فحوص ربط واجهة الحافظة الموحدة؛ السلوك الخالص لسياسة الأوامر والعودة له اختبارات وحدات مستقلة. */
class ClipPanelStructureTest {

    private val root = "src/main/java/com/arabicsmart/keyboard/keyboard/"

    private fun read(path: String): String = File(root + path).readText(Charsets.UTF_8)

    private fun section(src: String, from: String, to: String): String {
        val start = src.indexOf(from)
        val end = src.indexOf(to, start + from.length)
        assertTrue("$from missing", start >= 0)
        assertTrue("$to missing", end > start)
        return src.substring(start, end)
    }

    @Test
    fun longPressAndThreeDotsOpenTheSameOptionsWindow() {
        val panel = read("clip/ClipboardPanel.kt")
        val longPress = section(panel, "column.setOnLongClickListener", "column.setOnClickListener")
        val dots = section(panel, "private fun moreButton(", "private fun openOptions(")

        assertTrue(longPress.contains("openOptions(meta.id)"))
        assertFalse(longPress.contains("callbacks.onUnlock"))
        assertTrue(dots.contains("openOptions(meta.id)"))
        assertTrue(panel.contains("private fun openOptions(id: Long)"))
        assertFalse(panel.contains("openCard("))
        assertFalse(panel.contains("openBar("))
    }

    @Test
    fun optionsPreviewUsesCompactMetadataProjectionWithoutReadingTheBody() {
        val panel = read("clip/ClipboardPanel.kt")
        val preview = section(panel, "private fun applyOptionsPreview", "private fun optionButton")
        assertTrue(preview.contains("CompactPreview.build(meta.preview, meta.previewTail, meta.charCount)"))
        assertTrue(preview.contains("supportsIndividualLock(meta)"))
        assertFalse(preview.contains("readText"))
        assertFalse(preview.contains("openBody"))
        assertFalse(panel.contains("ClipAccessOperation.PUBLISH_TEXT"))
        assertFalse(panel.contains("manager.issueClipOperation"))
    }

    @Test
    fun lockedActionsStayClickableAndDeniedAttemptsDoNotCloseTheOptionsWindow() {
        val panel = read("clip/ClipboardPanel.kt")
        val button = section(panel, "private fun optionButton", "private fun openOptions")
        val action = section(panel, "private fun onOptionAction", "private fun deleteFromOptions")
        val denial = section(panel, "private fun showOptionDenial", "private fun onOptionAction")

        assertTrue(button.contains("button.isEnabled = true"))
        assertTrue(button.contains("button.isClickable = true"))
        assertTrue(button.contains("LOCKED_ACTION_ALPHA"))
        assertTrue(denial.contains("المقطع محمي، ألغ قفله ثم حاول مجددًا"))
        assertTrue(action.contains("if (!optionAllowed(current, action))"))
        assertTrue(action.indexOf("showOptionDenial") < action.indexOf("clearOptionHint()"))
        assertTrue(action.indexOf("if (!optionAllowed(current, action))") < action.indexOf("clearOptionHint()"))
        val denied = section(action, "if (!optionAllowed(current, action))", "clearOptionHint()")
        assertTrue(denied.contains("showOptionDenial(current, action)"))
        assertFalse(denied.contains("clearOptionHint()"))
        assertFalse(denied.contains("closeOptions()"))
        val clear = section(panel, "private fun clearOptionHint()", "private fun showOptionDenial")
        assertTrue(clear.contains("cardHint?.text = \"\""))
        assertTrue(clear.contains("cardHint?.visibility = View.GONE"))
    }

    @Test
    fun optionOrderIsDeleteShareEditPinSendThenLockUnlock() {
        val panel = read("clip/ClipboardPanel.kt")
        val order = section(panel, "private enum class OptionAction", "private fun supportsIndividualLock")
        val names = listOf("DELETE", "SHARE", "EDIT", "PIN", "SEND", "LOCK_UNLOCK")
        var cursor = -1
        for (name in names) {
            val next = order.indexOf(name)
            assertTrue("$name must follow the prior option", next > cursor)
            cursor = next
        }
        assertTrue(panel.contains("View.LAYOUT_DIRECTION_RTL"))
    }

    @Test
    fun successfulPinReturnsToTheSameOptionsContextInsteadOfOpeningAViewer() {
        val service = read("ime/ArabicImeService.kt")
        val pin = section(service, "private fun submitPendingClipPin(", "private fun requestClipboardAccess(")
        val panel = read("clip/ClipboardPanel.kt")

        assertTrue(pin.contains("closeExclusiveAndSync()"))
        assertTrue(pin.contains("clipboardPanel?.refreshOptionsAfterPin(request.clipId)"))
        assertTrue(pin.indexOf("closeExclusiveAndSync()") < pin.indexOf("clipboardPanel?.refreshOptionsAfterPin(request.clipId)"))
        val refresh = section(panel, "fun refreshOptionsAfterPin(clipId: Long)", "fun optionsSessionTokenForPin(")
        assertTrue(refresh.contains("hasCurrentOptionsWindow(clipId)"))
        assertFalse(refresh.contains("optionsSession.close()"))
        assertFalse(service.contains("openViewer("))
        assertFalse(service.contains("ClipViewerPanel"))
    }

    @Test
    fun individualPinStillUsesExistingPinOperationAndVaultSessionGate() {
        val service = read("ime/ArabicImeService.kt")
        val request = section(service, "private fun requestClipPinAction(", "private fun isCurrentPendingClipPinRequest(")
        val pendingGuard = section(service, "private fun isCurrentPendingClipPinRequest(", "private fun isCurrentClipPinRequest(")
        val currentGuard = section(service, "private fun isCurrentClipPinRequest(", "private fun submitPendingClipPin(")
        val submit = section(service, "private fun submitPendingClipPin(", "private fun requestClipboardAccess(")

        assertTrue(request.contains("clipboardPanel?.optionsSessionTokenForPin(id)"))
        assertTrue(request.contains("optionsSessionToken = optionsSessionToken"))
        assertTrue(request.indexOf("if (optionsSessionToken == null)") < request.indexOf("PendingClipPinAction("))
        assertTrue(request.indexOf("if (optionsSessionToken == null)") < request.indexOf("VaultImeBridge.refresh(this)"))
        assertTrue(request.contains("VaultImeBridge.refresh(this)"))
        assertTrue(request.indexOf("isCurrentPendingClipPinRequest(request, keyboard)") < request.indexOf("showVaultPin(outcome)"))
        assertTrue(request.contains("outcome.state.phase != VaultPhase.UNLOCKED"))
        assertTrue(pendingGuard.contains("pendingClipPinAction === request"))
        assertTrue(pendingGuard.contains("request.inputToken == inputToken"))
        assertTrue(pendingGuard.contains("!passwordField"))
        assertTrue(pendingGuard.contains("keyboardView === keyboard"))
        assertTrue(pendingGuard.contains("keyboard.isPanelOpen()"))
        assertTrue(Regex("""isOptionsSessionCurrent\(\s*request\.clipId,\s*request\.optionsSessionToken\s*\)\s*==\s*true""").containsMatchIn(pendingGuard))
        assertTrue(currentGuard.contains("pendingClipPinAction === request"))
        assertTrue(currentGuard.contains("request.optionsSessionToken"))
        assertTrue(currentGuard.contains("clipboardPanel?.isOptionsSessionCurrent"))
        val pinScreen = section(service, "private fun showVaultPin(", "private fun beginDeviceVerifiedReset(")
        assertTrue(pinScreen.contains("val individualPinRequest = pendingClipPinAction"))
        assertTrue(pinScreen.contains("pendingClipPinAction !== individualPinRequest"))
        assertTrue(pinScreen.indexOf("pendingClipPinAction !== individualPinRequest") < pinScreen.indexOf("submitPendingClipPin(individualPinRequest, panel, pin)"))
        assertTrue(pinScreen.contains("pin.fill(" + "'\\u0000'" + ")"))
        assertTrue(submit.contains("if (!isCurrentClipPinRequest(request, panel))"))
        assertTrue(submit.contains("if (pendingClipPinAction === request && vaultPinPanel === panel)"))
        assertTrue(submit.contains("pin.fill(" + "'\\u0000'" + ")"))
        assertTrue(submit.contains("pendingClipPinAction = null"))
        assertTrue(submit.contains("انتهى طلب هذا المقطع"))
        assertTrue(submit.contains("clipManager.runPinOperation(request.clipId, request.action, pin)"))
        assertTrue(submit.indexOf("isCurrentClipPinRequest(request, panel)") < submit.indexOf("clipManager.runPinOperation"))
    }

    @Test
    fun shareReturnCarriesOnlyFieldAndTimeAndRebuildsTheList() {
        val service = read("ime/ArabicImeService.kt")
        val returnSource = read("clip/ShareReturn.kt")

        assertTrue(service.contains("shareReturn.begin(key, SystemClock.elapsedRealtime())"))
        assertTrue(service.contains("shareReturn.consume(key, SystemClock.elapsedRealtime())"))
        assertTrue(service.contains("if (returnToList)"))
        assertTrue(service.contains("showClipList()"))
        assertFalse(service.contains("ViewerState"))
        assertFalse(service.contains("ShareSource"))
        val declaration = returnSource.indexOf("class ShareReturn")
        assertTrue(declaration >= 0)
        val implementation = returnSource.substring(declaration)
        assertFalse(implementation.contains("clipId"))
        assertFalse(implementation.contains("history"))
        assertFalse(implementation.contains("scrollY"))
    }

    @Test
    fun optionsWindowIsAnInPanelLayerDismissedOnlyByOutsideTap() {
        val panel = read("clip/ClipboardPanel.kt")
        val options = section(panel, "private fun openOptions(id: Long)", "private fun closeOptions()")
        val close = section(panel, "private fun closeOptions()", "private fun refreshOptionsState()")
        val sessionApi = section(panel, "private fun hasCurrentOptionsWindow(clipId: Long)", "private fun openOptions(")

        assertTrue(options.contains("optionsSession.open(id)"))
        assertTrue(close.contains("optionsSession.close()"))
        assertTrue(sessionApi.contains("!disposed"))
        assertTrue(sessionApi.contains("cardLayer?.parent === view"))
        assertTrue(sessionApi.contains("cardClipId == clipId"))
        assertTrue(sessionApi.contains("optionsSession.tokenFor(clipId)"))
        assertTrue(sessionApi.contains("optionsSession.isCurrent(clipId, token)"))
        assertTrue(options.contains("layer.setOnClickListener { closeOptions() }"))
        assertTrue(options.contains("box.isClickable = true"))
        assertTrue(options.contains("view.addView(layer, FrameLayout.LayoutParams("))
        assertFalse(options.contains("AlertDialog"))
        assertFalse(options.contains("PopupWindow"))
        assertFalse(options.contains("startActivity"))
    }

    @Test
    fun pinButtonRemainsIndependentFromTheThreeDotsOptionsButton() {
        val panel = read("clip/ClipboardPanel.kt")
        val row = section(panel, "private fun rowView(meta: ClipMeta)", "private fun clearRenderedText")
        val pin = section(panel, "private fun pinButton(meta: ClipMeta): ImageView", "private fun togglePinned(")
        val toggle = section(panel, "private fun togglePinned(meta: ClipMeta)", "private fun moreButton(")

        assertTrue(row.contains("card.addView(pinButton(meta)"))
        assertTrue(row.contains("card.addView(moreButton(meta)"))
        assertTrue(pin.contains("if (meta.pinned)"))
        assertTrue(pin.contains("color(ThemeSlot.POPUP_HIGHLIGHT)"))
        assertTrue(pin.contains("b.alpha = 1f"))
        assertTrue(pin.contains("UNPINNED_ALPHA"))
        assertTrue(pin.contains("togglePinned(current)"))
        assertTrue(toggle.contains("manager.run({ it.setPinned(meta.id, !meta.pinned) })"))
    }

    @Test
    fun optionActionsUseTheExistingClipboardCallbacksAndOperations() {
        val panel = read("clip/ClipboardPanel.kt")
        val action = section(panel, "private fun onOptionAction(action: OptionAction)", "private fun deleteFromOptions(")

        assertTrue(action.contains("deleteFromOptions(id)"))
        assertTrue(action.contains("callbacks.onShare(id)"))
        assertTrue(action.contains("callbacks.onEdit(id)"))
        assertTrue(action.contains("manager.run({ it.setPinned(id, !current.pinned) })"))
        assertTrue(action.contains("callbacks.onPaste(id)"))
        assertTrue(action.contains("callbacks.onLock(id)"))
        assertTrue(action.contains("callbacks.onUnlock(id)"))
    }

    @Test
    fun lockAndUnlockLastActionsHaveDedicatedRowIconsAndStoredLabels() {
        val icons = read("clip/ClipRowIcons.kt")
        val panel = read("clip/ClipboardPanel.kt")

        assertTrue(icons.contains("ClipAction.LOCK -> return Kind.LOCK"))
        assertTrue(icons.contains("ClipAction.UNLOCK -> return Kind.UNLOCK"))
        assertTrue(icons.contains("ClipAction.LOCK -> \"قفل\""))
        assertTrue(icons.contains("ClipAction.UNLOCK -> \"فتح قفل\""))
        assertTrue(panel.contains("ClipRowIcons.Kind.LOCK -> R.drawable.ic_clip_lock"))
        assertTrue(panel.contains("ClipRowIcons.Kind.UNLOCK -> R.drawable.ic_clip_unlock"))
        val lockedLine = panel.substring(
            panel.indexOf("private fun metaLine("),
            panel.indexOf("private fun rowView(", panel.indexOf("private fun metaLine("))
        )
        assertTrue(lockedLine.contains("ClipRowIcons.actionLabel(meta.lastAction)"))
        assertTrue(lockedLine.contains("meta.lastActionAt"))
        assertTrue(lockedLine.contains("DateUtils.getRelativeTimeSpanString"))
    }

    @Test
    fun fullViewerSourcesAndNavigationAreAbsent() {
        for (name in listOf(
            "clip/ClipViewerPanel.kt",
            "clip/ViewerOverlay.kt",
            "clip/ViewerMessages.kt",
            "clip/ViewerLimits.kt",
            "clip/ClipLineIndex.kt",
            "clip/ViewBatcher.kt"
        )) assertFalse("$name must be removed", File(root + name).exists())
        assertTrue("CopyLimits stays because ClipShareEngine uses the capped text reader", File(root + "clip/CopyLimits.kt").isFile)
        assertTrue(read("clip/ClipShareEngine.kt").contains("ClipTextReader.readCapped"))

        val service = read("ime/ArabicImeService.kt")
        val keyboard = read("KeyboardView.kt")
        assertFalse(service.contains("openViewer"))
        assertFalse(service.contains("ViewerState"))
        assertFalse(service.contains("ShareSource.VIEWER"))
        assertFalse(service.contains("onComputeInsets"))
        assertFalse(keyboard.contains("showOverlay"))
        assertFalse(keyboard.contains("isOverlayOpen"))
        assertTrue(keyboard.contains("showExclusive"))
        assertTrue(keyboard.contains("closeExclusive"))
    }

    @Test
    fun sensitiveImeSurfacesKeepFlagSecureWithoutViewerOverlayState() {
        val service = read("ime/ArabicImeService.kt")
        val sync = section(service, "private fun syncClipboardWindowSecurity()", "private fun closeExclusiveAndSync()")

        assertTrue(sync.contains("it.isPanelOpen() || it.isExclusiveOpen()"))
        assertTrue(sync.contains("FLAG_SECURE"))
        assertFalse(sync.contains("isOverlayOpen"))
        assertTrue(service.contains("syncClipboardWindowSecurity()"))
    }
}
