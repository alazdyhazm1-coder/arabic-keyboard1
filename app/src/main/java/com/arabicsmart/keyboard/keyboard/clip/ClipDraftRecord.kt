package com.arabicsmart.keyboard.clip

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

/**
 * الصيغة الدائمة للمسودة. لا تحتوي خصائص تركيز الواجهة أو ظهور IME؛ فهما خاصيتان
 * مؤقتتان في EditSnapshot ولا تُستعادان بعد موت العملية.
 */
data class ClipDraftRecord(
    val clipId: Long,
    val generation: Long,
    val original: String,
    val current: String,
    val selStart: Int,
    val selEnd: Int,
    val firstTapDone: Boolean,
    val formatVersion: Int = CURRENT_FORMAT
) {
    init {
        require(formatVersion == CURRENT_FORMAT) { "unsupported draft record version" }
        require(generation >= 0L) { "invalid draft generation" }
        require(selStart >= -1 && selEnd >= -1) { "invalid selection" }
        require((selStart == -1) == (selEnd == -1)) { "partial selection" }
        require(selStart <= current.length && selEnd <= current.length) { "selection outside text" }
        requireUtf8Length(original)
        requireUtf8Length(current)
    }

    fun openInputStream(): InputStream = RecordInputStream(this)

    /** يحول السجل الدائم إلى لقطة جلسة؛ خصائص التركيز وIME لا تُستعاد بعد موت العملية. */
    fun toSnapshot(): EditSnapshot = EditSnapshot(
        clipId = clipId,
        original = original,
        current = current,
        selStart = selStart,
        selEnd = selEnd,
        firstTapDone = firstTapDone,
        hadFocus = false,
        imeShown = false
    )

    fun serializedLength(): Long =
        HEADER_BYTES.toLong() + utf8Length(original) + utf8Length(current)

    companion object {
        const val CURRENT_FORMAT = 1
        private const val MAGIC = 0x41534452 // ASDR
        private const val HEADER_BYTES = 4 + 2 + 8 + 8 + 4 + 4 + 1 + 4 + 4
        private const val MAX_FIELD_BYTES = ClipLimits.MAX_TOTAL_BYTES

        fun fromSnapshot(snapshot: EditSnapshot, generation: Long): ClipDraftRecord =
            ClipDraftRecord(
                clipId = snapshot.clipId,
                generation = generation,
                original = snapshot.original,
                current = snapshot.current,
                selStart = snapshot.selStart,
                selEnd = snapshot.selEnd,
                firstTapDone = snapshot.firstTapDone
            )

        fun read(input: InputStream, expectedClipId: Long): ClipDraftRecord {
            val data = java.io.DataInputStream(input)
            val magic = data.readInt()
            val version = data.readUnsignedShort()
            val clipId = data.readLong()
            val generation = data.readLong()
            val selStart = data.readInt()
            val selEnd = data.readInt()
            val firstTap = when (val flag = data.readUnsignedByte()) {
                0 -> false
                1 -> true
                else -> throw IOException("invalid draft flag: $flag")
            }
            val originalLength = data.readInt()
            val currentLength = data.readInt()

            if (magic != MAGIC || version != CURRENT_FORMAT || clipId != expectedClipId ||
                generation < 0L || originalLength < 0 || currentLength < 0 ||
                originalLength.toLong() > MAX_FIELD_BYTES || currentLength.toLong() > MAX_FIELD_BYTES
            ) {
                throw IOException("invalid draft record header")
            }

            // فك كل حقل من المصدر مباشرةً بحد بايت مستقل؛ لا ننشئ مصفوفتين بحجم النصين.
            val original = readUtf8Field(data, originalLength)
            val current = readUtf8Field(data, currentLength)
            if (data.read() != -1) throw IOException("trailing draft bytes")
            return try {
                ClipDraftRecord(
                    clipId, generation, original, current,
                    selStart, selEnd, firstTap, version
                )
            } catch (e: IllegalArgumentException) {
                throw IOException("invalid draft fields", e)
            }
        }

        private fun readUtf8Field(input: InputStream, byteLength: Int): String {
            val limited = LimitedInputStream(input, byteLength.toLong())
            val decoder = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            val chars = CharArray(8192)
            val output = StringBuilder()
            try {
                InputStreamReader(limited, decoder).use { reader ->
                    while (true) {
                        val count = reader.read(chars, 0, chars.size)
                        if (count < 0) break
                        output.append(chars, 0, count)
                    }
                }
                if (limited.remaining != 0L) {
                    throw IOException("truncated draft field")
                }
                return output.toString()
            } finally {
                chars.fill('\u0000')
            }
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

        private fun requireUtf8Length(value: String) {
            val size = utf8Length(value)
            require(size <= MAX_FIELD_BYTES) { "draft field too large" }
            val stats = ClipLimits.statsOf(value)
            require(ClipLimits.checkPerClip(stats) == null) { "draft field exceeds ClipLimits" }
        }

        private fun utf8Length(value: String): Long {
            var total = 0L
            var i = 0
            while (i < value.length) {
                val ch = value[i]
                when {
                    ch.code <= 0x7F -> { total += 1L; i++ }
                    ch.code <= 0x7FF -> { total += 2L; i++ }
                    Character.isHighSurrogate(ch) -> {
                        require(i + 1 < value.length && Character.isLowSurrogate(value[i + 1])) {
                            "malformed UTF-16"
                        }
                        total += 4L
                        i += 2
                    }
                    Character.isLowSurrogate(ch) -> throw IllegalArgumentException("malformed UTF-16")
                    else -> { total += 3L; i++ }
                }
                require(total <= MAX_FIELD_BYTES) { "draft field too large" }
            }
            return total
        }
    }

    private class RecordInputStream(record: ClipDraftRecord) : InputStream() {
        private val header = ByteArrayOutputStream(HEADER_BYTES).also { bytes ->
            DataOutputStream(bytes).use { out ->
                out.writeInt(MAGIC)
                out.writeShort(record.formatVersion)
                out.writeLong(record.clipId)
                out.writeLong(record.generation)
                out.writeInt(record.selStart)
                out.writeInt(record.selEnd)
                out.writeByte(if (record.firstTapDone) 1 else 0)
                out.writeInt(utf8Length(record.original).toInt())
                out.writeInt(utf8Length(record.current).toInt())
            }
        }.toByteArray()

        private val streams = java.util.Vector<InputStream>().apply {
            add(java.io.ByteArrayInputStream(header))
            add(Utf8StringInputStream(record.original))
            add(Utf8StringInputStream(record.current))
        }
        private val sequence = java.io.SequenceInputStream(streams.elements())

        override fun read(): Int = sequence.read()

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
            sequence.read(buffer, offset, length)

        override fun close() = sequence.close()
    }

    /** UTF-8 encoder incremental؛ لا ينشئ نسخة بايتية كاملة من النص. */
    private class Utf8StringInputStream(value: String) : InputStream() {
        private val chars = CharBuffer.wrap(value)
        private val encoder = StandardCharsets.UTF_8.newEncoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        private val bytes = ByteBuffer.allocate(8192).apply { limit(0) }
        private var inputEnded = false
        private var flushed = false

        private fun fill(): Boolean {
            if (bytes.hasRemaining()) return true
            if (flushed) return false
            bytes.clear()
            if (!inputEnded) {
                val result = encoder.encode(chars, bytes, true)
                if (result.isError) result.throwException()
                if (result.isUnderflow) inputEnded = true
            }
            if (inputEnded && bytes.hasRemaining()) {
                val result = encoder.flush(bytes)
                if (result.isError) result.throwException()
                if (result.isUnderflow) flushed = true
            } else if (inputEnded && !bytes.hasRemaining()) {
                // flush will be attempted on the next read, after this full buffer is drained.
            }
            bytes.flip()
            return bytes.hasRemaining()
        }

        override fun read(): Int {
            if (!fill()) return -1
            return bytes.get().toInt() and 0xFF
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            require(offset >= 0 && length >= 0 && offset + length <= buffer.size)
            if (length == 0) return 0
            if (!fill()) return -1
            val count = minOf(length, bytes.remaining())
            bytes.get(buffer, offset, count)
            return count
        }
    }
}
