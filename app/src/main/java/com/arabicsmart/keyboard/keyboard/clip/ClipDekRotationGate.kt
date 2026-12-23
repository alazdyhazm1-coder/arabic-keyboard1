package com.arabicsmart.keyboard.clip

/**
 * حاجز وصول مؤقت لتدوير أغلفة DEK. يبدأ مغلقًا حتى يكتمل فحص سجل SQLite عند بدء التطبيق.
 * قراءة الحالة من هذا الكائن ذاكرية فقط؛ لا استعلام أو I/O في مسار إعادة التحقق على الخيط الرئيسي.
 */
class ClipDekRotationGate {
    @Volatile
    private var blocked: Boolean = true

    @Volatile
    private var revokeAll: (() -> Unit)? = null

    fun isBlocked(): Boolean = blocked

    /** يُربط مرة إنشاء ClipAccessAuthority. إذا كان الحاجز مغلقًا بالفعل تُسحب المنح فورًا. */
    fun attachRevoker(revoker: () -> Unit) {
        revokeAll = revoker
        if (blocked) revoker()
    }

    /** يُستدعى قبل قراءة أو تجهيز أي غلاف؛ الحجب يسبق سحب المنح. */
    fun blockAndRevoke() {
        blocked = true
        revokeAll?.invoke()
    }

    /** لا يُستدعى إلا بعد استرداد السجل أو اعتماد جميع الأغلفة ذريًا. */
    fun releaseAfterRecovery() {
        blocked = false
    }
}
