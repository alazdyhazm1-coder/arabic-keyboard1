package com.arabicsmart.keyboard.clip

import java.io.IOException

/**
 * فهرس أسطر ملف UTF-8: إزاحة بداية كل سطر ونهاية محتواه بالبايت (Long).
 * عدد الأسطر يطابق UnicodeText.lineCount: النص الفارغ صفر سطر، وغير ذلك عدد الفواصل + 1
 * (فاصل في آخر النص يعني سطرًا أخيرًا فارغًا). CRLF فاصل واحد، وCR وحدها فاصل.
 */
class ClipLineIndex(
    val length: Long,
    private val starts: LongArray,
    private val contentEnds: LongArray
) {

    val lineCount: Int get() = starts.size

    fun lineStart(line: Int): Long = starts[line]

    fun lineContentEnd(line: Int): Long = contentEnds[line]

    /** فهرس السطر الذي يقع فيه الموضع [offset] (0..length)، أو -1 إن لم توجد أسطر. */
    fun lineAt(offset: Long): Int {
        if (starts.isEmpty()) {
            return -1
        }

        var lo = 0
        var hi = starts.size - 1

        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1

            if (starts[mid] <= offset) {
                lo = mid
            } else {
                hi = mid - 1
            }
        }

        return lo
    }

    /** هل يطابق الفهرس البيانات الوصفية المسجلة؟ (الملف هو المرجع عند الاختلاف). */
    fun matchesMetadata(metaLines: Int, metaBytes: Long): Boolean =
        lineCount == metaLines && length == metaBytes
}

sealed class IndexResult {
    class Built(val index: ClipLineIndex) : IndexResult()
    object TooManyLines : IndexResult()
    object Cancelled : IndexResult()
    object Unreadable : IndexResult()
}

object ClipLineIndexer {

    private const val CR = 0x0D
    private const val LF = 0x0A

    /**
     * يبني الفهرس بالتدفق بمخزن [bufferSize] (8 KiB افتراضيًا) ويفحص الإلغاء بين القراءات.
     * يتوقف مبكرًا بـ TooManyLines عند تجاوز [maxLines]. لا يحمّل الملف في الذاكرة.
     */
    fun build(
        source: ClipByteSource,
        maxLines: Int = ViewerLimits.MAX_LINES,
        bufferSize: Int = ViewerLimits.READ_BUFFER,
        cancelled: () -> Boolean = { false }
    ): IndexResult {
        val length = source.length

        if (length == 0L) {
            return IndexResult.Built(ClipLineIndex(0L, LongArray(0), LongArray(0)))
        }

        val starts = ArrayList<Long>()
        val ends = ArrayList<Long>()
        val buffer = ByteArray(maxOf(1, bufferSize))

        var currentStart = 0L
        var crPending = false
        var position = 0L

        try {
            while (position < length) {
                if (cancelled()) {
                    return IndexResult.Cancelled
                }

                val read = source.read(position, buffer, 0, buffer.size)

                if (read <= 0) {
                    return IndexResult.Unreadable
                }

                for (k in 0 until read) {
                    val b = buffer[k].toInt() and 0xFF
                    val p = position + k

                    if (crPending) {
                        crPending = false

                        if (b == LF) {
                            // CRLF فاصل واحد: [p-1, p+1).
                            starts.add(currentStart)
                            ends.add(p - 1)
                            currentStart = p + 1

                            if (starts.size + 1 > maxLines) {
                                return IndexResult.TooManyLines
                            }

                            continue
                        }

                        // CR منفردة: [p-1, p).
                        starts.add(currentStart)
                        ends.add(p - 1)
                        currentStart = p

                        if (starts.size + 1 > maxLines) {
                            return IndexResult.TooManyLines
                        }
                    }

                    if (b == CR) {
                        crPending = true
                    } else if (b == LF) {
                        starts.add(currentStart)
                        ends.add(p)
                        currentStart = p + 1

                        if (starts.size + 1 > maxLines) {
                            return IndexResult.TooManyLines
                        }
                    }
                }

                position += read
            }
        } catch (e: IOException) {
            return IndexResult.Unreadable
        }

        if (crPending) {
            starts.add(currentStart)
            ends.add(length - 1)
            currentStart = length

            if (starts.size + 1 > maxLines) {
                return IndexResult.TooManyLines
            }
        }

        starts.add(currentStart)
        ends.add(length)

        if (cancelled()) {
            return IndexResult.Cancelled
        }

        return IndexResult.Built(ClipLineIndex(length, starts.toLongArray(), ends.toLongArray()))
    }
}
