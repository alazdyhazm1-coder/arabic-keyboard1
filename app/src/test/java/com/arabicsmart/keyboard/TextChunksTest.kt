package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.clip.TextChunks
import com.arabicsmart.keyboard.clip.UnicodeText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TextChunksTest {

    private val family = "\uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67\u200D\uD83D\uDC66"
    private val flag = "\uD83C\uDDF8\uD83C\uDDE6"
    private val thumbs = "\uD83D\uDC4D\uD83C\uDFFD"

    private fun split(text: String, target: Int = TextChunks.DEFAULT_CHUNK): List<String> {
        val plan = TextChunks.plan(text, target)

        assertTrue("expected Ready but was $plan", plan is TextChunks.ChunkPlan.Ready)

        return (plan as TextChunks.ChunkPlan.Ready).chunks
    }

    private val mixed = ("ab" + family + "\u0628\u064E\u0628\u064E" + flag + flag +
        "x\r\ny" + thumbs + "\uD83D\uDE00").repeat(3)

    @Test
    fun emptyTextGivesNoChunks() {
        assertTrue(split("").isEmpty())
    }

    @Test
    fun joiningChunksGivesTheOriginalText() {
        for (target in listOf(2, 3, 5, 7, 10, 30)) {
            assertEquals("target $target", mixed, split(mixed, target).joinToString(""))
        }
    }

    @Test
    fun everyChunkEndsOnAClusterBoundary() {
        for (target in listOf(2, 3, 5, 7, 10, 30)) {
            var offset = 0

            for (chunk in split(mixed, target)) {
                assertTrue(chunk.isNotEmpty())
                offset += chunk.length
                assertTrue("target $target offset $offset", UnicodeText.isBoundary(mixed, offset))
            }
        }
    }

    @Test
    fun surrogatePairAtTheLimitIsKeptTogether() {
        val text = "a".repeat(29_999) + "\uD83D\uDE00" + "b".repeat(10)
        val chunks = split(text)

        assertEquals(29_999, chunks[0].length)
        assertEquals(text, chunks.joinToString(""))
    }

    @Test
    fun clusterLargerThanTheChunkIsKeptWhole() {
        val chunks = split(family, 3)

        assertEquals(1, chunks.size)
        assertEquals(family, chunks[0])
    }

    @Test
    fun defaultChunkSizeBoundsLargeText() {
        val chunks = split("a".repeat(100_000))

        assertEquals(4, chunks.size)
        assertTrue(chunks.all { it.length <= TextChunks.DEFAULT_CHUNK })
    }

    @Test
    fun crlfIsNeverSplit() {
        val text = "a".repeat(9) + "\r\n" + "b".repeat(9)

        for (chunk in split(text, 10)) {
            assertTrue(!chunk.endsWith("\r") || chunk == text)
        }

        assertEquals(text, split(text, 10).joinToString(""))
    }

    @Test
    fun hugeClusterIsRefusedBeforeAnyChunkIsProduced() {
        val text = "a" + "\u064E".repeat(70_000)
        val plan = TextChunks.plan(text)

        assertEquals(TextChunks.ChunkPlan.ClusterTooLarge(0, 70_001), plan)
    }

    @Test
    fun clusterBelowTheCapIsKeptWholeEvenWhenLargerThanTheTarget() {
        val text = "a" + "\u064E".repeat(59_000)
        val plan = TextChunks.plan(text)

        assertTrue(plan is TextChunks.ChunkPlan.Ready)
        assertEquals(1, (plan as TextChunks.ChunkPlan.Ready).chunks.size)
    }

    @Test
    fun noChunkEverExceedsTheCap() {
        val text = ("x".repeat(40_000) + "\u0628" + "\u064E".repeat(50_000) + "y".repeat(70_000))
        val plan = TextChunks.plan(text)

        assertTrue(plan is TextChunks.ChunkPlan.Ready)

        val chunks = (plan as TextChunks.ChunkPlan.Ready).chunks

        assertTrue(chunks.all { it.length <= TextChunks.MAX_CHUNK })
        assertEquals(text, chunks.joinToString(""))
    }

    @Test
    fun customCapIsHonoured() {
        assertEquals(
            TextChunks.ChunkPlan.ClusterTooLarge(0, family.length),
            TextChunks.plan(family, 3, 5)
        )
        assertTrue(TextChunks.plan(family, 3, family.length) is TextChunks.ChunkPlan.Ready)
    }

    @Test
    fun longClusterBehindTheChunkEndDoesNotShrinkTheChunk() {
        // الحدّ الأقرب يبعد أكثر من 4096 وحدة للخلف: يجب ألا تنتج قطعة صغيرة.
        val text = "a".repeat(20_000) + "\u0628" + "\u064E".repeat(20_000)
        val chunks = split(text)

        assertEquals(listOf(20_000, 20_001), chunks.map { it.length })
    }

    private val ri = "\uD83C\uDDE6"

    @Test
    fun chunksNeverSplitAFlagEvenInVeryLongRuns() {
        val text = "\uD83C\uDDF8\uD83C\uDDE6".repeat(20_000)
        val chunks = split(text)
        var offset = 0

        for (chunk in chunks) {
            offset += chunk.length
            assertEquals("offset $offset", 0, offset % 4)
        }

        assertEquals(text, chunks.joinToString(""))
    }

    @Test
    fun oddRunAfterALetterKeepsParityRelativeToTheRun() {
        val text = "a" + ri.repeat(70_001)
        val chunks = split(text)
        var offset = 0

        for (chunk in chunks.dropLast(1)) {
            offset += chunk.length
            assertEquals("offset $offset", 0, (offset - 1) % 4)
        }

        assertEquals(text, chunks.joinToString(""))
    }

    @Test
    fun whitespaceHeavyTextRoundTripsExactlyThroughChunks() {
        val text = "    def f():\n\n        return 1\r\n\t\t  \n".repeat(5_000)

        assertEquals(text, split(text).joinToString(""))
    }
}
