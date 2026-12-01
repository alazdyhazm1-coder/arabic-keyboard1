package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.clip.ClipByteSource
import com.arabicsmart.keyboard.clip.ClipPreview
import com.arabicsmart.keyboard.clip.UnicodeText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private class TailBytesSource(private val data: ByteArray) : ClipByteSource {
    /** مجموع البايتات المسلَّمة فعليًا عبر read (لا حدّ الموضع). */
    var totalBytesRead = 0L
    var readCalls = 0
    override val length: Long = data.size.toLong()

    override fun read(position: Long, buffer: ByteArray, offset: Int, count: Int): Int {
        if (position >= data.size) return -1
        val n = minOf(count, data.size - position.toInt())
        System.arraycopy(data, position.toInt(), buffer, offset, n)
        totalBytesRead += n
        readCalls++
        return n
    }

    override fun close() {}
}

class ClipPreviewTailTest {

    private fun tail(text: String) = ClipPreview.tailFromSource(TailBytesSource(text.toByteArray(Charsets.UTF_8)))
    private fun clusters(s: String): Int {
        var n = 0
        var i = 0
        while (i < s.length) {
            i = UnicodeText.nextBoundaryAfter(s, i)
            n++
        }
        return n
    }

    @Test
    fun shortTextNeedsNoTail() {
        assertTrue(ClipPreview.previewCoversAll(5, "hello"))
        assertEquals("", ClipPreview.tailForStore("hello", 5, UnicodeText.preview("hello")))
    }

    @Test
    fun longTextKeepsLast64Clusters() {
        val text = "ا".repeat(500) + "END"
        val t = ClipPreview.tailForStore(text, 503, UnicodeText.preview(text))

        assertEquals(64, clusters(t))
        assertTrue(t.endsWith("END"))
    }

    @Test
    fun tailFromSourceMatchesInMemoryTailForLongText() {
        val text = (1..400).joinToString(" ") { "كلمة$it" } + " النهاية"
        val expected = ClipPreview.tailForStore(text, text.codePointCount(0, text.length), UnicodeText.preview(text))

        assertEquals(expected, tail(text))
    }

    @Test
    fun tailReadsOnlyNearTheEndNotWholeBody() {
        val text = "x".repeat(200_000)
        val src = TailBytesSource(text.toByteArray())

        assertEquals(64, ClipPreview.tailFromSource(src).length)
        assertTrue(src.readCalls > 0)
        // نافذة أولى 1KB تكفي لنص ASCII: القراءة الفعلية محدودة بعيدًا عن 200KB.
        assertTrue("read=" + src.totalBytesRead, src.totalBytesRead <= 4096L)
    }

    @Test
    fun windowGrowsBoundedWhenTailNeedsMoreBytes() {
        // 100 ألف مجموعة من 4 بايتات: النافذة الأولى 1KB (256 مجموعة) تكفي 64+8.
        val text = "\uD83D\uDE00".repeat(100_000)
        val src = TailBytesSource(text.toByteArray(Charsets.UTF_8))

        val t = ClipPreview.tailFromSource(src)

        assertEquals(64, t.codePointCount(0, t.length))
        assertTrue("read=" + src.totalBytesRead, src.totalBytesRead <= 64L * 1024L)
    }

    @Test
    fun hugeSingleClusterIsBoundedNeverReadsWholeFile() {
        val text = "a" + "\u0301".repeat(500_000)
        val src = TailBytesSource(text.toByteArray(Charsets.UTF_8))

        ClipPreview.tailFromSource(src)

        // سقف النافذة 64KB، وقد تُقرأ نوافذ متتالية 1+4+16+64KB على الأكثر.
        assertTrue("read=" + src.totalBytesRead, src.totalBytesRead <= 90L * 1024L)
    }

    @Test
    fun doesNotSplitMultiByteOrCombinedClusters() {
        val family = "\uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67"
        val flag = "\uD83C\uDDF8\uD83C\uDDE6"
        val arabic = "بَ"
        val text = "a".repeat(3000) + family.repeat(10) + flag.repeat(10) + arabic.repeat(20)
        val t = tail(text)

        assertEquals(64, clusters(t))
        assertFalse(Character.isLowSurrogate(t[0]))
        assertTrue(t.length <= text.length)
        assertTrue(text.endsWith(t))
    }

    @Test
    fun fourByteCharactersAtWindowEdgeStayWhole() {
        val text = "\uD83D\uDE00".repeat(3000)
        val t = tail(text)

        assertTrue(text.endsWith(t))
        assertEquals(64, t.codePointCount(0, t.length))
    }

    @Test
    fun corruptBytesGiveFinalEmptyResult() {
        val bytes = ByteArray(5000) { 0x61 }
        bytes[bytes.size - 3] = 0xFF.toByte()

        assertEquals("", ClipPreview.tailFromSource(TailBytesSource(bytes)))
    }

    @Test
    fun emptyFileGivesEmpty() {
        assertEquals("", ClipPreview.tailFromSource(TailBytesSource(ByteArray(0))))
    }

    @Test
    fun mixedDirectionTextTailIsSuffix() {
        val text = "Hello مرحبا ".repeat(200) + "world عالم"
        val t = tail(text)

        assertTrue(text.endsWith(t))
        assertEquals(64, clusters(t))
    }
}
