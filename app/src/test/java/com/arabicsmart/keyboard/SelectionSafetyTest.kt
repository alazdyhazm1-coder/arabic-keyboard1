package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.clip.SelectionSafety
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class SelectionSafetyTest {

    private fun expand(text: String, a: Int, b: Int): SelectionSafety.Range {
        val range = SelectionSafety.expand(text, a, b)
        assertNotNull(range)
        return range!!
    }

    @Test
    fun selectionInsideArabicBaseAndDiacriticExpandsBothWays() {
        val text = "\u0628\u064E\u0627\u0628"

        val onlyMark = expand(text, 1, 2)
        assertEquals(0, onlyMark.start)
        assertEquals(2, onlyMark.end)

        val onlyBase = expand(text, 0, 1)
        assertEquals(0, onlyBase.start)
        assertEquals(2, onlyBase.end)
    }

    @Test
    fun shaddaAndFathaStayWithTheirLetter() {
        val text = "\u0628\u0651\u064E"
        val range = expand(text, 2, 3)

        assertEquals(0, range.start)
        assertEquals(3, range.end)
    }

    @Test
    fun skinToneEmojiIsNotCut() {
        // a 👍 🏽 b
        val text = "a\uD83D\uDC4D\uD83C\uDFFDb"
        val range = expand(text, 2, 4)

        assertEquals(1, range.start)
        assertEquals(5, range.end)
    }

    @Test
    fun flagIsNotCutBetweenItsTwoIndicators() {
        val text = "a\uD83C\uDDF8\uD83C\uDDE6b"
        val range = expand(text, 3, 5)

        assertEquals(1, range.start)
        assertEquals(5, range.end)
    }

    @Test
    fun zwjFamilyIsNotCut() {
        val text = "x\uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67y"
        val range = expand(text, 4, 6)

        assertEquals(1, range.start)
        assertEquals(9, range.end)
    }

    @Test
    fun mixedArabicLatinSelectionOnBoundariesIsUnchanged() {
        val text = "abc \u0645\u0631\u062D\u0628\u0627 def"
        val range = expand(text, 2, 6)

        assertEquals(2, range.start)
        assertEquals(6, range.end)
    }

    @Test
    fun surrogatePairInsideSelectionStartIsExpanded() {
        val text = "ab\uD83D\uDE00cd"
        val range = expand(text, 3, 5)

        assertEquals(2, range.start)
        assertEquals(5, range.end)
    }

    @Test
    fun wholeTextAndTextEdges() {
        val text = "\u0628\u064E\u0627"
        val all = expand(text, 0, text.length)

        assertEquals(0, all.start)
        assertEquals(text.length, all.end)
    }

    @Test
    fun reversedSelectionIsNormalized() {
        val text = "ab\uD83D\uDE00cd"
        val range = expand(text, 5, 3)

        assertEquals(2, range.start)
        assertEquals(5, range.end)
    }

    @Test
    fun emptyOrInvalidSelectionIsNull() {
        assertNull(SelectionSafety.expand("abc", 1, 1))
        assertNull(SelectionSafety.expand("abc", -1, -1))
        assertNull(SelectionSafety.expand("abc", 0, 99))
    }
}
