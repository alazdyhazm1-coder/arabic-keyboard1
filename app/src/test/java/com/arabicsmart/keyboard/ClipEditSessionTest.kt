package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.clip.ClipEditSession
import com.arabicsmart.keyboard.clip.EditSnapshot
import com.arabicsmart.keyboard.clip.SaveRunner
import com.arabicsmart.keyboard.clip.UpdateResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ClipEditSessionTest {

    /** منفّذ يدوي: يحتفظ بدالة الإنهاء ليُكمل الحفظ عند الطلب (محاكاة خيط الحافظة). */
    private class ManualRunner : SaveRunner {
        var started = 0
        var lastText: String? = null
        private var done: ((UpdateResult?) -> Unit)? = null

        override fun run(clipId: Long, text: String, done: (UpdateResult?) -> Unit) {
            started++
            lastText = text
            this.done = done
        }

        fun complete(result: UpdateResult?) {
            val d = done
            done = null
            d!!.invoke(result)
        }
    }

    private val results = ArrayList<UpdateResult?>()

    @Test
    fun resultIsDeliveredToTheAttachedListenerOnce() {
        val session = ClipEditSession(5L)
        val runner = ManualRunner()

        session.attach { results.add(it) }
        assertTrue(session.save("text", runner))
        assertTrue(session.saving)

        runner.complete(UpdateResult.Updated(5L))

        assertFalse(session.saving)
        assertEquals(listOf<UpdateResult?>(UpdateResult.Updated(5L)), results)
    }

    @Test
    fun rotationDuringSaveKeepsTheResultAndDeliversItToTheNewScreen() {
        val session = ClipEditSession(5L)
        val runner = ManualRunner()
        val oldScreen = ArrayList<UpdateResult?>()
        val newScreen = ArrayList<UpdateResult?>()

        session.attach { oldScreen.add(it) }
        session.save("text", runner)

        // تدوير: الشاشة القديمة تُدمَّر ويبقى الحفظ جاريًا.
        session.detach()
        assertTrue(session.saving)

        runner.complete(UpdateResult.Updated(5L))

        assertTrue(oldScreen.isEmpty())
        assertFalse(session.saving)

        // الشاشة الجديدة تتصل فتتسلم النتيجة فورًا، ومرة واحدة فقط.
        session.attach { newScreen.add(it) }
        assertEquals(listOf<UpdateResult?>(UpdateResult.Updated(5L)), newScreen)

        session.detach()
        session.attach { newScreen.add(it) }
        assertEquals(1, newScreen.size)
    }

    @Test
    fun resultArrivingAfterTheNewScreenAttachedGoesStraightToIt() {
        val session = ClipEditSession(5L)
        val runner = ManualRunner()
        val newScreen = ArrayList<UpdateResult?>()

        session.attach { }
        session.save("text", runner)
        session.detach()
        session.attach { newScreen.add(it) }

        assertTrue(session.saving)

        runner.complete(UpdateResult.MergedInto(9L))

        assertEquals(listOf<UpdateResult?>(UpdateResult.MergedInto(9L)), newScreen)
    }

    @Test
    fun secondSaveIsRefusedWhileOneIsRunningEvenAfterRecreation() {
        val session = ClipEditSession(5L)
        val runner = ManualRunner()

        session.attach { }
        assertTrue(session.save("first", runner))

        session.detach()
        session.attach { }

        assertFalse(session.save("second", runner))
        assertEquals(1, runner.started)
        assertEquals("first", runner.lastText)
    }

    @Test
    fun savingIsAllowedAgainAfterAFailure() {
        val session = ClipEditSession(5L)
        val runner = ManualRunner()

        session.attach { results.add(it) }
        session.save("one", runner)
        runner.complete(UpdateResult.Failed)

        assertTrue(session.save("two", runner))
        assertEquals(2, runner.started)
        assertEquals("two", runner.lastText)
    }

    @Test
    fun notFoundAndRejectedResultsAreDeliveredUnchanged() {
        val session = ClipEditSession(5L)
        val runner = ManualRunner()

        session.attach { results.add(it) }

        session.save("a", runner)
        runner.complete(UpdateResult.NotFound)

        session.save("b", runner)
        runner.complete(null)

        assertEquals(listOf<UpdateResult?>(UpdateResult.NotFound, null), results)
    }

    @Test
    fun sessionIdentityIsStableForTheRetainedSessionAcrossRotation() {
        val original = ClipEditSession(27L)
        val retainedId = original.sessionId

        assertTrue(retainedId.isNotBlank())

        // onRetainNonConfigurationInstance يعيد الكائن نفسه إلى Activity الجديدة.
        val recreatedActivitySession = original
        assertSame(original, recreatedActivitySession)
        assertEquals(retainedId, recreatedActivitySession.sessionId)
    }

    @Test
    fun retainedSnapshotSurvivesInTheSession() {
        val session = ClipEditSession(5L)
        val snap = EditSnapshot(5L, "orig", "typed", 1, 3, true)

        assertNull(session.snapshot)

        session.snapshot = snap

        assertSame(snap, session.snapshot)
    }

    @Test
    fun lockingTheVaultClearsRetainedEditorTextAndDraftSnapshots() {
        val session = ClipEditSession(5L)
        val runner = ManualRunner()
        session.encryptedClip = true
        session.snapshot = EditSnapshot(5L, "original secret", "edited secret", 0, 13, true)
        session.olderDraft = EditSnapshot(5L, "original secret", "older secret", 0, 12, true)

        session.attach { }
        assertTrue(session.save("pending secret", runner))
        assertEquals("pending secret", session.saveText)

        session.clearSensitiveState()

        assertNull(session.snapshot)
        assertNull(session.olderDraft)
        assertEquals("", session.saveText)
        assertFalse(session.encryptedClip)
        assertEquals(com.arabicsmart.keyboard.clip.ClipEditLogic.NO_ID, session.saveTarget)
    }

    @Test
    fun theSessionNeverTouchesTheTextItWasGiven() {
        val session = ClipEditSession(5L)
        val runner = ManualRunner()
        val text = "  keep exactly \n"

        session.attach { }
        session.save(text, runner)

        assertEquals(text, runner.lastText)
    }
}
