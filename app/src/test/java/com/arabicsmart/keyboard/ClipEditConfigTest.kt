package com.arabicsmart.keyboard

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * فحوص ثابتة للمصدر لميزة تعديل عنصر الحافظة: استقلال الشاشة عن الخدمة، وإعدادات الحقل، وتمرير
 * المعرّف فقط، وبنية البطاقة. هي فحوص نصية على الشيفرة، لا تثبت سلوك Android الفعلي (هاتف).
 */
class ClipEditConfigTest {

    private val root = "src/main/java/com/arabicsmart/keyboard/keyboard/"

    private fun read(path: String): String = File(path).readText(Charsets.UTF_8)

    private val activity get() = read(root + "settings/ClipEditActivity.kt")
    private val panel get() = read(root + "clip/ClipboardPanel.kt")
    private val service get() = read(root + "ime/ArabicImeService.kt")
    private val manifest get() = read("src/main/AndroidManifest.xml")

    private fun activityBlock(): String {
        val match = Regex("<activity\\s+android:name=\"\\.settings\\.ClipEditActivity\"[\\s\\S]*?/>").find(manifest)
        assertTrue("activity block missing", match != null)
        return match!!.value
    }

    // ---- Manifest ----

    @Test
    fun activityIsPlainNonExportedAndAdjustResize() {
        val block = activityBlock()

        assertTrue(block.contains("android:exported=\"false\""))
        assertTrue(block.contains("android:windowSoftInputMode=\"adjustResize\""))
    }

    @Test
    fun activityIsNotADialogNorTranslucent() {
        val block = activityBlock()

        assertFalse(block.contains("android:theme"))
        assertFalse(block.contains("Dialog"))
        assertFalse(block.contains("Translucent"))
        assertFalse(block.contains("intent-filter"))
    }

    @Test
    fun noPermissionWasAdded() {
        assertFalse(manifest.contains("<uses-permission"))
    }

    // ---- استقلال الشاشة عن الخدمة والتخزين ----

    @Test
    fun activityDoesNotDependOnTheKeyboardServiceOrInputConnection() {
        val a = activity

        assertFalse(a.contains("ArabicImeService"))
        assertFalse(a.contains("InputMethodService"))
        assertFalse(a.contains("InputConnection"))
        assertFalse(a.contains("currentInputConnection"))
        assertFalse(a.contains("showInputMethodPicker"))
    }

    @Test
    fun activityUsesTheSharedClipManagerAndNoSecondDatabase() {
        val a = activity

        assertTrue(a.contains("ClipManager.get(this)"))
        assertFalse(a.contains("SqliteClipStorage"))
        assertFalse(a.contains("SQLiteDatabase"))
        assertFalse(a.contains("openOrCreateDatabase"))
        assertFalse(a.contains("ClipBodyFiles"))
        // الحفظ الفعلي في منفّذ مستقل عن عمر الشاشة (يعيش عبر التدوير).
        assertTrue(a.contains("session.save(text, ClipEditSaver(manager, drafts))"))
        assertFalse(a.contains("repo.updateText"))

        val saver = read(root + "clip/ClipEditSession.kt")

        assertTrue(saver.contains("repo.updateText(clipId, text)"))
        assertTrue(saver.contains("manager.notifyChanged()"))
        assertTrue(saver.contains("drafts.delete(clipId)"))
    }

    // ---- Intent: المعرّف فقط ----

    @Test
    fun intentCarriesOnlyTheClipId() {
        val a = activity

        assertEquals(1, Regex("putExtra\\(").findAll(a).count())
        assertTrue(a.contains("putExtra(EXTRA_CLIP_ID, clipId)"))
        assertFalse(a.contains("EXTRA_TEXT"))
        assertFalse(a.contains("setData"))
        assertFalse(a.contains("getStringExtra"))
        assertTrue(a.contains("getLongExtra(EXTRA_CLIP_ID"))
    }

    @Test
    fun serviceLaunchesTheActivityWithNewTaskAndNoExtraText() {
        val s = service

        assertTrue(
            s.contains("startActivity(ClipEditActivity.intent(this, id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))")
        )

        val start = s.indexOf("private fun openEditScreen")
        val end = s.indexOf("private fun openViewer")

        assertTrue(start > 0 && end > start)
        assertFalse(s.substring(start, end).contains("putExtra"))
        assertFalse(s.substring(start, end).contains("readText"))
    }

    // ---- الحقل والتركيز ----

    @Test
    fun editTextIsConfiguredAsSpecified() {
        val a = activity

        assertTrue(a.contains("InputType.TYPE_TEXT_FLAG_MULTI_LINE"))
        assertTrue(a.contains("InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS"))
        assertTrue(a.contains("EditorInfo.IME_FLAG_NO_EXTRACT_UI"))
        assertTrue(a.contains("editText.gravity = Gravity.TOP"))
        // محدَّث بقرار 8.1-د (إصلاح اتجاه النص العربي والمختلط): كان FIRST_STRONG وVIEW_START.
        // انظر ClipEditBidiConfigTest.
        assertTrue(a.contains("View.TEXT_DIRECTION_ANY_RTL"))
        assertTrue(a.contains("View.TEXT_ALIGNMENT_GRAVITY"))
        // يملأ المساحة بين الشريط العلوي وزر الحفظ: ارتفاع 0 ووزن 1.
        assertTrue(a.contains("LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)"))
    }

    @Test
    fun activityNeverRequestsFocusOrShowsTheKeyboardOnOpen() {
        val a = activity

        assertFalse(a.contains("requestFocus"))
        assertFalse(a.contains("showSoftInput"))
        assertFalse(a.contains("toggleSoftInput"))
        assertFalse(a.contains("SOFT_INPUT_STATE_ALWAYS_VISIBLE"))
        // الجذر هو من يأخذ التركيز الأولي.
        assertTrue(a.contains("root.isFocusableInTouchMode = true"))
    }

    @Test
    fun firstTapMovesCursorToEndOnlyOnce() {
        val a = activity

        assertTrue(a.contains("if (!firstTapDone && event.actionMasked == MotionEvent.ACTION_UP && loaded)"))
        assertTrue(a.contains("firstTapDone = true"))
        assertTrue(a.contains("editText.setSelection(editText.text.length)"))
        assertEquals(1, Regex("setSelection\\(editText\\.text\\.length\\)").findAll(a).count())
    }

    // ---- الحفظ ----

    @Test
    fun saveReadsTheEditTextDirectlyAndNeverTrims() {
        val a = activity

        val start = a.indexOf("private fun save()")
        val end = a.indexOf("private fun failSave")

        assertTrue(start > 0 && end > start)

        val save = a.substring(start, end)

        assertTrue(save.contains("val text = editText.text.toString()"))
        assertFalse(a.contains("trim("))
        assertFalse(a.contains("trimStart"))
        assertFalse(a.contains("trimEnd"))
        assertTrue(save.contains("saveButton.isEnabled = false"))
        assertTrue(save.contains("finish()"))
        // عند الفشل لا يُغلق ولا يُفقد النص.
        assertFalse(a.substring(a.indexOf("private fun failSave"), a.indexOf("override fun onBackPressed")).contains("finish()"))
    }

    @Test
    fun allBackPathsShareOneDecision() {
        val a = activity

        assertEquals(1, Regex("fun requestExit\\(").findAll(a).count())
        assertTrue(a.contains("back.setOnClickListener { requestExit() }"))
        assertTrue(a.contains("override fun onBackPressed()"))
        // الشريط + onBackPressed + رد النداء الحديث = ثلاثة مسارات إلى القرار نفسه.
        assertEquals(3, Regex("requestExit\\(\\)").findAll(a).count() - 1)
        assertTrue(a.contains("ClipEditLogic.onBack(original, current)"))
    }

    @Test
    fun discardDialogHasTheSpecifiedTitleAndChoices() {
        val m = read(root + "clip/ClipEditLogic.kt")

        assertTrue(m.contains("const val DISCARD_TITLE = \"تجاهل التعديلات؟\""))
        assertTrue(m.contains("const val DISCARD = \"تجاهل\""))
        assertTrue(m.contains("const val KEEP_EDITING = \"متابعة التعديل\""))
        assertFalse(m.contains("trim("))
    }

    @Test
    fun stateIsRestoredWithoutReloadingFromStorage() {
        val a = activity

        assertTrue(a.contains("override fun onRetainNonConfigurationInstance"))
        assertTrue(a.contains("override fun onSaveInstanceState"))
        assertTrue(a.contains("ClipEditLogic.startSnapshot(retained, fromBundle)"))
        assertTrue(a.contains("editText.isSaveEnabled = false"))
        // loadFromStorage يُستدعى فقط في فرع عدم وجود حالة.
        // تعريف + استدعاء في onCreate (حين لا توجد حالة محتفظ بها) + استدعاء عند الانتقال إلى عنصر آخر.
        assertEquals(3, Regex("loadFromStorage\\(\\)").findAll(a).count())
        assertTrue(a.contains("lastNonConfigurationInstance as? ClipEditSession"))
        assertTrue(a.contains("session.attach { result -> onSaveResult(result) }"))
        assertTrue(a.contains("session.detach()"))
    }

    // ---- البطاقة المنبثقة ----

    @Test
    fun cardIsAnInPanelLayerNotADialogOrWindowOrActivity() {
        val p = panel

        assertFalse(p.contains("AlertDialog"))
        assertFalse(p.contains("Dialog("))
        assertFalse(p.contains("PopupWindow"))
        assertFalse(p.contains("startActivity"))
        assertFalse(p.contains("WindowManager"))
        // الضغط المطوّل على منطقة النص يفتح البطاقة (بعد نقل المعالج من الصف إلى النص).
        assertTrue(p.contains("column.setOnLongClickListener"))
        assertTrue(p.contains("openCard(meta.id)"))
        assertTrue(p.contains("view.addView(\n            layer,"))
    }

    @Test
    fun cardHasTheFiveActionsInTheSpecifiedOrderAndNothingElse() {
        val p = panel

        val block = Regex("private val CARD_ACTIONS = listOf\\(([\\s\\S]*?)\\)").find(p)
        assertTrue(block != null)

        val names = Regex("CardAction\\.([A-Z]+)").findAll(block!!.groupValues[1]).map { it.groupValues[1] }.toList()

        assertEquals(listOf("DELETE", "SHARE", "EDIT", "PIN", "SEND"), names)
        val cardEnum = Regex("private enum class CardAction[\\s\\S]*?\\n    \\}").find(p)!!.value

        assertEquals(5, Regex("[A-Z]+\\(R\\.drawable").findAll(cardEnum).count())
    }

    @Test
    fun outsideTapClosesTheCardWithoutRunningAnyAction() {
        val p = panel

        assertTrue(p.contains("layer.setOnClickListener { closeCard() }"))
        assertTrue(p.contains("card.isClickable = true"))
    }

    @Test
    fun sendReusesTheExistingPasteCallbackAndNormalTapIsUnchanged() {
        val p = panel

        assertTrue(p.contains("callbacks.onPaste(id)"))
        assertTrue(p.contains("callbacks.onPaste(meta.id)"))
        // «عرض» الموسّع لم يعد له زر في القائمة بعد استبدال قائمة ⋮ النصية (مسألة مفتوحة).
        assertFalse(p.contains("callbacks.onView("))
    }

    @Test
    fun cardShareConfirmsInAStandaloneScreenThenUsesTheSharedShareEngine() {
        val s = service
        val engine = read(root + "clip/ClipShareEngine.kt")

        // R10: مسار مشاركة واحد مشترك؛ المشاركة من القائمة لا تفتح العارض.
        assertTrue(s.contains("requestShare(id, ViewerState.fromList(id))"))
        assertFalse(s.contains("openViewer(id, null, true)"))
        assertEquals(1, Regex("ShareIntents\\.textShare").findAll(engine).count())
    }

    @Test
    fun listObservesRepositoryChangesAndUnregistersOnDetach() {
        val p = panel
        val m = read(root + "clip/ClipManager.kt")

        assertTrue(p.contains("manager.addChangeListener(changeListener)"))
        assertTrue(p.contains("manager.removeChangeListener(changeListener)"))
        assertTrue(m.contains("fun notifyChanged()"))
        assertFalse(activity.contains("ArabicImeService"))
    }

    @Test
    fun storageUpdateDoesNotTouchIdentityOrderOrPinColumns() {
        val sql = read(root + "clip/SqliteClipStorage.kt")
        val start = sql.indexOf("override fun updateContent")
        val end = sql.indexOf("override fun delete(")

        assertTrue(start > 0 && end > start)

        val body = sql.substring(start, end)

        assertFalse(body.contains("created_at"))
        assertFalse(body.contains("updated_at"))
        assertFalse(body.contains("\"pinned\""))
        assertFalse(body.contains("pin_pos"))
        assertTrue(body.contains("\"content_hash\""))
    }

    // ---- R2 (استكمال): الرجوع الحديث والمسودة والحفظ عبر التدوير ----

    @Test
    fun modernBackIsRegisteredAndUnregisteredAndManifestOptsIn() {
        val a = activity

        assertTrue(a.contains("registerOnBackInvokedCallback"))
        assertTrue(a.contains("unregisterOnBackInvokedCallback"))
        assertTrue(a.contains("Build.VERSION.SDK_INT >= 33"))
        assertTrue(activityBlock().contains("android:enableOnBackInvokedCallback=\"true\""))
        // يبقى الدعم التقليدي (Android 10 وما قبل 13) عبر القرار الموحد نفسه.
        assertTrue(a.contains("override fun onBackPressed()"))
        // الحوار لا يُعرض مرتين.
        assertTrue(a.contains("if (discardDialog?.isShowing == true)"))
    }

    @Test
    fun draftIsWrittenOnStopReadOnLoadAndDeletedOnDiscardAndSave() {
        val a = activity

        assertTrue(a.contains("override fun onStop()"))
        assertTrue(a.contains("store.write(snap)"))
        assertTrue(a.contains("store.read(id)"))
        assertTrue(a.contains("ClipEditLogic.chooseStart(stored, draft)"))
        assertTrue(a.contains("manager.run({ store.delete(id) }, { })"))
        // المسودة لا تُكتب فوق نص العنصر المخزّن: لا استدعاء لـupdateText إلا عبر الحفظ.
        assertFalse(a.contains("updateText"))
    }

    @Test
    fun rowHasNoRowLevelTouchHandlerAndTheMoreButtonFillsTheRowHeight() {
        val p = panel
        val start = p.indexOf("private fun rowView(")
        val end = p.indexOf("private fun pinButton(")

        assertTrue(start > 0 && end > start)

        val row = p.substring(start, end)

        // الصف لا يملك معالجًا في الوضع العادي؛ أما وضع الإدارة فيجعل البطاقة كلها
        // قابلة للتحديد عمدًا، بما فيها مربع الاختيار.
        val manageStart = row.indexOf("if (manageMode) {")
        val normalStart = row.indexOf("} else {", manageStart)
        val normalEnd = row.indexOf("val column = LinearLayout(context)", normalStart)
        assertTrue(manageStart >= 0 && normalStart > manageStart && normalEnd > normalStart)

        val manageBranch = row.substring(manageStart, normalStart)
        val normalBranch = row.substring(normalStart, normalEnd)
        assertTrue(manageBranch.contains("card.setOnClickListener { toggleSelection(meta.id) }"))
        assertFalse(normalBranch.contains("card.setOnClickListener"))
        assertFalse(normalBranch.contains("card.isClickable"))
        assertFalse(normalBranch.contains("card.setOnLongClickListener"))

        // النص وحده يلصق ويفتح البطاقة في الوضع العادي.
        assertTrue(row.contains("column.setOnClickListener"))
        assertTrue(row.contains("column.setOnLongClickListener"))

        // التثبيت وزر النقاط يملآن ارتفاع الصف، والنص يأخذ ما بينهما بلا فراغ.
        assertTrue(row.contains("LinearLayout.LayoutParams(dp(PIN_WIDTH_DP), fill)"))
        assertTrue(row.contains("LinearLayout.LayoutParams(dp(MORE_WIDTH_DP), fill)"))
        assertTrue(row.contains("LinearLayout.LayoutParams(0, fill, 1f)"))
        assertFalse(row.contains("setMargins"))
    }

    @Test
    fun threeDotsBarHasFourActionsInTheSpecifiedOrderAndOneBarAtATime() {
        val p = panel

        val block = Regex("private val BAR_ACTIONS = listOf\\(([\\s\\S]*?)\\)").find(p)
        assertTrue(block != null)

        val names = Regex("BarAction\\.([A-Z]+)").findAll(block!!.groupValues[1]).map { it.groupValues[1] }.toList()

        assertEquals(listOf("OPEN", "EDIT", "SHARE", "DELETE"), names)

        // شريط واحد: openBar يغلق السابق أولًا، والطبقة الشفافة تستهلك أي لمسة خارجه.
        assertTrue(p.contains("private fun openBar(id: Long, anchor: View) {\n        closeBar()"))
        assertTrue(p.contains("event.actionMasked == MotionEvent.ACTION_DOWN"))
        assertTrue(p.contains("AbsListView.OnScrollListener"))
        assertTrue(p.contains("refreshBarState()"))
    }

    @Test
    fun pinIconIsIndependentOfTheBarAndReflectsState() {
        val p = panel
        val bar = p.substring(p.indexOf("private enum class BarAction"), p.indexOf("private fun openBar("))

        assertFalse(bar.contains("PIN"))
        assertTrue(p.contains("private fun pinButton(meta: ClipMeta): ImageView"))
        assertTrue(p.contains("if (meta.pinned)"))
        assertTrue(p.contains("UNPINNED_ALPHA"))
        assertTrue(p.contains("setPinned(meta.id, !meta.pinned)"))
    }

    @Test
    fun barActionsReuseExistingLogicWithoutNewPaths() {
        val p = panel

        assertTrue(p.contains("callbacks.onEdit(id)"))
        assertTrue(p.contains("callbacks.onShare(id)"))
        assertTrue(p.contains("manager.run({ it.delete(id) }) { reload() }"))
        assertTrue(p.contains("openCard(id)"))
    }

    @Test
    fun sendWithoutInputConnectionShowsAClearMessageAndNothingElse() {
        val s = service
        val start = s.indexOf("private fun pasteClip")
        val end = s.indexOf("private fun", start + 10)

        assertTrue(start > 0 && end > start)

        val body = s.substring(start, end)

        val issue = body.indexOf("issueClipOperation(id, ClipAccessOperation.PASTE)")
        val read = body.indexOf("it.readText(id)")
        val connectionGuard = body.indexOf("currentInputConnection == null")
        val paste = body.indexOf("clipPaster.paste(text, tokenAtClick, id, authorization.context)")

        assertTrue("PASTE ticket must be issued", issue >= 0)
        assertTrue("ticket must be issued before reading", read > issue)
        assertTrue("missing input connection must be checked", connectionGuard >= 0)
        assertTrue("connection guard must precede starting paste", paste > connectionGuard)
        assertTrue(body.contains("ClipMessages.NO_INPUT_CONNECTION"))
        assertTrue("opaque original context must reach ClipPaster", body.contains("authorization.context"))
        assertFalse("legacy unscoped paste call must be absent", body.contains("clipPaster.paste(text, tokenAtClick)"))
        assertEquals(1, Regex("clipPaster\\.paste").findAll(body).count())
    }
}
