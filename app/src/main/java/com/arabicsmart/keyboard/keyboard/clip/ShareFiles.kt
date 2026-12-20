package com.arabicsmart.keyboard.clip

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID

/**
 * ملفات المشاركة المؤقتة داخل cacheDir/share/: أسماء عشوائية (UUID) لا تكشف شيئًا،
 * ونسخ تدفقي بايتًا ببايت من جسم المقطع، وتنظيف الأقدم من 24 ساعة.
 * لا يضمن التطبيق بقاء الملفات: قد يحذف Android ملفات الكاش عند ضغط التخزين.
 */
class ShareFiles(private val dir: File, private val clock: () -> Long) {

    /** يحذف الملفات العادية التي تجاوز عمرها 24 ساعة؛ لا يسقط عند أي خطأ. يعيد عدد المحذوف. */
    fun cleanup(): Int {
        val files = try {
            dir.listFiles()
        } catch (e: Exception) {
            null
        } ?: return 0

        val now = clock()
        var deleted = 0

        for (f in files) {
            try {
                if (!f.isFile) {
                    continue
                }

                val modified = f.lastModified()

                if (modified > 0L && now - modified > MAX_AGE_MS) {
                    if (f.delete()) {
                        deleted++
                    }
                }
            } catch (e: Exception) {
                // يُترك الملف للتنظيف اللاحق.
            }
        }

        return deleted
    }


    /** يحذف الملفات المتبقية من عملية سابقة عند بدء التشغيل والخزنة مقفلة. */
    fun deleteAll(): Int {
        val files = try {
            dir.listFiles()
        } catch (e: Exception) {
            null
        } ?: return 0

        var deleted = 0
        for (file in files) {
            try {
                if (file.isFile && file.delete()) {
                    deleted++
                }
            } catch (e: Exception) {
                // يُترك الملف للتنظيف اللاحق.
            }
        }
        return deleted
    }

    /** ينشئ ملف مشاركة بنسخة مطابقة بايتًا ببايت؛ null إن أُلغي. يرمي IOException عند الفشل. */
    fun createFrom(source: ClipByteSource, cancelled: () -> Boolean = { false }): File? {
        if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) {
            throw IOException("share dir unavailable")
        }

        val target = File(dir, UUID.randomUUID().toString() + ".txt")
        var ok = false

        try {
            val finished = FileOutputStream(target).use { out ->
                ClipStreams.copy(source, out, cancelled)
            }

            if (!finished) {
                return null
            }

            if (!ClipPaths.isInside(dir, target)) {
                throw IOException("outside share dir")
            }

            ok = true

            return target
        } finally {
            if (!ok) {
                try {
                    target.delete()
                } catch (e: Exception) {
                    // لا شيء.
                }
            }
        }
    }

    companion object {
        const val DIR_NAME = "share"
        const val MAX_AGE_MS = 24L * 60L * 60L * 1000L
    }
}
