package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.clip.ChunkNotSentException
import com.arabicsmart.keyboard.clip.ChunkUncertainException
import com.arabicsmart.keyboard.clip.ClipLimits
import com.arabicsmart.keyboard.clip.ClipAccessDeniedException
import com.arabicsmart.keyboard.clip.ClipMessages
import com.arabicsmart.keyboard.clip.PasteSession
import com.arabicsmart.keyboard.clip.SaveResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ClipMessagesTest {

    private fun session(): PasteSession = PasteSession(listOf("a", "b", "c"), 1)

    @Test
    fun accessDeniedMapsAllCurrentReasonsToTheirMessages() {
        assertEquals(
            ClipMessages.VAULT_LOCKED,
            ClipMessages.accessDenied(ClipAccessDeniedException.Reason.NO_SESSION)
        )
        assertEquals(
            ClipMessages.CLIP_LOCKED,
            ClipMessages.accessDenied(ClipAccessDeniedException.Reason.NO_GRANT)
        )
        assertEquals(
            ClipMessages.ACCESS_DENIED,
            ClipMessages.accessDenied(ClipAccessDeniedException.Reason.NOT_ENCRYPTED)
        )
        assertEquals(
            ClipMessages.ACCESS_DENIED,
            ClipMessages.accessDenied(ClipAccessDeniedException.Reason.NOT_READY)
        )
    }

    @Test
    fun completionIsClaimedOnlyWhenEveryChunkWasSent() {
        val done = session()
        done.step(1) { true }
        done.step(1) { true }
        done.step(1) { true }

        assertTrue(ClipMessages.pasteReport(done).contains("كل الكتل"))

        val changed = session()
        changed.step(1) { true }
        changed.step(2) { true }

        val rejected = session()
        rejected.step(1) { true }
        rejected.step(1) { false }

        val stopped = session()
        stopped.step(1) { true }
        stopped.stopByUser()

        for (s in listOf(changed, rejected, stopped)) {
            val report = ClipMessages.pasteReport(s)

            assertFalse(report, report.contains("كل الكتل"))
            assertTrue(report, report.contains("1 كتلة من 3"))
        }
    }

    @Test
    fun spaceLinesKeepQuotaAndExtraSeparate() {
        assertTrue(ClipMessages.quotaLine(1L).contains("ضمن الحصة"))
        assertTrue(ClipMessages.extraLine(1L).contains("خارج الحصة"))
        assertFalse(ClipMessages.quotaLine(1L).contains("خارج"))
    }

    @Test
    fun sizeFormatting() {
        assertEquals("500 B", ClipMessages.sizeText(500))
        assertEquals("1.5 KiB", ClipMessages.sizeText(1536))
        assertEquals("2.0 MiB", ClipMessages.sizeText(2L * 1048576L))
        assertEquals("100.0 MiB", ClipMessages.mib(ClipLimits.MAX_TOTAL_BYTES))
    }

    @Test
    fun countLineShowsTheLimit() {
        assertEquals("المقاطع: 12 من 300 · مثبتة: 3", ClipMessages.countLine(12, 3))
    }

    @Test
    fun everyViolationHasAMessage() {
        for (v in ClipLimits.Violation.values()) {
            assertTrue(ClipMessages.rejected(v).isNotEmpty())
        }
    }

    @Test
    fun errorStopNeverClaimsCompletion() {
        val s = session()
        s.step(1) { true }
        s.step(1) { throw IllegalStateException("boom") }

        val report = ClipMessages.pasteReport(s)

        assertFalse(report, report.contains("كل الكتل"))
        assertTrue(report, report.contains("خطأ"))
        assertTrue(report, report.contains("1 كتلة من 3"))
    }

    @Test
    fun refusalMessageSaysNothingWasSent() {
        val message = ClipMessages.clusterTooLarge(120, 70_001)

        assertTrue(message.contains("لم يُرسل شيء"))
        assertTrue(message.contains("70001") || message.contains("70,001"))
    }

    @Test
    fun captureStatusShowsLimitMessagesOncePerSession() {
        val shown = HashSet<ClipLimits.Violation>()
        val result = SaveResult.Rejected(ClipLimits.Violation.TOO_MANY_CLIPS)

        assertEquals(
            ClipMessages.rejected(ClipLimits.Violation.TOO_MANY_CLIPS),
            ClipMessages.captureStatus(result, shown)
        )
        assertNull(ClipMessages.captureStatus(result, shown))
    }

    @Test
    fun captureStatusReportsFailureAndMissingResultAlways() {
        val shown = HashSet<ClipLimits.Violation>()

        assertEquals(ClipMessages.SAVE_FAILED, ClipMessages.captureStatus(SaveResult.Failed, shown))
        assertEquals(ClipMessages.SAVE_FAILED, ClipMessages.captureStatus(null, shown))
        assertEquals(ClipMessages.SAVE_FAILED, ClipMessages.captureStatus(null, shown))
    }

    @Test
    fun captureStatusIsSilentForSuccess() {
        val shown = HashSet<ClipLimits.Violation>()

        assertNull(ClipMessages.captureStatus(SaveResult.Saved(1L), shown))
        assertNull(ClipMessages.captureStatus(SaveResult.Duplicate(1L), shown))
    }

    @Test
    fun cancelledPasteMessageSaysNothingWasPasted() {
        assertTrue(ClipMessages.PASTE_CANCELLED_FIELD_CHANGED.contains("لم يُلصق شيء"))
    }

    @Test
    fun uncertainErrorSaysTheNextChunkIsUnconfirmed() {
        val s = session()
        s.step(1) { true }
        s.step(1) { throw ChunkUncertainException(null) }

        val report = ClipMessages.pasteReport(s)

        assertTrue(report, report.contains("غير مؤكدة"))
        assertTrue(report, report.contains("1 كتلة من 3"))
        assertFalse(report, report.contains("كل الكتل"))
    }

    @Test
    fun notSentErrorSaysItStoppedBeforeTheNextChunk() {
        val s = session()
        s.step(1) { true }
        s.step(1) { throw ChunkNotSentException(null) }

        val report = ClipMessages.pasteReport(s)

        assertTrue(report, report.contains("قبل إرسال الكتلة التالية"))
        assertFalse(report, report.contains("غير مؤكدة"))
    }
}
