package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.clip.ClipEditLogic
import com.arabicsmart.keyboard.clip.EditSnapshot
import com.arabicsmart.keyboard.clip.EditStateCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ClipEditLogicTest {

    private val logic = ClipEditLogic

    // ---- التحقق من المحتوى ----

    @Test
    fun emptyTextIsRejected() {
        assertEquals(ClipEditLogic.Validation.BLANK, logic.validate(""))
    }

    @Test
    fun whitespaceOnlyTextIsRejected() {
        for (text in listOf(" ", "   ", "\n", "\t", " \n\t \r\n ", "\u00A0", "\u2003")) {
            assertEquals(text, ClipEditLogic.Validation.BLANK, logic.validate(text))
        }
    }

    @Test
    fun textWithContentIsAcceptedEvenWithOuterWhitespace() {
        assertEquals(ClipEditLogic.Validation.OK, logic.validate("  a  "))
        assertEquals(ClipEditLogic.Validation.OK, logic.validate("\n\u0628\n"))
        assertEquals(ClipEditLogic.Validation.OK, logic.validate("."))
    }

    @Test
    fun validationNeverModifiesTheText() {
        val text = "  keep me \n"
        val copy = String(text.toCharArray())

        logic.validate(text)

        assertEquals(copy, text)
    }

    // ---- مقارنة الأصل والحالي ----

    @Test
    fun identicalTextHasNoChanges() {
        assertFalse(logic.hasChanges("abc \u0645", "abc \u0645"))
    }

    @Test
    fun addingOrRemovingAnySpaceIsAChange() {
        assertTrue(logic.hasChanges("abc", "abc "))
        assertTrue(logic.hasChanges("abc ", "abc"))
        assertTrue(logic.hasChanges("a b", "a  b"))
        assertTrue(logic.hasChanges("a\nb", "a\r\nb"))
    }

    @Test
    fun comparisonIsOnFullTextNotOnAPreview() {
        val long = "x".repeat(10_000)

        assertTrue(logic.hasChanges(long, long + "y"))
        assertTrue(logic.hasChanges(long + "a", long + "b"))
    }

    @Test
    fun backClosesImmediatelyWhenUnchangedAndAsksWhenChanged() {
        assertEquals(ClipEditLogic.BackAction.CLOSE, logic.onBack("same", "same"))
        assertEquals(ClipEditLogic.BackAction.ASK_DISCARD, logic.onBack("same", "same!"))
        assertEquals(ClipEditLogic.BackAction.ASK_DISCARD, logic.onBack("same", ""))
    }

    // ---- استعادة الحالة بعد إعادة الإنشاء ----

    private fun snapshot(
        current: String = "edited text",
        original: String = "original text",
        start: Int = 3,
        end: Int = 7,
        firstTap: Boolean = true
    ) = EditSnapshot(42L, original, current, start, end, firstTap)

    @Test
    fun currentTextSurvivesRecreationAndOriginalStaysForComparison() {
        val encoded = EditStateCodec.encode(snapshot())!!
        val restored = EditStateCodec.decode({ encoded[it] }, 42L)!!

        assertEquals("edited text", restored.current)
        assertEquals("original text", restored.original)
        assertTrue(logic.hasChanges(restored.original, restored.current))
    }

    @Test
    fun cursorAndSelectionSurviveRecreation() {
        val encoded = EditStateCodec.encode(snapshot(start = 3, end = 7))!!
        val restored = EditStateCodec.decode({ encoded[it] }, 42L)!!

        assertEquals(3, restored.selStart)
        assertEquals(7, restored.selEnd)
        assertEquals(Pair(3, 7), logic.clampSelection(restored.selStart, restored.selEnd, 11))
    }

    @Test
    fun cursorWithoutSelectionIsKept() {
        val encoded = EditStateCodec.encode(snapshot(start = 5, end = 5))!!
        val restored = EditStateCodec.decode({ encoded[it] }, 42L)!!

        assertEquals(restored.selStart, restored.selEnd)
        assertEquals(5, restored.selStart)
    }

    @Test
    fun firstTapFlagSurvivesSoTheCursorIsNotMovedAgain() {
        val done = EditStateCodec.decode({ EditStateCodec.encode(snapshot(firstTap = true))!![it] }, 42L)!!
        val notYet = EditStateCodec.decode({ EditStateCodec.encode(snapshot(firstTap = false))!![it] }, 42L)!!

        assertTrue(done.firstTapDone)
        assertFalse(notYet.firstTapDone)
    }

    @Test
    fun anExistingSnapshotIsNeverReplacedByStoredText() {
        val retained = snapshot(current = "typed after loading")
        val bundle = snapshot(current = "older bundle text")

        assertSame(retained, logic.startSnapshot(retained, bundle))
        assertSame(bundle, logic.startSnapshot(null, bundle))
        // بلا حالة: وحده هذا يعني التحميل من التخزين.
        assertNull(logic.startSnapshot(null, null))
    }

    @Test
    fun decodingRejectsAnotherClipOrMalformedState() {
        val encoded = EditStateCodec.encode(snapshot())!!

        assertNull(EditStateCodec.decode({ encoded[it] }, 7L))
        assertNull(EditStateCodec.decode({ null }, 42L))
        assertNull(EditStateCodec.decode({ key -> if (key == EditStateCodec.KEY_CURRENT) null else encoded[key] }, 42L))
    }

    @Test
    fun oversizedStateIsNotWrittenToTheBundle() {
        val big = "x".repeat(EditStateCodec.MAX_BUNDLE_CHARS)

        assertNull(EditStateCodec.encode(snapshot(current = big, original = "y")))
        assertNotNull(EditStateCodec.encode(snapshot(current = "small", original = "y")))
    }

    // ---- المسودة المحلية: متى تُستعاد ومتى تُهمل ----

    @Test
    fun draftWhoseOriginalMatchesTheStoredTextIsRestored() {
        val draft = snapshot(original = "stored text", current = "typed more")

        assertEquals(ClipEditLogic.StartChoice.DRAFT, logic.chooseStart("stored text", draft))
    }

    @Test
    fun draftOfAnOlderVersionIsStaleAndIgnoredSafely() {
        val draft = snapshot(original = "old stored", current = "typed more")

        assertEquals(ClipEditLogic.StartChoice.STALE_DRAFT, logic.chooseStart("new stored", draft))
        assertEquals(ClipEditLogic.StartChoice.STALE_DRAFT, logic.chooseStart("old stored ", draft))
    }

    @Test
    fun noDraftMeansStoredText() {
        assertEquals(ClipEditLogic.StartChoice.STORED, logic.chooseStart("stored", null))
    }

    @Test
    fun restoredDraftKeepsTheOriginalForChangeDetection() {
        val draft = snapshot(original = "stored", current = "stored plus edit")

        assertTrue(logic.hasChanges(draft.original, draft.current))
        assertFalse(logic.hasChanges(draft.original, draft.original))
    }

    @Test
    fun selectionIsClampedToTheCurrentLength() {
        assertEquals(Pair(0, 5), logic.clampSelection(-3, 99, 5))
        assertEquals(Pair(2, 2), logic.clampSelection(2, 2, 5))
        assertEquals(Pair(0, 0), logic.clampSelection(4, 9, 0))
    }
}
