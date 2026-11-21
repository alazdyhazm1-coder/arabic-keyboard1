package com.arabicsmart.keyboard.clip

/** خطة مصالحة الملفات اليتيمة عند بدء الخدمة (منطق نقي). */
object ClipReconciler {

    data class FileInfo(val name: String, val lastModified: Long, val temp: Boolean)

    data class Plan(
        val rowsToDelete: List<Long>,
        val bodyFilesToDelete: List<String>,
        val tempFilesToDelete: List<String>
    )

    /**
     * [rows]: معرّف السجل إلى اسم ملف نصه. لا يُحذف ملف عمره أقل من [graceMs]
     * لأنه قد يكون حفظًا جاريًا.
     */
    fun plan(
        rows: Map<Long, String>,
        files: List<FileInfo>,
        now: Long,
        graceMs: Long = 60_000L
    ): Plan {
        val bodies = files.filter { !it.temp }.map { it.name }.toSet()
        val referenced = rows.values.toSet()

        val rowsToDelete = rows
            .filter { (_, file) -> file !in bodies }
            .keys
            .sorted()

        val bodyFilesToDelete = files
            .filter { !it.temp && it.name !in referenced && now - it.lastModified >= graceMs }
            .map { it.name }

        val tempFilesToDelete = files
            .filter { it.temp && now - it.lastModified >= graceMs }
            .map { it.name }

        return Plan(rowsToDelete, bodyFilesToDelete, tempFilesToDelete)
    }
}
