package com.arabicsmart.keyboard.clip

/** هدف انتقال ينتظر قرار المستخدم؛ يُحفظ في الجلسة المحتفظ بها فيبقى الحوار صحيحًا بعد تدوير الشاشة. */
class PendingSwitch(val targetId: Long, val targetPreview: String)

enum class SwitchPhase { IDLE, PREPARING, DIALOG, SAVING_SWITCH, DISCARDING }

enum class SwitchRequest {
    IGNORE,
    NOOP,
    CANCEL_PENDING,
    KEEP_PENDING,
    REJECT_BUSY,
    REJECT_SAVING,
    REJECT_NOT_READY,
    BEGIN
}

enum class DialogKind { CLEAN, DIRTY }

enum class AfterSave { FINISH, STAY }

enum class TxOutcome { SWITCH, STAY }

enum class DraftAction { KEEP, RESTORE_OLDER, DELETE }

/** بوابة صلاحية: كل طلب يأخذ رمزًا، وأي نتيجة متأخرة برمز قديم تُهمل. */
class RequestGate {
    private var n = 0

    fun next(): Int {
        n += 1
        return n
    }

    fun invalidate() {
        n += 1
    }

    fun isCurrent(token: Int): Boolean = token == n
}

/** قواعد الانتقال النقية (بلا Android). */
object ClipSwitchLogic {

    fun onRequest(
        currentId: Long,
        requestedId: Long,
        phase: SwitchPhase,
        pendingTarget: Long,
        loaded: Boolean,
        saving: Boolean
    ): SwitchRequest {
        val pending = phase == SwitchPhase.PREPARING || phase == SwitchPhase.DIALOG

        return when {
            requestedId == ClipEditLogic.NO_ID -> SwitchRequest.IGNORE

            requestedId == currentId ->
                if (pending) SwitchRequest.CANCEL_PENDING else SwitchRequest.NOOP

            phase == SwitchPhase.SAVING_SWITCH || phase == SwitchPhase.DISCARDING ->
                SwitchRequest.REJECT_BUSY

            saving -> SwitchRequest.REJECT_SAVING

            !loaded -> SwitchRequest.REJECT_NOT_READY

            pending && requestedId == pendingTarget -> SwitchRequest.KEEP_PENDING

            else -> SwitchRequest.BEGIN
        }
    }

    /** التأكيد إلزامي دائمًا؛ النوع يحدد الأزرار فقط. */
    fun dialogKind(original: String, current: String): DialogKind =
        if (ClipEditLogic.hasChanges(original, current)) DialogKind.DIRTY else DialogKind.CLEAN

    /** بعد نجاح حفظ مستقل: يبقى A إن رُفض طلب انتقال أثناءه؛ وإلا يُغلق كالمعتاد. MergedInto يحذف هوية A فيُغلق دائمًا. */
    fun afterIndependentSave(result: UpdateResult?, switchRejectedDuringSave: Boolean): AfterSave =
        if (result is UpdateResult.Updated && switchRejectedDuringSave) AfterSave.STAY else AfterSave.FINISH

    /** حفظ A ضمن معاملة الانتقال: Updated وMergedInto نجاح (الهدف B لا يتغير)، وغيرهما بقاء في A. */
    fun afterTransactionSave(result: UpdateResult?): TxOutcome =
        if (result is UpdateResult.Updated || result is UpdateResult.MergedInto) {
            TxOutcome.SWITCH
        } else {
            TxOutcome.STAY
        }

    /** المسودة القديمة تُبطل بعد نجاح الحفظ فقط. */
    fun draftObsoleteAfter(result: UpdateResult?): Boolean =
        result is UpdateResult.Updated || result is UpdateResult.MergedInto

    /**
     * أثر «تجاهل التعديلات» على ملف المسودة: لا كتابة لما جرى تجاهله أبدًا.
     * KEEP: الجلسة لم تكتب شيئًا فالموجود على القرص سابق لها ويبقى.
     * RESTORE_OLDER: الجلسة كتبت فوق مسودة أقدم؛ تُعاد الأقدم.
     * DELETE: كل ما على القرص كتبته الجلسة نفسها (تعديلات متجاهَلة)؛ يُحذف.
     */
    fun draftActionOnDiscard(sessionWroteDraft: Boolean, olderDraft: EditSnapshot?): DraftAction = when {
        !sessionWroteDraft -> DraftAction.KEEP
        olderDraft != null -> DraftAction.RESTORE_OLDER
        else -> DraftAction.DELETE
    }

    /** الحفظ التلقائي عند الإيقاف ممنوع أثناء تنفيذ التجاهل كي لا يعيد كتابة ما جرى تجاهله. */
    fun mayWriteDraftOnStop(phase: SwitchPhase): Boolean = phase != SwitchPhase.DISCARDING
}

/**
 * آلة حالة الانتقال (نقية). لكل طلب رمز [seq]؛ أي حوار أو معاينة أو callback يحمل رمزًا قديمًا يُرفض،
 * وموافقة المستخدم مرتبطة بالهدف الذي ظهر في الحوار نفسه لا بمتغير خلفي.
 */
class ClipSwitchController {

    var phase: SwitchPhase = SwitchPhase.IDLE
        private set

    var targetId: Long = ClipEditLogic.NO_ID
        private set

    var seq: Int = 0
        private set

    val isWorking: Boolean
        get() = phase == SwitchPhase.SAVING_SWITCH || phase == SwitchPhase.DISCARDING

    fun onRequest(currentId: Long, requestedId: Long, loaded: Boolean, saving: Boolean): SwitchRequest {
        val action = ClipSwitchLogic.onRequest(currentId, requestedId, phase, targetId, loaded, saving)

        if (action == SwitchRequest.CANCEL_PENDING) {
            clear()
        } else if (action == SwitchRequest.BEGIN) {
            seq += 1
            phase = SwitchPhase.PREPARING
            targetId = requestedId
        }

        return action
    }

    private fun clear() {
        seq += 1
        phase = SwitchPhase.IDLE
        targetId = ClipEditLogic.NO_ID
    }

    /** المعاينة جاهزة وصالحة: ينتقل إلى حالة الحوار. */
    fun previewReady(token: Int, target: Long): Boolean {
        if (token != seq || phase != SwitchPhase.PREPARING || targetId != target) {
            return false
        }

        phase = SwitchPhase.DIALOG
        return true
    }

    /** إسقاط طلب في مرحلة التحضير (الهدف غير موجود، أو الحالة لم تعد تسمح). */
    fun dropPreview(token: Int, target: Long): Boolean {
        if (token != seq || phase != SwitchPhase.PREPARING || targetId != target) {
            return false
        }

        clear()
        return true
    }

    fun isDialogCurrent(token: Int, target: Long): Boolean =
        token == seq && phase == SwitchPhase.DIALOG && targetId == target

    /** «متابعة تعديل A» أو إلغاء الحوار: لا يتغير شيء سوى إنهاء الطلب المعلّق. */
    fun keepEditing(token: Int): Boolean {
        if (token == seq && phase == SwitchPhase.DIALOG) {
            clear()
            return true
        }

        return false
    }

    /** قرار المستخدم من الحوار الظاهر: يُستهلك الحوار ويُبطل رمزه. */
    fun choose(token: Int, target: Long, next: SwitchPhase): Boolean {
        if (!isDialogCurrent(token, target)) {
            return false
        }

        seq += 1
        phase = next
        targetId = ClipEditLogic.NO_ID
        return true
    }

    fun workDone() {
        if (isWorking) {
            phase = SwitchPhase.IDLE
        }
    }

    /** بعد إعادة إنشاء Activity أثناء معاملة حفظ-وانتقال: لا يُعاد الحفظ، وتُرفض الطلبات. */
    fun resumeSwitchSave() {
        seq += 1
        phase = SwitchPhase.SAVING_SWITCH
        targetId = ClipEditLogic.NO_ID
    }

    /** بعد إعادة إنشاء Activity مع حوار معلّق: الهدف نفسه الذي رآه المستخدم، دون تنفيذ تلقائي. */
    fun reopen(target: Long): Int {
        seq += 1
        phase = SwitchPhase.DIALOG
        targetId = target
        return seq
    }

    fun reset() {
        clear()
    }
}
