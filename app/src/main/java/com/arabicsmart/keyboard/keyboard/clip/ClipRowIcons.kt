package com.arabicsmart.keyboard.clip

/**
 * اختيار الأيقونة التي تظهر بجوار نص الصف (8.1 §4): الدبوس، أو أيقونة آخر إجراء في سطر الحداثة.
 * منطق نقي؛ الواجهة تقرأ نتيجته فقط. حالة التثبيت تبقى مخزنة ولا تتأثر بما يُعرض هنا.
 */
object ClipRowIcons {

    enum class Kind { PIN_ON, PIN_OFF, COPY, PASTE, EDIT, SHARE }

    /**
     * في سطر الحداثة (id == recentId) تحل أيقونة آخر إجراء محل الدبوس تمامًا ولو كان المقطع
     * مثبتًا؛ وخارجه يعود الدبوس بحسب حالة التثبيت المخزنة. لا تظهر الأيقونتان معًا.
     */
    fun kindFor(meta: ClipMeta, recentId: Long?): Kind {
        if (recentId != null && meta.id == recentId) {
            when (meta.lastAction) {
                ClipAction.COPY -> return Kind.COPY
                ClipAction.PASTE -> return Kind.PASTE
                ClipAction.EDIT -> return Kind.EDIT
                ClipAction.SHARE -> return Kind.SHARE
            }
        }

        return if (meta.pinned) Kind.PIN_ON else Kind.PIN_OFF
    }

    /** اسم الإجراء للنصوص ووصف الوصول؛ null لما ليس إجراءً مسجلًا. */
    fun actionLabel(action: Int): String? = when (action) {
        ClipAction.COPY -> "نسخ"
        ClipAction.PASTE -> "لصق"
        ClipAction.EDIT -> "تعديل"
        ClipAction.SHARE -> "مشاركة"
        else -> null
    }
}
