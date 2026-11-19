package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.keyboard.CodeLayout
import com.arabicsmart.keyboard.keyboard.Key
import com.arabicsmart.keyboard.keyboard.KeyAction
import com.arabicsmart.keyboard.keyboard.KeyboardLayout
import com.arabicsmart.keyboard.keyboard.ShortcutKeys
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CodeLayoutTest {

    private fun keys(layout: KeyboardLayout): List<Key> = layout.rows.flatten()

    private fun outputs(layout: KeyboardLayout): Set<String> =
        keys(layout).filter { it.action == KeyAction.CHAR }.map { it.output }.toSet()

    @Test
    fun lettersPageHasSixRowsAndIsLeftToRight() {
        val l = CodeLayout.letters(shifted = false, ctrlOn = false)

        assertEquals(6, l.rows.size)
        assertFalse(l.rtl)
        assertFalse(CodeLayout.symbols().rtl)
    }

    @Test
    fun symbolsPageHasEveryRequiredSymbol() {
        val out = outputs(CodeLayout.symbols())

        val required = listOf(
            "(", ")", "[", "]", "{", "}", "'", "\"", "`",
            "<", ">", "=", "!", "&", "|", "+", "-", "*", "/", "%", "^", "~",
            ";", ":", "_", "#", "@", "$", "\\", "?",
            "==", "!=", "<=", ">=", "&&", "||", "=>", "->", "::", "//"
        )

        for (symbol in required) {
            assertTrue("missing $symbol", symbol in out)
        }
    }

    @Test
    fun commaAndPeriodAreOnBothPages() {
        for (page in listOf(CodeLayout.letters(false, false), CodeLayout.symbols())) {
            val out = outputs(page)
            assertTrue("," in out)
            assertTrue("." in out)
        }
    }

    @Test
    fun toolsRowHasTabCtrlAndAllEditingShortcuts() {
        val tools = CodeLayout.letters(false, false).rows.first()

        assertTrue(tools.any { it.action == KeyAction.TAB && it.output == "\t" })
        assertTrue(tools.any { it.action == KeyAction.CTRL })

        val ids = tools.filter { it.action == KeyAction.SHORTCUT }.map { it.output }

        assertEquals(
            listOf(
                ShortcutKeys.ALL, ShortcutKeys.COPY, ShortcutKeys.CUT,
                ShortcutKeys.PASTE, ShortcutKeys.UNDO
            ),
            ids
        )
    }

    @Test
    fun everyShortcutKeyUsesAKnownId() {
        val all = keys(CodeLayout.letters(false, false)) + keys(CodeLayout.symbols())

        for (key in all.filter { it.action == KeyAction.SHORTCUT }) {
            assertTrue(key.output in ShortcutKeys.ALL_IDS)
        }
    }

    @Test
    fun pageKeysSwitchPagesAndOnlyLanguageKeyExits() {
        val letters = keys(CodeLayout.letters(false, false))
        val symbols = keys(CodeLayout.symbols())

        assertEquals(1, letters.count { it.action == KeyAction.SHOW_SYMBOLS })
        assertEquals(0, letters.count { it.action == KeyAction.SHOW_LETTERS })
        assertEquals(1, symbols.count { it.action == KeyAction.SHOW_LETTERS })
        assertEquals(0, symbols.count { it.action == KeyAction.SHOW_SYMBOLS })

        assertEquals(1, letters.count { it.action == KeyAction.SWITCH_LANGUAGE })
        assertEquals(0, symbols.count { it.action == KeyAction.SWITCH_LANGUAGE })
    }

    @Test
    fun bothPagesHaveSpaceBackspaceAndEnter() {
        for (page in listOf(CodeLayout.letters(false, false), CodeLayout.symbols())) {
            val all = keys(page)

            assertEquals(1, all.count { it.action == KeyAction.SPACE })
            assertEquals(1, all.count { it.action == KeyAction.BACKSPACE })
            assertEquals(1, all.count { it.action == KeyAction.ENTER })
        }
    }

    @Test
    fun shiftedLettersAreUpperCase() {
        val lower = outputs(CodeLayout.letters(false, false))
        val upper = outputs(CodeLayout.letters(true, false))

        assertTrue("a" in lower && "A" !in lower)
        assertTrue("A" in upper && "a" !in upper)
        assertTrue("1" in upper)
    }

    @Test
    fun ctrlKeyShowsItsArmedState() {
        fun label(ctrlOn: Boolean) =
            CodeLayout.letters(false, ctrlOn).rows.first()
                .first { it.action == KeyAction.CTRL }.label

        assertNotEquals(label(false), label(true))
    }

    @Test
    fun rowWeightsAreReasonableAndNoEmptyOutputs() {
        val pages = listOf(
            CodeLayout.letters(false, false),
            CodeLayout.letters(true, true),
            CodeLayout.symbols()
        )

        for (page in pages) {
            for (row in page.rows) {
                val weight = row.sumOf { it.weight.toDouble() }
                assertTrue("row weight $weight", weight in 8.5..11.5)
            }

            assertTrue(keys(page).all { it.output.isNotEmpty() })
        }
    }
}
