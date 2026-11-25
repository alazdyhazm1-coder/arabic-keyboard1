package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.clip.ClipBodyFiles
import com.arabicsmart.keyboard.clip.ClipStreams
import com.arabicsmart.keyboard.clip.FileByteSource
import com.arabicsmart.keyboard.clip.SourceInputStream
import com.arabicsmart.keyboard.clip.Utf8
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ClipByteSourceTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val text = "\u0645\u0631\u062D\u0628\u0627 \uD83D\uDE00 line1\r\nline2\n"

    @Test
    fun bodyFilesOpenSourceReadsRangesWithoutLoadingTheText() {
        val files = ClipBodyFiles(tmp.newFolder("clips"))
        val name = files.newFinalName()
        files.commitTemp(files.writeTemp(text), name)

        val source = files.openSource(name)
        assertNotNull(source)

        source!!.use { s ->
            val bytes = text.toByteArray(Charsets.UTF_8)
            assertEquals(bytes.size.toLong(), s.length)

            val buf = ByteArray(5)
            val n = s.read(3L, buf, 0, 5)

            assertEquals(5, n)
            assertEquals(bytes.copyOfRange(3, 8).toList(), buf.toList())
            assertEquals(-1, s.read(bytes.size.toLong(), buf, 0, 5))
        }

        // مسار القراءة الكاملة للّصق (7.1) لم يتغير.
        assertEquals(text, files.readText(name))
    }

    @Test
    fun missingBodyHasNoSource() {
        val files = ClipBodyFiles(tmp.newFolder("clips2"))

        assertNull(files.openSource("nope.txt"))
    }

    @Test
    fun fileByteSourceReadsAtArbitraryPositions() {
        val f = tmp.newFile("x.bin")
        f.writeBytes(byteArrayOf(1, 2, 3, 4, 5, 6))

        FileByteSource(f).use { s ->
            val buf = ByteArray(3)

            assertEquals(3, s.read(2L, buf, 0, 3))
            assertEquals(listOf<Byte>(3, 4, 5), buf.toList())
            assertEquals(3, s.read(0L, buf, 0, 3))
            assertEquals(listOf<Byte>(1, 2, 3), buf.toList())
        }
    }

    @Test
    fun sourceInputStreamAndCopyReproduceTheBytes() {
        val bytes = ByteArray(50_000) { (it * 31).toByte() }

        val viaStream = SourceInputStream(BytesSource(bytes, 777)).readBytes()
        assertTrue(bytes.contentEquals(viaStream))

        val out = ByteArrayOutputStream()
        assertTrue(ClipStreams.copy(BytesSource(bytes, 1234), out) { false })
        assertTrue(bytes.contentEquals(out.toByteArray()))
    }

    @Test
    fun copyStopsWhenCancelled() {
        val out = ByteArrayOutputStream()

        assertEquals(false, ClipStreams.copy(BytesSource(ByteArray(100)), out) { true })
        assertEquals(0, out.size())
    }

    @Test
    fun completePrefixTrimsIncompleteSequences() {
        val s = "a\u0645\uD83D\uDE00".toByteArray(Charsets.UTF_8) // 1 + 2 + 4 بايت

        assertEquals(7, Utf8.completePrefix(s, 7))
        assertEquals(3, Utf8.completePrefix(s, 6))
        assertEquals(3, Utf8.completePrefix(s, 4))
        assertEquals(3, Utf8.completePrefix(s, 3))
        assertEquals(1, Utf8.completePrefix(s, 2))
        assertEquals(1, Utf8.completePrefix(s, 1))
    }

    @Test
    fun byteBudgetIndexCountsUtf8Bytes() {
        val t = "a\u0645\uD83D\uDE00b"

        assertEquals(0, Utf8.charIndexForByteBudget(t, 0))
        assertEquals(1, Utf8.charIndexForByteBudget(t, 2))
        assertEquals(2, Utf8.charIndexForByteBudget(t, 3))
        assertEquals(2, Utf8.charIndexForByteBudget(t, 6))
        assertEquals(4, Utf8.charIndexForByteBudget(t, 7))
        assertEquals(5, Utf8.charIndexForByteBudget(t, 100))
    }
}
