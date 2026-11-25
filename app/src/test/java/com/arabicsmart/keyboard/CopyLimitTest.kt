package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.clip.CappedText
import com.arabicsmart.keyboard.clip.ClipTextReader
import com.arabicsmart.keyboard.clip.CopyPolicy
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class CopyLimitTest {

    private val emoji = "\uD83D\uDE00"
    private val arabic = "\u0645"

    private fun read(text: String, chunk: Int = Int.MAX_VALUE): CappedText =
        ClipTextReader.readCapped(
            BytesSource(text.toByteArray(Charsets.UTF_8), chunk),
            CopyPolicy.MAX
        )

    private fun assertBoundaries(unit: String) {
        val ok1 = read(unit.repeat(49_999))
        val ok2 = read(unit.repeat(50_000))
        val bad = read(unit.repeat(50_001))

        assertTrue(ok1 is CappedText.Text)
        assertEquals(49_999, (ok1 as CappedText.Text).codePoints)

        assertTrue(ok2 is CappedText.Text)
        assertEquals(50_000, (ok2 as CappedText.Text).codePoints)
        assertEquals(unit.repeat(50_000), ok2.text)

        assertTrue(bad is CappedText.TooLong)
    }

    @Test
    fun limitIsCodePointsForAscii() {
        assertBoundaries("a")
    }

    @Test
    fun limitIsCodePointsNotBytesForArabic() {
        assertBoundaries(arabic)
    }

    @Test
    fun limitIsCodePointsNotUtf16UnitsForEmoji() {
        // 50,000 رمزًا = 100,000 وحدة UTF-16 و200,000 بايت، ومع ذلك مسموح.
        assertBoundaries(emoji)
    }

    @Test
    fun tinyReadChunksGiveTheSameResult() {
        val text = "a".repeat(4095) + emoji + "\u0628\u064E" + emoji.repeat(10)
        val result = read(text, 3)

        assertTrue(result is CappedText.Text)
        assertEquals(text, (result as CappedText.Text).text)
        assertEquals(text.codePointCount(0, text.length), result.codePoints)
    }

    @Test
    fun surrogatePairSplitAcrossReaderBufferIsCountedOnce() {
        val text = "a".repeat(4095) + emoji
        val result = read(text)

        assertEquals(4096, (result as CappedText.Text).codePoints)
        assertEquals(text, result.text)
    }

    @Test
    fun cancelledReadReportsCancelled() {
        val result = ClipTextReader.readCapped(
            BytesSource("abc".toByteArray(Charsets.UTF_8)),
            CopyPolicy.MAX
        ) { true }

        assertTrue(result is CappedText.Cancelled)
    }

    @Test
    fun malformedUtf8IsAnErrorNotSilentlyChanged() {
        val bytes = byteArrayOf(0x61, 0xFF.toByte(), 0x62)

        try {
            ClipTextReader.readCapped(BytesSource(bytes), CopyPolicy.MAX)
            fail("expected IOException")
        } catch (e: IOException) {
            // المتوقع.
        }
    }

    @Test
    fun streamingStopsEarlyWhenOverLimit() {
        val source = BytesSource(("a".repeat(500_000)).toByteArray(Charsets.UTF_8))
        val result = ClipTextReader.readCapped(source, CopyPolicy.MAX)

        assertTrue(result is CappedText.TooLong)
        assertTrue(source.reads <= 20)
    }

    @Test
    fun codePointsCappedBoundaryValues() {
        assertEquals(49_999, CopyPolicy.codePointsCapped("a".repeat(49_999), CopyPolicy.MAX))
        assertEquals(50_000, CopyPolicy.codePointsCapped("a".repeat(50_000), CopyPolicy.MAX))
        assertTrue(CopyPolicy.codePointsCapped("a".repeat(50_001), CopyPolicy.MAX) > CopyPolicy.MAX)
        assertTrue(CopyPolicy.codePointsCapped(emoji.repeat(100_000), CopyPolicy.MAX) > CopyPolicy.MAX)
    }

    @Test
    fun withinLimitCountsCodePointsNotUnitsOrBytes() {
        assertTrue(CopyPolicy.withinLimit(emoji.repeat(50_000)))
        assertFalse(CopyPolicy.withinLimit(emoji.repeat(50_001)))
        assertTrue(CopyPolicy.withinLimit(arabic.repeat(50_000)))
        assertFalse(CopyPolicy.withinLimit(arabic.repeat(50_001)))
        assertTrue(CopyPolicy.withinLimit(""))
    }

    @Test
    fun loneSurrogatesCountAsOneEach() {
        assertEquals(3, CopyPolicy.codePointsCapped("\uD83Da\uDE00", CopyPolicy.MAX))
        assertEquals("\uD83Da\uDE00".codePointCount(0, 3), 3)
    }

    @Test
    fun fullBatchOfAsciiExceedsTheCopyLimit() {
        // دفعة 64 KiB من ASCII = 65,536 نقطة، أكثر من حد النسخ.
        assertFalse(CopyPolicy.withinLimit("a".repeat(65_536)))
    }
}
