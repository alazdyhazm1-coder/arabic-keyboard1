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
    fun longPressOpensTheLargeCardAndThreeDotsOpenTheAnchoredActionBar() {
        val panel = read("clip/ClipboardPanel.kt")
        val longPress = section(panel, "column.setOnLongClickListener", "column.setOnClickListener")
        val dots = section(panel, "private fun moreButton(", "private enum class BarAction")

        assertTrue(longPress.contains("openCard(meta.id)"))
        assertTrue(dots.contains("openOptions(meta.id, b)"))
        assertTrue(panel.contains("private fun openOptions(id: Long, anchor: View)"))
        assertTrue(panel.contains("private fun openCard(id: Long)"))
        assertFalse(longPress.contains("callbacks.onUnlock"))
    }    @Test
    fun unlockedCardLoadsFullTextOnlyAfterCurrentMetadataChecks() {
        val panel = read("clip/ClipboardPanel.kt")
        val load = section(panel, "private fun loadUnlockedOptionsText(", "private fun isCurrentOptionsTextRequest(")

        assertTrue(load.contains("manager.run({ operations ->"))
        assertTrue(load.contains("operations.meta(id)"))
        assertTrue(load.contains("before == null || before.locked"))
        assertTrue(load.indexOf("before.locked") < load.indexOf("operations.readText(id)"))
        assertTrue(load.indexOf("operations.readText(id)") < load.indexOf("after.locked"))
        assertTrue(load.contains("body.text = result.second"))
        assertFalse(load.contains("CompactPreview"))
        assertFalse(load.contains("openBody"))
    }

    @Test
    fun lockedCardUsesOnlyAllowedPreviewProjectionAndNeverReadsTheBody() {
        val panel = read("clip/ClipboardPanel.kt")
        val locked = section(panel, "private fun applyLockedOptionsPreview(", "private fun loadUnlockedOptionsText(")
        val refresh = section(panel, "private fun refreshOptionsBody(", "private fun optionButton(")

        assertTrue(locked.contains("CompactPreview.buildLockedCardPreview("))
        assertTrue(locked.contains("meta.preview"))
        assertTrue(locked.contains("meta.previewTail"))
        assertFalse(locked.contains("readText"))
        assertFalse(locked.contains("openBody"))
        assertTrue(locked.contains("مقطع محمي"))
        assertTrue(refresh.indexOf("if (meta.locked)") < refresh.indexOf("loadUnlockedOptionsText(meta)"))
    }

    @Test
    fun asynchronousCardTextIsBoundToCurrentSessionRequestAndVisiblePanel() {
        val panel = read("clip/ClipboardPanel.kt")
        val guard = section(panel, "private fun isCurrentOptionsTextRequest(", "private fun refreshOptionsBody(")

        assertTrue(guard.contains("!disposed"))
        assertTrue(guard.contains("view.isAttachedToWindow"))
        assertTrue(guard.contains("view.isShown"))
        assertTrue(guard.contains("cardLayer?.parent === view"))
        assertTrue(guard.contains("cardClipId == clipId"))
        assertTrue(guard.contains("cardTextRequest == requestToken"))
        assertTrue(guard.contains("optionsSession.isCurrent(clipId, sessionToken)"))
        assertTrue(guard.contains("items.firstOrNull { it.id == clipId }?.locked == false"))
    }

    @Test
    fun onlyLargeCardBodyScrollsWhileStatusAndActionsStayFixedAndVisible() {
        val panel = read("clip/ClipboardPanel.kt")
        val card = section(panel, "private fun openCard(id: Long)", "private fun showLockedPreviewLimit()")
        val scroll = section(card, "val scroll = ScrollView(context)", "box.addView(\n            hint")

        assertTrue(scroll.contains("scroll.addView(\n            preview"))
        assertFalse(scroll.contains("hint"))
        assertFalse(scroll.contains("actions"))
        assertTrue(card.indexOf("box.addView(scroll") < card.indexOf("box.addView(\n            hint"))
        assertTrue(card.indexOf("box.addView(\n            hint") < card.indexOf("box.addView(\n            actions"))
        assertTrue(card.contains("scroll.isFillViewport = false"))
        assertTrue(card.contains("scroll.overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS"))
        assertTrue(card.contains("LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)"))
        assertTrue(card.contains("refreshOptionsBody(current)"))

        val actions = section(card, "val actions = LinearLayout(context)", "val scroll = ScrollView(context)")
        assertTrue(actions.contains("actions.orientation = LinearLayout.HORIZONTAL"))
        assertTrue(actions.contains("actions.layoutDirection = View.LAYOUT_DIRECTION_LTR"))
        assertTrue(actions.contains("for (action in ordered)"))
        assertTrue(actions.contains("actions.addView(button"))
        assertFalse(actions.contains("step 3"))
        assertFalse(actions.contains("val row = LinearLayout(context)"))
        val actionsAdd = Regex("""box\.addView\(\s*actions\s*,""").find(card)
        assertTrue("actions must be added directly outside the ScrollView", actionsAdd != null)
        assertTrue(card.indexOf("box.addView(scroll") < actionsAdd!!.range.first)
    }    @Test
    fun staleCardTextIsInvalidatedWhenCardOrPanelClosesOrIsHidden() {
        val panel = read("clip/ClipboardPanel.kt")
        val close = section(panel, "private fun closeOptions()", "private fun refreshOptionsState()")
        val dispose = section(panel, "fun dispose()", "private fun showLockedClipMessage()")
        val detached = section(panel, "override fun onViewDetachedFromWindow(v: View)", "        })")
        val locked = section(panel, "private val vaultLockListener:", "private lateinit var manageButton")
        val visibility = section(panel, "val view = object : FrameLayout(context)", "    private val content = LinearLayout(context)")

        assertTrue(close.contains("invalidateCardText()"))
        assertTrue(dispose.contains("closeOptions()"))
        assertTrue(detached.contains("closeOptions()"))
        assertTrue(locked.contains("closeOptions()"))
        assertTrue(visibility.contains("override fun onVisibilityChanged"))
        assertTrue(visibility.contains("if (visibility != View.VISIBLE)"))
        assertTrue(visibility.contains("invalidateCardText()"))
        assertTrue(visibility.contains("&& isShown) reload()"))
    }

    @Test
    fun startingAnIndividualLockClearsFullTextAndPinReturnRefreshesTheCard() {
        val panel = read("clip/ClipboardPanel.kt")
        val action = section(panel, "private fun onOptionAction(action: OptionAction)", "private fun deleteFromOptions(")
        val refresh = section(panel, "fun refreshOptionsAfterPin(clipId: Long)", "fun optionsSessionTokenForPin(")

        assertTrue(action.indexOf("invalidateCardText()") >= 0)
        assertTrue(action.indexOf("invalidateCardText()") < action.indexOf("callbacks.onLock(id)"))
        assertTrue(action.indexOf("cardTextRequest++") < action.indexOf("callbacks.onUnlock(id)"))
        assertTrue(refresh.contains("reload()"))
    }

    @Test
    fun rowPreviewWidthReservesLockIconOnlyForLockedRowsInNormalMode() {
        val panel = read("clip/ClipboardPanel.kt")
        val preview = section(panel, "private fun applyPreview(", "private fun actionSlot(")
        val sizing = section(panel, "private fun previewReservedWidth(meta: ClipMeta)", "private fun actionSlot(")

        assertTrue(preview.contains("val reserved = previewReservedWidth(meta)"))
        assertTrue(sizing.contains("if (manageMode) return dp(48)"))
        assertTrue(sizing.contains("val lockIconWidth = if (meta.locked) LOCK_ICON_WIDTH_DP else 0"))
        assertTrue(sizing.contains("ACTION_SLOT_DP + PIN_WIDTH_DP + lockIconWidth + MORE_WIDTH_DP"))
    }

    @Test
    fun lockedRowIconIsIndependentAndPlacedBetweenThreeDotsAndPinInVisualRtlOrder() {
        val panel = read("clip/ClipboardPanel.kt")
        val row = section(panel, "private fun rowView(meta: ClipMeta)", "private fun clearRenderedText(")
        val icon = section(panel, "private fun lockedRowIcon(meta: ClipMeta)", "private fun pinButton(meta: ClipMeta)")

        val lock = row.indexOf("lockedRowIcon(meta)")
        val pin = row.indexOf("card.addView(pinButton(meta)")
        val dots = row.indexOf("card.addView(moreButton(meta)")
        assertTrue(row.contains("card.layoutDirection = View.LAYOUT_DIRECTION_RTL"))
        assertTrue(lock >= 0 && lock < pin && pin < dots)
        assertTrue(icon.contains("R.drawable.ic_clip_lock"))
        assertTrue(icon.contains("if (meta.locked) View.VISIBLE else View.GONE"))
        assertTrue(icon.contains("isClickable = false"))
        assertTrue(icon.contains("isFocusable = false"))
        assertFalse(icon.contains("setOnClickListener"))
    }    @Test
    fun policyDeniedLargeCardActionsRemainTouchableForDenialWhileBarActionsStayDisabled() {
        val panel = read("clip/ClipboardPanel.kt")
        val button = section(panel, "private fun optionButton", "private fun showDeleteUnpinnedConfirm")
        val refresh = section(panel, "private fun refreshOptionsState()", "private fun clearOptionHint()")
        val action = section(panel, "private fun onOptionAction", "private fun deleteFromOptions(")
        val denial = section(panel, "private fun showOptionDenial(", "private fun onOptionAction(")
        val bar = section(panel, "private fun openOptions(id: Long, anchor: View)", "private fun updateOptionsBarPosition()")

        assertTrue(button.contains("button.isEnabled = true"))
        assertTrue(button.contains("button.isClickable = true"))
        assertTrue(button.contains("button.alpha = if (optionAllowed(meta, action)) 1f else LOCKED_ACTION_ALPHA"))
        assertTrue(refresh.contains("button.isEnabled = true"))
        assertTrue(refresh.contains("button.isClickable = true"))
        assertTrue(refresh.contains("button.alpha = if (optionAllowed(current, action)) 1f else LOCKED_ACTION_ALPHA"))

        val deniedPath = action.substring(
            action.indexOf("if (!optionAllowed(current, action))"),
            action.indexOf("clearOptionHint()")
        )
        assertTrue(deniedPath.contains("showOptionDenial(current, action)"))
        assertTrue(deniedPath.contains("return"))
        assertFalse(deniedPath.contains("closeOptions()"))
        assertFalse(deniedPath.contains("callbacks.onShare"))
        assertFalse(deniedPath.contains("manager.run"))

        assertTrue(denial.contains("المقطع محمي، ألغ قفله ثم حاول مجددًا"))
        assertTrue(bar.contains("button.isEnabled = action == BarAction.LOCK_UNLOCK || barActionAllowed(current, action)"))
        assertTrue(bar.contains("button.alpha = if (barActionAllowed(current, action)) 1f else LOCKED_ACTION_ALPHA"))
        val barAction = section(panel, "private fun onBarAction(action: BarAction)", "private fun openCard(id: Long)")
        assertTrue(barAction.contains("lockActionDenialMessage(current)"))
        assertTrue(barAction.indexOf("if (!barActionAllowed(current, action))") < barAction.indexOf("when (action)"))

        val lockDenial = section(panel, "private fun lockActionDenialMessage(", "private fun showOptionDenial(")
        assertTrue(lockDenial.contains("StorageState.LEGACY_PLAINTEXT"))
        assertTrue(lockDenial.contains("يلزم تهيئة الخزنة وترحيل هذا المقطع قبل قفله."))
        assertTrue(lockDenial.contains("StorageState.PENDING"))
        assertTrue(lockDenial.contains("المقطع قيد التهيئة، أعد المحاولة بعد اكتمالها."))
        assertTrue(lockDenial.contains("لا يمكن تغيير حماية هذا المقطع حاليًا."))
    }    @Test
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
    fun optionsBarAndLargeCardAreInPanelLayersDismissedByOutsideTap() {
        val panel = read("clip/ClipboardPanel.kt")
        val bar = section(panel, "private fun openOptions(id: Long, anchor: View)", "private fun updateOptionsBarPosition()")
        val card = section(panel, "private fun openCard(id: Long)", "private fun showLockedPreviewLimit()")
        val close = section(panel, "private fun closeOptions()", "private fun refreshOptionsState()")

        assertTrue(bar.contains("optionsSession.open(id)"))
        assertTrue(bar.contains("layer.setOnClickListener { closeOptions() }"))
        assertTrue(bar.contains("view.addView(layer"))
        assertTrue(card.contains("layer.setOnClickListener { closeOptions() }"))
        assertTrue(card.contains("box.isClickable = true"))
        assertTrue(card.contains("box.setOnClickListener"))
        assertTrue(close.contains("optionsSession.close()"))
        assertTrue(close.contains("invalidateCardText()"))
        assertTrue(panel.contains("optionsSession.isCurrent(clipId, token)"))
    }    @Test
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
    fun floatingBarUsesSharedRootVisibleRectsAndNeverMixesScreenCoordinates() {
        val panel = read("clip/ClipboardPanel.kt")
        val bar = section(panel, "private fun openOptions(id: Long, anchor: View)", "private fun updateOptionsBarPosition()")
        val position = section(panel, "private fun updateOptionsBarPosition()", "private fun onBarAction(")
        val scroll = section(panel, "listView.setOnScrollListener(", "emptyText = text(")

        val names = listOf("BarAction.DELETE", "BarAction.SHARE", "BarAction.EDIT", "BarAction.EXPAND", "BarAction.LOCK_UNLOCK")
        var cursor = -1
        for (name in names) {
            val next = bar.indexOf(name)
            assertTrue("$name must follow the prior action", next > cursor)
            cursor = next
        }
        assertTrue(bar.contains("button.isEnabled = action == BarAction.LOCK_UNLOCK || barActionAllowed(current, action)"))
        assertTrue(position.contains("anchor.getGlobalVisibleRect(anchorVisible)"))
        assertTrue(position.contains("view.getGlobalVisibleRect(panelVisible)"))
        assertTrue(position.contains("anchor.rootView !== root"))
        assertTrue(position.contains("anchorVisible.top - panelVisible.top"))
        assertTrue(position.contains("anchorVisible.centerX() - hostVisible.left"))
        assertTrue(position.contains("panelVisible.left - hostVisible.left"))
        assertTrue(position.contains("view.rootView"))
        assertTrue(position.contains("val height = dp(48)"))
        assertTrue(position.contains("listView.getPositionForView(anchor)"))
        assertTrue(position.contains("(anchor.tag as? Long) != clipId"))
        assertFalse(position.contains("getLocationOnScreen"))
        assertFalse(position.contains("getLocationInWindow"))
        assertTrue(scroll.contains("updateOptionsBarPosition()"))
        assertTrue(position.contains("layer.bringToFront()"))
    }

    @Test
    fun expandRemainsAvailableWhenIndividualLockPolicyRejectsLockUnlock() {
        val panel = read("clip/ClipboardPanel.kt")
        val allowed = section(panel, "private fun barActionAllowed", "private fun barActionIcon")
        val action = section(panel, "private fun onBarAction(", "private fun openCard(")
        val card = section(panel, "private fun openCard(id: Long)", "private fun showLockedPreviewLimit()")
        val lockedPreview = section(panel, "private fun applyLockedOptionsPreview(", "private fun loadUnlockedOptionsText(")

        assertTrue(allowed.contains("BarAction.EXPAND -> true"))
        assertTrue(allowed.contains("BarAction.LOCK_UNLOCK -> optionAllowed(meta, OptionAction.LOCK_UNLOCK)"))
        assertFalse(allowed.contains("BarAction.EXPAND -> optionAllowed(meta, OptionAction.LOCK_UNLOCK)"))
        assertTrue(action.contains("BarAction.EXPAND -> openCard(id)"))
        assertTrue(card.contains("refreshOptionsBody(current)"))
        assertTrue(lockedPreview.contains("meta.preview"))
        assertTrue(lockedPreview.contains("meta.previewTail"))
        assertFalse(lockedPreview.contains("readText("))
        assertFalse(lockedPreview.contains("openBody("))
    }

    @Test
    fun expandBarUsesDedicatedOutwardFullscreenVectorDrawable() {
        val panel = read("clip/ClipboardPanel.kt")
        val icon = File("src/main/res/drawable/ic_clip_expand.xml")

        assertTrue(panel.contains("BarAction.EXPAND -> R.drawable.ic_clip_expand"))
        assertTrue(icon.isFile)
        val xml = icon.readText(Charsets.UTF_8)
        assertTrue(xml.contains("<vector"))
        assertTrue(xml.contains("android:pathData"))
        assertTrue(xml.contains("M7,14H5"))
    }

    @Test
    fun outsideBarTapOnlyDismissesAndExpandUsesTheSameLargeCardAsLongPress() {
        val panel = read("clip/ClipboardPanel.kt")
        val action = section(panel, "private fun onBarAction(", "private fun openCard(")
        val longPress = section(panel, "column.setOnLongClickListener", "column.setOnClickListener")

        assertTrue(action.contains("BarAction.EXPAND -> openCard(id)"))
        assertTrue(longPress.contains("openCard(meta.id)"))
        assertTrue(action.contains("BarAction.DELETE -> deleteFromOptions(id)"))
        assertTrue(action.contains("callbacks.onShare(id)"))
        assertTrue(action.contains("callbacks.onEdit(id)"))
        assertTrue(action.contains("callbacks.onLock(id)"))
        assertTrue(action.contains("callbacks.onUnlock(id)"))
    }

    @Test
    fun largeCardUsesContrastingThemeSurfaceAndHasCloseControlAtTopRight() {
        val panel = read("clip/ClipboardPanel.kt")
        val card = section(panel, "private fun openCard(id: Long)", "private fun showLockedPreviewLimit()")

        assertTrue(card.contains("rounded(CARD_SURFACE_COLOR, 4)"))
        assertTrue(panel.contains("CARD_SURFACE_COLOR = 0xFF37474F.toInt()"))
        assertTrue(card.contains("preview.setTextColor(0xFFFFFFFF.toInt())"))
        assertTrue(card.contains("text(14f, ThemeSlot.POPUP_TEXT)"))
        assertTrue(card.contains("preview.gravity = Gravity.START"))
        assertTrue(card.contains("val close = iconButton(R.drawable.ic_clip_close"))
        assertTrue(card.contains("close.setColorFilter(0xFFFFFFFF.toInt())"))
        assertTrue(card.contains("header.layoutDirection = View.LAYOUT_DIRECTION_RTL"))
        assertTrue(card.contains("(view.width * 0.80f)"))
        assertTrue(card.contains("layer.setOnClickListener { closeOptions() }"))
    }

    @Test
    fun lockedCardScrollAttemptShowsOnlyTheSpecifiedFloatingWarning() {
        val panel = read("clip/ClipboardPanel.kt")
        val card = section(panel, "private fun openCard(id: Long)", "private fun showLockedPreviewLimit()")
        val warning = section(panel, "private fun showLockedPreviewLimit()", "private fun closeOptions()")

        assertTrue(card.contains("current.locked && lockedScrollAttempt && atEndOrShort"))
        assertTrue(card.contains("showLockedPreviewLimit()"))
        assertTrue(warning.contains("النص مقفل، ألغ القفل لعرض المحتوى!"))
        assertFalse(card.contains("operations.readText"))
        assertFalse(card.contains("callbacks.onUnlock"))
        assertTrue(card.contains("CompactPreview") == false)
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
    fun windowSecuritySyncUsesTheRealClipboardPanelAndChangesImeWindowFlags() {
        val service = read("ime/ArabicImeService.kt")
        val sync = section(service, "private fun syncClipboardWindowSecurity()", "private fun closeExclusiveAndSync()")

        assertTrue(sync.contains("clipboardPanel?.let"))
        assertTrue(sync.contains("panel.view.parent === keyboard"))
        assertTrue(sync.contains("panel.view.visibility == View.VISIBLE"))
        assertTrue(sync.contains("ImeWindowSecurityPolicy.requiresSecureFlag("))
        assertTrue(sync.contains("imeWindow.addFlags(WindowManager.LayoutParams.FLAG_SECURE)"))
        assertTrue(sync.contains("imeWindow.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)"))
        assertFalse(sync.contains("it.isPanelOpen() || it.isExclusiveOpen()"))
        assertFalse(sync.contains("isOverlayOpen"))
        assertTrue(service.contains("syncClipboardWindowSecurity()"))
    }
}
