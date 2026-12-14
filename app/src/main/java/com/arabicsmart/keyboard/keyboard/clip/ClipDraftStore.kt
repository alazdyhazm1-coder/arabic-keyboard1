package com.arabicsmart.keyboard.clip

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * مخزن المسودات القديمة. يبقى مسار الكتابة للجلسات غير المحمية كما هو؛
 * وتُستخدم واجهات القراءة المنفصلة لترحيل bin/tmp قبل إتاحة المحرر المحمي.
 */
class ClipDraftStore(private val dir: File) {

    sealed class ReadResult {
        class Valid(val draft: EditSnapshot) : ReadResult()
        object Missing : ReadResult()
        object Invalid : ReadResult()
    }

    data class LegacySource(val clipId: Long, val isPublished: Boolean, val file: File)

    private fun fileFor(clipId: Long) = File(dir, "draft_$clipId.bin")
    private fun tempFor(clipId: Long) = File(dir, "draft_$clipId.tmp")

    /** يكتب المسودة ذريًا؛ يحافظ على سلوك النسخ القديمة. */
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
            throw IOException("draft write failed", e)
        } finally {
            original.fill(0)
            current.fill(0)
        }
    }

    /** القراءة الاعتيادية للمحرر القديم: bin فقط. */
    fun read(clipId: Long): ReadResult = readFile(fileFor(clipId), clipId)

    /** يقرأ مصدرًا محددًا (bin أو tmp) للترحيل؛ لا يختار بينهما بحسب وقت التعديل. */
    fun readFile(file: File, expectedClipId: Long): ReadResult {
        if (!file.isFile) return ReadResult.Missing
        if (!isManagedLegacyFile(file, expectedClipId)) return ReadResult.Invalid

        return try {
            FileInputStream(file).use { input ->
                parse(expectedClipId, file.length(), input) ?: ReadResult.Invalid
            }
        } catch (_: Exception) {
            ReadResult.Invalid
        }
    }

    /** يسرد المصادر المعروفة فقط، مرتبة بالمعرّف ثم bin قبل tmp، وليس بوقت التعديل. */
    fun listLegacySources(): List<LegacySource> {
        val files = dir.listFiles()?.filter { it.isFile } ?: return emptyList()
        return files.mapNotNull { file ->
            val match = LEGACY_NAME.matchEntire(file.name) ?: return@mapNotNull null
            val id = match.groupValues[1].toLongOrNull() ?: return@mapNotNull null
            LegacySource(id, match.groupValues[2] == "bin", file)
        }.sortedWith(compareBy<LegacySource>({ it.clipId }, { if (it.isPublished) 0 else 1 }))
    }

    /** لا يزيل إلا ملفًا داخل مجلد المسودات وباسم يطابق المعرّف المتوقع. */
    fun deleteSource(file: File, expectedClipId: Long): Boolean {
        if (!isManagedLegacyFile(file, expectedClipId)) return false
        return !file.exists() || file.delete() && !file.exists()
    }

    fun delete(clipId: Long) {
        quietly { fileFor(clipId).delete() }
        quietly { tempFor(clipId).delete() }
    }

    private fun isManagedLegacyFile(file: File, expectedClipId: Long): Boolean {
        return try {
            val base = dir.canonicalFile
            val candidate = file.canonicalFile
            candidate.parentFile == base &&
                LEGACY_NAME.matchEntire(candidate.name)?.groupValues?.get(1)?.toLongOrNull() == expectedClipId
        } catch (_: Exception) {
            false
        }
    }

    private fun parse(expectedId: Long, fileLength: Long, input: InputStream): ReadResult? {
        val lines = ArrayList<String>(HEADER_LINES)
        repeat(HEADER_LINES) {
            val line = readAsciiLine(input, MAX_HEADER_LINE_BYTES) ?: return null
            lines.add(line)
        }

        if (lines[0] != MAGIC) return null
        val id = lines[1].toLongOrNull() ?: return null
        val selStart = lines[2].toIntOrNull() ?: return null
        val selEnd = lines[3].toIntOrNull() ?: return null
        val firstTap = when (lines[4]) {
            "0" -> false
            "1" -> true
            else -> return null
        }
        val originalSize = lines[5].toLongOrNull() ?: return null
        val currentSize = lines[6].toLongOrNull() ?: return null

        if (id != expectedId || originalSize < 0L || currentSize < 0L ||
            originalSize > ClipLimits.MAX_TOTAL_BYTES ||
            currentSize > ClipLimits.MAX_TOTAL_BYTES ||
            originalSize + currentSize > MAX_LEGACY_TEXT_BYTES
        ) return null

        // يمنع ملفات مشوهة ذات أطوال معلنة لا تطابق الملف، دون تحميل بايتات النص إلى مصفوفات.
        val consumedHeader = 0L // fileLength check is finalized by the bounded reads below.
        if (fileLength < originalSize + currentSize + consumedHeader) return null

        val original = readUtf8Field(input, originalSize) ?: return null
        val current = readUtf8Field(input, currentSize) ?: return null
        if (input.read() != -1) return null

        val originalStats = ClipLimits.statsOf(original)
        val currentStats = ClipLimits.statsOf(current)
        if (ClipLimits.checkPerClip(originalStats) != null ||
            ClipLimits.checkPerClip(currentStats) != null
        ) return null
        if (selStart < 0 || selEnd < 0 || selStart > current.length || selEnd > current.length) return null

        return ReadResult.Valid(EditSnapshot(id, original, current, selStart, selEnd, firstTap))
    }

    private fun readAsciiLine(input: InputStream, maxBytes: Int): String? {
        val bytes = ByteArray(maxBytes)
        var size = 0
        while (size < maxBytes) {
            val value = input.read()
            if (value < 0) return null
            if (value == '\n'.code) {
                return String(bytes, 0, size, Charsets.US_ASCII)
            }
            if (value > 0x7F) return null
            bytes[size++] = value.toByte()
        }
        return null
    }

    private fun readUtf8Field(input: InputStream, expectedBytes: Long): String? {
        val limited = LimitedInputStream(input, expectedBytes)
        val decoder = StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        val reader = InputStreamReader(limited, decoder)
        val builder = StringBuilder()
        val chars = CharArray(8192)
        while (true) {
            val count = reader.read(chars)
            if (count < 0) break
            builder.append(chars, 0, count)
        }
        return if (limited.remaining == 0L) builder.toString() else null
    }

    private class LimitedInputStream(
        private val source: InputStream,
        length: Long
    ) : InputStream() {
        var remaining: Long = length
            private set

        override fun read(): Int {
            if (remaining == 0L) return -1
            val value = source.read()
            if (value >= 0) remaining--
            return value
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (remaining == 0L) return -1
            val requested = minOf(length.toLong(), remaining).toInt()
            val count = source.read(buffer, offset, requested)
            if (count > 0) remaining -= count.toLong()
            return count
        }

        override fun close() = Unit
    }

    private inline fun quietly(block: () -> Unit) {
        try { block() } catch (_: Exception) { }
    }

    companion object {
        private const val MAGIC = "ASKDRAFT1"
        private const val HEADER_LINES = 7
        private const val MAX_HEADER_LINE_BYTES = 128
        private const val MAX_LEGACY_TEXT_BYTES = ClipLimits.MAX_TOTAL_BYTES * 2L
        private val LEGACY_NAME = Regex("^draft_(-?[0-9]+)\\.(bin|tmp)$")
    }
}
