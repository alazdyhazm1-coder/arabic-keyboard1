package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.clip.ClipDraftStore
import com.arabicsmart.keyboard.clip.EditSnapshot
import java.io.File
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ClipDraftStoreTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun dir() = File(tmp.root, "drafts")

    private fun store() = ClipDraftStore(dir())

    private fun snap(
        id: Long = 7L,
        original: String = "original",
        current: String = "current",
        start: Int = 2,
        end: Int = 4,
        firstTap: Boolean = true
    ) = EditSnapshot(id, original, current, start, end, firstTap)

    private fun valid(result: ClipDraftStore.ReadResult): EditSnapshot {
        assertTrue(result is ClipDraftStore.ReadResult.Valid)
        return (result as ClipDraftStore.ReadResult.Valid).draft
    }

    @Test
    fun roundTripKeepsEveryFieldVerbatim() {
        val s = store()
        val original = "  \u0645\u0631\u062D\u0628\u0627\r\n\uD83D\uDE00 \n"
        val current = "\u0628\u064E\u0627 mixed {code}\n\t  tail  "

        s.write(snap(original = original, current = current, start = 3, end = 9, firstTap = false))

        val read = valid(s.read(7L))

        assertEquals(7L, read.clipId)
        assertEquals(original, read.original)
        assertEquals(current, read.current)
        assertEquals(3, read.selStart)
        assertEquals(9, read.selEnd)
        assertFalse(read.firstTapDone)
    }

    @Test
    fun largeTextIsNotLimitedByBundleSize() {
        val big = "\u0645x\uD83D\uDE00".repeat(300_000) // 900,000 code points; UTF-8 payload remains above 2 MB

        store().write(snap(original = "o", current = big, start = 0, end = 0))

        val read = valid(store().read(7L))

        assertEquals(big.length, read.current.length)
        assertTrue(read.current == big)
    }

    @Test
    fun overwriteReplacesAtomicallyAndLeavesNoTempFile() {
        val s = store()

        s.write(snap(current = "first"))
        s.write(snap(current = "second"))

        assertEquals("second", valid(s.read(7L)).current)
        assertEquals(listOf("draft_7.bin"), dir().list()!!.toList())
    }

    @Test
    fun legacySourcesListPublishedBinBeforeTmpRegardlessOfModificationTime() {
        val s = store()
        s.write(snap(id = 27L, original = "bin original", current = "bin current"))
        val bin = File(dir(), "draft_27.bin")
        val tmpFile = File(dir(), "draft_27.tmp")
        bin.copyTo(tmpFile, overwrite = true)

        assertTrue(bin.setLastModified(1_000L))
        assertTrue(tmpFile.setLastModified(System.currentTimeMillis()))

        val sources = s.listLegacySources()
        assertEquals(2, sources.size)
        assertEquals(listOf(true, false), sources.map { it.isPublished })
        assertEquals(listOf("draft_27.bin", "draft_27.tmp"), sources.map { it.file.name })
        assertEquals("bin current", valid(s.readFile(sources[0].file, 27L)).current)
        assertEquals("bin current", valid(s.readFile(sources[1].file, 27L)).current)
    }

    @Test
    fun validTmpIsAvailableAsTheOnlyLegacyRecoveryCandidate() {
        val s = store()
        s.write(snap(id = 28L, original = "tmp original", current = "tmp only"))
        val bin = File(dir(), "draft_28.bin")
        val tmpFile = File(dir(), "draft_28.tmp")
        bin.copyTo(tmpFile, overwrite = true)
        assertTrue(bin.delete())

        val sources = s.listLegacySources()
        assertEquals(1, sources.size)
        assertFalse(sources.single().isPublished)
        assertEquals("draft_28.tmp", sources.single().file.name)
        assertEquals("tmp only", valid(s.readFile(sources.single().file, 28L)).current)
    }

    @Test
    fun rejectsLegacySourceOutsideDraftDirectoryOrWithDifferentId() {
        val s = store()
        val outside = File(tmp.root, "draft_7.bin")
        outside.writeText("not managed")
        assertFalse(s.deleteSource(outside, 7L))

        assertTrue(dir().mkdirs())
        val wrongId = File(dir(), "draft_8.tmp")
        wrongId.writeText("not managed")
        assertFalse(s.deleteSource(wrongId, 7L))
        assertTrue(wrongId.exists())
    }

    @Test
    fun missingDraftIsReportedAsMissing() {
        assertTrue(store().read(1L) is ClipDraftStore.ReadResult.Missing)
    }

    @Test
    fun draftOfAnotherItemIsNeverReturned() {
        val s = store()
        s.write(snap(id = 5L, current = "five"))

        // نسخة ملف العنصر 5 باسم ملف العنصر 6: المعرّف الداخلي لا يطابق.
        File(dir(), "draft_5.bin").copyTo(File(dir(), "draft_6.bin"))

        assertTrue(s.read(6L) is ClipDraftStore.ReadResult.Invalid)
        assertEquals("five", valid(s.read(5L)).current)
    }

    @Test
    fun corruptFilesAreInvalidNotCrashes() {
        val s = store()
        s.write(snap())

        val file = File(dir(), "draft_7.bin")
        val good = file.readBytes()

        // مبتورة.
        file.writeBytes(good.copyOf(good.size - 3))
        assertTrue(s.read(7L) is ClipDraftStore.ReadResult.Invalid)

        // زائدة.
        file.writeBytes(good + byteArrayOf(1, 2))
        assertTrue(s.read(7L) is ClipDraftStore.ReadResult.Invalid)

        // علامة خاطئة.
        file.writeBytes("NOTADRAFT\n7\n0\n0\n0\n0\n0\n".toByteArray())
        assertTrue(s.read(7L) is ClipDraftStore.ReadResult.Invalid)

        // رأس ناقص.
        file.writeBytes("ASKDRAFT1\n7\n".toByteArray())
        assertTrue(s.read(7L) is ClipDraftStore.ReadResult.Invalid)

        // UTF-8 تالف.
        val header = "ASKDRAFT1\n7\n0\n0\n0\n1\n0\n".toByteArray()
        file.writeBytes(header + byteArrayOf(0xFF.toByte()))
        assertTrue(s.read(7L) is ClipDraftStore.ReadResult.Invalid)

        // فارغة.
        file.writeBytes(ByteArray(0))
        assertTrue(s.read(7L) is ClipDraftStore.ReadResult.Invalid)
    }

    @Test
    fun deleteRemovesTheDraftAndIsHarmlessWhenMissing() {
        val s = store()
        s.write(snap())

        s.delete(7L)
        assertTrue(s.read(7L) is ClipDraftStore.ReadResult.Missing)

        s.delete(7L)
        s.delete(12345L)
    }

    @Test
    fun draftsOfDifferentItemsAreIndependent() {
        val s = store()
        s.write(snap(id = 1L, current = "one", start = 0, end = 3))
        s.write(snap(id = 2L, current = "two", start = 0, end = 3))

        s.delete(1L)

        assertTrue(s.read(1L) is ClipDraftStore.ReadResult.Missing)
        assertEquals("two", valid(s.read(2L)).current)
    }

    @Test
    fun writeFailureReportsErrorAndLeavesTheOldDraftIntact() {
        val s = store()
        s.write(snap(current = "old draft"))

        // يُحوَّل ملف المسودة المؤقت إلى مجلد كي تفشل الكتابة.
        val temp = File(dir(), "draft_7.tmp")
        assertTrue(temp.mkdirs())

        try {
            s.write(snap(current = "new draft"))
            fail("expected IOException")
        } catch (e: IOException) {
            // المتوقع.
        }

        assertEquals("old draft", valid(s.read(7L)).current)
    }
}
