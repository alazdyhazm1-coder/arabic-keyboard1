package com.arabicsmart.keyboard.clip

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * مسودات التحرير المؤقتة (ملف لكل عنصر) داخل مجلد خاص بالتطبيق، لاستعادة نص كبير جاري تعديله
 * بعد قتل العملية (حد معاملة Bundle لا يتسع له). لا تستبدل نص العنصر المخزّن أبدًا؛ هي مقترح
 * استعادة داخل شاشة التحرير فقط.
 *
 * الصيغة: سبعة أسطر رأس (علامة وإصدار، المعرّف، بداية التحديد، نهايته، علامة اللمسة الأولى،
 * طول الأصل بالبايت، طول الحالي بالبايت) ثم بايتات UTF-8 للأصل ثم الحالي. الكتابة ذرية: ملف
 * مؤقت ثم fsync ثم إعادة تسمية ذرية. لا حد صغير على الحجم.
 */
class ClipDraftStore(private val dir: File) {

    sealed class ReadResult {
        class Valid(val draft: EditSnapshot) : ReadResult()
        object Missing : ReadResult()
        object Invalid : ReadResult()
    }

    private fun fileFor(clipId: Long) = File(dir, "draft_$clipId.bin")

    private fun tempFor(clipId: Long) = File(dir, "draft_$clipId.tmp")

    /** يكتب المسودة ذريًا؛ يرمي IOException عند الفشل (والمسودة السابقة تبقى سليمة). */
    fun write(draft: EditSnapshot) {
        if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) {
            throw IOException("drafts dir unavailable")
        }

        val original = draft.original.toByteArray(Charsets.UTF_8)
        val current = draft.current.toByteArray(Charsets.UTF_8)

        val header = listOf(
            MAGIC,
            draft.clipId.toString(),
            draft.selStart.toString(),
            draft.selEnd.toString(),
            if (draft.firstTapDone) "1" else "0",
            original.size.toString(),
            current.size.toString()
        ).joinToString("\n", postfix = "\n").toByteArray(Charsets.UTF_8)

        val temp = tempFor(draft.clipId)
        val target = fileFor(draft.clipId)

        try {
            FileOutputStream(temp).use { out ->
                out.write(header)
                out.write(original)
                out.write(current)
                out.flush()
                out.fd.sync()
            }

            try {
                Files.move(
                    temp.toPath(),
                    target.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING
                )
            } catch (e: Exception) {
                if (!temp.renameTo(target)) {
                    throw IOException("draft rename failed")
                }
            }
        } catch (e: Exception) {
            quietly { temp.delete() }
            throw IOException("draft write failed")
        }
    }

    /** يقرأ مسودة العنصر [clipId] فقط؛ التالفة أو غير المطابقة للمعرّف تُعدّ غير صالحة. */
    fun read(clipId: Long): ReadResult {
        val file = fileFor(clipId)

        if (!file.isFile) {
            return ReadResult.Missing
        }

        return try {
            parse(clipId, file.readBytes()) ?: ReadResult.Invalid
        } catch (e: Exception) {
            ReadResult.Invalid
        }
    }

    fun delete(clipId: Long) {
        quietly { fileFor(clipId).delete() }
        quietly { tempFor(clipId).delete() }
    }

    private fun parse(expectedId: Long, bytes: ByteArray): ReadResult? {
        val lines = ArrayList<String>()
        var start = 0
        var pos = 0

        while (lines.size < HEADER_LINES && pos < bytes.size) {
            if (bytes[pos] == '\n'.code.toByte()) {
                lines.add(String(bytes, start, pos - start, Charsets.UTF_8))
                start = pos + 1
            }

            pos++
        }

        if (lines.size < HEADER_LINES || lines[0] != MAGIC) {
            return null
        }

        val id = lines[1].toLongOrNull() ?: return null
        val selStart = lines[2].toIntOrNull() ?: return null
        val selEnd = lines[3].toIntOrNull() ?: return null
        val firstTap = lines[4] == "1"
        val originalSize = lines[5].toIntOrNull() ?: return null
        val currentSize = lines[6].toIntOrNull() ?: return null

        if (id != expectedId || originalSize < 0 || currentSize < 0) {
            return null
        }

        if (start.toLong() + originalSize + currentSize != bytes.size.toLong()) {
            return null
        }

        val original = Utf8.decodeStrict(bytes, start, originalSize)
        val current = Utf8.decodeStrict(bytes, start + originalSize, currentSize)

        return ReadResult.Valid(EditSnapshot(id, original, current, selStart, selEnd, firstTap))
    }

    private inline fun quietly(block: () -> Unit) {
        try {
            block()
        } catch (e: Exception) {
            // لا شيء.
        }
    }

    companion object {
        private const val MAGIC = "ASKDRAFT1"
        private const val HEADER_LINES = 7
    }
}
