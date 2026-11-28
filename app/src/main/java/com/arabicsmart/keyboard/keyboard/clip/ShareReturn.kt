package com.arabicsmart.keyboard.clip

/** من أين بدأت المشاركة، وإليه تعود الواجهة تلقائيًا. */
enum class ShareSource { LIST, VIEWER }

/**
 * حالة العودة من المشاركة (ذاكرة فقط، لا نص ولا محتوى): من العارض تحمل المقطع والدفعة وسجل التنقل
 * وموضع التمرير، ومن القائمة تحمل [source] = LIST ومعرّف المقطع فقط (موضع القائمة محفوظ في اللوحة
 * المحجوبة نفسها).
 */
class ViewerState(
    val clipId: Long,
    val batchStart: Long,
    val history: List<Long>,
    val scrollY: Int,
    val byteLength: Long,
    val lineCount: Int,
    val source: ShareSource = ShareSource.VIEWER
) {
    companion object {
        fun fromList(clipId: Long): ViewerState =
            ViewerState(clipId, 0L, emptyList(), 0, 0L, 0, ShareSource.LIST)
    }
}

/**
 * يحمل حالة العودة أثناء نافذة المشاركة. تُسلَّم مرة واحدة فقط، وبشرط: مشاركة معلّقة،
 * وتطابق مفتاح الحقل (انظر [FieldKey]: قرائن EditorInfo فقط)، وعدم انتهاء المدة (قيمة مؤقتة
 * غير معتمدة). أي استدعاء لـ[consume] يستهلك الحالة حتى لو لم تُسلَّم، فلا تُستعاد واجهة قديمة في
 * سياق لاحق. عند التسليم تعود الواجهة تلقائيًا بلا خطوة استئناف يدوية.
 */
class ShareReturn(private val ttlMs: Long = ViewerLimits.SHARE_RETURN_TTL_MS) {

    private class Pending(val fieldKey: String, val state: ViewerState, val atMs: Long)

    private var pending: Pending? = null

    fun begin(fieldKey: String, state: ViewerState, nowMs: Long) {
        pending = Pending(fieldKey, state, nowMs)
    }

    fun cancel() {
        pending = null
    }

    fun hasPending(): Boolean = pending != null

    fun consume(fieldKey: String?, nowMs: Long): ViewerState? {
        val p = pending ?: return null
        pending = null

        if (fieldKey == null || fieldKey != p.fieldKey) {
            return null
        }

        if (nowMs < p.atMs || nowMs - p.atMs > ttlMs) {
            return null
        }

        return p.state
    }
}
