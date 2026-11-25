package com.arabicsmart.keyboard.clip

import java.io.IOException
import java.io.InputStreamReader
import java.nio.charset.CodingErrorAction

/** حد النسخ والمشاركة النصية المباشرة: 50,000 نقطة Unicode (لا وحدات UTF-16 ولا بايتات). */
object CopyPolicy {

    const val MAX = ViewerLimits.MAX_COPY_CODE_POINTS

    /**
     * عدد نقاط Unicode مع إيقاف مبكر: يعيد العدد الفعلي إن لم يتجاوز [cap]،
     * وإلا يتوقف عند أول تجاوز ويعيد قيمة أكبر من [cap].
     */
    fun codePointsCapped(text: CharSequence, cap: Int): Int {
        var count = 0
        var i = 0
        val n = text.length

        while (i < n) {
            if (count > cap) {
                return count
            }

            val c = text[i]

            if (Character.isHighSurrogate(c) && i + 1 < n && Character.isLowSurrogate(text[i + 1])) {
                i += 2
            } else {
                i++
            }

            count++
        }

        return count
    }

    fun withinLimit(text: CharSequence): Boolean = codePointsCapped(text, MAX) <= MAX
}

/** توسيع التحديد إلى حدّين آمنين وفق خوارزمية UnicodeText (وهي ليست UAX 29 كاملة). */
object SelectionSafety {

    class Range(val start: Int, val end: Int)

    /**
     * [selStart] و[selEnd] بوحدات UTF-16 كما يعيدهما TextView. يعيد null إن كان التحديد فارغًا
     * أو غير صالح. البداية تُوسَّع للخلف إلى أقرب حدّ، والنهاية للأمام إلى أقرب حدّ.
     */
    fun expand(text: CharSequence, selStart: Int, selEnd: Int): Range? {
        val n = text.length
        val a = minOf(selStart, selEnd)
        val b = maxOf(selStart, selEnd)

        if (a < 0 || b > n || a == b) {
            return null
        }

        val s = if (UnicodeText.isBoundary(text, a)) {
            a
        } else {
            UnicodeText.boundaryAtOrBefore(text, a, 0, Int.MAX_VALUE)
        }

        val e = if (UnicodeText.isBoundary(text, b)) {
            b
        } else {
            UnicodeText.nextBoundaryAfter(text, b)
        }

        return Range(maxOf(s, 0), e)
    }
}

sealed class CappedText {
    class Text(val text: String, val codePoints: Int) : CappedText()
    object TooLong : CappedText()
    object Cancelled : CappedText()
}

object ClipTextReader {

    /**
     * يقرأ النص الأصلي بالتدفق (UTF-8 صارم) ويعدّ نقاط Unicode، ويتوقف بمجرد تجاوز
     * [maxCodePoints] (TooLong) دون الاحتفاظ بأكثر من الحد. يرمي IOException للبايتات التالفة.
     */
    fun readCapped(
        source: ClipByteSource,
        maxCodePoints: Int,
        cancelled: () -> Boolean = { false }
    ): CappedText {
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)

        val reader = InputStreamReader(SourceInputStream(source), decoder)
        val out = StringBuilder()
        val buffer = CharArray(4096)
        var count = 0
        var pendingHigh = false

        try {
            while (true) {
                if (cancelled()) {
                    return CappedText.Cancelled
                }

                val n = reader.read(buffer, 0, buffer.size)

                if (n < 0) {
                    break
                }

                for (k in 0 until n) {
                    val c = buffer[k]

                    if (pendingHigh) {
                        pendingHigh = false

                        if (Character.isLowSurrogate(c)) {
                            out.append(c)
                            continue
                        }
                    }

                    count++

                    if (count > maxCodePoints) {
                        return CappedText.TooLong
                    }

                    if (Character.isHighSurrogate(c)) {
                        pendingHigh = true
                    }

                    out.append(c)
                }
            }
        } catch (e: IOException) {
            throw e
        } finally {
            try {
                reader.close()
            } catch (e: Exception) {
                // لا شيء.
            }
        }

        return CappedText.Text(out.toString(), count)
    }
}
