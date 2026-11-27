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
    val bodyFile: String
)

/** صف جديد يُدرج في القاعدة بعد وجود ملف نصه النهائي. */
data class NewRow(
    val createdAt: Long,
    val updatedAt: Long,
    val lineCount: Int,
    val charCount: Int,
    val byteCount: Long,
    val hash: String,
    val preview: String,
    val bodyFile: String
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
    val bodyFile: String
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
    val extraBytes: Long
)
