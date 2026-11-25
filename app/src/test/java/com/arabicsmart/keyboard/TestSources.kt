package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.clip.ClipByteSource
import java.io.IOException

/** مصدر بايتات في الذاكرة للاختبارات، بحد اختياري لحجم كل قراءة. */
class BytesSource(
    private val bytes: ByteArray,
    private val maxChunk: Int = Int.MAX_VALUE,
    private val onRead: () -> Unit = { }
) : ClipByteSource {

    var reads = 0
        private set

    override val length: Long get() = bytes.size.toLong()

    override fun read(position: Long, buffer: ByteArray, offset: Int, count: Int): Int {
        reads++
        onRead()

        if (position >= bytes.size) {
            return -1
        }

        val n = minOf(count, bytes.size - position.toInt(), maxChunk)
        System.arraycopy(bytes, position.toInt(), buffer, offset, n)

        return n
    }

    override fun close() {
    }
}

/** مصدر يدّعي طولًا ثم يفشل في القراءة. */
class FailingSource(private val claimed: Long) : ClipByteSource {

    override val length: Long get() = claimed

    override fun read(position: Long, buffer: ByteArray, offset: Int, count: Int): Int {
        throw IOException("boom")
    }

    override fun close() {
    }
}
