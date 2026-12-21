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
    private fun stagingDir(): File = File(shareDir(), ShareFiles.STAGING_DIR_NAME)
    private fun outboundDir(): File = File(shareDir(), ShareFiles.OUTBOUND_DIR_NAME)

    private fun files(clock: () -> Long = { now }) = ShareFiles(shareDir(), clock)

    private fun assertNoFiles(directory: File) {
        assertTrue(directory.isDirectory)
        assertTrue(directory.listFiles().orEmpty().none { it.isFile })
    }

    @Test
    fun copyIsByteIdenticalAndPublishesOnlyInsideOutbound() {
        val random = Random(7)
        val original = ByteArray(300_000)
        random.nextBytes(original)

        val file = files().createFrom(BytesSource(original, 1000))

        assertTrue(file != null)
        assertTrue(original.contentEquals(file!!.readBytes()))
        assertEquals(outboundDir().canonicalFile, file.parentFile!!.canonicalFile)
        assertTrue(ClipPaths.isInside(outboundDir(), file))
        assertNoFiles(stagingDir())
    }

    @Test
    fun textBytesAreNotNormalized() {
        val text = "\u0645\u0631\u062D\u0628\u0627\r\n\uD83D\uDE00\r\u0628\u064E\n"
        val original = text.toByteArray(Charsets.UTF_8)

        val file = files().createFrom(BytesSource(original))!!

        assertTrue(original.contentEquals(file.readBytes()))
        assertEquals(text, String(file.readBytes(), Charsets.UTF_8))
        assertEquals(original.size.toLong(), file.length())
    }

    @Test
    fun finalFileNameIsRandomAndDoesNotExposeClipData() {
        val share = files()
        val a = share.createFrom(BytesSource("private-clip-123".toByteArray()))!!
        val b = share.createFrom(BytesSource("private-clip-123".toByteArray()))!!

        val uuid = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\\.txt")

        assertTrue(uuid.matches(a.name))
        assertTrue(uuid.matches(b.name))
        assertFalse(a.name.contains("private"))
        assertFalse(a.name.contains("123"))
        assertNotEquals(a.name, b.name)
        assertEquals(outboundDir().canonicalFile, a.parentFile!!.canonicalFile)
    }

    @Test
    fun cancelledCopyDeletesTheStagingFileAndReturnsNoShareFile() {
        val result = files().createFrom(BytesSource("abc".toByteArray())) { true }

        assertNull(result)
        assertNoFiles(stagingDir())
        assertNoFiles(outboundDir())
    }

    @Test
    fun operationGateCancellationDuringLongCopyDeletesThePartialStagingFile() {
        val share = files()
        val gate = OperationGate()
        val ticket = gate.begin()
        var cancellationChecks = 0
        val source = BytesSource(ByteArray(128 * 1024) { 7 }, maxChunk = 1024)

        val result = share.createFrom(source) {
            cancellationChecks++
            if (cancellationChecks == 3) gate.cancelAll()
            ticket.token.isCancelled
        }

        assertNull(result)
        assertTrue(source.reads > 0)
        assertTrue(ticket.token.isCancelled)
        assertNoFiles(stagingDir())
        assertNoFiles(outboundDir())
    }

    @Test
    fun failingSourceDeletesTheStagingFileAndReportsError() {
        try {
            files().createFrom(FailingSource(10L))
            fail("expected IOException")
        } catch (e: IOException) {
            // المتوقع.
        }

        assertNoFiles(stagingDir())
        assertNoFiles(outboundDir())
    }

    @Test
    fun cleanupDeletesPreviousStagingFilesAndOnlyOutboundFilesOlderThan24Hours() {
        val staging = stagingDir()
        val outbound = outboundDir()
        staging.mkdirs()
        outbound.mkdirs()

        val staged = File(staging, "leftover.tmp").also { it.writeText("partial") }
        val old = File(outbound, "old.txt").also {
            it.writeText("expired")
            it.setLastModified(now - 25 * hour)
        }
        val justOver = File(outbound, "justover.txt").also {
            it.writeText("expired")
            it.setLastModified(now - 24 * hour - 2000)
        }
        val exactly = File(outbound, "exactly.txt").also {
            it.writeText("keep")
            it.setLastModified(now - 24 * hour)
        }
        val recent = File(outbound, "recent.txt").also {
            it.writeText("keep")
            it.setLastModified(now - 23 * hour)
        }
        val fresh = File(outbound, "fresh.txt").also {
            it.writeText("keep")
            it.setLastModified(now)
        }
        val nested = File(outbound, "nested").also {
            it.mkdirs()
            it.setLastModified(now - 48 * hour)
        }

        val deleted = files().cleanup()

        assertEquals(3, deleted)
        assertFalse(staged.exists())
        assertFalse(old.exists())
        assertFalse(justOver.exists())
        assertTrue(exactly.exists())
        assertTrue(recent.exists())
        assertTrue(fresh.exists())
        assertTrue(nested.isDirectory)
    }

    @Test
    fun cleanupDoesNotTouchFilesOrDirectoriesOutsideTheSharePaths() {
        val cacheDir = File(tmp.root, "cache").also {
            assertTrue(it.mkdirs() || it.isDirectory)
        }
        val outside = File(cacheDir, "outside.txt").also {
            it.writeText("keep")
            it.setLastModified(now - 72 * hour)
        }
        val outsideDirectory = File(cacheDir, "unrelated").also {
            it.mkdirs()
            File(it, "old.txt").writeText("keep")
            it.setLastModified(now - 72 * hour)
        }
        val staged = File(stagingDir(), "partial.tmp").also {
            stagingDir().mkdirs()
            it.writeText("remove")
        }
        val fresh = File(outboundDir(), "fresh.txt").also {
            outboundDir().mkdirs()
            it.writeText("keep")
            it.setLastModified(now)
        }

        files().cleanup()

        assertFalse(staged.exists())
        assertTrue(outside.exists())
        assertTrue(outsideDirectory.isDirectory)
        assertTrue(File(outsideDirectory, "old.txt").exists())
        assertTrue(fresh.exists())
    }

    @Test
    fun cleanupWithMissingShareDirectoriesIsHarmless() {
        assertEquals(0, files().cleanup())
    }

    @Test
    fun vaultLockDiscardsOnlyUnlaunchedOwnedFiles() {
        val dir = outboundDir()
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
        val dir = outboundDir()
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
    fun cleanupRightAfterCreationKeepsTheCompletedOutboundFile() {
        val clockNow = System.currentTimeMillis()
        val share = ShareFiles(shareDir()) { clockNow }
        val file = share.createFrom(BytesSource("keep".toByteArray()))!!

        assertEquals(0, share.cleanup())
        assertTrue(file.exists())
        assertEquals(outboundDir().canonicalFile, file.parentFile!!.canonicalFile)
    }
}
