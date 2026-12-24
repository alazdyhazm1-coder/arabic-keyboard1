package com.arabicsmart.keyboard

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * فحوص بنيوية لمصدر ClipboardPanel (8.1 §4): ترتيب الشريط السفلي والصف وصفحة المعلومات.
 * هي فحوص نصية على الشيفرة كبقية فحوص R11 البنيوية؛ لا تثبت المظهر ولا سلوك Android الفعلي (هاتف).
 */
class ClipPanelStructureTest {

    private val root = "src/main/java/com/arabicsmart/keyboard/keyboard/"
    private val panel get() = File(root + "clip/ClipboardPanel.kt").readText(Charsets.UTF_8)
    private val service get() = File(root + "ime/ArabicImeService.kt").readText(Charsets.UTF_8)

    private fun section(text: String, from: String, to: String): String {
        val a = text.indexOf(from)
        val b = text.indexOf(to, a + from.length)
        assertTrue("section $from", a >= 0 && b > a)
        return text.substring(a, b)
    }

    @Test
    fun oldTextControlRowAndPermanentStatsAreGone() {
        val p = panel

        assertFalse(p.contains("buildTopBar"))
        assertFalse(p.contains("content.addView(buildStatusBlock())"))
        assertFalse(p.contains("button(\"رجوع\")"))
        assertFalse(p.contains("button(\"إدارة\")"))
        assertFalse(p.contains("manageButton.text"))
    }

    @Test
    fun bottomBarHasFourIconsInTheSpecifiedOrderWithoutVisibleLabels() {
        val bar = section(panel, "private fun buildBottomBar()", "private fun barIcon(")

        val order = Regex("R\\.drawable\\.(ic_clip_[a-z]+)").findAll(bar).map { it.groupValues[1] }.toList()

        assertEquals(listOf("ic_clip_back", "ic_clip_new", "ic_clip_manage", "ic_clip_info"), order)
        assertTrue(bar.contains("for (button in listOf(back, create, manageButton, infoButton))"))
        assertTrue(bar.contains("dp(BOTTOM_BAR_DP)"))
        assertTrue(panel.contains("BOTTOM_BAR_DP = 48"))

        val icon = section(panel, "private fun barIcon(", "/** يبدّل بين القائمة")

        assertTrue(icon.contains("b.contentDescription = description"))
        assertFalse(icon.contains("b.text"))
        assertTrue(panel.contains("\"رجوع\""))
        assertTrue(panel.contains("\"مقطع جديد\""))
        assertTrue(panel.contains("\"إدارة\""))
        assertTrue(panel.contains("\"معلومات الحافظة\""))
    }

    @Test
    fun backKeepsItsCurrentBehaviourAndNewClipGoesThroughTheCallback() {
        val bar = section(panel, "private fun buildBottomBar()", "private fun barIcon(")

        assertTrue(bar.contains("callbacks.onBack()"))
        assertTrue(bar.contains("callbacks.onNewClip()"))
        assertTrue(service.contains("openEditScreen(ClipEditLogic.NEW_CLIP_KEY)"))
        assertEquals(1, Regex("ClipEditActivity\\.intent\\(").findAll(service).count())
    }

    @Test
    fun infoPageReplacesTheListInsideTheSameFrameAndIsReadOnly() {
        val info = section(panel, "private fun buildInfoPage()", "private fun buildStatusBlock()")
        val chrome = section(panel, "private fun refreshChrome()", "fun reload()")

        assertTrue(chrome.contains("listView.visibility = if (infoOpen) View.GONE else View.VISIBLE"))
        assertTrue(chrome.contains("infoPage.visibility = if (infoOpen) View.VISIBLE else View.GONE"))
        assertTrue(panel.contains("frame.addView(\n            infoPage,"))
        assertFalse(info.contains("Switch"))
        assertFalse(info.contains("CheckBox"))
        assertFalse(info.contains("setOnClickListener"))
        assertFalse(info.contains("settings.enabled ="))
        assertTrue(chrome.contains("يمكن تغيير ذلك من إعدادات التطبيق"))
        assertFalse(panel.contains("startActivity"))
    }

    @Test
    fun infoPageIsToggledByTheSameButtonAndBarStaysVisible() {
        val toggle = section(panel, "private fun toggleInfo()", "private fun buildInfoPage()")

        assertTrue(toggle.contains("infoOpen = !infoOpen"))
        assertTrue(toggle.contains("refreshChrome()"))
        // الشريط جزء من content لا من الإطار: لا يُخفى مع صفحة المعلومات.
        assertTrue(panel.contains("content.addView(buildBottomBar())"))
    }

    @Test
    fun rowOrderIsActionSlotThenTextThenPinThenDots() {
        val row = section(panel, "private fun rowView(", "/** معاينة الصف")
        val slot = row.indexOf("card.addView(actionSlot(meta)")
        val text = row.indexOf("card.addView(column, LinearLayout.LayoutParams(0, fill, 1f))")
        val pin = row.indexOf("card.addView(pinButton(meta)")
        val more = row.indexOf("card.addView(moreButton(meta)")

        // RTL: أول إضافة = أقصى اليمين. آخر إجراء يمين النص دائمًا، لا يسار النص.
        assertTrue(slot > 0 && text > slot && pin > text && more > pin)
        assertTrue(panel.contains("ACTION_SLOT_DP = 32"))
        assertTrue(panel.contains("PIN_WIDTH_DP = 36"))
    }

    @Test
    fun rowTextComesFromCompactPreviewNotFromTheOldPreviewAlone() {
        val apply = section(panel, "private fun applyPreview(", "private fun actionSlot(")
        val row = section(panel, "private fun rowView(", "/** معاينة الصف")

        assertTrue(apply.contains("CompactPreview.build(meta.preview, meta.previewTail, meta.charCount)"))
        assertTrue(apply.contains("paint.measureText(candidate) <= available"))
        assertFalse(apply.contains("textSize ="))
        assertFalse(row.contains("preview.text = meta.preview"))
        assertTrue(row.contains("applyPreview(preview, meta)"))
    }

    @Test
    fun actionSlotIsDrivenByRecentIdAndTheStoredActionAndStaysReservedWhenEmpty() {
        val slot = section(panel, "private fun actionSlot(", "/** أيقونة تثبيت مستقلة")

        assertTrue(slot.contains("ClipRowIcons.actionKindFor(meta, recentId)"))
        assertTrue(slot.contains("?: return View(context)"))
        assertTrue(slot.contains("R.drawable.ic_clip_pin_off"))
        assertTrue(panel.contains("recentId = snapshot.recentId"))
        // أيقونة التثبيت تبقى خانة مستقلة تعكس الحالة المخزنة.
        assertTrue(panel.contains("private fun pinButton(meta: ClipMeta): ImageView"))
    }

    @Test
    fun deleteUnpinnedUsesAStandaloneConfirmationWithTheApprovedTextAndAtomicManagerCall() {
        val confirm = section(panel, "private fun showDeleteUnpinnedConfirm()", "private fun closeConfirm()")

        assertTrue(confirm.contains("تأكيد الحذف"))
        assertTrue(confirm.contains("سيؤدي الاستمرار إلى حذف جميع المقاطع غير المثبتة من الحافظة. لن تتأثر المقاطع المثبتة."))
        assertTrue(confirm.contains("button(\"حذف\")"))
        assertTrue(confirm.contains("button(\"إلغاء\")"))
        // لا حذف قبل «حذف»: الاستدعاء داخل زر الحذف فقط.
        assertEquals(1, Regex("manager\\.deleteUnpinned").findAll(panel).count())
        assertTrue(confirm.indexOf("manager.deleteUnpinned") > confirm.indexOf("button(\"حذف\")"))
        assertFalse(panel.contains("confirmButton(\n            \"حذف غير المثبتة\""))
        // «مسح الكل» يبقى منفصلًا بتأكيده الحالي.
        assertTrue(panel.contains("\"تأكيد مسح الكل (مع المثبتة)\""))
    }

    @Test
    fun manageModeMakesTheWholeRowIncludingTheCheckboxSelectable() {
        val row = section(panel, "private fun rowView(", "/** معاينة الصف")

        assertTrue(row.contains("card.setOnClickListener { toggleSelection(meta.id) }"))
        assertTrue(row.contains("check.isClickable = false"))
        assertTrue(row.contains("column.isClickable = false"))
        assertTrue(panel.contains("private fun toggleSelection(id: Long)"))
        assertTrue(panel.contains("selected.retainAll(items.map { it.id }.toSet())"))
    }

    @Test
    fun vaultLockInvalidatesClipboardOverlaysAndViewerContent() {
        assertTrue(panel.contains("private val vaultLockListener"))
        assertTrue(panel.contains("closeCard()"))
        assertTrue(panel.contains("closeBar()"))
        assertTrue(panel.contains("selected.clear()"))
        assertTrue(panel.contains("items = emptyList()"))
        assertTrue(panel.contains("reloadGate.next()"))
        assertTrue(panel.contains("reloadGate.isCurrent(token)"))

        val viewer = File(root + "clip/ClipViewerPanel.kt").readText(Charsets.UTF_8)
        assertTrue(viewer.contains("manager.addVaultLockListener(vaultLockListener)"))
        assertTrue(viewer.contains("callbacks.onBack()"))
        assertTrue(viewer.contains("currentText = \"\""))

        val share = File(root + "clip/ClipShareEngine.kt").readText(Charsets.UTF_8)
        assertTrue(share.contains("manager.addVaultLockListener(vaultLockListener)"))
        assertTrue(share.contains("gate.cancelAll()"))

        val factory = File(root + "clip/ClipRouterFactory.kt").readText(Charsets.UTF_8)
        assertTrue(share.contains("private val shareFiles = ShareFiles(shareDirectory)"))
        assertTrue(share.contains("shareFiles.cleanup()"))
        assertFalse(factory.contains("ShareFiles("))

        assertTrue(service.contains("clipManager.addVaultLockListener(vaultLockListener)"))
        assertTrue(service.contains("clipPaster.stop()"))
        assertTrue(service.contains("inputToken++"))

        val editor = File(root + "settings/ClipEditActivity.kt")
            .readText(Charsets.UTF_8)
        assertTrue(editor.contains("manager.addVaultLockListener(vaultLockListener)"))
        assertTrue(editor.contains("drafts.delete(clipId)"))
        assertTrue(editor.contains("session.clearSensitiveState()"))
        assertTrue(editor.contains("if (encryptedClip)"))
        assertTrue(editor.contains("session.encryptedClip = encryptedClip"))
    }

    @Test
    fun greenKeyboardClipboardEntryButtonIsUntouched() {
        val kb = File(root + "KeyboardView.kt").readText(Charsets.UTF_8)

        assertTrue(kb.contains("ToolIds.CLIPBOARD"))
    }

    @Test
    fun pausedAndCaptureTogglesAreNotInThePanelAnymore() {
        val p = panel

        assertFalse(p.contains("pauseButton"))
        assertFalse(p.contains("captureButton"))
        assertFalse(p.contains("settings.paused"))
        assertFalse(p.contains("movePinned"))
    }


    @Test
    fun individualLockActionIsLimitedToEligibleRowsInTheDotsBarAndUsesTheBoundClipId() {
        val eligibility = section(panel, "private fun supportsIndividualLock(", "private fun barActionsFor(")
        val actions = section(panel, "private fun barActionsFor(", "private fun openBar(")
        val open = section(panel, "private fun openBar(", "private fun closeBar(")
        val dispatch = section(panel, "private fun onBarAction(", "private fun deleteFromBar(")

        assertTrue(eligibility.contains("meta.storageState == StorageState.ACTIVE"))
        assertTrue(eligibility.contains("meta.pendingKind == PendingKind.NONE"))
        assertTrue(eligibility.contains("meta.formatVersion == BodyFormat.ENCRYPTED_V1"))
        assertTrue(actions.contains("BarAction.LOCK_UNLOCK"))
        assertTrue(open.contains("val actions = barActionsFor(meta)"))
        assertTrue(open.contains("for (action in actions)"))
        assertTrue(open.contains("meta.locked"))
        assertTrue(open.contains("actions.size"))
        assertTrue(dispatch.contains("val id = barClipId"))
        assertTrue(dispatch.contains("if (current.locked) callbacks.onUnlock(id) else callbacks.onLock(id)"))
        assertFalse(dispatch.contains("selected.first"))
    }

    @Test
    fun lockedRowsShowProtectedCopyAndNeutralMetadataUntilAnActualPreviewExists() {
        val metaLine = section(panel, "private fun metaLine(", "    /**")
        val preview = section(panel, "private fun applyPreview(", "    private fun actionSlot(")

        assertTrue(metaLine.contains("meta.locked &&"))
        assertTrue(metaLine.contains("return \"محتوى محمي\""))
        val protectedBranch = metaLine.substring(
            metaLine.indexOf("if (protectedWithoutPreview)"),
            metaLine.indexOf("parts.add(meta.lineCount")
        )
        assertFalse(protectedBranch.contains("lastAction"))
        assertFalse(protectedBranch.contains("updatedAt"))
        assertTrue(preview.contains("meta.locked && meta.preview.isEmpty()"))
        assertTrue(preview.contains("target.text = \"مقطع محمي\""))
        assertTrue(preview.contains("CompactPreview.build(meta.preview, meta.previewTail, meta.charCount)"))

        val actionSlot = section(panel, "private fun actionSlot(", "private fun pinButton(")
        val lockGuard = "if (meta.locked && meta.preview.isEmpty() && meta.previewTail.isNullOrEmpty())"
        val emptySlotReturn = "return View(context)"
        val actionLookup = "ClipRowIcons.actionKindFor(meta, recentId)"
        val lockGuardIndex = actionSlot.indexOf(lockGuard)
        val emptySlotReturnIndex = actionSlot.indexOf(emptySlotReturn)
        val actionLookupIndex = actionSlot.indexOf(actionLookup)

        assertTrue(lockGuardIndex >= 0)
        assertTrue(emptySlotReturnIndex > lockGuardIndex)
        assertTrue(actionLookupIndex > emptySlotReturnIndex)
    }

    @Test
    fun perClipPinCallbacksUseTheSpecializedManagerPathAndNeverUnlockTheWholeVault() {
        val unlockCallback = section(service, "override fun onUnlock(pin: CharArray)", "override fun onReset(pin: CharArray)")
        val submit = section(service, "private fun submitPendingClipPin(", "private fun requestClipboardAccess(")

        assertTrue(unlockCallback.contains("individualPinPanel"))
        assertTrue(unlockCallback.contains("if (individualPinPanel)"))
        assertTrue(unlockCallback.contains("pendingClipPinAction"))
        assertTrue(unlockCallback.indexOf("submitPendingClipPin") < unlockCallback.indexOf("VaultImeBridge.unlock"))
        assertTrue(unlockCallback.contains("انتهى طلب هذا المقطع"))
        assertTrue(unlockCallback.contains("return"))
        assertTrue(submit.contains("clipManager.runPinOperation"))
        assertFalse(submit.contains("VaultImeBridge.unlock"))
        assertFalse(service.contains("VaultManager"))
        assertTrue(service.contains("pendingClipPinAction = null"))
        val closePanels = section(service, "private fun closeClipPanels()", "    /**")
        assertTrue(closePanels.contains("pendingClipPinAction = null"))
        val requestCheck = section(service, "private fun requestClipPinAction(", "private fun isCurrentClipPinRequest(")
        assertTrue(requestCheck.contains("VaultImeBridge.refresh(this)"))
        assertTrue(requestCheck.contains("if (outcome.state.phase != VaultPhase.UNLOCKED)"))
        assertTrue(
            requestCheck.indexOf("VaultImeBridge.refresh(this)") <
                requestCheck.indexOf("if (outcome.state.phase != VaultPhase.UNLOCKED)")
        )
        assertTrue(requestCheck.contains("!keyboard.isPanelOpen()"))
        assertTrue(requestCheck.contains("pendingClipPinAction = null"))
    }

    @Test
    fun lockAndUnlockDrawablesStayOutOfTheKeyboardViewAndFourButtonBottomBar() {
        val keyboard = File(root + "KeyboardView.kt").readText(Charsets.UTF_8)
        val bar = section(panel, "private fun buildBottomBar()", "private fun barIcon(")
        val unlock = File("src/main/res/drawable/ic_clip_unlock.xml").readText(Charsets.UTF_8)

        assertFalse(keyboard.contains("ic_clip_lock"))
        assertFalse(keyboard.contains("ic_clip_unlock"))
        assertFalse(bar.contains("ic_clip_lock"))
        assertFalse(bar.contains("ic_clip_unlock"))
        assertEquals(
            listOf("ic_clip_back", "ic_clip_new", "ic_clip_manage", "ic_clip_info"),
            Regex("R\\.drawable\\.(ic_clip_[a-z]+)").findAll(bar).map { it.groupValues[1] }.toList()
        )
        assertTrue(unlock.contains("android:width") && unlock.contains("24dp"))
        assertTrue(unlock.contains("android:height") && unlock.contains("24dp"))
        assertTrue(unlock.contains("android:fillColor") && unlock.contains("#FFFFFFFF"))
        assertTrue(unlock.contains("android:viewportWidth") && unlock.contains("24"))
        assertTrue(unlock.contains("android:viewportHeight") && unlock.contains("24"))
    }

    @Test
    fun lockBarActionIconAndDescriptionReflectTheCurrentLockState() {
        val open = section(panel, "private fun openBar(", "private fun closeBar(")
        val eligibility = section(panel, "private fun supportsIndividualLock(", "private fun barActionsFor(")
        val actions = section(panel, "private fun barActionsFor(", "private fun openBar(")
        val dispatch = section(panel, "private fun onBarAction(", "private fun deleteFromBar(")

        assertTrue(open.contains("action == BarAction.LOCK_UNLOCK && meta.locked"))
        assertTrue(open.contains("R.drawable.ic_clip_unlock"))
        assertTrue(open.contains("action.icon"))
        assertTrue(open.contains("فتح قفل المقطع"))
        assertTrue(open.contains("قفل المقطع"))
        assertTrue(eligibility.contains("meta.storageState == StorageState.ACTIVE"))
        assertTrue(eligibility.contains("meta.pendingKind == PendingKind.NONE"))
        assertTrue(eligibility.contains("meta.formatVersion == BodyFormat.ENCRYPTED_V1"))
        assertTrue(actions.contains("BarAction.LOCK_UNLOCK"))
        assertTrue(dispatch.contains("val id = barClipId"))
        assertTrue(dispatch.contains("if (current.locked) callbacks.onUnlock(id) else callbacks.onLock(id)"))
    }

    @Test
    fun longPressUnlocksOnlyEligibleLockedClipsAndKeepsOrdinaryPaste() {
        val row = section(panel, "private fun rowView(", "/** معاينة الصف")
        val longPress = section(row, "column.setOnLongClickListener {", "column.setOnClickListener {")
        val tap = section(row, "column.setOnClickListener {", "card.addView(column")

        assertTrue(longPress.contains("if (meta.locked && supportsIndividualLock(meta))"))
        assertTrue(longPress.contains("callbacks.onUnlock(meta.id)"))
        assertTrue(longPress.contains("} else {"))
        assertTrue(longPress.contains("openCard(meta.id)"))
        assertTrue(longPress.indexOf("callbacks.onUnlock(meta.id)") < longPress.indexOf("openCard(meta.id)"))
        assertTrue(tap.contains("callbacks.onPaste(meta.id)"))
        assertFalse(longPress.contains("callbacks.onPaste(meta.id)"))
    }

    @Test
    fun cardFlashesTheNativeScrollBarForOneSecondOnlyWhenMeasuredScrollable() {
        val flash = section(panel, "private fun flashScrollBarWhenMeasured()", "private fun refreshCardState()")

        assertTrue(panel.contains("SCROLLBAR_FLASH_MS = 1000"))
        assertTrue(flash.contains("addOnGlobalLayoutListener"))
        assertTrue(flash.contains("ScrollMath.isScrollable(ScrollMath.maxScrollY(body.height, viewport))"))
        assertTrue(flash.contains("scroll.flashScrollBar(SCROLLBAR_FLASH_MS)"))
        assertTrue(panel.contains("awakenScrollBars(durationMs)"))
        // لا مقبض مخصص ولا مؤشر كتابة في البطاقة.
        assertFalse(panel.contains("EditText"))
        assertFalse(panel.contains("onTouchEvent"))
    }
}
