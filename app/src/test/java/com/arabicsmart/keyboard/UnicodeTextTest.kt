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

    // استُبدل اختبار «ضغط المسافات» القديم: المتطلب تغيّر صراحة، فالمعاينة لا تضغط المسافات
    // ولا الأسطر (مهمة في الأكواد)، وتُختبر الآن بقاؤها كما هي.
    @Test
    fun previewKeepsInnerSpacesTabsAndNewlines() {
        val text = "a    b\tc\n\nd"

        assertEquals(text, UnicodeText.preview(text))
        assertEquals("short", UnicodeText.preview("short"))
    }

    @Test
    fun previewKeepsIndentationAndBlankLinesOfCode() {
        val code = "def f(x):\n    if x:\n\n        return 1\n    return 0\n"

        assertEquals(code, UnicodeText.preview(code))
    }

    @Test
    fun previewKeepsShortLeadingWhitespace() {
        assertEquals("   x", UnicodeText.preview("   x"))
        assertEquals(" ".repeat(100) + "x", UnicodeText.preview(" ".repeat(100) + "x"))
    }

    @Test
    fun hugeLeadingBlankLinesAreSkippedWithAMarker() {
        val text = " ".repeat(5_000) + "\n".repeat(50) + "def f():\n    pass"

        assertEquals("\u2026def f():\n    pass", UnicodeText.preview(text))
    }

    @Test
    fun hugeLeadingSpacesOnTheContentLineKeepOnlyTheLastHundred() {
        assertEquals(
            "\u2026" + " ".repeat(100) + "x = 1",
            UnicodeText.preview(" ".repeat(500) + "x = 1")
        )
    }

    @Test
    fun previewIsNotEmptyWhenContentFollowsAHugePrefix() {
        assertEquals("\u2026content", UnicodeText.preview("\n".repeat(10_000) + "content"))
    }

    @Test
    fun previewNormalisesCrlfAndCrToLfOnly() {
        assertEquals("a\nb\nc", UnicodeText.preview("a\r\nb\rc"))
    }

    @Test
    fun previewCutRespectsWhitespaceAndClusters() {
        val text = " ".repeat(10) + "a".repeat(190) + family

        assertEquals(" ".repeat(10) + "a".repeat(190) + "\u2026", UnicodeText.preview(text))
    }

    @Test
    fun previewOfOnlyWhitespaceIsEmpty() {
        assertEquals("", UnicodeText.preview("   \n\t "))
    }

    @Test
    fun previewNeverSplitsASurrogatePairWhenSkippingOrCutting() {
        val emoji = "\uD83D\uDE00"
        val p = UnicodeText.preview(" ".repeat(300) + emoji.repeat(300))

        assertTrue(p.startsWith("\u2026"))
        assertTrue(p.endsWith("\u2026"))

        val body = p.substring(1, p.length - 1)
        val emojiPart = body.trimStart(' ')

        // البادئة المتبقية 100 فراغ فقط، والباقي أزواج بدائل كاملة لا يُشطر أي منها.
        assertEquals(100, body.length - emojiPart.length)
        assertEquals(0, emojiPart.length % 2)
        assertTrue(emojiPart.chunked(2).all { it == emoji })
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

    private val ri = "\uD83C\uDDE6"

    @Test
    fun regionalIndicatorParityIsExactBeyond256() {
        val run = ri.repeat(301)

        for (k in listOf(1, 2, 127, 128, 255, 256, 257, 258, 299, 300)) {
            assertEquals("k=$k", k % 2 == 0, UnicodeText.isBoundary(run, 2 * k))
        }
    }

    @Test
    fun parityIsRelativeToTheStartOfEachRun() {
        val text = "x" + ri.repeat(5) + "y" + ri.repeat(4)

        assertFalse(UnicodeText.isBoundary(text, 1 + 2 * 1))
        assertTrue(UnicodeText.isBoundary(text, 1 + 2 * 2))
        assertFalse(UnicodeText.isBoundary(text, 1 + 2 * 3))
        assertTrue(UnicodeText.isBoundary(text, 1 + 2 * 4))
        assertTrue(UnicodeText.isBoundary(text, 1 + 2 * 5))

        assertFalse(UnicodeText.isBoundary(text, 12 + 2 * 1))
        assertTrue(UnicodeText.isBoundary(text, 12 + 2 * 2))
        assertFalse(UnicodeText.isBoundary(text, 12 + 2 * 3))
    }

    @Test
    fun veryLongRunKeepsExactParity() {
        val run = ri.repeat(100_001)

        assertFalse(UnicodeText.isBoundary(run, 2 * 99_999))
        assertTrue(UnicodeText.isBoundary(run, 2 * 100_000))
    }

    @Test
    fun veryLongBlankPrefixBeyondMaxBackIsSkippedWithAMarker() {
        assertEquals(
            "\u2026" + " ".repeat(100) + "x",
            UnicodeText.preview(" ".repeat(10_000) + "x")
        )
    }

    @Test
    fun longPrefixFollowedByAHugeClusterStillShowsUsefulContent() {
        val text = " ".repeat(10_000) + "a" + "\u064E".repeat(70_000) + " tail"

        assertEquals(
            "\u2026" + " ".repeat(100) + UnicodeText.OVERSIZED_MARK + " tail",
            UnicodeText.preview(text)
        )
    }

    @Test
    fun clusterBeyond4096UnitsIsRepresentedByAMarkerNotSplit() {
        assertEquals(
            UnicodeText.OVERSIZED_MARK + "end",
            UnicodeText.preview("a" + "\u064E".repeat(5_000) + "end")
        )
    }

    @Test
    fun aHugeClusterAloneGivesTheMarkerNotABlankPreview() {
        val p = UnicodeText.preview("b" + "\u064E".repeat(10_000))

        assertEquals(UnicodeText.OVERSIZED_MARK, p)
        assertTrue(p.isNotBlank())
    }

    @Test
    fun clusterWithinTheLimitIsShownWholeOrNotAtAll() {
        val cluster = "\u0628" + "\u064E".repeat(10)

        assertEquals("a".repeat(100) + cluster, UnicodeText.preview("a".repeat(100) + cluster))
        assertEquals("a".repeat(195) + "\u2026", UnicodeText.preview("a".repeat(195) + cluster))
    }

    @Test
    fun zwjSkinToneAndFlagsAtTheCutAreNotSplit() {
        assertEquals("a".repeat(199) + "\u2026", UnicodeText.preview("a".repeat(199) + flagSa + "b"))
        assertEquals(
            "a".repeat(198) + flagSa + "\u2026",
            UnicodeText.preview("a".repeat(198) + flagSa + "b")
        )
        assertEquals(
            "a".repeat(199) + "\u2026",
            UnicodeText.preview("a".repeat(199) + thumbsMedium + "b")
        )
        assertEquals("a".repeat(199) + "\u2026", UnicodeText.preview("a".repeat(199) + family))
    }

    @Test
    fun surrogatePairsAndDiacriticsInsideALargeClusterBelowTheLimitStayWhole() {
        val cluster = "\uD83D\uDE00" + "\u064E".repeat(10)

        assertEquals(cluster + "x", UnicodeText.preview(cluster + "x"))
    }

    @Test
    fun previewMemoryIsBoundedForPathologicalInput() {
        assertEquals(
            UnicodeText.OVERSIZED_MARK,
            UnicodeText.preview("a" + "\u064E".repeat(500_000))
        )

        val many = UnicodeText.preview(("a" + "\u064E".repeat(100)).repeat(300))

        assertTrue(many.length <= 1_000)
    }

    @Test
    fun longFlagRunPreviewIsExactAndFast() {
        assertEquals(ri.repeat(200) + "\u2026", UnicodeText.preview(ri.repeat(200_000)))
    }

    @Test
    fun codeFormattingAndTabsStillSurviveTheClusterWalk() {
        val code = "\tdef f():\n\t\treturn  1\n\n"

        assertEquals(code, UnicodeText.preview(code))
    }
}
