package com.arabicsmart.keyboard.clip

/** حالة العارض المحفوظة في الذاكرة فقط عند بدء مشاركة (لا نص ولا محتوى). */
class ViewerState(
    val clipId: Long,
    val batchStart: Long,
    val history: List<Long>,
    val scrollY: Int,
    val byteLength: Long,
    val lineCount: Int
)

/**
 * يحمل حالة العارض أثناء نافذة المشاركة. تُسلَّم مرة واحدة فقط، وبشرط: مشاركة معلّقة،
 * وتطابق مفتاح الحقل (انظر [FieldKey]: قرائن EditorInfo فقط، وهي لا تثبت أن الحقل هو نفسه)،
 * وعدم انتهاء المدة (قيمة مؤقتة غير معتمدة). أي استدعاء لـ[consume] يستهلك الحالة حتى لو لم
 * تُسلَّم، فلا تظهر في سياق لاحق. التسليم لا يعني فتح العارض تلقائيًا: يعرضها المستدعي
 * اقتراحًا يؤكده المستخدم.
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
