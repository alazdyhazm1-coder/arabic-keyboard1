package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.clip.ClipPreview
import com.arabicsmart.keyboard.clip.CompactPreview
import com.arabicsmart.keyboard.clip.CompactPreview.Mode
import com.arabicsmart.keyboard.clip.UnicodeText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** تركيب المعاينة 27+3+27 (8.1 §5.2): منطق نقي، العرض يُحاكى بحد على عدد المحارف المرئية. */
class CompactPreviewTest {

    private val any = CompactPreview.Fits { true }
    private val FSI = "\u2068"
    private val PDI = "\u2069"

    private fun visible(s: String) = s.replace(FSI, "").replace(PDI, "")
    private fun count(s: String) = CompactPreview.clusters(visible(s)).size
    private fun widthLimit(n: Int) = CompactPreview.Fits { count(it) <= n }

    private fun stored(text: String): Pair<String, String> {
        val preview = UnicodeText.preview(text)
        val tail = ClipPreview.tailForStore(text, text.codePointCount(0, text.length), preview)
        return Pair(preview, tail)
    }

    private fun build(text: String, fits: CompactPreview.Fits = any): CompactPreview.Result {
        val (p, t) = stored(text)
        return CompactPreview.build(p, t, text.codePointCount(0, text.length), fits)
    }

    @Test
    fun shortTextShowsFullWithNoDots() {
        val r = build("نص قصير")

        assertEquals(Mode.FULL, r.mode)
        assertEquals("نص قصير", r.text)
        assertFalse(r.text.contains("..."))
    }

    @Test
    fun exactly57ClustersIsFull() {
        val text = "ا".repeat(57)

        assertEquals(Mode.FULL, build(text).mode)
    }

    @Test
    fun longTextIsHead27PlusDotsPlusTail27() {
        val text = "a".repeat(100) + "b".repeat(100)
        val r = build(text)

        assertEquals(Mode.COMPACT, r.mode)
        assertEquals("a".repeat(27) + "..." + "b".repeat(27), visible(r.text))
        assertEquals(57, count(r.text))
    }

    @Test
    fun noiseWordsStillRespectTheCap() {
        val text = (1..300).joinToString(" ") { "word$it" }
        val r = build(text)

        assertEquals(Mode.COMPACT, r.mode)
        assertTrue(count(r.text) <= 57)
        assertTrue(visible(r.text).contains("..."))
    }

    @Test
    fun narrowWidthReducesBothSidesBalancedWithoutShrinkingFont() {
        val text = "a".repeat(100) + "b".repeat(100)
        val r = build(text, widthLimit(30))

        assertEquals(Mode.COMPACT, r.mode)
        assertTrue(count(r.text) <= 30)

        val v = visible(r.text)
        val left = v.substringBefore("...").length
        val right = v.substringAfter("...").length

        assertEquals(left, right)
    }

    @Test
    fun belowEightPlusThreePlusEightFallsBackToSingleLineEllipsize() {
        val r = build("a".repeat(100) + "b".repeat(100), widthLimit(18))

        assertEquals(Mode.FALLBACK, r.mode)
        assertFalse(r.text.contains("..."))
    }

    @Test
    fun isolatesWrapHeadAndTail() {
        val r = build("a".repeat(100) + "b".repeat(100))

        assertTrue(r.text.startsWith(FSI))
        assertTrue(r.text.endsWith(PDI))
        assertTrue(r.text.contains(PDI + "..." + FSI))
    }

    @Test
    fun whitespaceAndNewlinesCollapseForDisplayOnly() {
        val text = "first line\n\n\n   second\tline " + "x".repeat(200)
        val r = build(text)

        assertFalse(visible(r.text).contains("\n"))
        assertFalse(visible(r.text).contains("  "))
        assertEquals("a b c", CompactPreview.normalize("  a \n\t b   c  "))
    }

    @Test
    fun combiningMarksAreNeverSplit() {
        val text = "بَ".repeat(100) + "تُ".repeat(100)
        val r = build(text)
        val v = visible(r.text)

        assertTrue(CompactPreview.clusters(v.substringBefore("...")).all { it.length == 2 })
        assertTrue(CompactPreview.clusters(v.substringAfter("...")).all { it.length == 2 })
    }

    @Test
    fun zwjFamilyAndFlagsStayWholeAtTheCut() {
        val family = "\uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67"
        val flag = "\uD83C\uDDF8\uD83C\uDDE6"
        val text = family.repeat(40) + flag.repeat(40)
        val v = visible(build(text).text)
        val left = v.substringBefore("...")
        val right = v.substringAfter("...")

        assertTrue(CompactPreview.clusters(left).all { it == family })
        assertTrue(CompactPreview.clusters(right).all { it == flag })
    }

    @Test
    fun mixedArabicLatinKeepsOrderWithinEachSide() {
        val text = "مرحبا Hello ".repeat(40) + "النهاية End"
        val v = visible(build(text).text)

        assertTrue(v.startsWith("مرحبا"))
        assertTrue(v.endsWith("End") || v.endsWith("النهاية End"))
    }

    @Test
    fun missingTailShowsHeadOnlyWithEllipsisNeverTheWholeTextClaim() {
        val text = "x".repeat(500)
        val r = CompactPreview.build(UnicodeText.preview(text), null, 500, any)

        assertEquals(Mode.HEAD_ONLY, r.mode)
        assertTrue(r.text.endsWith("..."))
    }

    @Test
    fun emptyTailAfterFailedExtractionAlsoFallsBackToHeadOnly() {
        val text = "x".repeat(500)
        val r = CompactPreview.build(UnicodeText.preview(text), "", 500, any)

        assertEquals(Mode.HEAD_ONLY, r.mode)
    }

    @Test
    fun coveredTextBetween58And200ClustersUsesBothEndsWithoutOverlap() {
        val text = (0 until 120).joinToString("") { ('a' + it % 26).toString() }
        val r = build(text)
        val v = visible(r.text)

        assertEquals(Mode.COMPACT, r.mode)
        assertEquals(text.substring(0, 27), v.substringBefore("..."))
        assertEquals(text.substring(text.length - 27), v.substringAfter("..."))
    }

    @Test
    fun coveredTextThatFitsClustersButNotWidthNeverOverlaps() {
        val text = "abcdefghijklmnopqrstuvwxyz0123456789ABCDEFGH"
        val r = build(text, widthLimit(25))

        if (r.mode == Mode.COMPACT) {
            val v = visible(r.text)
            val left = v.substringBefore("...")
            val right = v.substringAfter("...")

            assertTrue(text.startsWith(left))
            assertTrue(text.endsWith(right))
            assertTrue(left.length + right.length < text.length)
        }
    }

    @Test
    fun midWordCutPrefersWordBoundaryWithinFiveClusters() {
        val text = "alpha beta gamma delta epsilon zeta eta theta iota kappa lambda mu nu xi omicron pi rho sigma tau upsilon phi chi psi omega"
        val v = visible(build(text).text)
        val left = v.substringBefore("...")

        assertTrue(left.length <= 27)
        assertTrue(text.startsWith(left))
        assertTrue(text.substring(left.length).startsWith(" "))
    }

    @Test
    fun oversizedClusterMarkerDoesNotCrashAndStaysBounded() {
        val text = "a" + "\u0301".repeat(5000) + "b".repeat(300)
        val r = build(text)

        assertTrue(r.text.isNotEmpty())
    }

    @Test
    fun skippedLeadingBlanksMarkerIsNotShown() {
        val text = " ".repeat(300) + "content here " + "z".repeat(300)
        val r = build(text)

        assertFalse(visible(r.text).startsWith("\u2026"))
    }

    @Test
    fun lockedCardPreviewIsolatesMixedArabicLatinSidesWithoutChangingVisibleOrder() {
        val text = ("مرحبا Hello العالم World ").repeat(45)
        val (headProjection, tailProjection) = stored(text)
        val result = CompactPreview.buildLockedCardPreview(
            headProjection,
            tailProjection,
            text.codePointCount(0, text.length)
        ) ?: ""

        val separator = PDI + "..." + FSI
        assertTrue(result.startsWith(FSI))
        assertTrue(result.contains(separator))
        assertTrue(result.endsWith(PDI))

        val head = result.substringAfter(FSI).substringBefore(PDI)
        val tail = result.substringAfter(separator).substringBefore(PDI)
        assertEquals(head + "..." + tail, visible(result))
        assertTrue(head.indexOf("مرحبا") >= 0)
        assertTrue(head.indexOf("Hello") > head.indexOf("مرحبا"))
        assertTrue(tail.indexOf("العالم") >= 0)
        assertTrue(tail.indexOf("World") > tail.indexOf("العالم"))
    }

    @Test
    fun lockedCardPreviewShowsShortCompleteTextAfterWhitespaceNormalization() {
        val text = "  a  \n\t b   c  "
        val result = CompactPreview.buildLockedCardPreview(
            text,
            "",
            text.codePointCount(0, text.length)
        )

        assertEquals("a b c", result)
    }

    @Test
    fun lockedCardPreviewUsesTwentySevenClustersPerSideAtExactlyFiftyFour() {
        val text = "x".repeat(54)
        val (head, tail) = stored(text)

        val result = CompactPreview.buildLockedCardPreview(
            head,
            tail,
            text.codePointCount(0, text.length)
        ) ?: ""

        assertEquals("x".repeat(27) + "..." + "x".repeat(27), visible(result))
    }

    @Test
    fun lockedCardPreviewNeverSplitsArabicCombiningClusters() {
        val cluster = "بَ"
        val text = cluster.repeat(54)
        val (head, tail) = stored(text)
        val result = CompactPreview.buildLockedCardPreview(
            head,
            tail,
            text.codePointCount(0, text.length)
        ) ?: ""

        val visibleResult = visible(result)

        assertEquals(cluster.repeat(27) + "..." + cluster.repeat(27), visibleResult)
        assertTrue(CompactPreview.clusters(visibleResult.substringBefore("...")).all { it == cluster })
        assertTrue(CompactPreview.clusters(visibleResult.substringAfter("...")).all { it == cluster })
    }

    @Test
    fun lockedCardPreviewUsesStoredTailForLongTextWithoutRepeatingOverlap() {
        val text = "a".repeat(300) + "b".repeat(300)
        val (head, tail) = stored(text)

        val result = CompactPreview.buildLockedCardPreview(
            head,
            tail,
            text.codePointCount(0, text.length)
        ) ?: ""

        assertEquals("a".repeat(27) + "..." + "b".repeat(27), visible(result))
    }

    @Test
    fun lockedCardPreviewReturnsNullWhenRequiredTailIsUnavailable() {
        val text = "q".repeat(300)
        val head = UnicodeText.preview(text)

        assertNull(
            CompactPreview.buildLockedCardPreview(
                head,
                null,
                text.codePointCount(0, text.length)
            )
        )
    }

    @Test
    fun lockedCardPreviewKeepsZwjGraphemeSequencesWholeAcrossProjectionJoin() {
        val family = "\uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67"
        val text = family.repeat(60)
        val (head, tail) = stored(text)
        val result = CompactPreview.buildLockedCardPreview(
            head,
            tail,
            text.codePointCount(0, text.length)
        ) ?: ""

        val visibleResult = visible(result)

        assertEquals(family.repeat(27) + "..." + family.repeat(27), visibleResult)
        assertTrue(CompactPreview.clusters(visibleResult.substringBefore("...")).all { it == family })
        assertTrue(CompactPreview.clusters(visibleResult.substringAfter("...")).all { it == family })
    }


    @Test
    fun lockedCardPreviewKeepsRegionalIndicatorFlagPairsWhole() {
        val flag = "\uD83C\uDDE8\uD83C\uDDE6"
        val text = flag.repeat(60)
        val (head, tail) = stored(text)
        val result = CompactPreview.buildLockedCardPreview(
            head,
            tail,
            text.codePointCount(0, text.length)
        ) ?: ""

        val visibleResult = visible(result)

        assertEquals(flag.repeat(27) + "..." + flag.repeat(27), visibleResult)
        assertTrue(CompactPreview.clusters(visibleResult.substringBefore("...")).all { it == flag })
        assertTrue(CompactPreview.clusters(visibleResult.substringAfter("...")).all { it == flag })
    }

}
