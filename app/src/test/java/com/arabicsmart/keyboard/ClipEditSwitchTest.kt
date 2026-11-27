package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.clip.ClipDraftStore
import com.arabicsmart.keyboard.clip.ClipEditLogic
import com.arabicsmart.keyboard.clip.ClipEditLogic.SwitchDecision
import com.arabicsmart.keyboard.clip.ClipEditSession
import com.arabicsmart.keyboard.clip.EditSnapshot
import com.arabicsmart.keyboard.clip.EditStateCodec
import com.arabicsmart.keyboard.clip.SaveRunner
import com.arabicsmart.keyboard.clip.UpdateResult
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
 * الانتقال من عنصر A إلى عنصر B أثناء فتح شاشة التعديل (R4).
 * القسم الأول والثاني والثالث سلوكيات حقيقية على الشيفرة النقية (قرار الانتقال، الجلسات، المسودات
 * على ملفات فعلية، ترميز الحالة). القسم الأخير فحوص نصية للمصدر لا تثبت سلوك Android الفعلي،
 * وهو يُتحقق منه على الهاتف.
 */
class ClipEditSwitchTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val a = 1L
    private val b = 2L

    // ---- قرار الانتقال ----

    private fun decide(
        current: Long = a,
        requested: Long = b,
        loaded: Boolean = true,
        saving: Boolean = false,
        original: String = "نص A",
        text: String = "نص A"
    ) = ClipEditLogic.onOpenRequest(current, requested, loaded, saving, original, text)

    @Test
    fun differentItemWithoutChangesSwitchesImmediatelyWithoutDialog() {
        assertEquals(SwitchDecision.SWITCH_NOW, decide())
    }

    @Test
    fun differentItemWithChangesAsksForConfirmation() {
        assertEquals(SwitchDecision.ASK_CONFIRM, decide(text = "نص A معدّل"))
    }

    @Test
    fun whitespaceOnlyChangeCountsAsUnsavedChange() {
        assertEquals(SwitchDecision.ASK_CONFIRM, decide(text = "نص A "))
    }

    @Test
    fun requestForTheCurrentItemChangesNothing() {
        assertEquals(SwitchDecision.STAY_SAME, decide(requested = a))
        assertEquals(SwitchDecision.STAY_SAME, decide(requested = a, text = "معدّل"))
        assertEquals(SwitchDecision.STAY_SAME, decide(requested = a, saving = true))
    }

    @Test
    fun missingIdIsIgnored() {
        assertEquals(SwitchDecision.IGNORE, decide(requested = ClipEditLogic.NO_ID))
        assertEquals(-1L, ClipEditLogic.NO_ID)
    }

    @Test
    fun saveInProgressBlocksTheSwitchWhetherOrNotTextChanged() {
        assertEquals(SwitchDecision.BLOCKED_SAVING, decide(saving = true))
        assertEquals(SwitchDecision.BLOCKED_SAVING, decide(saving = true, text = "معدّل"))
    }

    @Test
    fun itemStillLoadingSwitchesWithoutDialogBecauseNothingCouldBeEdited() {
        assertEquals(SwitchDecision.SWITCH_NOW, decide(loaded = false, original = "", text = "x"))
    }

    // ---- عزل الجلسات ونتائج الحفظ ----

    private class ManualRunner : SaveRunner {
        private var done: ((UpdateResult?) -> Unit)? = null

        override fun run(clipId: Long, text: String, done: (UpdateResult?) -> Unit) {
            this.done = done
        }

        fun complete(result: UpdateResult?) {
            val d = done
            done = null
            d!!.invoke(result)
        }
    }

    @Test
    fun oldSaveResultOfAIsNeverDeliveredToTheSessionOfB() {
        val runner = ManualRunner()
        val sessionA = ClipEditSession(a)
        val deliveredToA = ArrayList<UpdateResult?>()
        val deliveredToB = ArrayList<UpdateResult?>()

        sessionA.attach { deliveredToA.add(it) }
        assertTrue(sessionA.save("نص A", runner))

        // الانتقال: فصل جلسة A وإنشاء جلسة B (كما يفعل switchTo).
        sessionA.detach()
        val sessionB = ClipEditSession(b)
        sessionB.attach { deliveredToB.add(it) }

        runner.complete(UpdateResult.Updated(a))

        assertTrue(deliveredToB.isEmpty())
        assertTrue(deliveredToA.isEmpty())
        assertFalse(sessionB.saving)
        assertEquals(b, sessionB.clipId)
    }

    @Test
    fun newSessionStartsCleanAndIndependentOfThePreviousOne() {
        val sessionA = ClipEditSession(a)
        sessionA.snapshot = EditSnapshot(a, "o", "c", 1, 1, true)

        val sessionB = ClipEditSession(b)

        assertNull(sessionB.snapshot)
        assertFalse(sessionB.saving)
    }

    @Test
    fun sessionsDoNotShareTheSavingFlag() {
        val sessionA = ClipEditSession(a)
        val sessionB = ClipEditSession(b)

        assertTrue(sessionA.save("A", ManualRunner()))

        assertTrue(sessionA.saving)
        assertFalse(sessionB.saving)
        assertTrue(sessionB.save("B", ManualRunner()))
    }

    // ---- عزل المسودات ----

    private fun draftStore() = ClipDraftStore(File(tmp.root, "drafts"))

    private fun snap(id: Long, original: String, current: String) =
        EditSnapshot(id, original, current, 0, 0, false)

    @Test
    fun draftOfAIsNotVisibleWhenReadingB() {
        val store = draftStore()

        store.write(snap(a, "أصل A", "حالي A"))

        assertTrue(store.read(b) is ClipDraftStore.ReadResult.Missing)

        val readA = store.read(a)
        assertTrue(readA is ClipDraftStore.ReadResult.Valid)
        assertEquals("حالي A", (readA as ClipDraftStore.ReadResult.Valid).draft.current)
    }

    @Test
    fun twoDraftsCoexistAndDeletingOneKeepsTheOther() {
        val store = draftStore()

        store.write(snap(a, "أصل A", "حالي A"))
        store.write(snap(b, "أصل B", "حالي B"))

        store.delete(a)

        assertTrue(store.read(a) is ClipDraftStore.ReadResult.Missing)

        val readB = store.read(b)
        assertTrue(readB is ClipDraftStore.ReadResult.Valid)
        assertEquals("حالي B", (readB as ClipDraftStore.ReadResult.Valid).draft.current)
    }

    @Test
    fun draftSavedWhenLeavingAIsRestoredWhenReopeningAButNeverIntoB() {
        val store = draftStore()

        // المستخدم عدّل A ثم أكّد الانتقال: تُكتب مسودة A.
        store.write(snap(a, "أصل A", "A بعد التعديل"))

        // فتح B: لا مسودة له ⇒ يُحمَّل من التخزين.
        val draftForB = (store.read(b) as? ClipDraftStore.ReadResult.Valid)?.draft
        assertNull(draftForB)
        assertEquals(ClipEditLogic.StartChoice.STORED, ClipEditLogic.chooseStart("أصل B", draftForB))

        // الرجوع إلى A لاحقًا: تُستعاد مسودته إن كان أصلها مطابقًا للمخزّن.
        val draftForA = (store.read(a) as ClipDraftStore.ReadResult.Valid).draft
        assertEquals(ClipEditLogic.StartChoice.DRAFT, ClipEditLogic.chooseStart("أصل A", draftForA))
        assertEquals("A بعد التعديل", draftForA.current)
    }

    @Test
    fun staleDraftOfAIsIgnoredIfAChangedMeanwhile() {
        val store = draftStore()

        store.write(snap(a, "أصل A", "معدّل"))

        val draft = (store.read(a) as ClipDraftStore.ReadResult.Valid).draft

        assertEquals(ClipEditLogic.StartChoice.STALE_DRAFT, ClipEditLogic.chooseStart("A تغيّر", draft))
    }

    @Test
    fun draftFileOfAIsRejectedIfItsHeaderClaimsAnotherId() {
        val store = draftStore()
        val dir = File(tmp.root, "drafts")

        store.write(snap(a, "o", "c"))

        // نسخ ملف A إلى اسم ملف B: المعرّف في الرأس لا يطابق، فيُعدّ غير صالح لا مسودة B.
        File(dir, "draft_${a}.bin").copyTo(File(dir, "draft_${b}.bin"), overwrite = true)

        assertTrue(store.read(b) is ClipDraftStore.ReadResult.Invalid)
    }

    // ---- تدوير الشاشة بعد الانتقال ----

    @Test
    fun savedStateOfAIsNotRestoredIntoBAfterRotation() {
        val encodedA = EditStateCodec.encode(snap(a, "أصل A", "حالي A"))
        assertNotNull(encodedA)

        val map = encodedA!!

        assertNull(EditStateCodec.decode({ key -> map[key] }, b))
        assertNotNull(EditStateCodec.decode({ key -> map[key] }, a))
    }

    @Test
    fun retainedSessionOfADoesNotMatchBAfterRotation() {
        // منطق onCreate: الجلسة المحتفظ بها تُستخدم فقط إن طابق معرّفها معرّف الـIntent الحالي.
        val retained = ClipEditSession(a)

        assertTrue(retained.clipId == a)
        assertFalse(retained.clipId == b)
    }

    // ---- فحوص نصية للمصدر (لا تثبت سلوك Android) ----

    private val root = "src/main/java/com/arabicsmart/keyboard/keyboard/"

    private val activity get() = File(root + "settings/ClipEditActivity.kt").readText(Charsets.UTF_8)

    private fun section(src: String, from: String, to: String): String {
        val start = src.indexOf(from)
        val end = src.indexOf(to, start + from.length)

        assertTrue("$from missing", start >= 0)
        assertTrue("$to missing", end > start)

        return src.substring(start, end)
    }

    @Test
    fun activityHandlesNewIntentByDecisionNotBySilentOverwrite() {
        val a = activity
        val body = section(a, "override fun onNewIntent", "private fun handleOpenRequest")

        assertTrue(body.contains("handleOpenRequest(intent.getLongExtra(EXTRA_CLIP_ID, NO_ID))"))
        // لا يُستبدل Intent الشاشة قبل تأكيد الانتقال (وإلا ضاع A عند الرفض).
        assertFalse(body.contains("setIntent("))
    }

    @Test
    fun switchReplacesSessionResetsStateAndUpdatesTheIntent() {
        val body = section(activity, "private fun switchTo", "// ------")

        assertTrue(body.contains("session.detach()"))
        assertTrue(body.contains("session = ClipEditSession(newId)"))
        assertTrue(body.contains("clipId = newId"))
        assertTrue(body.contains("original = \"\""))
        assertTrue(body.contains("loaded = false"))
        assertTrue(body.contains("firstTapDone = false"))
        assertTrue(body.contains("setIntent(ClipEditActivity.intent(this, newId))"))
        assertTrue(body.contains("loadFromStorage()"))
    }

    @Test
    fun staleLoadResultOfThePreviousItemIsDroppedByToken() {
        val a = activity

        assertTrue(a.contains("val token = ++loadToken"))
        assertTrue(a.contains("if (token == loadToken && !isFinishing && !isDestroyed)"))
    }

    @Test
    fun confirmedSwitchWritesTheDraftFirstAndSwitchesOnlyAfterSuccess() {
        val confirm = section(activity, "private fun confirmSwitch", "private fun onDraftWritten")
        val written = section(activity, "private fun onDraftWritten", "private fun switchTo")

        assertTrue(confirm.contains("store.write(snap)"))
        assertFalse(confirm.contains("switchTo("))
        assertTrue(written.contains("if (!ok)"))
        assertTrue(written.contains("switchTo(target)"))
    }

    @Test
    fun launchModeAndServiceLaunchAreUnchanged() {
        val manifest = File("src/main/AndroidManifest.xml").readText(Charsets.UTF_8)
        val service = File(root + "ime/ArabicImeService.kt").readText(Charsets.UTF_8)

        assertFalse(manifest.contains("launchMode"))
        assertTrue(
            service.contains("startActivity(ClipEditActivity.intent(this, id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))")
        )
    }
}
