package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.keyboard.ArabicLayout
import com.arabicsmart.keyboard.keyboard.EnglishLayout
import com.arabicsmart.keyboard.keyboard.KeyAction
import com.arabicsmart.keyboard.keyboard.KeyboardLayout
import com.arabicsmart.keyboard.keyboard.SymbolsLayout
import com.arabicsmart.keyboard.text.UnicodeUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LayoutTest {

    private fun KeyboardLayout.row(i: Int) =
        rows[i].filter { it.action == KeyAction.CHAR }.joinToString("") { it.output }

    private val all = listOf(
        ArabicLayout.layout,
        EnglishLayout.lower,
        EnglishLayout.upper,
        SymbolsLayout.layout("ABC")
    )

    @Test
    fun arabicRowsMatchReferenceScreenshot() {
        val l = ArabicLayout.layout
        assertEquals("\u0636\u0635\u062B\u0642\u0641\u063A\u0639\u0647\u062E\u062D\u062C", l.row(0))
        assertEquals("\u0634\u0633\u064A\u0628\u0644\u0627\u062A\u0646\u0645\u0643\u0637", l.row(1))
        assertEquals("\u0630\u0621\u0624\u0631\u0649\u0629\u0648\u0632\u0638\u062F\u0626\u0644\u0627", l.row(2))
    }

    @Test
    fun englishUpperIsUppercaseOfLower() {
        for (i in 0..2) {
            assertEquals(EnglishLayout.lower.row(i).uppercase(), EnglishLayout.upper.row(i))
        }
    }

    @Test
    fun everyLayoutHasSpaceBackspaceAndEnter() {
        for (l in all) {
            val actions = l.rows.flatten().map { it.action }.toSet()
            assertTrue(l.id, KeyAction.SPACE in actions)
            assertTrue(l.id, KeyAction.BACKSPACE in actions)
            assertTrue(l.id, KeyAction.ENTER in actions)
        }
    }

    @Test
    fun everyCharKeyHasOutput() {
        for (l in all) {
            for (k in l.rows.flatten()) {
                if (k.action == KeyAction.CHAR) assertTrue(k.output.isNotEmpty())
            }
        }
    }

    @Test
    fun deleteLengthHandlesUnicode() {
        assertEquals(0, UnicodeUtils.lastDeleteLength(""))
        assertEquals(1, UnicodeUtils.lastDeleteLength("ab"))
        assertEquals(2, UnicodeUtils.lastDeleteLength("a\uD83D\uDE00"))
        assertEquals(1, UnicodeUtils.lastDeleteLength("\u0645\u064E"))
        assertEquals(4, UnicodeUtils.lastDeleteLength("x\uD83D\uDC4D\uD83C\uDFFD"))
        assertEquals(5, UnicodeUtils.lastDeleteLength("x\uD83D\uDC68\u200D\uD83D\uDC69"))
    }
}
