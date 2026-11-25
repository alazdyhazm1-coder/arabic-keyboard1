package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.clip.ClipLineIndex
import com.arabicsmart.keyboard.clip.ClipLineIndexer
import com.arabicsmart.keyboard.clip.IndexResult
import com.arabicsmart.keyboard.clip.UnicodeText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClipLineIndexTest {

    private fun built(text: String, buffer: Int = 8192): ClipLineIndex {
        val result = ClipLineIndexer.build(
            BytesSource(text.toByteArray(Charsets.UTF_8)),
            10_000,
            buffer
        )

        assertTrue("expected Built for: " + text.length, result is IndexResult.Built)

        return (result as IndexResult.Built).index
    }

    @Test
    fun emptyTextHasZeroLines() {
        assertEquals(0, built("").lineCount)
    }

    @Test
    fun singleLineWithoutSeparator() {
        val index = built("abc")

        assertEquals(1, index.lineCount)
        assertEquals(0L, index.lineStart(0))
        assertEquals(3L, index.lineContentEnd(0))
    }

    @Test
    fun lineCountMatchesUnicodeTextForAllSeparatorKinds() {
        val samples = listOf(
            "", "a", "a\n", "\n", "a\r\nb", "a\rb", "a\nb\r\nc\rd", "\r\n\r\n",
            "\n\n\n", "a\r", "\r", "\r\r\n", "\n\r", "\r\n", "x\r\ny\r\n", "\r\r\r",
            "\u0645\u0631\u062D\u0628\u0627\r\n\uD83D\uDE00\nend"
        )

        for (sample in samples) {
            for (buffer in listOf(1, 2, 3, 5, 8192)) {
                assertEquals(
                    "sample=" + sample.replace("\r", "\\r").replace("\n", "\\n") + " buffer=" + buffer,
                    UnicodeText.lineCount(sample),
                    built(sample, buffer).lineCount
                )
            }
        }
    }

    @Test
    fun offsetsForMixedSeparators() {
        // a0 b1 \r2 \n3 c4 d5 \n6 e7 f8
        val index = built("ab\r\ncd\nef")

        assertEquals(3, index.lineCount)
        assertEquals(0L, index.lineStart(0))
        assertEquals(2L, index.lineContentEnd(0))
        assertEquals(4L, index.lineStart(1))
        assertEquals(6L, index.lineContentEnd(1))
        assertEquals(7L, index.lineStart(2))
        assertEquals(9L, index.lineContentEnd(2))
    }

    @Test
    fun crlfIsOneSeparatorAndLoneCrIsOne() {
        assertEquals(2, built("a\r\nb").lineCount)
        assertEquals(2, built("a\rb").lineCount)
        assertEquals(3, built("a\r\rb").lineCount)
        assertEquals(3, built("a\n\nb").lineCount)
    }

    @Test
    fun trailingSeparatorGivesFinalEmptyLine() {
        val index = built("a\n")

        assertEquals(2, index.lineCount)
        assertEquals(2L, index.lineStart(1))
        assertEquals(2L, index.lineContentEnd(1))
    }

    @Test
    fun crlfSplitAcrossBufferBoundaryIsOneSeparator() {
        val text = "a".repeat(8191) + "\r\n" + "b"
        val index = built(text)

        assertEquals(2, index.lineCount)
        assertEquals(8191L, index.lineContentEnd(0))
        assertEquals(8193L, index.lineStart(1))
    }

    @Test
    fun multiByteOffsetsAreInBytes() {
        val first = "\u0645\u0631\u062D\u0628\u0627"
        val text = first + "\n\uD83D\uDE00\nz"
        val index = built(text)

        val firstBytes = UnicodeText.utf8Length(first)

        assertEquals(3, index.lineCount)
        assertEquals(firstBytes, index.lineContentEnd(0))
        assertEquals(firstBytes + 1, index.lineStart(1))
        assertEquals(firstBytes + 1 + 4, index.lineContentEnd(1))
        assertEquals(UnicodeText.utf8Length(text), index.length)
    }

    @Test
    fun multiByteAtBufferBoundaryDoesNotAffectLines() {
        val text = "\u0645".repeat(5000) + "\n" + "\u0645".repeat(5000)

        for (buffer in listOf(1, 3, 7, 8192)) {
            assertEquals(2, built(text, buffer).lineCount)
        }
    }

    @Test
    fun fileLargerThan64KiBIsIndexed() {
        val text = "x".repeat(70_000) + "\n" + "y"
        val index = built(text)

        assertEquals(2, index.lineCount)
        assertEquals(70_001L, index.lineStart(1))
        assertTrue(index.length > 65_536L)
    }

    @Test
    fun exactlyTenThousandLinesIsAllowed() {
        val text = (1..10_000).joinToString("\n") { "l" }

        assertEquals(10_000, built(text).lineCount)
    }

    @Test
    fun moreThanTenThousandLinesIsRejectedEarly() {
        val text = (1..10_001).joinToString("\n") { "l" } + "\n" + "x".repeat(100_000)
        val source = BytesSource(text.toByteArray(Charsets.UTF_8), 64)

        val result = ClipLineIndexer.build(source, 10_000, 64)

        assertTrue(result is IndexResult.TooManyLines)
        // توقف مبكر: لم تُقرأ معظم البيانات بعد تجاوز الحد.
        assertTrue(source.reads * 64L < source.length / 2)
    }

    @Test
    fun lineAtFindsContainingLine() {
        val index = built("ab\r\ncd\nef")

        assertEquals(0, index.lineAt(0))
        assertEquals(0, index.lineAt(3))
        assertEquals(1, index.lineAt(4))
        assertEquals(1, index.lineAt(6))
        assertEquals(2, index.lineAt(7))
        assertEquals(2, index.lineAt(9))
    }

    @Test
    fun metadataMismatchIsDetected() {
        val index = built("a\nb\nc")

        assertTrue(index.matchesMetadata(3, 5L))
        assertFalse(index.matchesMetadata(4, 5L))
        assertFalse(index.matchesMetadata(3, 6L))
    }

    @Test
    fun cancelledBeforeStartReturnsCancelled() {
        val source = BytesSource("a\nb".toByteArray(Charsets.UTF_8))
        val result = ClipLineIndexer.build(source, 10_000, 8192) { true }

        assertTrue(result is IndexResult.Cancelled)
    }

    @Test
    fun cancelledBetweenReadsStopsScanning() {
        val bytes = "x".repeat(100).toByteArray(Charsets.UTF_8)
        var flagged = false
        val source = BytesSource(bytes, 10) { flagged = true }

        val result = ClipLineIndexer.build(source, 10_000, 10) { flagged }

        assertTrue(result is IndexResult.Cancelled)
        assertEquals(1, source.reads)
    }

    @Test
    fun unreadableSourceIsReported() {
        assertTrue(ClipLineIndexer.build(FailingSource(10L)) is IndexResult.Unreadable)

        // الملف أقصر مما ادّعاه الطول: قراءة -1 قبل النهاية.
        val shortSource = object : com.arabicsmart.keyboard.clip.ClipByteSource {
            override val length: Long get() = 100L
            override fun read(position: Long, buffer: ByteArray, offset: Int, count: Int): Int = -1
            override fun close() {}
        }

        assertTrue(ClipLineIndexer.build(shortSource) is IndexResult.Unreadable)
    }
}
