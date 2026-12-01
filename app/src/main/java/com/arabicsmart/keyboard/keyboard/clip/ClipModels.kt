package com.arabicsmart.keyboard.clip

/** بيانات وصفية لمقطع محفوظ؛ نص المقطع نفسه في ملف مستقل ولا يُحمَّل مع القائمة. */
data class ClipMeta(
    val id: Long,
    val createdAt: Long,
    val updatedAt: Long,
    val pinned: Boolean,
    val pinPos: Int,
    val lineCount: Int,
    val charCount: Int,
    val byteCount: Long,
    val preview: String,
    val bodyFile: String,
    /** آخر إجراء ناجح (ClipAction)؛ 0 = لا شيء. أُضيف في المخطط 2. */
    val lastAction: Int = ClipAction.NONE,
    /** ختم آخر إجراء؛ يحدد الحداثة والترتيب. 0 = لم يُسجَّل إجراء منذ 8.1. */
    val lastActionAt: Long = 0L,
    /** ذيل النص للمعاينة فقط؛ null = لم يكتمل الملء الخلفي، "" = لا ذيل مطلوب. */
    val previewTail: String? = null
)

/** أنواع آخر إجراء (قيم مخزّنة في العمود last_action؛ لا تُغيَّر أرقامها). */
object ClipAction {
    const val NONE = 0
    const val COPY = 1
    const val PASTE = 2
    const val EDIT = 3
    const val SHARE = 4

    fun isValid(action: Int): Boolean = action in COPY..SHARE
}

/** صف جديد يُدرج في القاعدة بعد وجود ملف نصه النهائي. */
data class NewRow(
    val createdAt: Long,
    val updatedAt: Long,
    val lineCount: Int,
    val charCount: Int,
    val byteCount: Long,
    val hash: String,
    val preview: String,
    val bodyFile: String,
    val previewTail: String? = null
)

/**
 * تحديث محتوى مقطع قائم (تعديل النص): كل الأعمدة المرتبطة بالنص فقط. لا تتضمن المعرّف ولا
 * تاريخ الإنشاء ولا تاريخ التحديث (مفتاح الترتيب) ولا التثبيت ولا موضع التثبيت.
 */
data class ContentUpdate(
    val lineCount: Int,
    val charCount: Int,
    val byteCount: Long,
    val hash: String,
    val preview: String,
    val bodyFile: String,
    val previewTail: String? = null
)

sealed class UpdateResult {
    data class Updated(val id: Long) : UpdateResult()

    /**
     * النص الجديد يطابق مقطعًا آخر موجودًا: حُذف المقطع الجاري تعديله ورُفع الموجود
     * ([existingId]) إلى مقدمة قائمته مع بقاء هويته وتثبيته وبياناته.
     */
    data class MergedInto(val existingId: Long) : UpdateResult()
    object NotFound : UpdateResult()
    data class Rejected(val violation: ClipLimits.Violation) : UpdateResult()
    object Failed : UpdateResult()
}

sealed class SaveResult {
    data class Saved(val id: Long) : SaveResult()
    data class Duplicate(val id: Long) : SaveResult()
    data class Rejected(val violation: ClipLimits.Violation) : SaveResult()
    object Failed : SaveResult()
}

/** لقطة لما تعرضه لوحة الحافظة: المقاطع مرتبة والمساحتان (ضمن الحصة وخارجها) منفصلتان. */
data class ClipSnapshot(
    val items: List<ClipMeta>,
    val pinnedCount: Int,
    val usedBytes: Long,
    val extraBytes: Long,
    /** معرّف مقطع سطر الحداثة (items[0] إن وُجد)، أو null. */
    val recentId: Long? = null
)
