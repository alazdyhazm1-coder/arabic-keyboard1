package com.arabicsmart.keyboard.clip

import java.io.IOException

/**
 * دفعة عرض: نطاق بايتات [start, end) من الملف الأصلي. الأسطر 1-based.
 * [oversizeCluster] تعني أن الدفعة مجموعة Unicode واحدة أكبر من سقف العرض: تُعرض بالعلامة […]
 * ولا يُقرأ نصها ولا يُنسخ من العرض.
 */
class ViewBatch(
    val start: Long,
    val end: Long,
    val firstLine: Int,
    val lastLine: Int,
    val startsMidLine: Boolean,
    val endsMidLine: Boolean,
    val oversizeCluster: Boolean
) {
    val byteSize: Long get() = end - start
}

sealed class PlanResult {
    class Ok(val batch: ViewBatch) : PlanResult()
    object Cancelled : PlanResult()
    object Unreadable : PlanResult()
}

/**
 * تخطيط دفعات العرض وقراءتها. تنتهي الدفعة عند 40 سطرًا أو 64 KiB (أيهما أولًا).
 * القص بالبايت يقع دائمًا عند حدّ مجموعة حروف آمن وفق UnicodeText، وعلى حدّ محرف UTF-8.
 * لا تُحمَّل أكثر من دفعة واحدة في الذاكرة.
 */
object ViewBatcher {

    private const val CONTEXT_CHARS = 256
    private const val LOOKAHEAD_BYTES = 4

    fun plan(
        source: ClipByteSource,
        index: ClipLineIndex,
        start: Long,
        cap: Long = index.length,
        cancelled: () -> Boolean = { false }
    ): PlanResult {
        return try {
            planUnchecked(source, index, start, cap, cancelled)
        } catch (e: IOException) {
            PlanResult.Unreadable
        }
    }

    private fun emptyBatch(index: ClipLineIndex, start: Long): ViewBatch {
        val n = index.lineCount
        val line = if (n == 0) 0 else index.lineAt(start) + 1

        return ViewBatch(start, start, line, line, false, false, false)
    }

    private fun makeBatch(
        index: ClipLineIndex,
        start: Long,
        end: Long,
        oversize: Boolean
    ): ViewBatch {
        val len = index.length
        val n = index.lineCount
        val firstIdx = index.lineAt(start)
        val startsMid = start != index.lineStart(firstIdx)

        val lastLine = if (end >= len) n else index.lineAt(end - 1) + 1

        val endsMid = if (end >= len) {
            false
        } else {
            end != index.lineStart(index.lineAt(end))
        }

        return ViewBatch(start, end, firstIdx + 1, lastLine, startsMid, endsMid, oversize)
    }

    private fun planUnchecked(
        source: ClipByteSource,
        index: ClipLineIndex,
        start: Long,
        cap: Long,
        cancelled: () -> Boolean
    ): PlanResult {
        val len = index.length
        val n = index.lineCount

        if (start < 0L || start > len || cap < start || cap > len) {
            return PlanResult.Unreadable
        }

        if (n == 0 || start >= cap) {
            return PlanResult.Ok(emptyBatch(index, start))
        }

        val lineIdx = index.lineAt(start)
        val target = lineIdx + ViewerLimits.TARGET_LINES
        val lineEnd = if (target >= n) len else index.lineStart(target)
        val limit = minOf(lineEnd, cap)
        val byteEnd = start + ViewerLimits.MAX_BATCH_BYTES

        if (byteEnd >= limit) {
            return PlanResult.Ok(makeBatch(index, start, limit, false))
        }

        // حدّ 64 KiB يأتي أولًا: قصّ آمن عند حدّ مجموعة حروف.
        val winEnd = minOf(len, byteEnd + LOOKAHEAD_BYTES)
        val bytes = ClipStreams.readRange(source, start, winEnd, cancelled)
            ?: return PlanResult.Cancelled

        val valid = Utf8.completePrefix(bytes, bytes.size)
        val window = Utf8.decodeStrict(bytes, 0, valid)
        val iMax = Utf8.charIndexForByteBudget(window, ViewerLimits.MAX_BATCH_BYTES)
        val cut = UnicodeText.boundaryAtOrBefore(window, iMax, 1, Int.MAX_VALUE)

        if (cut > 0) {
            val end = start + UnicodeText.utf8Length(window.subSequence(0, cut))
            return PlanResult.Ok(makeBatch(index, start, end, false))
        }

        // أول مجموعة حروف وحدها أكبر من السقف: لا تُشطر، وتُعرض بعلامة.
        val clusterEnd = findClusterEnd(source, start, window, valid, iMax, cancelled)
            ?: return PlanResult.Cancelled

        return PlanResult.Ok(makeBatch(index, start, clusterEnd, true))
    }

    /** نهاية المجموعة التي تبدأ عند [start] بمسح تدفقي (8 KiB)؛ null عند الإلغاء. */
    private fun findClusterEnd(
        source: ClipByteSource,
        start: Long,
        window: String,
        validBytes: Int,
        iMax: Int,
        cancelled: () -> Boolean
    ): Long? {
        val len = source.length

        var i = iMax + 1

        while (i < window.length) {
            if (UnicodeText.isBoundary(window, i)) {
                return start + UnicodeText.utf8Length(window.subSequence(0, i))
            }

            i++
        }

        var readPos = start + validBytes

        if (readPos >= len) {
            return len
        }

        var context = tail(window)

        // مخزن 8 KiB + 3 بايتات لاستكمال تسلسل UTF-8 مقطوع بين قراءتين (القراءة قد تعيد أقل).
        val chunk = ByteArray(ViewerLimits.READ_BUFFER + 3)
        var carryLen = 0

        while (true) {
            if (cancelled()) {
                return null
            }

            val n = source.read(readPos, chunk, carryLen, ViewerLimits.READ_BUFFER)

            if (n <= 0) {
                throw IOException("short read")
            }

            val total = carryLen + n
            val chunkPos = readPos - carryLen
            readPos += n

            val v = Utf8.completePrefix(chunk, total)

            if (v == 0) {
                // تسلسل ناقص: يُعطى فرصة لاستكماله من القراءة التالية، إلا إن كان تالفًا فعلًا.
                if (total >= 4 || readPos >= len) {
                    throw IOException("bad utf8")
                }

                carryLen = total
                continue
            }

            val piece = Utf8.decodeStrict(chunk, 0, v)
            val text = context + piece

            var k = context.length

            while (k < text.length) {
                if (UnicodeText.isBoundary(text, k)) {
                    val inPiece = k - context.length

                    return chunkPos + UnicodeText.utf8Length(piece.subSequence(0, inPiece))
                }

                k++
            }

            // البايتات غير المكتملة تبقى للقراءة التالية دون إسقاط أو تكرار.
            carryLen = total - v

            if (carryLen > 0) {
                System.arraycopy(chunk, v, chunk, 0, carryLen)
            }

            context = tail(text)

            if (readPos >= len) {
                if (carryLen > 0) {
                    throw IOException("truncated utf8")
                }

                return len
            }
        }
    }

    private fun tail(text: String): String =
        text.substring(maxOf(0, text.length - CONTEXT_CHARS))

    /** نص الدفعة الأصلي (لا يُستدعى لدفعة مستثناة)؛ null عند الإلغاء. */
    fun readText(
        source: ClipByteSource,
        batch: ViewBatch,
        cancelled: () -> Boolean = { false }
    ): String? {
        val bytes = ClipStreams.readRange(source, batch.start, batch.end, cancelled) ?: return null

        return Utf8.decodeStrict(bytes, 0, bytes.size)
    }

    /**
     * الدفعة السابقة للموضع [currentStart]: تبدأ من 39 سطرًا قبله وتمشي أمامًا حتى تنتهي
     * عنده تمامًا (بسقف [currentStart])، وتُعاد آخر دفعة.
     */
    fun planPrevious(
        source: ClipByteSource,
        index: ClipLineIndex,
        currentStart: Long,
        cancelled: () -> Boolean = { false }
    ): PlanResult {
        if (currentStart <= 0L || currentStart > index.length) {
            return PlanResult.Unreadable
        }

        val lineBefore = index.lineAt(currentStart - 1)
        val firstLine = maxOf(0, lineBefore - (ViewerLimits.TARGET_LINES - 1))
        var cursor = index.lineStart(firstLine)
        var last: ViewBatch? = null

        while (cursor < currentStart) {
            when (val r = plan(source, index, cursor, currentStart, cancelled)) {
                is PlanResult.Ok -> {
                    last = r.batch

                    if (r.batch.end <= cursor) {
                        return PlanResult.Unreadable
                    }

                    cursor = r.batch.end
                }

                is PlanResult.Cancelled -> return PlanResult.Cancelled
                is PlanResult.Unreadable -> return PlanResult.Unreadable
            }
        }

        val found = last ?: return PlanResult.Unreadable

        return PlanResult.Ok(found)
    }
}

object ViewText {

    /**
     * نص العرض: CR المنفردة تُعرض فاصل سطر (حرف مقابل حرف، فتبقى الإزاحات مطابقة للأصل).
     * لا تغيير آخر: النص الأصلي هو المرجع الوحيد للنسخ.
     */
    fun toDisplay(original: String): String {
        if (original.indexOf('\r') < 0) {
            return original
        }

        val chars = original.toCharArray()

        for (i in chars.indices) {
            if (chars[i] == '\r' && !(i + 1 < chars.size && chars[i + 1] == '\n')) {
                chars[i] = '\n'
            }
        }

        return String(chars)
    }
}
