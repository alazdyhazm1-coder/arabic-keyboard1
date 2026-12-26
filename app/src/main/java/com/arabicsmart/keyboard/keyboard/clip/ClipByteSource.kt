package com.arabicsmart.keyboard.clip

import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

/** حجم مخزن القراءة المشترك لمسارات تدفق المقاطع، مستقل عن واجهة العرض. */
private const val STREAM_READ_BUFFER = 8 * 1024

/** مصدر بايتات بقراءة نطاقية (موضع صريح) دون تحميل الملف كاملًا. */
interface ClipByteSource : Closeable {

    val length: Long

    /** يقرأ حتى [count] بايتًا من [position]؛ يعيد عدد المقروء أو -1 عند نهاية الملف. */
    fun read(position: Long, buffer: ByteArray, offset: Int, count: Int): Int
}

class FileByteSource(file: File) : ClipByteSource {

    private val raf = RandomAccessFile(file, "r")

    override val length: Long = raf.length()

    override fun read(position: Long, buffer: ByteArray, offset: Int, count: Int): Int {
        raf.seek(position)
        return raf.read(buffer, offset, count)
    }

    override fun close() {
        raf.close()
    }
}

/** قراءة متسلسلة فوق [ClipByteSource] بخطوات لا تتجاوز مخزن القراءة (8 KiB). */
class SourceInputStream(private val source: ClipByteSource) : InputStream() {

    private var position = 0L

    override fun read(): Int {
        val one = ByteArray(1)
        val n = read(one, 0, 1)

        return if (n <= 0) -1 else one[0].toInt() and 0xFF
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) {
            return 0
        }

        val n = source.read(position, b, off, minOf(len, STREAM_READ_BUFFER))

        if (n <= 0) {
            return -1
        }

        position += n

        return n
    }
}

object ClipStreams {

    /**
     * يقرأ النطاق [start, end) بخطوات 8 KiB ويفحص الإلغاء بينها؛ null عند الإلغاء.
     * يرمي IOException عند قراءة ناقصة. المدى يجب أن يكون صغيرًا (دفعة عرض).
     */
    fun readRange(
        source: ClipByteSource,
        start: Long,
        end: Long,
        cancelled: () -> Boolean
    ): ByteArray? {
        val size = (end - start).toInt()
        val out = ByteArray(size)
        var done = 0

        while (done < size) {
            if (cancelled()) {
                return null
            }

            val want = minOf(STREAM_READ_BUFFER, size - done)
            val n = source.read(start + done, out, done, want)

            if (n <= 0) {
                throw IOException("short read")
            }

            done += n
        }

        return out
    }

    /** ينسخ المصدر كاملًا إلى [out] بالتدفق؛ false إن أُلغي. لا يحمّل الجسم في الذاكرة. */
    fun copy(source: ClipByteSource, out: OutputStream, cancelled: () -> Boolean): Boolean {
        val buffer = ByteArray(STREAM_READ_BUFFER)
        val length = source.length
        var position = 0L

        while (position < length) {
            if (cancelled()) {
                return false
            }

            val n = source.read(position, buffer, 0, buffer.size)

            if (n <= 0) {
                throw IOException("short read")
            }

            out.write(buffer, 0, n)
            position += n
        }

        return true
    }
}

object Utf8 {

    /** طول أطول بادئة من [bytes] لا تنتهي بتسلسل UTF-8 ناقص. */
    fun completePrefix(bytes: ByteArray, size: Int): Int {
        var i = size - 1
        var back = 0

        while (i >= 0 && back < 3 && (bytes[i].toInt() and 0xC0) == 0x80) {
            i--
            back++
        }

        if (i < 0) {
            return size
        }

        val lead = bytes[i].toInt() and 0xFF

        val need = when {
            lead < 0x80 -> 1
            lead >= 0xF0 -> 4
            lead >= 0xE0 -> 3
            lead >= 0xC0 -> 2
            else -> 1
        }

        return if (i + need > size) i else size
    }

    /** فك صارم: أي بايتات UTF-8 تالفة ترمي CharacterCodingException (وهي IOException). */
    fun decodeStrict(bytes: ByteArray, offset: Int, length: Int): String {
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)

        return decoder.decode(ByteBuffer.wrap(bytes, offset, length)).toString()
    }

    /** أكبر فهرس UTF-16 تبقى عنده بايتات UTF-8 للبادئة ضمن [budget]. */
    fun charIndexForByteBudget(text: String, budget: Int): Int {
        var bytes = 0L
        var i = 0

        while (i < text.length) {
            val cp = text.codePointAt(i)

            val cost = when {
                cp < 0x80 -> 1
                cp < 0x800 -> 2
                cp < 0x10000 -> 3
                else -> 4
            }

            if (bytes + cost > budget) {
                break
            }

            bytes += cost
            i += Character.charCount(cp)
        }

        return i
    }
}
