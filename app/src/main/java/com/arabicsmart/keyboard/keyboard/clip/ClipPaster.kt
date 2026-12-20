package com.arabicsmart.keyboard.clip

import android.os.Handler
import android.view.inputmethod.InputConnection

/**
 * يلصق مقطعًا على كتل، كل كتلة في رسالة Handler منفصلة داخل beginBatchEdit/endBatchEdit
 * فلا تتجمد اللوحة ولا يُتجاوز حد Binder. يتوقف عند تغيّر الحقل (رمز الجلسة وقت الضغط)
 * أو رفض كتلة أو استثناء أو طلب المستخدم، ولا يعيد المحاولة، ولا يدّعي الاكتمال
 * (انظر ClipMessages.pasteReport). لا تنتقل الاستثناءات إلى الخدمة.
 */
internal class ClipPaster(
    private val handler: Handler,
    private val connection: () -> InputConnection?,
    private val token: () -> Int,
    private val onStart: () -> Unit,
    private val onReport: (String, Boolean) -> Unit,
    private val onActive: (Boolean) -> Unit,
    private val withAuthorizedEffect: (
        ClipOperationContext,
        Long,
        ClipAccessOperation,
        () -> Boolean
    ) -> Boolean
) {

    private var session: PasteSession? = null
    private var onCompleted: (() -> Unit)? = null
    private var authorization: Pair<Long, ClipOperationContext>? = null

    fun isPasting(): Boolean = session != null

    /**
     * [tokenAtClick] هو رمز الجلسة وقت ضغط المستخدم على المقطع (قبل قراءته في الخلفية).
     * إن تغيّر الرمز أثناء القراءة لا يُرسل شيء. [onCompleted] تُستدعى مرة واحدة فقط عند اكتمال اللصق
     * كاملًا (حالة COMPLETED)؛ لا تُستدعى عند التوقف أو تغيّر الحقل أو الخطأ.
     */
    fun paste(
        text: String,
        tokenAtClick: Int,
        clipId: Long,
        context: ClipOperationContext,
        onCompleted: (() -> Unit)? = null
    ) {
        if (session != null || text.isEmpty()) {
            return
        }

        val plan = TextChunks.plan(text)

        if (plan is TextChunks.ChunkPlan.ClusterTooLarge) {
            onReport(ClipMessages.clusterTooLarge(plan.start, plan.length), true)
            return
        }

        val chunks = (plan as TextChunks.ChunkPlan.Ready).chunks
        val created = PasteSession.startIfCurrent(chunks, tokenAtClick, token())

        if (created == null) {
            onReport(ClipMessages.PASTE_CANCELLED_FIELD_CHANGED, true)
            return
        }

        session = created
        authorization = clipId to context
        this.onCompleted = onCompleted
        onStart()
        onActive(true)

        handler.post { step() }
    }

    fun stop() {
        session?.stopByUser()
    }

    private fun step() {
        val current = session ?: return

        try {
            if (current.state != PasteSession.State.RUNNING) {
                finish(current)
                return
            }

            val ic = connection()

            if (ic == null) {
                current.markFieldChanged()
                finish(current)
                return
            }

            val authorized = authorization
                ?: throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NOT_READY)
            val more = current.step(token()) { chunk ->
                ChunkCommitter.commit(ic, chunk) { commit ->
                    withAuthorizedEffect(
                        authorized.second,
                        authorized.first,
                        ClipAccessOperation.PASTE,
                        commit
                    )
                }
            }

            if (more) {
                handler.post { step() }
            } else {
                finish(current)
            }
        } catch (e: Exception) {
            // حماية أخيرة: لا ينهار شيء، ويتوقف اللصق دون إعادة محاولة.
            current.markError()
            finish(current)
        }
    }

    private fun finish(finished: PasteSession) {
        session = null
        authorization = null

        val completion = onCompleted
        onCompleted = null

        if (finished.state == PasteSession.State.COMPLETED) {
            try {
                completion?.invoke()
            } catch (e: Exception) {
                // تسجيل الحداثة لا يعطّل تقرير اللصق.
            }
        }

        try {
            onActive(false)
            onReport(
                ClipMessages.pasteReport(finished),
                finished.state != PasteSession.State.COMPLETED
            )
        } catch (e: Exception) {
            // لا شيء: التقرير للمستخدم فقط.
        }
    }
}
