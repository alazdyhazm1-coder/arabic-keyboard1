package com.arabicsmart.keyboard.clip

import android.os.Handler
import android.view.inputmethod.InputConnection

/**
 * يلصق مقطعًا على كتل، كل كتلة في رسالة Handler منفصلة داخل beginBatchEdit/endBatchEdit
 * فلا تتجمد اللوحة ولا يُتجاوز حد Binder. يتوقف عند تغيّر الحقل (رمز الجلسة وقت الضغط)
 * أو رفض كتلة أو استثناء أو طلب المستخدم، ولا يعيد المحاولة، ولا يدّعي الاكتمال
 * (انظر ClipMessages.pasteReport). لا تنتقل الاستثناءات إلى الخدمة.
 */
class ClipPaster(
    private val handler: Handler,
    private val connection: () -> InputConnection?,
    private val token: () -> Int,
    private val onStart: () -> Unit,
    private val onReport: (String, Boolean) -> Unit,
    private val onActive: (Boolean) -> Unit
) {

    private var session: PasteSession? = null
    private var accessLease: ClipAccessLease? = null
    private var accessDeniedReason: ClipAccessDeniedException.Reason? = null
    private var onCompleted: (() -> Unit)? = null

    fun isPasting(): Boolean = session != null

    /**
     * [tokenAtClick] هو رمز الجلسة وقت ضغط المستخدم على المقطع (قبل قراءته في الخلفية).
     * إن تغيّر الرمز أثناء القراءة لا يُرسل شيء. [onCompleted] تُستدعى مرة واحدة فقط عند اكتمال اللصق
     * كاملًا (حالة COMPLETED)؛ لا تُستدعى عند التوقف أو تغيّر الحقل أو الخطأ.
     */
    fun paste(
        text: String,
        tokenAtClick: Int,
        lease: ClipAccessLease,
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
        accessLease = lease
        accessDeniedReason = null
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

            val lease = accessLease ?: throw ChunkNotSentException(IllegalStateException("clip access lease missing"))
            val more = current.step(token()) { chunk ->
                try {
                    lease.withAccess { ChunkCommitter.commit(ic, chunk) }
                } catch (e: ClipAccessDeniedException) {
                    accessDeniedReason = e.reason
                    // لم تبدأ كتلة الإدراج بعد؛ لا نعدها غير مؤكدة ولا نرسل أي كتلة لاحقة.
                    throw ChunkNotSentException(e)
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
        accessLease = null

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
            val denied = accessDeniedReason
            accessDeniedReason = null
            onReport(
                denied?.let { ClipMessages.accessDenied(it) } ?: ClipMessages.pasteReport(finished),
                denied != null || finished.state != PasteSession.State.COMPLETED
            )
        } catch (e: Exception) {
            // لا شيء: التقرير للمستخدم فقط.
        }
    }
}
