package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.clip.UnicodeText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UnicodeTextTest {

    private val smile = "\uD83D\uDE00"
    private val family = "\uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67\u200D\uD83D\uDC66"
    private val flagSa = "\uD83C\uDDF8\uD83C\uDDE6"
    private val flagUs = "\uD83C\uDDFA\uD83C\uDDF8"
    private val thumbsMedium = "\uD83D\uDC4D\uD83C\uDFFD"
    private val baaWithFatha = "\u0628\u064E"

    @Test
    fun codePointsAreCountedNotUtf16Units() {
        assertEquals(3, UnicodeText.codePointCount("abc"))
        assertEquals(1, UnicodeText.codePointCount(smile))
        assertEquals(2, UnicodeText.codePointCount(baaWithFatha))
        assertEquals(7, UnicodeText.codePointCount(family))
        assertEquals(2, UnicodeText.codePointCount(flagSa))
    }

    @Test
    fun lineCountUsesLfCrlfAndLoneCr() {
        assertEquals(0, UnicodeText.lineCount(""))
        assertEquals(1, UnicodeText.lineCount("a"))
        assertEquals(2, UnicodeText.lineCount("a\nb"))
        assertEquals(2, UnicodeText.lineCount("a\r\nb"))
        assertEquals(2, UnicodeText.lineCount("a\rb"))
        assertEquals(3, UnicodeText.lineCount("a\r\n\r\nb"))
        assertEquals(2, UnicodeText.lineCount("a\n"))
    }

    @Test
    fun utf8LengthMatchesRealEncoding() {
        val samples = listOf("abc", "\u0628", "\u20AC", smile, family, baaWithFatha, "x\r\ny")

        for (s in samples) {
            assertEquals(s.toByteArray(Charsets.UTF_8).size.toLong(), UnicodeText.utf8Length(s))
        }
    }

    @Test
    fun unpairedSurrogateCountsAsOneByteLikeTheWriter() {
        assertEquals(1L, UnicodeText.utf8Length("\uD83D"))
    }

    @Test
    fun surrogatePairIsNotSplit() {
        val text = "a${smile}b"

        assertTrue(UnicodeText.isBoundary(text, 1))
        assertFalse(UnicodeText.isBoundary(text, 2))
        assertTrue(UnicodeText.isBoundary(text, 3))
    }

    @Test
    fun arabicDiacriticStaysWithItsLetter() {
        val text = "\u0628\u064E\u0628"

        assertFalse(UnicodeText.isBoundary(text, 1))
        assertTrue(UnicodeText.isBoundary(text, 2))
    }

    @Test
    fun zwjSequenceIsOneCluster() {
        for (i in 1 until family.length) {
            assertFalse("index $i", UnicodeText.isBoundary(family, i))
        }

        assertTrue(UnicodeText.isBoundary(family, family.length))
    }

    @Test
    fun flagsPairUpCorrectly() {
        val text = flagSa + flagUs

        assertTrue(UnicodeText.isBoundary(text, 0))
        assertFalse(UnicodeText.isBoundary(text, 2))
        assertTrue(UnicodeText.isBoundary(text, 4))
        assertFalse(UnicodeText.isBoundary(text, 6))
        assertTrue(UnicodeText.isBoundary(text, 8))
    }

    @Test
    fun crlfIsOneBoundaryUnit() {
        val text = "a\r\nb"

        assertTrue(UnicodeText.isBoundary(text, 1))
        assertFalse(UnicodeText.isBoundary(text, 2))
        assertTrue(UnicodeText.isBoundary(text, 3))
    }

    @Test
    fun skinToneModifierStaysWithEmoji() {
        assertFalse(UnicodeText.isBoundary(thumbsMedium, 2))
        assertTrue(UnicodeText.isBoundary(thumbsMedium, thumbsMedium.length))
    }

    @Test
    fun boundarySearchHonoursFloor() {
        val text = "\u0628\u064E\u0628"

        assertEquals(0, UnicodeText.boundaryAtOrBefore(text, 1))
        assertEquals(-1, UnicodeText.boundaryAtOrBefore(text, 1, 1))
        assertEquals(2, UnicodeText.nextBoundaryAfter(text, 0))
    }

    @Test
    fun previewCollapsesWhitespace() {
        assertEquals("a b", UnicodeText.preview("  a \n\n b  "))
        assertEquals("short", UnicodeText.preview("short"))
    }

    @Test
    fun previewIsCutAtTwoHundredCodePoints() {
        val p = UnicodeText.preview("x".repeat(300))

        assertEquals("x".repeat(200) + "\u2026", p)
    }

    @Test
    fun previewNeverSplitsAnEmojiSequence() {
        val p = UnicodeText.preview("a".repeat(199) + family)

        assertEquals("a".repeat(199) + "\u2026", p)
    }

    @Test
    fun previewNeverSplitsALetterFromItsDiacritic() {
        val p = UnicodeText.preview("a".repeat(199) + baaWithFatha)

        assertEquals("a".repeat(199) + "\u2026", p)
    }
}
