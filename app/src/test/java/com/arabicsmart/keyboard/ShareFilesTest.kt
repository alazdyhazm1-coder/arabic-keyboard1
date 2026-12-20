package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.clip.ClipPaths
import com.arabicsmart.keyboard.clip.OperationGate
import com.arabicsmart.keyboard.clip.PendingShareFileOwnership
import com.arabicsmart.keyboard.clip.ShareFiles
import java.io.File
import java.io.IOException
import java.util.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ShareFilesTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val hour = 60L * 60L * 1000L
    private val now = 1_800_000_000_000L

    private fun shareDir(): File = File(tmp.root, "cache/share")

    private fun files(clock: () -> Long = { now }) = ShareFiles(shareDir(), clock)

    @Test
    fun copyIsByteIdenticalToTheOriginal() {
        val random = Random(7)
        val original = ByteArray(300_000)
        random.nextBytes(original)

        val file = files().createFrom(BytesSource(original, 1000))

        assertTrue(file != null)
        assertTrue(original.contentEquals(file!!.readBytes()))
    }

    @Test
    fun textBytesAreNotNormalized() {
        val text = "\u0645\u0631\u062D\u0628\u0627\r\n\uD83D\uDE00\r\u0628\u064E\n"
        val original = text.toByteArray(Charsets.UTF_8)

        val file = files().createFrom(BytesSource(original))!!

        assertEquals(text, String(file.readBytes(), Charsets.UTF_8))
        assertEquals(original.size.toLong(), file.length())
    }

    @Test
    fun fileNameIsRandomUuidAndLivesInsideShareDir() {
        val share = files()
        val a = share.createFrom(BytesSource("a".toByteArray()))!!
        val b = share.createFrom(BytesSource("a".toByteArray()))!!

        val uuid = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\\.txt")

        assertTrue(uuid.matches(a.name))
        assertTrue(uuid.matches(b.name))
        assertNotEquals(a.name, b.name)
        assertEquals(shareDir().canonicalFile, a.parentFile!!.canonicalFile)
        assertTrue(ClipPaths.isInside(shareDir(), a))
    }

    @Test
    fun cancelledCopyLeavesNoFile() {
        val result = files().createFrom(BytesSource("abc".toByteArray())) { true }

        assertNull(result)
        assertEquals(0, shareDir().listFiles()!!.size)
    }


    @Test
    fun operationGateCancellationDuringLongCopyDeletesThePartialShareFile() {
        val share = files()
        val gate = OperationGate()
        val ticket = gate.begin()
        var cancellationChecks = 0
        val source = BytesSource(ByteArray(128 * 1024) { 7 }, maxChunk = 1024)

        val result = share.createFrom(source) {
            cancellationChecks++
            if (cancellationChecks == 2) gate.cancelAll()
            ticket.token.isCancelled
        }

        assertNull(result)
        assertTrue(source.reads > 0)
        assertTrue(ticket.token.isCancelled)
        assertEquals(0, shareDir().listFiles()!!.size)
    }

    @Test
    fun failingSourceLeavesNoFileAndReportsError() {
        try {
            files().createFrom(FailingSource(10L))
            fail("expected IOException")
        } catch (e: IOException) {
            // المتوقع.
        }

        assertEquals(0, shareDir().listFiles()!!.size)
    }

    @Test
    fun cleanupDeletesOnlyFilesOlderThan24Hours() {
        val dir = shareDir()
        dir.mkdirs()

        val old = File(dir, "old.txt").also { it.writeText("x"); it.setLastModified(now - 25 * hour) }
        val justOver = File(dir, "justover.txt").also {
            it.writeText("x")
            it.setLastModified(now - 24 * hour - 2000)
        }
        val exactly = File(dir, "exactly.txt").also { it.writeText("x"); it.setLastModified(now - 24 * hour) }
        val recent = File(dir, "recent.txt").also { it.writeText("x"); it.setLastModified(now - 23 * hour) }
        val fresh = File(dir, "fresh.txt").also { it.writeText("x"); it.setLastModified(now) }
        val subDir = File(dir, "nested").also { it.mkdirs(); it.setLastModified(now - 48 * hour) }

        val deleted = files().cleanup()

        assertEquals(2, deleted)
        assertFalse(old.exists())
        assertFalse(justOver.exists())
        assertTrue(exactly.exists())
        assertTrue(recent.exists())
        assertTrue(fresh.exists())
        assertTrue(subDir.isDirectory)
    }

    @Test
    fun vaultLockDiscardsOnlyUnlaunchedOwnedFiles() {
        val dir = shareDir()
        dir.mkdirs()
        val pendingFile = File(dir, "pending.txt").also { it.writeText("not handed off") }
        val launchedFile = File(dir, "launched.txt").also { it.writeText("handed off") }
        val unrelatedFile = File(dir, "unrelated.txt").also { it.writeText("not owned") }
        val ownership = PendingShareFileOwnership()

        ownership.track(pendingFile)
        ownership.track(launchedFile)
        ownership.markLaunched(launchedFile)

        val discarded = ownership.drainForDiscard()
        assertEquals(listOf(pendingFile), discarded)
        assertTrue(discarded.single().delete())

        assertFalse(pendingFile.exists())
        assertTrue(launchedFile.exists())
        assertTrue(unrelatedFile.exists())
        assertTrue(ownership.drainForDiscard().isEmpty())
    }

    @Test
    fun explicitDiscardCannotDeleteAFileAlreadyHandedOff() {
        val dir = shareDir()
        dir.mkdirs()
        val launchedFile = File(dir, "launched.txt").also { it.writeText("recipient owns this") }
        val ownership = PendingShareFileOwnership()

        ownership.track(launchedFile)
        ownership.markLaunched(launchedFile)

        assertFalse(ownership.takeForDiscard(launchedFile))
        assertTrue(launchedFile.exists())
        assertTrue(ownership.drainForDiscard().isEmpty())
    }


    @Test
    fun coldStartCleanupRemovesLeftoversFromThePreviousProcess() {
        val dir = shareDir()
        dir.mkdirs()
        val first = File(dir, "first.txt").also { it.writeText("previous session one") }
        val second = File(dir, "second.txt").also { it.writeText("previous session two") }
        val nested = File(dir, "nested").also { it.mkdirs() }

        assertEquals(2, files().deleteAll())
        assertFalse(first.exists())
        assertFalse(second.exists())
        assertTrue(nested.isDirectory)
    }

    @Test
    fun cleanupRightAfterCreationKeepsTheFile() {
        val clockNow = System.currentTimeMillis()
        val share = ShareFiles(shareDir()) { clockNow }
        val file = share.createFrom(BytesSource("keep".toByteArray()))!!

        assertEquals(0, share.cleanup())
        assertTrue(file.exists())
    }

    @Test
    fun cleanupWithMissingDirectoryIsHarmless() {
        assertEquals(0, files().cleanup())
    }
}
