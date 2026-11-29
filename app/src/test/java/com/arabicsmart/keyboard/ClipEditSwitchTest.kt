package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.clip.AfterSave
import com.arabicsmart.keyboard.clip.ClipDraftStore
import com.arabicsmart.keyboard.clip.ClipEditHost
import com.arabicsmart.keyboard.clip.ClipEditLogic
import com.arabicsmart.keyboard.clip.ClipEditMessages
import com.arabicsmart.keyboard.clip.ClipEditSession
import com.arabicsmart.keyboard.clip.ClipSwitchController
import com.arabicsmart.keyboard.clip.ClipSwitchLogic
import com.arabicsmart.keyboard.clip.DialogKind
import com.arabicsmart.keyboard.clip.DraftAction
import com.arabicsmart.keyboard.clip.EditRequestTarget
import com.arabicsmart.keyboard.clip.EditSnapshot
import com.arabicsmart.keyboard.clip.EditStateCodec
import com.arabicsmart.keyboard.clip.PendingSwitch
import com.arabicsmart.keyboard.clip.RequestGate
import com.arabicsmart.keyboard.clip.SaveRunner
import com.arabicsmart.keyboard.clip.SwitchPhase
import com.arabicsmart.keyboard.clip.SwitchRequest
import com.arabicsmart.keyboard.clip.TxOutcome
import com.arabicsmart.keyboard.clip.UpdateResult
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * معالجة الانتقال من A إلى B في شاشة تعديل الحافظة (R5).
 *
 * اختبارات منطق وحدات (JVM): آلة الحالة النقية، قواعد القرار، الجلسات، ومسودات على ملفات فعلية.
 * لا تثبت سلوك Android (استقبال onNewIntent، دورة الحياة، الحوار الفعلي) ولا سلامة SQLite؛ هذه
 * تُتحقق على الهاتف. القسم الأخير فحوص نصية للمصدر فقط.
 */
class ClipEditSwitchTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val a = 1L
    private val b = 2L
    private val c = 3L

    private class ManualRunner : SaveRunner {
        var runs = 0
        var lastClipId = -1L
        var lastText = ""
        private var done: ((UpdateResult?) -> Unit)? = null

        override fun run(clipId: Long, text: String, done: (UpdateResult?) -> Unit) {
            runs += 1
            lastClipId = clipId
            lastText = text
            this.done = done
        }

        fun complete(result: UpdateResult?) {
            val d = done
            done = null
            d!!.invoke(result)
        }
    }

    private fun draftStore() = ClipDraftStore(File(tmp.root, "drafts"))

    private fun snap(id: Long, original: String, current: String) =
        EditSnapshot(id, original, current, 0, 0, false)

    /** يبدأ طلب انتقال إلى [target] ويصل به إلى الحوار؛ يعيد رمز الحوار. */
    private fun openDialog(ctl: ClipSwitchController, target: Long): Int {
        assertEquals(SwitchRequest.BEGIN, ctl.onRequest(a, target, true, false))
        val token = ctl.seq
        assertTrue(ctl.previewReady(token, target))
        return token
    }

    // ================= 1-2: اختيار العنصر نفسه =================

    @Test
    fun selectingTheSameItemIsANoOp() {
        val ctl = ClipSwitchController()
        val seqBefore = ctl.seq

        assertEquals(SwitchRequest.NOOP, ctl.onRequest(a, a, true, false))
        assertEquals(SwitchPhase.IDLE, ctl.phase)
        assertEquals(seqBefore, ctl.seq)
        assertEquals(ClipEditLogic.NO_ID, ctl.targetId)
    }

    @Test
    fun selectingTheSameItemWhileEditingWithChangesChangesNothing() {
        val ctl = ClipSwitchController()

        assertEquals(SwitchRequest.NOOP, ctl.onRequest(a, a, true, true))
        assertEquals(SwitchPhase.IDLE, ctl.phase)
    }

    @Test
    fun selectingAWhileDialogForBIsPendingCancelsItWithoutTouchingTheEditor() {
        val ctl = ClipSwitchController()
        val token = openDialog(ctl, b)

        assertEquals(SwitchRequest.CANCEL_PENDING, ctl.onRequest(a, a, true, false))

        assertEquals(SwitchPhase.IDLE, ctl.phase)
        assertEquals(ClipEditLogic.NO_ID, ctl.targetId)
        // الحوار القديم لم يعد صالحًا: لا موافقة ولا إلغاء متأخر يؤثران.
        assertFalse(ctl.isDialogCurrent(token, b))
        assertFalse(ctl.choose(token, b, SwitchPhase.IDLE))
        assertFalse(ctl.keepEditing(token))
    }

    // ================= 3-5: انتقال نظيف =================

    @Test
    fun cleanItemStillRequiresTheConfirmationDialog() {
        val ctl = ClipSwitchController()

        // لا مسار «انتقال صامت»: الطلب يبدأ دائمًا بتحضير الحوار.
        assertEquals(SwitchRequest.BEGIN, ctl.onRequest(a, b, true, false))
        assertEquals(SwitchPhase.PREPARING, ctl.phase)
        assertEquals(b, ctl.targetId)
        assertEquals(DialogKind.CLEAN, ClipSwitchLogic.dialogKind("نص A", "نص A"))
    }

    @Test
    fun cancellingTheCleanConfirmationKeepsTheSessionExactlyAsItWas() {
        val ctl = ClipSwitchController()
        val session = ClipEditSession(a)
        val kept = snap(a, "نص A", "نص A").also { session.snapshot = it }
        val token = openDialog(ctl, b)

        assertTrue(ctl.keepEditing(token))

        assertEquals(SwitchPhase.IDLE, ctl.phase)
        assertEquals(ClipEditLogic.NO_ID, ctl.targetId)
        assertSame(kept, session.snapshot)
        assertEquals(a, session.clipId)
        assertFalse(session.saving)
        assertNull(session.pendingSwitch)
    }

    @Test
    fun approvingTheCleanReplaceCreatesAnIndependentSessionForB() {
        val ctl = ClipSwitchController()
        val sessionA = ClipEditSession(a)
        sessionA.snapshot = snap(a, "نص A", "نص A")
        val token = openDialog(ctl, b)

        assertTrue(ctl.choose(token, b, SwitchPhase.IDLE))

        val sessionB = ClipEditSession(b)

        assertEquals(b, sessionB.clipId)
        assertNull(sessionB.snapshot)
        assertNull(sessionB.olderDraft)
        assertNull(sessionB.pendingSwitch)
        assertFalse(sessionB.sessionWroteDraft)
        assertEquals(a, sessionA.clipId)
        assertNotNull(sessionA.snapshot)
    }

    // ================= 6-9: انتقال من A معدّل =================

    @Test
    fun modifiedItemGetsTheThreeOptionDialogKind() {
        assertEquals(DialogKind.DIRTY, ClipSwitchLogic.dialogKind("نص A", "نص A معدّل"))
        assertEquals(DialogKind.DIRTY, ClipSwitchLogic.dialogKind("نص A", "نص A "))
    }

    @Test
    fun keepEditingADirtyItemPreservesEverything() {
        val ctl = ClipSwitchController()
        val session = ClipEditSession(a)
        val kept = snap(a, "نص A", "نص A معدّل").also { session.snapshot = it }
        session.pendingSwitch = PendingSwitch(b, "معاينة B")
        val token = openDialog(ctl, b)

        assertTrue(ctl.keepEditing(token))
        session.pendingSwitch = null

        assertSame(kept, session.snapshot)
        assertEquals(a, session.clipId)
        assertEquals(SwitchPhase.IDLE, ctl.phase)
        assertFalse(session.saving)
    }

    @Test
    fun discardWithNothingWrittenBySessionTouchesNoDraft() {
        val store = draftStore()

        assertEquals(DraftAction.KEEP, ClipSwitchLogic.draftActionOnDiscard(false, null))
        assertTrue(store.read(a) is ClipDraftStore.ReadResult.Missing)
    }

    @Test
    fun discardKeepsAnOlderDraftThatThisSessionOverwroteByAutosave() {
        val store = draftStore()
        val older = snap(a, "أصل A", "مسودة قديمة")

        // مسودة أقدم على القرص استُعيدت عند فتح الجلسة.
        store.write(older)
        val session = ClipEditSession(a)
        session.olderDraft = older

        // حفظ تلقائي عند الإيقاف بالتعديلات الجديدة (ما سيُتجاهل).
        assertTrue(ClipSwitchLogic.mayWriteDraftOnStop(SwitchPhase.IDLE))
        store.write(snap(a, "أصل A", "تعديلات سيجري تجاهلها"))
        session.sessionWroteDraft = true

        val action = ClipSwitchLogic.draftActionOnDiscard(session.sessionWroteDraft, session.olderDraft)
        assertEquals(DraftAction.RESTORE_OLDER, action)

        store.write(session.olderDraft!!)

        val read = store.read(a)
        assertTrue(read is ClipDraftStore.ReadResult.Valid)
        assertEquals("مسودة قديمة", (read as ClipDraftStore.ReadResult.Valid).draft.current)
    }

    @Test
    fun discardDeletesADraftThatWasOnlyTheDiscardedChanges() {
        val store = draftStore()

        store.write(snap(a, "أصل A", "تعديلات سيجري تجاهلها"))

        val action = ClipSwitchLogic.draftActionOnDiscard(true, null)
        assertEquals(DraftAction.DELETE, action)

        store.delete(a)

        assertTrue(store.read(a) is ClipDraftStore.ReadResult.Missing)
    }

    @Test
    fun discardLeavesAnOlderDraftUntouchedWhenSessionNeverOverwroteIt() {
        val store = draftStore()
        val older = snap(a, "أصل A", "مسودة قديمة")

        store.write(older)

        assertEquals(DraftAction.KEEP, ClipSwitchLogic.draftActionOnDiscard(false, older))

        val read = store.read(a) as ClipDraftStore.ReadResult.Valid
        assertEquals("مسودة قديمة", read.draft.current)
    }

    // ================= 10-14: حفظ الأصل ضمن معاملة =================

    @Test
    fun saveChangesWritesTheOriginalOfAThenSwitchesToBOnSuccess() {
        val runner = ManualRunner()
        val session = ClipEditSession(a)
        val delivered = ArrayList<UpdateResult?>()

        session.attach { delivered.add(it) }
        assertTrue(session.save("A المعدّل", runner, b))

        assertEquals(a, runner.lastClipId)
        assertEquals("A المعدّل", runner.lastText)
        assertTrue(session.saving)
        assertEquals(b, session.saveTarget)

        runner.complete(UpdateResult.Updated(a))

        assertEquals(1, delivered.size)
        assertEquals(TxOutcome.SWITCH, ClipSwitchLogic.afterTransactionSave(delivered[0]))
        assertEquals("A المعدّل", session.saveText)
        assertFalse(session.saving)
    }

    @Test
    fun failedSaveOfAStaysInAWithTheCurrentTextAndTargetUnreached() {
        for (failure in listOf<UpdateResult?>(UpdateResult.Failed, UpdateResult.NotFound, null)) {
            val runner = ManualRunner()
            val session = ClipEditSession(a)
            val delivered = ArrayList<UpdateResult?>()

            session.attach { delivered.add(it) }
            session.snapshot = snap(a, "أصل", "حالي")
            session.save("حالي", runner, b)
            runner.complete(failure)

            assertEquals(TxOutcome.STAY, ClipSwitchLogic.afterTransactionSave(delivered[0]))
            assertFalse(session.saving)
            assertEquals("حالي", session.snapshot!!.current)
            assertFalse(ClipSwitchLogic.draftObsoleteAfter(failure))
        }
    }

    @Test
    fun successfulSaveInvalidatesAnOlderDraftSoItCannotOverwriteTheNewOriginal() {
        val store = draftStore()

        store.write(snap(a, "أصل قديم", "مسودة قديمة"))

        assertTrue(ClipSwitchLogic.draftObsoleteAfter(UpdateResult.Updated(a)))
        assertTrue(ClipSwitchLogic.draftObsoleteAfter(UpdateResult.MergedInto(9L)))

        // حتى لو بقيت المسودة على القرص (حفظ تلقائي متأخر)، لا تُستعاد فوق الأصل المحدّث.
        val draft = (store.read(a) as ClipDraftStore.ReadResult.Valid).draft

        assertEquals(
            ClipEditLogic.StartChoice.STALE_DRAFT,
            ClipEditLogic.chooseStart("الأصل بعد الحفظ", draft)
        )
    }

    @Test
    fun mergedIntoThirdItemDoesNotChangeTheApprovedTargetB() {
        val runner = ManualRunner()
        val session = ClipEditSession(a)
        val delivered = ArrayList<UpdateResult?>()

        session.attach { delivered.add(it) }
        session.save("نص", runner, b)
        runner.complete(UpdateResult.MergedInto(c))

        assertEquals(TxOutcome.SWITCH, ClipSwitchLogic.afterTransactionSave(delivered[0]))
        assertEquals(b, session.saveTarget)
        assertNotEquals(c, session.saveTarget)
    }

    @Test
    fun mergedIntoBItselfStillSwitchesToTheSurvivingB() {
        val runner = ManualRunner()
        val session = ClipEditSession(a)
        val delivered = ArrayList<UpdateResult?>()

        session.attach { delivered.add(it) }
        session.save("نص B", runner, b)
        runner.complete(UpdateResult.MergedInto(b))

        assertEquals(TxOutcome.SWITCH, ClipSwitchLogic.afterTransactionSave(delivered[0]))
        assertEquals(b, session.saveTarget)
    }

    @Test
    fun existingDraftOfBIsRestoredByPolicyAndNeverReplacesStoredB() {
        val store = draftStore()

        store.write(snap(b, "أصل B", "مسودة B"))

        val draftB = (store.read(b) as ClipDraftStore.ReadResult.Valid).draft

        assertEquals(ClipEditLogic.StartChoice.DRAFT, ClipEditLogic.chooseStart("أصل B", draftB))
        assertEquals("مسودة B", draftB.current)
        // مسودة A لا تظهر عند قراءة B.
        assertTrue(store.read(a) is ClipDraftStore.ReadResult.Missing)
    }

    // ================= 15-16: نتائج التحميل المتأخرة =================

    @Test
    fun lateLoadResultOfAIsIgnoredOnceBStarted() {
        val gate = RequestGate()
        val loadA = gate.next()
        val loadB = gate.next()

        assertFalse(gate.isCurrent(loadA))
        assertTrue(gate.isCurrent(loadB))
    }

    @Test
    fun afterBThenCOnlyTheLatestLoadResultIsApplied() {
        val gate = RequestGate()
        val loadA = gate.next()
        val loadB = gate.next()
        val loadC = gate.next()

        assertFalse(gate.isCurrent(loadA))
        assertFalse(gate.isCurrent(loadB))
        assertTrue(gate.isCurrent(loadC))
    }

    // ================= 17-18: طلبات متتابعة =================

    @Test
    fun requestForCWhileDialogForBInvalidatesTheOldDialog() {
        val ctl = ClipSwitchController()
        val tokenB = openDialog(ctl, b)

        assertEquals(SwitchRequest.BEGIN, ctl.onRequest(a, c, true, false))
        val tokenC = ctl.seq

        assertEquals(c, ctl.targetId)
        assertEquals(SwitchPhase.PREPARING, ctl.phase)
        assertNotEquals(tokenB, tokenC)

        // موافقة قديمة على B لا تنفذ شيئًا.
        assertFalse(ctl.isDialogCurrent(tokenB, b))
        assertFalse(ctl.choose(tokenB, b, SwitchPhase.SAVING_SWITCH))
        assertFalse(ctl.keepEditing(tokenB))
        assertFalse(ctl.previewReady(tokenB, b))

        // الحوار الجديد مرتبط بـC فقط.
        assertTrue(ctl.previewReady(tokenC, c))
        assertTrue(ctl.choose(tokenC, c, SwitchPhase.IDLE))
    }

    @Test
    fun lateBPreviewAfterCRequestIsDropped() {
        val ctl = ClipSwitchController()

        ctl.onRequest(a, b, true, false)
        val tokenB = ctl.seq
        ctl.onRequest(a, c, true, false)

        assertFalse(ctl.previewReady(tokenB, b))
        assertFalse(ctl.dropPreview(tokenB, b))
        assertEquals(c, ctl.targetId)
    }

    @Test
    fun repeatedRequestForThePendingTargetCreatesNothingNew() {
        val ctl = ClipSwitchController()

        ctl.onRequest(a, b, true, false)
        val seqPreparing = ctl.seq

        assertEquals(SwitchRequest.KEEP_PENDING, ctl.onRequest(a, b, true, false))
        assertEquals(seqPreparing, ctl.seq)

        assertTrue(ctl.previewReady(seqPreparing, b))

        assertEquals(SwitchRequest.KEEP_PENDING, ctl.onRequest(a, b, true, false))
        assertEquals(seqPreparing, ctl.seq)
        assertEquals(SwitchPhase.DIALOG, ctl.phase)
    }

    // ================= 19-22: حفظ مستقل جارٍ =================

    @Test
    fun switchRequestDuringIndependentSaveIsRejectedAndNeverQueued() {
        val ctl = ClipSwitchController()
        val session = ClipEditSession(a)
        session.save("نص", ManualRunner())

        assertEquals(SwitchRequest.REJECT_SAVING, ctl.onRequest(a, b, true, session.saving))
        assertEquals(SwitchPhase.IDLE, ctl.phase)
        assertEquals(ClipEditLogic.NO_ID, ctl.targetId)
        assertEquals("جارٍ حفظ التعديل الحالي، حاول الانتقال بعد انتهائه", ClipEditMessages.SWITCH_BLOCKED_SAVING)
    }

    @Test
    fun successfulIndependentSaveAfterARejectedRequestKeepsAOpenAndReRequestAsksAgain() {
        val ctl = ClipSwitchController()
        val runner = ManualRunner()
        val session = ClipEditSession(a)
        val delivered = ArrayList<UpdateResult?>()

        session.attach { delivered.add(it) }
        session.save("A المحفوظ", runner)
        assertEquals(SwitchRequest.REJECT_SAVING, ctl.onRequest(a, b, true, session.saving))
        session.switchRejectedDuringSave = true
        runner.complete(UpdateResult.Updated(a))

        assertEquals(AfterSave.STAY, ClipSwitchLogic.afterIndependentSave(delivered[0], session.switchRejectedDuringSave))

        // النص المحفوظ هو الأصل الجديد؛ ثم إعادة اختيار B تعرض الحوار المعتاد (نظيف).
        val newOriginal = session.saveText
        assertEquals(SwitchRequest.BEGIN, ctl.onRequest(a, b, true, session.saving))
        assertEquals(DialogKind.CLEAN, ClipSwitchLogic.dialogKind(newOriginal, "A المحفوظ"))
        assertEquals(DialogKind.DIRTY, ClipSwitchLogic.dialogKind(newOriginal, "A المحفوظ وأكثر"))
    }

    @Test
    fun failedIndependentSaveAfterARejectedRequestKeepsTheTextAndAllowsRetry() {
        val ctl = ClipSwitchController()
        val runner = ManualRunner()
        val session = ClipEditSession(a)

        session.attach { }
        session.snapshot = snap(a, "أصل", "حالي")
        session.save("حالي", runner)
        assertEquals(SwitchRequest.REJECT_SAVING, ctl.onRequest(a, b, true, session.saving))
        runner.complete(UpdateResult.Failed)

        assertFalse(session.saving)
        assertEquals("حالي", session.snapshot!!.current)
        assertEquals(SwitchRequest.BEGIN, ctl.onRequest(a, b, true, session.saving))
    }

    @Test
    fun ordinaryIndependentSaveStillClosesTheScreen() {
        assertEquals(AfterSave.FINISH, ClipSwitchLogic.afterIndependentSave(UpdateResult.Updated(a), false))
        // MergedInto يحذف هوية A: لا معنى لبقاء الشاشة عليه حتى بعد رفض طلب انتقال.
        assertEquals(AfterSave.FINISH, ClipSwitchLogic.afterIndependentSave(UpdateResult.MergedInto(c), true))
    }

    @Test
    fun notReadyItemBlocksTheSwitchWithoutQueueing() {
        val ctl = ClipSwitchController()

        assertEquals(SwitchRequest.REJECT_NOT_READY, ctl.onRequest(a, b, false, false))
        assertEquals(SwitchPhase.IDLE, ctl.phase)
        assertEquals(ClipEditLogic.NO_ID, ctl.targetId)
    }

    // ================= 23-24: معاملة حفظ-وانتقال =================

    @Test
    fun requestForCDuringTheSaveAndSwitchTransactionIsRejectedAndBStaysTheTarget() {
        val ctl = ClipSwitchController()
        val session = ClipEditSession(a)
        val token = openDialog(ctl, b)

        assertTrue(ctl.choose(token, b, SwitchPhase.SAVING_SWITCH))
        session.save("نص", ManualRunner(), b)

        assertEquals(SwitchRequest.REJECT_BUSY, ctl.onRequest(a, c, true, session.saving))
        assertEquals(SwitchPhase.SAVING_SWITCH, ctl.phase)
        assertEquals(b, session.saveTarget)
        assertNotEquals(c, session.saveTarget)
    }

    @Test
    fun failedTransactionReturnsToIdleSoTheUserCanAskAgain() {
        val ctl = ClipSwitchController()
        val token = openDialog(ctl, b)

        ctl.choose(token, b, SwitchPhase.SAVING_SWITCH)
        ctl.workDone()

        assertEquals(SwitchPhase.IDLE, ctl.phase)
        assertEquals(SwitchRequest.BEGIN, ctl.onRequest(a, b, true, false))
    }

    @Test
    fun requestsAreRejectedWhileDiscardCleanupRuns() {
        val ctl = ClipSwitchController()
        val token = openDialog(ctl, b)

        ctl.choose(token, b, SwitchPhase.DISCARDING)

        assertEquals(SwitchRequest.REJECT_BUSY, ctl.onRequest(a, c, true, false))
        assertTrue(ctl.isWorking)
    }

    // ================= 25-26: تدوير الشاشة =================

    @Test
    fun rotationWithOpenDialogReopensTheSameTargetWithoutExecutingIt() {
        val session = ClipEditSession(a)
        session.pendingSwitch = PendingSwitch(b, "معاينة B")

        // Activity جديدة بعد التدوير: آلة حالة جديدة، والجلسة المحتفظ بها تحمل الهدف.
        val ctl = ClipSwitchController()
        val pending = session.pendingSwitch!!
        val token = ctl.reopen(pending.targetId)

        assertEquals(SwitchPhase.DIALOG, ctl.phase)
        assertEquals(b, ctl.targetId)
        assertTrue(ctl.isDialogCurrent(token, b))
        assertEquals("معاينة B", pending.targetPreview)
        assertFalse(session.saving)
        assertEquals(a, session.clipId)
    }

    @Test
    fun rotationDuringTheTransactionDoesNotRepeatTheSaveNorLoseIt() {
        val runner = ManualRunner()
        val session = ClipEditSession(a)
        val oldListener = ArrayList<UpdateResult?>()
        val newListener = ArrayList<UpdateResult?>()

        session.attach { oldListener.add(it) }
        session.save("نص", runner, b)

        // تدوير: فصل الواجهة القديمة وربط جديدة، وآلة حالة جديدة تستأنف المعاملة.
        session.detach()
        val ctl = ClipSwitchController()

        assertTrue(session.saving && session.saveTarget != ClipEditLogic.NO_ID)
        ctl.resumeSwitchSave()

        assertEquals(SwitchPhase.SAVING_SWITCH, ctl.phase)
        assertEquals(SwitchRequest.REJECT_BUSY, ctl.onRequest(a, c, true, session.saving))
        assertFalse(session.save("نص", runner, b))
        assertEquals(1, runner.runs)

        session.attach { newListener.add(it) }
        runner.complete(UpdateResult.Updated(a))

        assertTrue(oldListener.isEmpty())
        assertEquals(1, newListener.size)
        assertEquals(TxOutcome.SWITCH, ClipSwitchLogic.afterTransactionSave(newListener[0]))
        assertEquals(b, session.saveTarget)
    }

    @Test
    fun resultFinishedWhileDetachedIsDeliveredOnceOnAttach() {
        val runner = ManualRunner()
        val session = ClipEditSession(a)
        val got = ArrayList<UpdateResult?>()

        session.attach { }
        session.save("نص", runner, b)
        session.detach()
        runner.complete(UpdateResult.Updated(a))
        session.attach { got.add(it) }
        session.detach()
        session.attach { got.add(it) }

        assertEquals(1, got.size)
        assertEquals(b, session.saveTarget)
    }

    // ================= 27-29: onStop والمعرّفات والمؤشر =================

    @Test
    fun autosaveOnStopIsBlockedOnlyWhileDiscardCleanupRuns() {
        assertFalse(ClipSwitchLogic.mayWriteDraftOnStop(SwitchPhase.DISCARDING))

        for (phase in listOf(
            SwitchPhase.IDLE, SwitchPhase.PREPARING, SwitchPhase.DIALOG, SwitchPhase.SAVING_SWITCH
        )) {
            assertTrue(ClipSwitchLogic.mayWriteDraftOnStop(phase))
        }
    }

    @Test
    fun oldSaveResultOfAIsNeverDeliveredToTheSessionOfB() {
        val runner = ManualRunner()
        val sessionA = ClipEditSession(a)
        val toA = ArrayList<UpdateResult?>()
        val toB = ArrayList<UpdateResult?>()

        sessionA.attach { toA.add(it) }
        sessionA.save("نص A", runner)

        sessionA.detach()
        val sessionB = ClipEditSession(b)
        sessionB.attach { toB.add(it) }

        runner.complete(UpdateResult.Updated(a))

        assertTrue(toB.isEmpty())
        assertTrue(toA.isEmpty())
        assertFalse(sessionB.saving)
        assertEquals(b, sessionB.clipId)
        assertEquals(ClipEditLogic.NO_ID, sessionB.saveTarget)
    }

    @Test
    fun draftsEncodedStateAndDraftFilesStayBoundToTheirOwnIds() {
        val store = draftStore()

        store.write(snap(a, "أصل A", "حالي A"))
        store.write(snap(b, "أصل B", "حالي B"))
        store.delete(a)

        assertTrue(store.read(a) is ClipDraftStore.ReadResult.Missing)
        assertEquals("حالي B", ((store.read(b) as ClipDraftStore.ReadResult.Valid).draft.current))

        val map = EditStateCodec.encode(snap(a, "أصل A", "حالي A"))!!

        assertNull(EditStateCodec.decode({ key -> map[key] }, b))
        assertNotNull(EditStateCodec.decode({ key -> map[key] }, a))
    }

    @Test
    fun cancellingNeverMovesPhaseOrTargetAndSelectionClampIsStable() {
        val ctl = ClipSwitchController()
        val token = openDialog(ctl, b)

        assertTrue(ctl.keepEditing(token))
        assertEquals(SwitchPhase.IDLE, ctl.phase)
        // استعادة المؤشر بعد الإلغاء تعتمد clampSelection: مؤشر صالح يبقى كما هو.
        assertEquals(Pair(3, 7), ClipEditLogic.clampSelection(3, 7, 10))
        assertEquals(Pair(10, 10), ClipEditLogic.clampSelection(12, 15, 10))
    }


    // ================= قناة التسليم المباشرة: مساران بديلان لا يجتمعان =================

    private class FakeTarget(var visible: Boolean = true) : EditRequestTarget {
        val received = ArrayList<Long>()

        override fun canReceiveNow() = visible

        override fun onOpenRequest(id: Long) {
            received.add(id)
        }
    }

    private fun <T> withHost(target: EditRequestTarget, block: () -> T): T {
        ClipEditHost.register(target)

        try {
            return block()
        } finally {
            ClipEditHost.unregister(target)
        }
    }

    /**
     * نموذج اختباري للشاشة الواحدة: يستخدم آلة الحالة والجلسة الحقيقيتين بنفس تسلسل ClipEditActivity
     * (طلب ← معاينة ← حوار ← قرار). ليس Activity فعلية؛ سلوك Android الفعلي يُتحقق منه على الهاتف.
     */
    private class FakeScreen(startId: Long) : EditRequestTarget {
        var clipId = startId
        var session = ClipEditSession(startId)
        val controller = ClipSwitchController()
        var resumed = true
        var dialogsShown = 0
        var loadsStarted = 0

        override fun canReceiveNow() = resumed

        override fun onOpenRequest(id: Long) {
            when (controller.onRequest(clipId, id, true, session.saving)) {
                SwitchRequest.BEGIN -> {
                    if (controller.previewReady(controller.seq, id)) {
                        dialogsShown += 1
                        session.pendingSwitch = PendingSwitch(id, "معاينة")
                    }
                }

                SwitchRequest.CANCEL_PENDING -> session.pendingSwitch = null

                else -> Unit
            }
        }

        fun cancel() {
            if (controller.keepEditing(controller.seq)) {
                session.pendingSwitch = null
            }
        }

        fun approve() {
            val target = controller.targetId

            if (controller.choose(controller.seq, target, SwitchPhase.IDLE)) {
                session.pendingSwitch = null
                session.detach()
                clipId = target
                session = ClipEditSession(target)
                loadsStarted += 1
            }
        }
    }

    @Test
    fun hostDeliversTheRequestToTheVisibleScreenWithoutAnyIntent() {
        val target = FakeTarget()

        withHost(target) {
            assertTrue(ClipEditHost.deliver(b))
        }

        assertEquals(listOf(b), target.received)
    }

    @Test
    fun hostReportsNotDeliveredWhenNoScreenOrANotVisibleScreen() {
        val target = FakeTarget()

        withHost(target) { }
        assertFalse(ClipEditHost.deliver(b))

        val hidden = FakeTarget(visible = false)

        withHost(hidden) {
            assertFalse(ClipEditHost.deliver(b))
        }

        assertTrue(hidden.received.isEmpty())
    }

    @Test
    fun destroyingAnOlderScreenDoesNotUnregisterANewerOne() {
        val older = FakeTarget()
        val newer = FakeTarget()

        withHost(newer) {
            ClipEditHost.register(older)
            ClipEditHost.register(newer)
            ClipEditHost.unregister(older)

            assertTrue(ClipEditHost.deliver(c))
        }

        assertEquals(listOf(c), newer.received)
        assertTrue(older.received.isEmpty())
    }

    @Test
    fun successfulDeliveryPreventsLaunchingAnotherActivity() {
        val screen = FakeScreen(a)
        var launches = 0

        withHost(screen) {
            ClipEditHost.open(b) { launches += 1 }
        }

        assertEquals(0, launches)
        assertEquals(1, screen.dialogsShown)
    }

    @Test
    fun failedDeliveryLaunchesExactlyOneNewActivity() {
        var launches = 0

        ClipEditHost.open(b) { launches += 1 }

        assertEquals(1, launches)
    }

    @Test
    fun notVisibleScreenIsNeverGivenTheRequestAndFallsBackToLaunch() {
        val screen = FakeScreen(a)
        var launches = 0

        screen.resumed = false

        withHost(screen) {
            ClipEditHost.open(b) { launches += 1 }
        }

        assertEquals(1, launches)
        assertEquals(0, screen.dialogsShown)
        assertEquals(SwitchPhase.IDLE, screen.controller.phase)
    }

    @Test
    fun requestingBWhileAIsOpenKeepsASingleScreenWithASingleDialog() {
        val screen = FakeScreen(a)
        var launches = 0

        withHost(screen) {
            ClipEditHost.open(b) { launches += 1 }

            assertEquals(0, launches)
            assertEquals(a, screen.clipId)
            assertEquals(SwitchPhase.DIALOG, screen.controller.phase)
            assertEquals(b, screen.controller.targetId)
            // لا يُحمَّل B قبل قرار المستخدم ولا تُنشأ له جلسة.
            assertEquals(0, screen.loadsStarted)
            assertEquals(a, screen.session.clipId)
        }
    }

    @Test
    fun repeatingTheRequestForBDoesNotRepeatTheDialogNorLaunch() {
        val screen = FakeScreen(a)
        var launches = 0

        withHost(screen) {
            ClipEditHost.open(b) { launches += 1 }
            ClipEditHost.open(b) { launches += 1 }
            ClipEditHost.open(b) { launches += 1 }
        }

        assertEquals(0, launches)
        assertEquals(1, screen.dialogsShown)
        assertEquals(0, screen.loadsStarted)
    }

    @Test
    fun cancellingTheDialogKeepsAInTheSameScreenAndSession() {
        val screen = FakeScreen(a)
        val sessionBefore = screen.session
        var launches = 0

        withHost(screen) {
            ClipEditHost.open(b) { launches += 1 }
            screen.cancel()
        }

        assertEquals(0, launches)
        assertEquals(a, screen.clipId)
        assertSame(sessionBefore, screen.session)
        assertEquals(0, screen.loadsStarted)
        assertEquals(SwitchPhase.IDLE, screen.controller.phase)
        assertNull(screen.session.pendingSwitch)
    }

    @Test
    fun approvalMovesTheSameScreenToBWithAFreshSessionAndNoStaleDialog() {
        val screen = FakeScreen(a)
        val sessionA = screen.session
        var launches = 0

        withHost(screen) {
            ClipEditHost.open(b) { launches += 1 }
            screen.approve()
        }

        assertEquals(0, launches)
        assertEquals(b, screen.clipId)
        assertEquals(b, screen.session.clipId)
        assertNotEquals(sessionA, screen.session)
        assertEquals(1, screen.loadsStarted)
        // لا حوار معلّق ولا هدف باقٍ: الرجوع بعد الموافقة لا يجد ما يعيده إلى A.
        assertEquals(SwitchPhase.IDLE, screen.controller.phase)
        assertEquals(ClipEditLogic.NO_ID, screen.controller.targetId)
        assertNull(screen.session.pendingSwitch)
        assertNull(sessionA.pendingSwitch)
    }

    @Test
    fun afterApprovalFurtherRequestsStillGoToTheSameScreen() {
        val screen = FakeScreen(a)
        var launches = 0

        withHost(screen) {
            ClipEditHost.open(b) { launches += 1 }
            screen.approve()
            ClipEditHost.open(a) { launches += 1 }
        }

        assertEquals(0, launches)
        assertEquals(2, screen.dialogsShown)
        assertEquals(a, screen.controller.targetId)
        assertEquals(b, screen.clipId)
    }

    @Test
    fun duplicateDeliveryOfTheSameTargetIsIdempotentInTheStateMachine() {
        // الخدمة تسلّم مباشرة ثم قد يسلّم النظام onNewIntent بالهدف نفسه: لا حوار ثانٍ ولا تحضير ثانٍ.
        val ctl = ClipSwitchController()

        assertEquals(SwitchRequest.BEGIN, ctl.onRequest(a, b, true, false))
        val seq = ctl.seq

        assertEquals(SwitchRequest.KEEP_PENDING, ctl.onRequest(a, b, true, false))
        assertTrue(ctl.previewReady(seq, b))
        assertEquals(SwitchRequest.KEEP_PENDING, ctl.onRequest(a, b, true, false))
        assertEquals(seq, ctl.seq)
    }

    // ================= رسائل الحوار =================

    @Test
    fun cleanMessageNamesBothItemsAndTheReplaceDirection() {
        val msg = ClipEditMessages.switchCleanMessage("نص أ", "نص ب")

        assertTrue(msg.startsWith("أنت تعدّل الآن النص «نص أ»"))
        assertTrue(msg.contains("أن تستبدل به النص «نص ب» في محرر البطاقة والانتقال إلى تعديله؟"))
        assertTrue(msg.indexOf("نص أ") < msg.indexOf("نص ب"))
    }

    @Test
    fun dirtyMessageAsksAboutSavingTheOriginalOfAThenMovingToB() {
        val msg = ClipEditMessages.switchDirtyMessage("نص أ", "نص ب")

        assertTrue(msg.startsWith("تعديلات غير محفوظة على النص «نص أ»"))
        assertTrue(msg.contains("حفظ تعديلاتك على النص الأصلي «نص أ» قبل الانتقال إلى النص «نص ب»؟"))
    }

    @Test
    fun previewIsDisplayOnlyShortAndSingleLine() {
        assertEquals("سطر أول سطر ثان", ClipEditMessages.previewOf("  سطر أول\n\nسطر   ثان  "))
        assertEquals("—", ClipEditMessages.previewOf("   \n "))

        val long = ClipEditMessages.previewOf("ب".repeat(100))
        assertEquals(41, long.length)
        assertTrue(long.endsWith("…"))
    }

    @Test
    fun buttonLabelsMatchTheApprovedWording() {
        assertEquals("استبدال النص", ClipEditMessages.SWITCH_REPLACE)
        assertEquals("حفظ التعديلات", ClipEditMessages.SWITCH_SAVE)
        assertEquals("تجاهل التعديلات", ClipEditMessages.SWITCH_DISCARD)
        assertTrue(ClipEditMessages.keepEditingLabel("نص أ").startsWith("متابعة تعديل"))
    }

    // ================= فحوص نصية للمصدر (لا تثبت سلوك Android) =================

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
    fun sourceNewIntentDelegatesWithoutReplacingTheIntent() {
        val body = section(activity, "override fun onNewIntent", "private fun handleOpenRequest")

        assertTrue(body.contains("onOpenRequest(intent.getLongExtra(EXTRA_CLIP_ID, NO_ID))"))
        assertFalse(body.contains("setIntent("))
    }

    @Test
    fun sourceSwitchToReplacesSessionAndUpdatesIntentOnlyOnApprovedSwitch() {
        val body = section(activity, "private fun switchTo", "// ------")

        assertTrue(body.contains("session.detach()"))
        assertTrue(body.contains("session = ClipEditSession(newId)"))
        assertTrue(body.contains("setIntent(ClipEditActivity.intent(this, newId))"))
        assertTrue(body.contains("loadFromStorage()"))
        assertEquals(1, Regex("setIntent\\(").findAll(activity).count())
    }

    @Test
    fun sourceDiscardNeverWritesTheDiscardedSnapshot() {
        val body = section(activity, "private fun onDiscardAndSwitch", "private fun onDiscardCleaned")

        assertFalse(body.contains("snapshot()"))
        assertFalse(body.contains("session.save("))
        assertTrue(body.contains("ClipSwitchLogic.draftActionOnDiscard("))
    }

    @Test
    fun sourceSaveChoiceUsesTheOriginalSavePathWithTheApprovedTarget() {
        val body = section(activity, "private fun onSaveAndSwitch", "private fun onDiscardAndSwitch")

        assertTrue(body.contains("session.save(text, ClipEditSaver(manager, drafts), target)"))
        assertFalse(body.contains("store.write"))
        assertFalse(body.contains("switchTo("))
    }

    @Test
    fun sourceApprovalIsBoundToTheDialogTokenAndTarget() {
        val a = activity

        assertTrue(a.contains("{ _, _ -> onReplace(token, target) }"))
        assertTrue(a.contains("{ _, _ -> onSaveAndSwitch(token, target) }"))
        assertTrue(a.contains("{ _, _ -> onDiscardAndSwitch(token, target) }"))
        assertTrue(a.contains("switcher.choose(token, target,"))
        assertFalse(a.contains("pendingId"))
    }

    @Test
    fun sourceStaleLoadAndStopGuards() {
        val a = activity

        assertTrue(a.contains("val token = loadGate.next()"))
        assertTrue(a.contains("loadGate.isCurrent(token) && !isFinishing && !isDestroyed"))
        assertTrue(a.contains("ClipSwitchLogic.mayWriteDraftOnStop(switcher.phase)"))
    }

    @Test
    fun sourceServiceUsesExclusiveDeliverOrLaunchAndNoLogging() {
        val service = File(root + "ime/ArabicImeService.kt").readText(Charsets.UTF_8)
        // يقتصر الفحص على openEditScreen: بعدها يأتي مسار المشاركة (R10) وله startActivity خاص به.
        val body = section(service, "private fun openEditScreen", "private fun requestShare")

        assertTrue(body.contains("ClipEditHost.open(id) {"))
        // لا تسليم مستقل متبوع بإطلاق غير مشروط.
        assertFalse(body.contains("ClipEditHost.deliver("))
        assertEquals(1, Regex("startActivity\\(").findAll(body).count())
        assertFalse(body.contains("putExtra"))
        assertFalse(Regex("\\bLog\\.").containsMatchIn(service))
        assertFalse(service.contains("android.util.Log"))
    }

    @Test
    fun sourceActivityNeverStartsActivitiesNorLogs() {
        val a = activity
        val host = File(root + "clip/ClipEditHost.kt").readText(Charsets.UTF_8)

        assertFalse(a.contains("startActivity("))
        assertFalse(Regex("\\bLog\\.").containsMatchIn(a))
        assertFalse(a.contains("android.util.Log"))
        assertFalse(Regex("\\bLog\\.").containsMatchIn(host))
    }

    @Test
    fun sourceActivityRegistersWithTheHostAndDefersUntilResumed() {
        val a = activity

        assertTrue(a.contains("ClipEditHost.register(this)"))
        assertTrue(a.contains("ClipEditHost.unregister(this)"))
        assertTrue(a.contains("deferredRequestId = id"))
        assertTrue(section(a, "override fun onResume", "override fun onPause").contains("handleOpenRequest(id)"))
    }

    @Test
    fun sourceLaunchModeAndServiceLaunchAreUnchanged() {
        val manifest = File("src/main/AndroidManifest.xml").readText(Charsets.UTF_8)
        val service = File(root + "ime/ArabicImeService.kt").readText(Charsets.UTF_8)

        assertFalse(manifest.contains("launchMode"))
        assertTrue(
            service.contains("startActivity(ClipEditActivity.intent(this, id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))")
        )
    }
}
