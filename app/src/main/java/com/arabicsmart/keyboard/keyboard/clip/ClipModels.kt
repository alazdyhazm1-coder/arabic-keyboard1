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
