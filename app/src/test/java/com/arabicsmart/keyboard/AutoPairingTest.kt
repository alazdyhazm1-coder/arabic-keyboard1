package com.arabicsmart.keyboard

import android.text.InputType
import com.arabicsmart.keyboard.ime.AutoPairing
import com.arabicsmart.keyboard.ime.PairEditor
import com.arabicsmart.keyboard.ime.ReplaceDecision
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** محرر وهمي يحاكي InputConnection: تحديثات المؤشر تصل بعد انتهاء العملية (flush). */
private class FakeEditor : PairEditor {
    val text = StringBuilder()
    var start = 0
    var end = 0
    var reportsSelection = true
    var failSelectedText = false

    /** يحاكي حقولًا (مثل تيليجرام) تضع المؤشر بعد النص حتى مع newCursorPosition = 0. */
    var cursorZeroActsLikeOne = false

    /** يحاكي تطبيقًا يبلّغ عن كل تغيير داخل الدفعة، لا عن نتيجتها فقط. */
    var reportEachChange = false
    var onUpdate: ((Int, Int) -> Unit)? = null

    private val pending = ArrayList<IntArray>()
    private var batchDepth = 0
    private var dirty = false

    private fun changed() {
        if (batchDepth > 0 && !reportEachChange) {
            dirty = true
        } else {
            report()
        }
    }

    private fun report() {
        if (reportsSelection) {
            pending.add(intArrayOf(start, end))
        }
    }

    /** يسلّم تحديثات المؤشر المعلقة كما تفعل حلقة الرسائل. */
    fun flush() {
        val list = ArrayList(pending)
        pending.clear()

        for (u in list) {
            onUpdate?.invoke(u[0], u[1])
        }
    }

    override fun selectedText(): CharSequence? {
        if (failSelectedText || start == end) {
            return null
        }

        return text.substring(minOf(start, end), maxOf(start, end))
    }

    override fun commit(text: String, newCursorPosition: Int): Boolean {
        val s = minOf(start, end)
        val e = maxOf(start, end)

        this.text.replace(s, e, text)

        val effective =
            if (cursorZeroActsLikeOne && newCursorPosition <= 0) 1 else newCursorPosition

        val cursor =
            if (effective > 0) {
                s + text.length + (effective - 1)
            } else {
                s + effective
            }

        start = cursor
        end = cursor
        changed()

        return true
    }

    override fun deleteSurrounding(before: Int, after: Int): Boolean {
        val from = maxOf(0, start - before)
        val to = minOf(text.length, start + after)

        text.delete(from, to)
        start = from
        end = from
        changed()

        return true
    }

    override fun setSelection(start: Int, end: Int): Boolean {
        this.start = start
        this.end = end
        changed()

        return true
    }

    override fun batch(block: () -> Unit) {
        batchDepth++
        block()
        batchDepth--

        if (batchDepth == 0 && dirty) {
            dirty = false
            report()
        }
    }

    /** المستخدم يحرك المؤشر أو يحدد نصًا. */
    fun userSelect(a: Int, b: Int) {
        start = a
        end = b
        report()
    }

    /** حذف عادي بحرف واحد كما يفعل التطبيق. */
    fun backspaceChar() {
        if (start != end) {
            val s = minOf(start, end)
            text.delete(s, maxOf(start, end))
            start = s
            end = s
        } else if (start > 0) {
            text.deleteCharAt(start - 1)
            start--
            end = start
        }

        changed()
    }
}

private class Rig(eligible: Boolean = true) {
    var clockMs = 0L
    val fake = FakeEditor()
    val pairing = AutoPairing(fake) { clockMs }

    init {
        fake.onUpdate = { s, e -> pairing.onSelectionUpdate(s, e) }
        pairing.startSession(eligible, 0, 0)
    }

    fun type(s: String) {
        if (!pairing.onChar(s)) {
            fake.commit(s, 1)
        }

        fake.flush()
    }

    fun backspace() {
        if (!pairing.onBackspace()) {
            fake.backspaceChar()
        }

        fake.flush()
    }

    fun select(a: Int, b: Int) {
        fake.userSelect(a, b)
        fake.flush()
    }

    fun text(): String = fake.text.toString()
}

class AutoPairingTest {

    @Test
    fun emptyPairIsInsertedWithCursorBetween() {
        val r = Rig()
        r.type("(")

        assertEquals("()", r.text())
        assertEquals(1, r.fake.start)
        assertEquals(1, r.fake.end)
    }

    @Test
    fun cursorStaysBetweenEvenWhenFieldIgnoresCursorPositionZero() {
        val r = Rig()
        r.fake.cursorZeroActsLikeOne = true

        r.type("\"")
        r.type("x")

        // النص المكتوب يقع بين علامتي الاقتباس لا بعدهما.
        assertEquals("\"x\"", r.text())
        assertEquals(2, r.fake.start)
    }

    @Test
    fun pairStaysTrackedWhenIntermediateAndFinalUpdatesBothArrive() {
        val r = Rig()
        r.fake.reportEachChange = true

        r.type("(")
        r.type(")")

        assertEquals("()", r.text())
        assertEquals(2, r.fake.start)
    }

    @Test
    fun noPairIsCreatedWhileCursorUpdatesArePending() {
        val r = Rig()

        // "a" ثم "(" قبل وصول تحديث المؤشر: لا يقين بالموضع.
        if (!r.pairing.onChar("a")) {
            r.fake.commit("a", 1)
        }

        if (!r.pairing.onChar("(")) {
            r.fake.commit("(", 1)
        }

        r.fake.flush()

        assertEquals("a(", r.text())
    }

    @Test
    fun allOpenersGetTheirMatchingClosers() {
        val pairs = listOf(
            "(" to "()", "[" to "[]", "{" to "{}", "\"" to "\"\"", "`" to "``",
            "\u00AB" to "\u00AB\u00BB", "\u201C" to "\u201C\u201D"
        )

        for ((typed, expected) in pairs) {
            val r = Rig()
            r.type(typed)
            assertEquals(expected, r.text())
            assertEquals(1, r.fake.start)
        }
    }

    @Test
    fun selectionIsWrappedAndPreserved() {
        val r = Rig()
        r.fake.text.append("abc")
        r.select(0, 3)

        r.type("(")

        assertEquals("(abc)", r.text())
        assertEquals(5, r.fake.start)
        assertEquals(5, r.fake.end)
    }

    @Test
    fun failedSelectionReadLeavesFieldUntouched() {
        val r = Rig()
        r.fake.text.append("abc")
        r.select(0, 3)
        r.fake.failSelectedText = true

        r.type("(")

        assertEquals("abc", r.text())
        assertEquals(0, r.fake.start)
        assertEquals(3, r.fake.end)
    }

    @Test
    fun closerCreatedByKeyboardIsSkipped() {
        val r = Rig()
        r.type("(")
        r.type("a")
        r.type(")")

        assertEquals("(a)", r.text())
        assertEquals(3, r.fake.start)
    }

    @Test
    fun symmetricQuoteClosingSkipsInsteadOfDuplicating() {
        val r = Rig()
        r.type("\"")
        r.type("\"")

        assertEquals("\"\"", r.text())
        assertEquals(2, r.fake.start)
    }

    @Test
    fun nestedPairsAreSkippedInOrder() {
        val r = Rig()
        r.type("(")
        r.type("[")
        r.type("x")
        r.type("]")
        r.type(")")

        assertEquals("([x])", r.text())
        assertEquals(5, r.fake.start)
    }

    @Test
    fun closersNeverCreatePairs() {
        val r = Rig()
        r.type("\u00BB")
        r.type("\u201D")
        r.type(")")

        assertEquals("\u00BB\u201D)", r.text())
    }

    @Test
    fun freshEmptyPairIsDeletedTogetherOnFirstBackspace() {
        val r = Rig()
        r.type("(")
        r.backspace()

        assertEquals("", r.text())
        assertEquals(0, r.fake.start)
    }

    @Test
    fun backspaceIsNormalAfterUserMovedTheCursor() {
        val r = Rig()
        r.type("(")
        r.select(0, 0)
        r.select(1, 1)
        r.backspace()

        // الزوج لم يعد مؤكدًا: حذف عادي لرمز الفتح فقط.
        assertEquals(")", r.text())
    }

    @Test
    fun backspaceIsNormalOnceContentWasTypedAndDeleted() {
        val r = Rig()
        r.type("(")
        r.type("a")
        r.backspace()
        assertEquals("()", r.text())

        r.backspace()
        assertEquals(")", r.text())
    }

    @Test
    fun backspaceIsNormalWhenUpdatesAreStillPending() {
        val r = Rig()

        if (!r.pairing.onChar("(")) {
            r.fake.commit("(", 1)
        }

        // الحذف قبل وصول تحديث المؤشر: لا يقين، فحذف عادي.
        if (!r.pairing.onBackspace()) {
            r.fake.backspaceChar()
        }

        r.fake.flush()

        assertEquals(")", r.text())
    }

    @Test
    fun apostropheIsAPlainInsert() {
        val r = Rig()

        for (c in "don't") {
            r.type(c.toString())
        }

        assertEquals("don't", r.text())
    }

    @Test
    fun mixedArabicAndEnglishText() {
        val r = Rig()
        r.type("\u0628")
        r.type("(")
        r.type("a")
        r.type(")")
        r.type("\u062A")

        assertEquals("\u0628(a)\u062A", r.text())
        assertEquals(5, r.fake.start)
    }

    @Test
    fun ineligibleSessionDoesNothing() {
        val r = Rig(eligible = false)

        assertFalse(r.pairing.onChar("("))
        assertFalse(r.pairing.onBackspace())
        assertEquals(ReplaceDecision.NORMAL, r.pairing.beforeReplaceBase())
    }

    @Test
    fun excludedFieldTypes() {
        val text = InputType.TYPE_CLASS_TEXT

        assertTrue(AutoPairing.eligibleField(text))
        assertTrue(AutoPairing.eligibleField(text or InputType.TYPE_TEXT_FLAG_MULTI_LINE))

        assertFalse(AutoPairing.eligibleField(text or InputType.TYPE_TEXT_VARIATION_PASSWORD))
        assertFalse(AutoPairing.eligibleField(text or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD))
        assertFalse(AutoPairing.eligibleField(text or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD))
        assertFalse(AutoPairing.eligibleField(text or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS))
        assertFalse(AutoPairing.eligibleField(text or InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS))
        assertFalse(AutoPairing.eligibleField(text or InputType.TYPE_TEXT_VARIATION_URI))
        assertFalse(AutoPairing.eligibleField(InputType.TYPE_CLASS_NUMBER))
        assertFalse(AutoPairing.eligibleField(InputType.TYPE_CLASS_PHONE))
        assertFalse(AutoPairing.eligibleField(InputType.TYPE_NULL))
        assertFalse(AutoPairing.eligibleField(text, isPassword = true))
    }

    @Test
    fun appThatNeverReportsSelectionDisablesPairing() {
        val r = Rig()
        r.fake.reportsSelection = false

        r.type("(")
        assertEquals("()", r.text())

        r.clockMs = AutoPairing.CONFIRM_MS + 500

        r.type("a")
        assertFalse(r.pairing.isActive())

        r.type("(")
        // بعد التعطيل لا يُنشأ زوج جديد.
        assertEquals("(a()", r.text())
    }

    @Test
    fun popupReplacementRemovesFreshQuotePairThenPairsNewOpener() {
        val r = Rig()
        r.type("\"")

        assertEquals(ReplaceDecision.PAIR_REMOVED, r.pairing.beforeReplaceBase())
        r.fake.flush()
        assertEquals("", r.text())

        r.type("\u00AB")
        assertEquals("\u00AB\u00BB", r.text())
        assertEquals(1, r.fake.start)
    }

    @Test
    fun popupReplacementIsCancelledWhenPairIsNoLongerConfirmed() {
        val r = Rig()
        r.type("\"")
        r.select(0, 0)

        assertEquals(ReplaceDecision.CANCEL, r.pairing.beforeReplaceBase())
        assertEquals("\"\"", r.text())
    }

    @Test
    fun normalPopupReplacementInsideAPairKeepsTracking() {
        val r = Rig()
        r.type("(")
        r.type("-")

        assertEquals(ReplaceDecision.NORMAL, r.pairing.beforeReplaceBase())

        r.fake.backspaceChar()
        r.fake.commit("\u2013", 1)
        r.pairing.noteReplaced(1, 1)
        r.fake.flush()

        r.type(")")

        assertEquals("(\u2013)", r.text())
        assertEquals(3, r.fake.start)
    }

    @Test
    fun invalidateDropsTracking() {
        val r = Rig()
        r.type("(")
        r.pairing.invalidate()
        r.type("a")
        r.type(")")

        // لا تخطٍّ بعد الإبطال: الإغلاق يُدرج كحرف عادي.
        assertEquals("(a))", r.text())
    }

    @Test
    fun apostropheIsPairedOnlyInCodeMode() {
        val plain = Rig()
        plain.type("'")
        assertEquals("'", plain.text())

        val code = Rig()
        code.pairing.setCodeMode(true)
        code.type("'")
        assertEquals("''", code.text())
        assertEquals(1, code.fake.start)
    }

    @Test
    fun codeModeApostropheIsSkippedWhenClosing() {
        val r = Rig()
        r.pairing.setCodeMode(true)
        r.type("'")
        r.type("a")
        r.type("'")

        assertEquals("'a'", r.text())
        assertEquals(3, r.fake.start)
    }

    @Test
    fun leavingCodeModeStopsApostrophePairing() {
        val r = Rig()
        r.pairing.setCodeMode(true)
        r.pairing.setCodeMode(false)
        r.type("'")

        assertEquals("'", r.text())
    }
}
