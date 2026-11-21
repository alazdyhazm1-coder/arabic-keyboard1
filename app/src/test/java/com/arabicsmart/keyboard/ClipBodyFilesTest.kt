package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.clip.ClipBodyFiles
import com.arabicsmart.keyboard.clip.UnicodeText
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ClipBodyFilesTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun bodies(): Pair<ClipBodyFiles, File> {
        val root = tmp.newFolder("clips")
        return ClipBodyFiles(root) to root
    }

    private val text = "\u0645\u0631\u062D\u0628\u0627 \uD83D\uDE00 line1\r\nline2\n"

    @Test
    fun tempThenAtomicCommitThenReadGivesTheSameText() {
        val (files, root) = bodies()

        val temp = files.writeTemp(text)
        assertTrue(File(root, "tmp/$temp").isFile)

        val name = files.newFinalName()
        files.commitTemp(temp, name)

        assertFalse(File(root, "tmp/$temp").exists())
        assertTrue(File(root, "bodies/$name").isFile)
        assertEquals(text, files.readText(name))
    }

    @Test
    fun missingBodyReadsAsNull() {
        val (files, _) = bodies()

        assertNull(files.readText("nope.txt"))
    }

    @Test
    fun listingMarksTempFilesSeparately() {
        val (files, _) = bodies()

        val temp = files.writeTemp("x")
        val name = files.newFinalName()
        files.commitTemp(files.writeTemp("y"), name)

        val listing = files.listFiles()
        assertNotNull(listing)

        assertTrue(listing!!.any { it.name == name && !it.temp })
        assertTrue(listing.any { it.name == temp && it.temp })
    }

    @Test
    fun extraBytesCountTempAndDraftsButNotBodies() {
        val (files, root) = bodies()

        files.commitTemp(files.writeTemp("12345"), files.newFinalName())
        files.writeTemp("abc")
        File(root, "drafts/d1.txt").writeText("xy")

        assertEquals(5L, files.extraBytes())
    }

    @Test
    fun deleteAllRemovesEverything() {
        val (files, root) = bodies()

        files.commitTemp(files.writeTemp("a"), files.newFinalName())
        files.writeTemp("b")
        File(root, "drafts/d1.txt").writeText("c")

        files.deleteAllFiles()

        assertEquals(0, files.listFiles()!!.size)
        assertEquals(0L, files.extraBytes())
    }

    @Test
    fun finalNamesAreUnique() {
        val (files, _) = bodies()
        val names = (1..50).map { files.newFinalName() }

        assertEquals(50, names.toSet().size)
    }

    @Test
    fun loneSurrogateAtTheEndIsEncodedAndCountedConsistently() {
        val (files, root) = bodies()

        for (sample in listOf("abc\uD83D", "\uDE00", "a\uD83Db", "\u0645\uD83D")) {
            val temp = files.writeTemp(sample)
            val size = File(root, "tmp/$temp").length()

            assertEquals(sample, UnicodeText.utf8Length(sample), size)

            val name = files.newFinalName()
            files.commitTemp(temp, name)

            // البديل المنفرد يُرمَّز "?" كما يفعل Java، فلا يضيع شيء من الباقي.
            assertEquals(sample.toByteArray(Charsets.UTF_8).toString(Charsets.UTF_8), files.readText(name))
        }
    }

    @Test
    fun arabicAndEmojiByteCountsMatchTheFileSize() {
        val (files, root) = bodies()
        val samples = listOf(
            "\u0645\u0631\u062D\u0628\u0627 \u0628\u064E",
            "\uD83D\uDE00\uD83D\uDC68\u200D\uD83D\uDC69",
            "line1\r\nline2\n"
        )

        for (sample in samples) {
            val temp = files.writeTemp(sample)

            assertEquals(UnicodeText.utf8Length(sample), File(root, "tmp/$temp").length())
        }
    }
}
