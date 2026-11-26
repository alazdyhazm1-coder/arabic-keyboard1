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
        assertTrue(a.contains("repo.updateText(clipId, text)"))
        assertTrue(a.contains("manager.notifyChanged()"))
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
        assertTrue(a.contains("View.TEXT_DIRECTION_FIRST_STRONG"))
        assertTrue(a.contains("View.TEXT_ALIGNMENT_VIEW_START"))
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
        assertEquals(2, Regex("requestExit\\(\\)").findAll(a).count() - 1)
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
        assertEquals(2, Regex("loadFromStorage\\(\\)").findAll(a).count())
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
        assertTrue(p.contains("card.setOnLongClickListener") || p.contains("card.isLongClickable = true"))
        assertTrue(p.contains("view.addView(\n            layer,"))
    }

    @Test
    fun cardHasTheFiveActionsInTheSpecifiedOrderAndNothingElse() {
        val p = panel

        val block = Regex("private val CARD_ACTIONS = listOf\\(([\\s\\S]*?)\\)").find(p)
        assertTrue(block != null)

        val names = Regex("CardAction\\.([A-Z]+)").findAll(block!!.groupValues[1]).map { it.groupValues[1] }.toList()

        assertEquals(listOf("DELETE", "SHARE", "EDIT", "PIN", "SEND"), names)
        assertEquals(5, Regex("^        [A-Z]+\\(R\\.drawable", RegexOption.MULTILINE).findAll(p).count())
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
        assertTrue(p.contains("callbacks.onView(meta.id)"))
    }

    @Test
    fun cardShareReusesTheViewerSharePathWithConfirmation() {
        val s = service
        val viewer = read(root + "clip/ClipViewerPanel.kt")

        assertTrue(s.contains("openViewer(id, null, true)"))
        assertTrue(viewer.contains("if (confirmShareOnOpen)"))
        assertEquals(1, Regex("ShareIntents\\.textShare").findAll(viewer).count())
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
}
