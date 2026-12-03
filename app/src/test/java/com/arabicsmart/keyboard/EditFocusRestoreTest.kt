package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.clip.ClipDraftStore
import com.arabicsmart.keyboard.clip.ClipEditLogic
import com.arabicsmart.keyboard.clip.EditFocusLogic
import com.arabicsmart.keyboard.clip.EditSnapshot
import com.arabicsmart.keyboard.clip.EditStateCodec
import com.arabicsmart.keyboard.clip.FocusRestoreGate
import com.arabicsmart.keyboard.clip.ImeVisibilityTracker
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 8.1 — استعادة المؤشر والتحديد والتركيز ولوحة المفاتيح بعد تدوير الشاشة.
 *
 * الجزء الأول (منطق نقي): يثبت قرارات الاستعادة وحفظ/ترميز الحالة ومنع فرض ظهور اللوحة.
 * الجزء الأخير (فحوص نصية للمصدر): يثبت الربط فقط، ولا يثبت سلوك Android الفعلي؛ ذلك يحتاج هاتفًا.
 */
class EditFocusRestoreTest {

    @get:Rule
    val tmp = TemporaryFolder()

    // ---------------- خطة الاستعادة ----------------

    @Test
    fun noFocusBeforeRotationMeansNothingIsRequestedEvenIfTheKeyboardWasShown() {
        assertEquals(EditFocusLogic.Step.NONE, EditFocusLogic.plan(hadFocus = false, imeShown = false))
        assertEquals(EditFocusLogic.Step.NONE, EditFocusLogic.plan(hadFocus = false, imeShown = true))
    }

    @Test
    fun focusedWithKeyboardHiddenRestoresFocusButNeverShowsTheKeyboard() {
        assertEquals(EditFocusLogic.Step.FOCUS_ONLY, EditFocusLogic.plan(hadFocus = true, imeShown = false))
    }

    @Test
    fun focusedWithKeyboardShownRestoresFocusAndTheKeyboard() {
        assertEquals(EditFocusLogic.Step.FOCUS_AND_SHOW, EditFocusLogic.plan(hadFocus = true, imeShown = true))
    }

    @Test
    fun readinessNeedsEveryConditionSoNothingIsRequestedTooEarly() {
        assertTrue(EditFocusLogic.ready(true, true, true, true, true))

        assertFalse(EditFocusLogic.ready(false, true, true, true, true)) // لم يُحمَّل النص
        assertFalse(EditFocusLogic.ready(true, false, true, true, true)) // الحقل معطّل (لا يقبل التركيز)
        assertFalse(EditFocusLogic.ready(true, true, false, true, true)) // غير مرتبط بالنافذة
        assertFalse(EditFocusLogic.ready(true, true, true, false, true)) // النافذة بلا تركيز بعد
        assertFalse(EditFocusLogic.ready(true, true, true, true, false)) // لا تخطيط (قد ينقل onTakeFocus المؤشر)
    }

    @Test
    fun legacyImeDetectionComparesBottomInsetWithTheStableOne() {
        assertTrue(EditFocusLogic.legacyImeVisible(systemBottom = 900, stableBottom = 120))
        assertFalse(EditFocusLogic.legacyImeVisible(systemBottom = 120, stableBottom = 120))
        assertFalse(EditFocusLogic.legacyImeVisible(systemBottom = 0, stableBottom = 0))
    }

    // ---------------- بوابة الطلب المعلّق ----------------

    @Test
    fun noFocusMeansNoPendingRequestSoOpeningTheScreenNeverFocusesOrShowsTheKeyboard() {
        val gate = FocusRestoreGate()

        gate.arm(hadFocus = false, imeShown = false, selStart = 0, selEnd = 0)

        assertFalse(gate.isPending)
        assertNull(gate.takeIfReady(true))
    }

    @Test
    fun aRequestWaitsUntilReadyAndIsNotLost() {
        val gate = FocusRestoreGate()

        gate.arm(true, true, 4, 9)

        assertNull(gate.takeIfReady(false))
        assertTrue(gate.isPending)
        assertNull(gate.takeIfReady(false))
        assertTrue(gate.isPending)

        val request = gate.takeIfReady(true)

        assertNotNull(request)
        assertEquals(EditFocusLogic.Step.FOCUS_AND_SHOW, request!!.step)
    }

    @Test
    fun aRequestIsConsumedExactlyOnceSoTheKeyboardIsNotShownAgain() {
        val gate = FocusRestoreGate()

        gate.arm(true, true, 1, 1)

        assertNotNull(gate.takeIfReady(true))
        assertNull(gate.takeIfReady(true))
        assertFalse(gate.isPending)
    }

    @Test
    fun theRequestCarriesTheIntendedSelectionRangeNotJustACursor() {
        val gate = FocusRestoreGate()

        gate.arm(true, false, selStart = 12, selEnd = 20)

        val request = gate.takeIfReady(true)!!

        assertEquals(12, request.selStart)
        assertEquals(20, request.selEnd)
        assertEquals(EditFocusLogic.Step.FOCUS_ONLY, request.step)
    }

    @Test
    fun aCollapsedCursorStaysACursor() {
        val gate = FocusRestoreGate()

        gate.arm(true, false, selStart = 33, selEnd = 33)

        val request = gate.takeIfReady(true)!!

        assertEquals(request.selStart, request.selEnd)
        assertEquals(33, request.selStart)
    }

    @Test
    fun rearmingWithoutFocusCancelsAStalePendingRequest() {
        val gate = FocusRestoreGate()

        gate.arm(true, true, 3, 3)
        gate.arm(false, false, 3, 3)

        assertFalse(gate.isPending)
    }

    @Test
    fun aSecondRotationBeforeTheRequestRunsKeepsTheOriginalIntent() {
        val gate = FocusRestoreGate()

        gate.arm(true, true, 5, 8)

        // الحقل لم يُركَّز بعد والواجهة تقول «لا تركيز، لا لوحة»، لكن النيّة السابقة هي المحفوظة.
        val saved = gate.effective(actualHadFocus = false, actualImeShown = false)

        assertTrue(saved.hadFocus)
        assertTrue(saved.imeShown)

        val next = FocusRestoreGate()
        next.arm(saved.hadFocus, saved.imeShown, 5, 8)

        assertEquals(EditFocusLogic.Step.FOCUS_AND_SHOW, next.takeIfReady(true)!!.step)
    }

    @Test
    fun withoutAPendingRequestTheActualStateIsWhatGetsSaved() {
        val gate = FocusRestoreGate()

        val a = gate.effective(actualHadFocus = true, actualImeShown = false)
        val b = gate.effective(actualHadFocus = false, actualImeShown = false)

        assertTrue(a.hadFocus)
        assertFalse(a.imeShown)
        assertFalse(b.hadFocus)
    }

    @Test
    fun aHiddenKeyboardPendingRequestIsSavedAsHidden() {
        val gate = FocusRestoreGate()

        gate.arm(true, false, 2, 2)

        val saved = gate.effective(false, false)

        assertTrue(saved.hadFocus)
        assertFalse(saved.imeShown)
    }

    // ---------------- تتبع ظهور اللوحة ----------------

    @Test
    fun theTrackerFollowsTheKeyboardWhileTheWindowIsFocused() {
        val tracker = ImeVisibilityTracker()

        assertFalse(tracker.visible)

        tracker.onInsets(true)
        assertTrue(tracker.visible)

        tracker.onInsets(false)
        assertFalse(tracker.visible)
    }

    @Test
    fun theSystemHidingTheKeyboardDuringRotationIsNotCountedAsTheUsersChoice() {
        val tracker = ImeVisibilityTracker()

        tracker.onInsets(true)
        tracker.freeze() // فقد تركيز النافذة / onPause
        tracker.onInsets(false) // النظام يخفي اللوحة بفعل التدوير

        assertTrue(tracker.visible)
    }

    @Test
    fun trackingResumesWhenWindowFocusReturns() {
        val tracker = ImeVisibilityTracker()

        tracker.onInsets(true)
        tracker.freeze()
        tracker.unfreeze()
        tracker.onInsets(false)

        assertFalse(tracker.visible)
    }

    // ---------------- حفظ الحالة وترميزها ----------------

    private fun snap(
        current: String = "نص جارٍ تعديله",
        start: Int = 3,
        end: Int = 7,
        hadFocus: Boolean = true,
        imeShown: Boolean = true
    ) = EditSnapshot(42L, "الأصل", current, start, end, true, hadFocus, imeShown)

    @Test
    fun focusAndKeyboardFlagsSurviveTheBundleRoundTrip() {
        val encoded = EditStateCodec.encode(snap(hadFocus = true, imeShown = true))!!
        val restored = EditStateCodec.decode({ encoded[it] }, 42L)!!

        assertTrue(restored.hadFocus)
        assertTrue(restored.imeShown)

        val hidden = EditStateCodec.encode(snap(hadFocus = true, imeShown = false))!!
        val hiddenRestored = EditStateCodec.decode({ hidden[it] }, 42L)!!

        assertTrue(hiddenRestored.hadFocus)
        assertFalse(hiddenRestored.imeShown)

        val none = EditStateCodec.encode(snap(hadFocus = false, imeShown = false))!!
        val noneRestored = EditStateCodec.decode({ none[it] }, 42L)!!

        assertFalse(noneRestored.hadFocus)
        assertFalse(noneRestored.imeShown)
    }

    @Test
    fun stateWrittenBeforeTheFixDecodesAsNoFocusAndKeepsEverythingElse() {
        val encoded = EditStateCodec.encode(snap())!!.toMutableMap()

        encoded.remove(EditStateCodec.KEY_HAD_FOCUS)
        encoded.remove(EditStateCodec.KEY_IME_SHOWN)

        val restored = EditStateCodec.decode({ encoded[it] }, 42L)!!

        assertFalse(restored.hadFocus)
        assertFalse(restored.imeShown)
        assertEquals("نص جارٍ تعديله", restored.current)
        assertEquals(3, restored.selStart)
        assertEquals(7, restored.selEnd)
    }

    @Test
    fun selectionRangeAndCursorOffsetsAreRestoredExactly() {
        val range = EditStateCodec.decode({ EditStateCodec.encode(snap(start = 5, end = 11))!![it] }, 42L)!!
        val cursor = EditStateCodec.decode({ EditStateCodec.encode(snap(start = 9, end = 9))!![it] }, 42L)!!

        assertEquals(Pair(5, 11), ClipEditLogic.clampSelection(range.selStart, range.selEnd, 40))
        assertEquals(Pair(9, 9), ClipEditLogic.clampSelection(cursor.selStart, cursor.selEnd, 40))
    }

    @Test
    fun offsetsBeyondTheTextAreClampedNotMovedToTheStartAndNeverCrash() {
        assertEquals(Pair(10, 10), ClipEditLogic.clampSelection(25, 30, 10))
        assertEquals(Pair(4, 10), ClipEditLogic.clampSelection(4, 30, 10))
        assertEquals(Pair(0, 0), ClipEditLogic.clampSelection(0, 0, 0))
    }

    @Test
    fun unsavedDraftTextIsRestoredVerbatimWithoutControlCharacters() {
        val text = "سطر أول\nline two ‏العربية mixed 😀 **raw** `code`\r\nنهاية"
        val encoded = EditStateCodec.encode(snap(current = text))!!
        val restored = EditStateCodec.decode({ encoded[it] }, 42L)!!

        assertEquals(text, restored.current)
        assertEquals(text.length, restored.current.length)
        assertFalse(restored.current.contains('\u202E'))
        assertTrue(ClipEditLogic.hasChanges(restored.original, restored.current))
    }

    @Test
    fun aRetainedSnapshotIsNeverReplacedByOlderStoredText() {
        val retained = snap(current = "typed after loading")
        val older = snap(current = "older bundle text")

        assertTrue(ClipEditLogic.startSnapshot(retained, older) === retained)
    }

    @Test
    fun draftsOnDiskNeverCarryFocusSoRestoringADraftNeverFocusesOrShowsTheKeyboard() {
        val store = ClipDraftStore(File(tmp.root, "drafts"))

        store.write(snap(hadFocus = true, imeShown = true))

        val read = store.read(42L)

        assertTrue(read is ClipDraftStore.ReadResult.Valid)

        val draft = (read as ClipDraftStore.ReadResult.Valid).draft

        assertFalse(draft.hadFocus)
        assertFalse(draft.imeShown)
        assertEquals("نص جارٍ تعديله", draft.current)
        assertEquals(3, draft.selStart)
        assertEquals(7, draft.selEnd)

        val gate = FocusRestoreGate()
        gate.arm(draft.hadFocus, draft.imeShown, draft.selStart, draft.selEnd)

        assertFalse(gate.isPending)
    }

    @Test
    fun fullRotationScenarioMatchesTheRequiredBeforeAfterTable() {
        // قبل: مركّز + لوحة ظاهرة ⇒ بعد: مركّز + لوحة ظاهرة
        assertEquals(EditFocusLogic.Step.FOCUS_AND_SHOW, EditFocusLogic.plan(true, true))
        // قبل: مركّز + لوحة مخفية ⇒ بعد: مركّز + لوحة مخفية (لا إظهار)
        assertEquals(EditFocusLogic.Step.FOCUS_ONLY, EditFocusLogic.plan(true, false))
        // قبل: غير مركّز ⇒ بعد: غير مركّز، لا لوحة
        assertEquals(EditFocusLogic.Step.NONE, EditFocusLogic.plan(false, false))
    }

    // ---------------- فحوص نصية للربط (لا تثبت سلوك Android) ----------------

    private val root = "src/main/java/com/arabicsmart/keyboard/keyboard/"

    private fun read(path: String) = File(path).readText(Charsets.UTF_8)

    @Test
    fun structuralActivityArmsTheGateOnlyWhenRestoringASnapshot() {
        val a = read(root + "settings/ClipEditActivity.kt")

        assertEquals(1, Regex("focusGate\\.arm\\(").findAll(a).count())
        assertTrue(a.contains("focusGate.arm(snapshot.hadFocus, snapshot.imeShown, start, end)"))
        assertTrue(a.contains("override fun onWindowFocusChanged"))
        assertTrue(a.contains("EditFocusRestorer.apply(editText, request)"))
        assertTrue(a.contains("focusGate.effective(editText.hasFocus(), imeTracker.visible)"))
    }

    @Test
    fun structuralFocusAndKeyboardCallsLiveOnlyInTheRestorer() {
        val restorer = read(root + "settings/EditFocusRestorer.kt")
        val activity = read(root + "settings/ClipEditActivity.kt")

        assertTrue(restorer.contains("requestFocus()"))
        assertTrue(restorer.contains("showSoftInput"))
        assertFalse(restorer.contains("toggleSoftInput"))
        assertFalse(restorer.contains("SOFT_INPUT_STATE_ALWAYS_VISIBLE"))
        assertFalse(restorer.contains("hideSoftInput"))
        assertFalse(activity.contains("requestFocus"))
        assertFalse(activity.contains("showSoftInput"))
        assertFalse(activity.contains("hideSoftInputFromWindow"))
    }

    @Test
    fun structuralNoConfigChangesAndNoBlanketKeyboardForcingWereAdded() {
        val manifest = read("src/main/AndroidManifest.xml")
        val service = read(root + "ime/ArabicImeService.kt")

        assertFalse(manifest.contains("configChanges"))
        assertTrue(manifest.contains("android:windowSoftInputMode=\"adjustResize\""))
        assertFalse(manifest.contains("stateAlwaysVisible"))
        assertFalse(service.contains("requestHideSelf"))
        assertFalse(service.contains("requestShowSelf"))
        assertFalse(service.contains("hideWindow"))
        assertFalse(service.contains("showWindow"))
    }

    @Test
    fun structuralStableScrollAndBidiSourcesAreUntouchedByThisFix() {
        val fling = read(root + "settings/FlingEditText.kt")
        val thumb = read(root + "settings/ScrollThumbView.kt")

        assertFalse(fling.contains("requestFocus"))
        assertFalse(fling.contains("showSoftInput"))
        assertFalse(thumb.contains("requestFocus"))
        assertFalse(thumb.contains("showSoftInput"))
    }
}
