package com.arabicsmart.keyboard.clip

/** حدود عارض النصوص الطويلة (المرحلة 7.2). */
object ViewerLimits {

    /** حجم مخزن القراءة أثناء المسح والنسخ. */
    const val READ_BUFFER = 8 * 1024

    /** الحد الأقصى لمحتوى دفعة العرض: 64 KiB من النص الأصلي بصيغة UTF-8. */
    const val MAX_BATCH_BYTES = 64 * 1024

    /** الهدف الافتراضي لعدد الأسطر في الدفعة. */
    const val TARGET_LINES = 40

    /** أقصى عدد أسطر يدعمه العارض في هذه المرحلة. */
    const val MAX_LINES = ClipLimits.MAX_LINES

    /** أقصى عدد نقاط Unicode يُرسل مباشرة إلى حافظة Android أو EXTRA_TEXT. */
    const val MAX_COPY_CODE_POINTS = 50_000

    /**
     * مدة بقاء حالة العودة من نافذة المشاركة في الذاكرة. قيمة مؤقتة أضيفت أثناء التنفيذ،
     * وليست قرارًا معتمدًا؛ تبقى مفتوحة إلى أن تُحسم.
     */
    const val SHARE_RETURN_TTL_MS = 10L * 60L * 1000L
}
