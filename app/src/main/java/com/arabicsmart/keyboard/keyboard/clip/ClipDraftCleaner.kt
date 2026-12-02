package com.arabicsmart.keyboard.clip

/**
 * تخطيط تنظيف ملفات المسودات اليتيمة عند المصالحة (8.1 §10.1): منطق نقي.
 * - مسودة مقطع انحذف صفه (لا معرّف له في القاعدة) تُحذف بعد مهلة سماح.
 * - مسودة NEW_CLIP ([ClipEditLogic.NEW_CLIP_KEY]) لا تُحذف أبدًا هنا؛ فلا صف لها بطبيعتها.
 * - ملف المسودة الحديث (ضمن المهلة) لا يُحذف: قد تكتبه جلسة حية الآن.
 * - اسم لا يطابق نمط المسودات لا يُمس.
 */
object ClipDraftCleaner {

    data class DraftFile(val name: String, val lastModified: Long)

    private val PATTERN = Regex("^draft_(-?[0-9]+)\\.(bin|tmp)$")

    fun idOf(name: String): Long? = PATTERN.matchEntire(name)?.groupValues?.get(1)?.toLongOrNull()

    fun plan(files: List<DraftFile>, rowIds: Set<Long>, now: Long, graceMs: Long = 60_000L): List<String> =
        files.filter { file ->
            val id = idOf(file.name)

            id != null &&
                id != ClipEditLogic.NEW_CLIP_KEY &&
                id !in rowIds &&
                now - file.lastModified >= graceMs
        }.map { it.name }
}
