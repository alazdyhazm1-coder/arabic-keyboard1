package com.arabicsmart.keyboard.clip

/**
 * إشارة عودة أحادية الاستهلاك من تطبيق المشاركة إلى قائمة الحافظة فقط.
 * لا تحمل محتوى أو clipId أو حالة عارض أو تاريخًا أو موضع تمرير.
 */
class ShareReturn(private val ttlMs: Long = DEFAULT_TTL_MS) {

    private class Pending(val fieldKey: String, val atMs: Long)

    private var pending: Pending? = null

    /** يبدأ طلبًا جديدًا ويستبدل أي طلب سابق. */
    fun begin(fieldKey: String, nowMs: Long) {
        pending = Pending(fieldKey, nowMs)
    }

    fun cancel() {
        pending = null
    }

    fun hasPending(): Boolean = pending != null

    /**
     * يستهلك الطلب سواء نجح التحقق أم لا؛ لا يعيد حالة بعد اختلاف الحقل أو انتهاء الوقت
     * أو رجوع الساعة الرتيبة إلى قيمة أسبق من وقت البدء.
     */
    fun consume(fieldKey: String?, nowMs: Long): Boolean {
        val current = pending ?: return false
        pending = null
        if (fieldKey == null || fieldKey != current.fieldKey) return false
        if (nowMs < current.atMs || nowMs - current.atMs > ttlMs) return false
        return true
    }

    companion object {
        // يحتفظ بمدة السياسة الحالية: عشر دقائق، دون تغيير اعتباطي.
        const val DEFAULT_TTL_MS = 10L * 60L * 1000L
    }
}
