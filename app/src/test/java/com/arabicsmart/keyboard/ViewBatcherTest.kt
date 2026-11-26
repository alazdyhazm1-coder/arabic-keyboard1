package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.clip.ClipLineIndex
import com.arabicsmart.keyboard.clip.ClipLineIndexer
import com.arabicsmart.keyboard.clip.IndexResult
import com.arabicsmart.keyboard.clip.PlanResult
import com.arabicsmart.keyboard.clip.UnicodeText
import com.arabicsmart.keyboard.clip.ViewBatch
import com.arabicsmart.keyboard.clip.ViewBatcher
import com.arabicsmart.keyboard.clip.ViewText
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ViewBatcherTest {

    private class Fixture(val bytes: ByteArray, chunk: Int = Int.MAX_VALUE) {
        val source = BytesSource(bytes, chunk)
        val index: ClipLineIndex

        init {
            val result = ClipLineIndexer.build(source)
            assertTrue(result is IndexResult.Built)
            index = (result as IndexResult.Built).index
        }

        fun raw(batch: ViewBatch): String =
            String(bytes, batch.start.toInt(), (batch.end - batch.start).toInt(), Charsets.UTF_8)

        fun plan(start: Long, cap: Long = index.length): ViewBatch {
            val result = ViewBatcher.plan(source, index, start, cap)
            assertTrue(result is PlanResult.Ok)
            return (result as PlanResult.Ok).batch
        }

        fun all(): List<ViewBatch> {
            val out = ArrayList<ViewBatch>()
            var start = 0L

            while (true) {
                val batch = plan(start)
                out.add(batch)

                if (batch.end >= index.length) {
                    break
                }

                assertTrue("progress", batch.end > start)
                start = batch.end
            }

            return out
        }
    }

    private fun fixture(text: String) = Fixture(text.toByteArray(Charsets.UTF_8))

    private fun assertTilesWholeFile(f: Fixture, batches: List<ViewBatch>) {
        var expected = 0L
        val sb = StringBuilder()

        for (b in batches) {
            assertEquals(expected, b.start)
            assertTrue(b.oversizeCluster || b.byteSize <= 65_536L)
            expected = b.end
            sb.append(f.raw(b))
        }

        assertEquals(f.index.length, expected)
        assertEquals(String(f.bytes, Charsets.UTF_8), sb.toString())
    }

    @Test
    fun fortyLinesPerBatch() {
        val f = fixture((1..100).joinToString("\n") { "line$it" })
        val batches = f.all()

        assertEquals(3, batches.size)
        assertEquals(1, batches[0].firstLine)
        assertEquals(40, batches[0].lastLine)
        assertEquals(41, batches[1].firstLine)
        assertEquals(80, batches[1].lastLine)
        assertEquals(81, batches[2].firstLine)
        assertEquals(100, batches[2].lastLine)

        for (b in batches) {
            assertFalse(b.startsMidLine)
            assertFalse(b.endsMidLine)
        }

        assertTilesWholeFile(f, batches)
    }

    @Test
    fun fewerThanFortyLinesIsOneBatch() {
        val f = fixture("a\nb\nc")
        val batches = f.all()

        assertEquals(1, batches.size)
        assertEquals(1, batches[0].firstLine)
        assertEquals(3, batches[0].lastLine)
    }

    @Test
    fun sixtyFourKiBReachedBeforeFortyLines() {
        val line = "a".repeat(10_000)
        val f = fixture((1..10).joinToString("\n") { line })
        val batches = f.all()

        assertEquals(65_536L, batches[0].byteSize)
        assertTrue(batches[0].endsMidLine)
        assertFalse(batches[0].startsMidLine)
        assertTrue(batches[1].startsMidLine)
        assertTilesWholeFile(f, batches)
    }

    @Test
    fun fortyLinesReachedBeforeSixtyFourKiB() {
        val f = fixture((1..100).joinToString("\n") { "x".repeat(100) })
        val batches = f.all()

        assertEquals(40, batches[0].lastLine)
        assertTrue(batches[0].byteSize < 65_536L)
        assertTilesWholeFile(f, batches)
    }

    @Test
    fun exactSixtyFourKiBIsOneBatchAndOneByteMoreIsTwo() {
        val exact = fixture("a".repeat(65_536)).all()
        assertEquals(1, exact.size)
        assertEquals(65_536L, exact[0].byteSize)

        val f = fixture("a".repeat(65_537))
        val over = f.all()

        assertEquals(2, over.size)
        assertEquals(65_536L, over[0].byteSize)
        assertEquals(1L, over[1].byteSize)
        assertTilesWholeFile(f, over)
    }

    @Test
    fun longMultiByteLineSplitsWithoutLossOrDuplication() {
        val f = fixture("\u0645".repeat(100_000))
        val batches = f.all()

        assertTrue(batches.size >= 4)

        for (b in batches) {
            assertTrue(b.byteSize % 2L == 0L)
            val text = ViewBatcher.readText(f.source, b)
            assertTrue(text != null)
        }

        assertTilesWholeFile(f, batches)
    }

    @Test
    fun arabicWithDiacriticsAndMixedTextNeverLosesCharacters() {
        val unit = "\u0628\u064E\u0627 abc \u0645\u0651\u064E\u0631 "
        val f = fixture(unit.repeat(20_000))

        assertTilesWholeFile(f, f.all())
    }

    @Test
    fun cutNeverSplitsCombiningMarkFromBase() {
        // 'e' يبدأ عند 65,535 وعلامته المركبة (بايتان) بعد حدّ 65,536 مباشرة.
        val f = fixture("a".repeat(65_535) + "e\u0301" + "z")
        val batches = f.all()

        assertEquals(65_535L, batches[0].byteSize)
        assertTrue(f.raw(batches[1]).startsWith("e\u0301"))
        assertTilesWholeFile(f, batches)
    }

    @Test
    fun cutNeverSplitsZwjFamily() {
        val family = "\uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67"
        val f = fixture("a".repeat(65_531) + family + "z")
        val batches = f.all()

        assertEquals(65_531L, batches[0].byteSize)
        assertTrue(f.raw(batches[1]).startsWith(family))
        assertTilesWholeFile(f, batches)
    }

    @Test
    fun cutNeverSplitsFlag() {
        val flag = "\uD83C\uDDF8\uD83C\uDDE6"
        val f = fixture("a".repeat(65_532) + flag + "z")
        val batches = f.all()

        assertEquals(65_532L, batches[0].byteSize)
        assertTrue(f.raw(batches[1]).startsWith(flag))
        assertTilesWholeFile(f, batches)
    }

    @Test
    fun cutNeverSplitsSurrogatePairOrSkinTone() {
        val emoji = "\uD83D\uDC4D\uD83C\uDFFD"
        val f = fixture("a".repeat(65_533) + emoji + "z")
        val batches = f.all()

        assertTrue(f.raw(batches[1]).startsWith(emoji))

        for (b in batches) {
            val text = f.raw(b)

            if (text.isNotEmpty()) {
                assertFalse(Character.isLowSurrogate(text[0]))
                assertFalse(Character.isHighSurrogate(text[text.length - 1]))
            }
        }

        assertTilesWholeFile(f, batches)
    }

    @Test
    fun oversizeClusterIsMarkedAndNotSplit() {
        // x | a + 40,000 علامة (80,000 بايت) | yz
        val f = fixture("xa" + "\u0301".repeat(40_000) + "yz")
        val batches = f.all()

        assertEquals(3, batches.size)
        assertFalse(batches[0].oversizeCluster)
        assertEquals("x", f.raw(batches[0]))

        assertTrue(batches[1].oversizeCluster)
        assertEquals(1L, batches[1].start)
        assertEquals(80_002L, batches[1].end)

        assertFalse(batches[2].oversizeCluster)
        assertEquals("yz", f.raw(batches[2]))

        assertTilesWholeFile(f, batches)
    }

    @Test
    fun oversizeClusterAtStartOfFile() {
        val f = fixture("a" + "\u0301".repeat(40_000))
        val batches = f.all()

        assertEquals(1, batches.size)
        assertTrue(batches[0].oversizeCluster)
        assertEquals(f.index.length, batches[0].end)
    }

    @Test
    fun clusterThatFitsIsShownWhole() {
        val f = fixture("a" + "\u0301".repeat(20_000) + "b")
        val batches = f.all()

        assertEquals(1, batches.size)
        assertFalse(batches[0].oversizeCluster)
    }

    @Test
    fun oversizeMarkConstantIsTheAgreedMark() {
        assertEquals("[\u2026]", UnicodeText.OVERSIZED_MARK)
    }

    @Test
    fun gotoLineStartsAtThatLine() {
        val f = fixture((1..200).joinToString("\n") { "line$it" })
        val batch = f.plan(f.index.lineStart(50))

        assertEquals(51, batch.firstLine)
        assertFalse(batch.startsMidLine)
        assertEquals(90, batch.lastLine)
    }

    @Test
    fun gotoLongLineStartsAtLineThenSplitsIt() {
        val f = fixture("short\n" + "b".repeat(150_000) + "\nend")
        val batch = f.plan(f.index.lineStart(1))

        assertEquals(2, batch.firstLine)
        assertFalse(batch.startsMidLine)
        assertEquals(65_536L, batch.byteSize)
        assertTrue(batch.endsMidLine)
    }

    @Test
    fun previousBatchEndsExactlyAtCurrentStart() {
        val f = fixture((1..200).joinToString("\n") { "line$it" })
        val forward = f.all()

        for (i in 1 until forward.size) {
            val result = ViewBatcher.planPrevious(f.source, f.index, forward[i].start)
            assertTrue(result is PlanResult.Ok)

            val prev = (result as PlanResult.Ok).batch
            assertEquals(forward[i].start, prev.end)
            assertEquals(forward[i - 1].start, prev.start)
        }
    }

    @Test
    fun previousBatchInsideLongLineEndsAtCurrentStart() {
        val f = fixture("m".repeat(200_000))
        val forward = f.all()

        for (i in 1 until forward.size) {
            val result = ViewBatcher.planPrevious(f.source, f.index, forward[i].start)
            val prev = (result as PlanResult.Ok).batch

            assertEquals(forward[i].start, prev.end)
            assertTrue(prev.byteSize <= 65_536L)
        }
    }

    @Test
    fun emptyFileAndEndOffsetGiveEmptyBatch() {
        val empty = fixture("")
        val batch = empty.plan(0L)

        assertEquals(0L, batch.byteSize)
        assertEquals(1, empty.all().size)

        val f = fixture("a\n")
        val atEnd = f.plan(f.index.length)

        assertEquals(0L, atEnd.byteSize)
        assertEquals(2, atEnd.firstLine)
    }

    @Test
    fun fileContentIsNeverModifiedByPlanning() {
        val text = "xa" + "\u0301".repeat(40_000) + "yz\r\nq"
        val f = fixture(text)
        val before = f.bytes.copyOf()

        f.all()

        assertTrue(before.contentEquals(f.bytes))
    }

    @Test
    fun cancelledPlanningReturnsCancelled() {
        val f = fixture("a".repeat(100_000))
        val result = ViewBatcher.plan(f.source, f.index, 0L, f.index.length) { true }

        assertTrue(result is PlanResult.Cancelled)
    }

    @Test
    fun invalidUtf8IsReportedNotMangled() {
        val bytes = ByteArray(70_000) { 'a'.code.toByte() }
        bytes[100] = 0xFF.toByte()

        val f = Fixture(bytes)
        val result = ViewBatcher.plan(f.source, f.index, 0L)

        assertTrue(result is PlanResult.Unreadable)

        val small = Fixture(byteArrayOf(0x61, 0xFF.toByte(), 0x62))
        val batch = small.plan(0L)

        try {
            ViewBatcher.readText(small.source, batch)
            fail("expected IOException")
        } catch (e: IOException) {
            // المتوقع.
        }
    }

    // ---- R2: قراءات جزئية داخل findClusterEnd ----

    private val partialChunks = listOf(1, 2, 3, 7, Int.MAX_VALUE)

    // (علامة مركبة، عدد التكرار) بأحجام UTF-8 مختلفة: 2 و3 و4 بايتات، وتشكيل عربي.
    private val clusterMarks = listOf(
        Pair("\u0301", 40_000),
        Pair("\u064E", 40_000),
        Pair("\u0E31", 30_000),
        Pair("\uD834\uDD67", 25_000)
    )

    @Test
    fun oversizeClusterEndIsExactWhateverTheSourceReturnsPerRead() {
        for (chunk in partialChunks) {
            for ((mark, count) in clusterMarks) {
                for (pad in 0..1) {
                    val text = "p".repeat(pad) + "a" + mark.repeat(count) + "yz"
                    val f = Fixture(text.toByteArray(Charsets.UTF_8), chunk)
                    val batches = f.all()
                    val big = batches.filter { it.oversizeCluster }
                    val label = "chunk=" + chunk + " mark=" + mark.length + " pad=" + pad

                    assertEquals(label, 1, big.size)
                    assertTrue(label, f.raw(big[0]).startsWith("a"))
                    assertTrue(label, f.raw(big[0]).endsWith(mark))
                    assertEquals(label, "yz", f.raw(batches[batches.size - 1]))
                    // لا بايت مُسقَط ولا مكرر: النهاية عند 'y' تمامًا.
                    assertEquals(label, f.index.length - 2, big[0].end)
                    assertTilesWholeFile(f, batches)
                }
            }
        }
    }

    @Test
    fun oversizeClusterEndingAtEndOfFileWithPartialReads() {
        for (chunk in partialChunks) {
            val text = "a" + "\u0E31".repeat(30_000)
            val f = Fixture(text.toByteArray(Charsets.UTF_8), chunk)
            val batches = f.all()

            assertEquals(1, batches.size)
            assertTrue(batches[0].oversizeCluster)
            assertEquals(f.index.length, batches[0].end)
        }
    }

    @Test
    fun genuinelyCorruptUtf8InsideTheClusterIsStillRejected() {
        for (chunk in listOf(1, 3, Int.MAX_VALUE)) {
            val bytes = ("a" + "\u0301".repeat(40_000)).toByteArray(Charsets.UTF_8)
            bytes[70_001] = 0xFF.toByte()

            val f = Fixture(bytes, chunk)
            val result = ViewBatcher.plan(f.source, f.index, 0L)

            assertTrue("chunk=" + chunk, result is PlanResult.Unreadable)
        }
    }

    @Test
    fun truncatedSequenceAtEndOfFileIsRejectedOnlyAfterWaitingForMoreBytes() {
        val body = ("a" + "\u0301".repeat(40_000)).toByteArray(Charsets.UTF_8)
        val bytes = body + byteArrayOf(0xE0.toByte())

        for (chunk in listOf(1, 2, Int.MAX_VALUE)) {
            val f = Fixture(bytes, chunk)

            assertTrue(ViewBatcher.plan(f.source, f.index, 0L) is PlanResult.Unreadable)
        }
    }

    @Test
    fun partialReadsDoNotChangeOrdinaryBatching() {
        val text = "\u0645".repeat(100_000)
        val reference = fixture(text).all()

        for (chunk in listOf(1, 3, 7)) {
            val f = Fixture(text.toByteArray(Charsets.UTF_8), chunk)
            val batches = f.all()

            assertEquals(reference.size, batches.size)

            for (i in batches.indices) {
                assertEquals(reference[i].start, batches[i].start)
                assertEquals(reference[i].end, batches[i].end)
            }
        }
    }

    @Test
    fun displayTextKeepsOffsetsAndOnlyChangesLoneCr() {
        val original = "a\rb\r\nc\r"
        val shown = ViewText.toDisplay(original)

        assertEquals(original.length, shown.length)
        assertEquals("a\nb\r\nc\n", shown)
        assertEquals("plain", ViewText.toDisplay("plain"))
    }
}
