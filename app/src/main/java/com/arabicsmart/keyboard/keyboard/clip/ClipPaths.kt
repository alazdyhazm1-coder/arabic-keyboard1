package com.arabicsmart.keyboard.clip

import android.content.Context
import java.io.File

/**
 * مسارات تخزين الحافظة. كل شيء داخل noBackupFilesDir/clips، وهو مستبعد تلقائيًا
 * من النسخ الاحتياطي. قاعدة البيانات تُفتح بمسار ملف صريح (لا بالاسم) كي لا
 * تقع في مجلد databases الافتراضي، وملفاتها المساعدة (journal) تُنشأ بجوارها.
 */
object ClipPaths {

    const val DB_NAME = "clips.db"

    fun root(context: Context): File = File(context.noBackupFilesDir, "clips")

    fun dbFile(context: Context): File = File(root(context), DB_NAME)

    /** هل [child] داخل [parent] فعلًا (بعد حل الروابط والمسارات النسبية)؟ */
    fun isInside(parent: File, child: File): Boolean {
        val p = parent.canonicalFile.toPath()
        val c = child.canonicalFile.toPath()

        return c.startsWith(p)
    }

    /** تقرير مسارات فقط (بلا أي محتوى) لتأكيد مكان القاعدة وملفاتها على الجهاز. */
    fun diagnostics(context: Context): String {
        val root = root(context)
        val db = dbFile(context)
        val noBackup = context.noBackupFilesDir

        val helpers = root.list()
            ?.filter { it.startsWith(DB_NAME) }
            ?.sorted()
            .orEmpty()

        val defaultDir = context.getDatabasePath(DB_NAME).parentFile
        val strays = defaultDir?.list()
            ?.filter { it.startsWith("clips") }
            ?.sorted()
            .orEmpty()

        val lines = ArrayList<String>()
        lines.add("مجلد الحافظة: " + root.path)
        lines.add("القاعدة داخل no_backup: " + yesNo(isInside(noBackup, db)))
        lines.add("ملف القاعدة موجود: " + yesNo(db.isFile))
        lines.add(
            "ملفات القاعدة بجوارها: " +
                if (helpers.isEmpty()) "لا شيء" else helpers.joinToString(", ")
        )
        lines.add(
            "ملفات الحافظة في مجلد databases الافتراضي: " +
                if (strays.isEmpty()) "لا يوجد" else strays.joinToString(", ")
        )

        return lines.joinToString("\n")
    }

    private fun yesNo(value: Boolean): String = if (value) "نعم" else "لا"
}
