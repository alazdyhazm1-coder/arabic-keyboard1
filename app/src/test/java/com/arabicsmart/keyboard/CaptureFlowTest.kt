package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.clip.CaptureFlow
import com.arabicsmart.keyboard.clip.CaptureGate
import com.arabicsmart.keyboard.clip.CaptureGate.Action
import com.arabicsmart.keyboard.clip.CaptureSettings
import com.arabicsmart.keyboard.clip.ClipLimits
import com.arabicsmart.keyboard.clip.ClipMessages
import com.arabicsmart.keyboard.clip.ClipRead
import com.arabicsmart.keyboard.clip.ClipSource
import com.arabicsmart.keyboard.clip.SaveResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private class FakeSettings : CaptureSettings {
    override var enabled = true
    override var paused = false
    override var lastClipTimestamp = 0L
    override var lastSkippedTimestamp = 0L
}

private class FakeSource : ClipSource {
    var timestamp = 100L
    var text: CharSequence? = "hello"
    var own = false
    var sensitive = false
    var descriptionCalls = 0
    var readCalls = 0

    override fun descriptionTimestamp(): Long {
        descriptionCalls++
        return timestamp
    }

    override fun readClip(): ClipRead? {
        readCalls++
        return ClipRead(timestamp, own, sensitive, text)
    }
}

private class CaptureFlowRig {
    val settings = FakeSettings()
    val source = FakeSource()
    var action = Action.CAPTURE
    val saved = ArrayList<String>()
    val statuses = ArrayList<String>()
    var result: SaveResult? = SaveResult.Saved(1L)
    var hold = false
    var pending: ((SaveResult?) -> Unit)? = null

    val flow = CaptureFlow(
        settings,
        source,
        { action },
        { text, done ->
            saved.add(text)

            if (hold) {
                pending = done
            } else {
                done(result)
            }
        },
        { message, _ -> statuses.add(message) }
    )
}

class CaptureFlowTest {

    @Test
    fun passwordFieldNotificationMarksSkippedAndNeverReadsContent() {
        val r = CaptureFlowRig()
        r.action = Action.SKIP

        r.flow.check()

        assertEquals(0, r.source.readCalls)
        assertTrue(r.saved.isEmpty())
        assertEquals(100L, r.settings.lastSkippedTimestamp)
        assertEquals(0L, r.settings.lastClipTimestamp)
    }

    @Test
    fun passwordFieldIsStillSkippedWhenCaptureIsDisabledOrPaused() {
        for (mode in listOf("disabled", "paused")) {
            val r = CaptureFlowRig()
            r.action = Action.SKIP

            if (mode == "disabled") r.settings.enabled = false else r.settings.paused = true

            r.flow.check()

            assertEquals(mode, 0, r.source.readCalls)
            assertEquals(mode, 100L, r.settings.lastSkippedTimestamp)
            assertTrue(mode, r.saved.isEmpty())
        }
    }

    @Test
    fun normalFieldWithCaptureDisabledOrPausedSavesNothingAndReadsNothing() {
        for (mode in listOf("disabled", "paused")) {
            val r = CaptureFlowRig()

            if (mode == "disabled") r.settings.enabled = false else r.settings.paused = true

            r.flow.check()

            assertEquals(mode, 0, r.source.readCalls)
            assertTrue(mode, r.saved.isEmpty())
        }
    }

    @Test
    fun aClipCopiedWhilePausedIsNotCapturedAfterResuming() {
        val r = CaptureFlowRig()
        r.settings.paused = true
        r.flow.check()

        r.settings.paused = false
        r.flow.check()

        assertTrue(r.saved.isEmpty())
        assertEquals(0, r.source.readCalls)

        r.source.timestamp = 101L
        r.flow.check()

        assertEquals(listOf("hello"), r.saved)
    }

    @Test
    fun movingFromAPasswordFieldToANormalFieldDoesNotCaptureTheOldClip() {
        val r = CaptureFlowRig()

        r.action = Action.SKIP
        r.flow.check()

        r.action = Action.CAPTURE
        r.flow.check()

        assertEquals(0, r.source.readCalls)
        assertTrue(r.saved.isEmpty())
        assertEquals(0L, r.settings.lastClipTimestamp)
    }

    @Test
    fun newClipsAreStillCapturedInNormalFieldsAfterThePasswordFieldClip() {
        val r = CaptureFlowRig()

        r.action = Action.SKIP
        r.flow.check()

        r.action = Action.CAPTURE
        r.source.timestamp = 200L
        r.source.text = "fresh"
        r.flow.check()

        assertEquals(listOf("fresh"), r.saved)
        assertEquals(200L, r.settings.lastClipTimestamp)
        assertEquals(100L, r.settings.lastSkippedTimestamp)
    }

    @Test
    fun deferNeverReadsAndNeverMarksAndIsProcessedLaterWithAValidSession() {
        val r = CaptureFlowRig()
        r.action = Action.DEFER

        r.flow.check()

        assertEquals(0, r.source.readCalls)
        assertEquals(0, r.source.descriptionCalls)
        assertEquals(0L, r.settings.lastSkippedTimestamp)
        assertTrue(r.saved.isEmpty())

        r.action = Action.CAPTURE
        r.flow.check()

        assertEquals(listOf("hello"), r.saved)
    }

    @Test
    fun normalFieldCapturesAndRecordsTheTimestampAfterASuccessfulSave() {
        val r = CaptureFlowRig()

        r.flow.check()

        assertEquals(listOf("hello"), r.saved)
        assertEquals(100L, r.settings.lastClipTimestamp)
        assertEquals(0L, r.settings.lastSkippedTimestamp)
    }

    @Test
    fun failedSaveDoesNotRecordTheTimestampAndIsRetried() {
        val r = CaptureFlowRig()
        r.result = SaveResult.Failed

        r.flow.check()

        assertEquals(0L, r.settings.lastClipTimestamp)
        assertEquals(listOf(ClipMessages.SAVE_FAILED), r.statuses)

        r.result = SaveResult.Saved(1L)
        r.flow.check()

        assertEquals(listOf("hello", "hello"), r.saved)
        assertEquals(100L, r.settings.lastClipTimestamp)
    }

    @Test
    fun aNullResultIsReportedAndRetriedLikeAFailure() {
        val r = CaptureFlowRig()
        r.result = null

        r.flow.check()

        assertEquals(0L, r.settings.lastClipTimestamp)
        assertEquals(listOf(ClipMessages.SAVE_FAILED), r.statuses)

        r.flow.check()

        assertEquals(2, r.saved.size)
    }

    @Test
    fun rejectedByALimitIsFinalAndReportedOncePerSession() {
        val r = CaptureFlowRig()
        r.result = SaveResult.Rejected(ClipLimits.Violation.TOO_MANY_CLIPS)

        r.flow.check()
        r.source.timestamp = 101L
        r.flow.check()

        assertEquals(101L, r.settings.lastClipTimestamp)
        assertEquals(1, r.statuses.size)

        r.flow.newSession()
        r.source.timestamp = 102L
        r.flow.check()

        assertEquals(2, r.statuses.size)
    }

    @Test
    fun aClipWhoseSaveIsInFlightIsNotSavedTwice() {
        val r = CaptureFlowRig()
        r.hold = true

        r.flow.check()
        r.flow.check()

        assertEquals(1, r.saved.size)

        r.pending!!.invoke(SaveResult.Saved(1L))
        r.flow.check()

        assertEquals(1, r.saved.size)
        assertEquals(100L, r.settings.lastClipTimestamp)
    }

    @Test
    fun alreadyCapturedClipIsNotReadAgain() {
        val r = CaptureFlowRig()

        r.flow.check()
        r.flow.check()

        assertEquals(1, r.source.readCalls)
        assertEquals(1, r.saved.size)
    }

    @Test
    fun policySkipsAreRecordedAsSkippedNotAsCaptured() {
        val sensitive = CaptureFlowRig()
        sensitive.source.sensitive = true
        sensitive.source.text = null
        sensitive.flow.check()

        assertEquals(100L, sensitive.settings.lastSkippedTimestamp)
        assertEquals(0L, sensitive.settings.lastClipTimestamp)
        assertTrue(sensitive.saved.isEmpty())

        val own = CaptureFlowRig()
        own.source.own = true
        own.flow.check()

        assertEquals(100L, own.settings.lastSkippedTimestamp)
        assertTrue(own.saved.isEmpty())

        val blank = CaptureFlowRig()
        blank.source.text = "   "
        blank.flow.check()

        assertEquals(100L, blank.settings.lastSkippedTimestamp)
        assertTrue(blank.saved.isEmpty())
    }

    @Test
    fun theGateOrderIsExposedByStep() {
        assertEquals(
            CaptureGate.Step.MARK_SKIPPED,
            CaptureGate.step(Action.SKIP, false, true)
        )
    }
}
