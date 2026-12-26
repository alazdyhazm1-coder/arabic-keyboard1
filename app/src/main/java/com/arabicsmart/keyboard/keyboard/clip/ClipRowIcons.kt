package com.arabicsmart.keyboard.clip

/**
 * اختيار الأيقونة التي تظهر بجوار نص الصف (8.1 §4): الدبوس، أو أيقونة آخر إجراء في سطر الحداثة.
 * منطق نقي؛ الواجهة تقرأ نتيجته فقط. حالة التثبيت تبقى مخزنة ولا تتأثر بما يُعرض هنا.
 */
object ClipRowIcons {

    enum class Kind { PIN_ON, PIN_OFF, COPY, PASTE, EDIT, SHARE, PIN_MARK, UNPIN_MARK, LOCK, UNLOCK }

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

    /**
     * أيقونة خانة «آخر إجراء» (يمين النص دائمًا، 8.1-ب): علامة التثبيت/إلغاء التثبيت تظهر عند حاملها
     * أينما كان؛ وLOCK/UNLOCK وبقية إجراءات المحتوى تظهر في سطر الحداثة فقط.
     */
    fun actionKindFor(meta: ClipMeta, recentId: Long?): Kind? {
        when (meta.lastAction) {
            ClipAction.PIN -> return Kind.PIN_MARK
            ClipAction.UNPIN_RECENT, ClipAction.UNPIN_OLD -> return Kind.UNPIN_MARK
        }

        if (recentId != null && meta.id == recentId) {
            when (meta.lastAction) {
                ClipAction.COPY -> return Kind.COPY
                ClipAction.PASTE -> return Kind.PASTE
                ClipAction.EDIT -> return Kind.EDIT
                ClipAction.SHARE -> return Kind.SHARE
                ClipAction.LOCK -> return Kind.LOCK
                ClipAction.UNLOCK -> return Kind.UNLOCK
            }
        }

        return null
    }

    /** أيقونة خانة التثبيت (بعد النص باتجاه اليسار): تعكس حالة التثبيت المخزنة دائمًا. */
    fun pinKindFor(meta: ClipMeta): Kind = if (meta.pinned) Kind.PIN_ON else Kind.PIN_OFF

    /** اسم الإجراء للنصوص ووصف الوصول؛ null لما ليس إجراءً مسجلًا. */
    fun actionLabel(action: Int): String? = when (action) {
        ClipAction.COPY -> "نسخ"
        ClipAction.PASTE -> "لصق"
        ClipAction.EDIT -> "تعديل"
        ClipAction.SHARE -> "مشاركة"
        ClipAction.PIN -> "تثبيت"
        ClipAction.UNPIN_RECENT, ClipAction.UNPIN_OLD -> "إلغاء تثبيت"
        ClipAction.LOCK -> "قفل"
        ClipAction.UNLOCK -> "فتح قفل"
        else -> null
    }
}
