package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.keyboard.KeyboardTheme
import com.arabicsmart.keyboard.keyboard.ThemeSlot
import com.arabicsmart.keyboard.keyboard.ToolButtonOverride
import com.arabicsmart.keyboard.keyboard.ToolButtonStyle
import com.arabicsmart.keyboard.keyboard.ToolIds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNotEquals
import org.junit.Test

class ThemeTest {

    @Test
    fun defaultThemeMatchesStable2Colors() {
        val t = KeyboardTheme.DEFAULT

        assertEquals(0xFF1E1E1E.toInt(), t.color(ThemeSlot.KEYBOARD_BG))
        assertEquals(0xFFFFFFFF.toInt(), t.color(ThemeSlot.KEY_TEXT))
        assertEquals(0xFF3A3A3A.toInt(), t.color(ThemeSlot.LETTER_KEY_BG))
        assertEquals(0xFF3A3A3A.toInt(), t.color(ThemeSlot.PUNCTUATION_KEY_BG))
        assertEquals(0xFF3A3A3A.toInt(), t.color(ThemeSlot.SPACE_KEY_BG))
        assertEquals(0xFF505050.toInt(), t.color(ThemeSlot.FUNCTION_KEY_BG))
        assertEquals(0xFF505050.toInt(), t.color(ThemeSlot.BACKSPACE_KEY_BG))
        assertEquals(0xFF505050.toInt(), t.color(ThemeSlot.ENTER_KEY_BG))
        assertEquals(0xFFB0B0B0.toInt(), t.color(ThemeSlot.STATUS_TEXT))
        assertEquals(0xFFFFC107.toInt(), t.color(ThemeSlot.WARNING_TEXT))
        assertEquals(0xFF263238.toInt(), t.color(ThemeSlot.POPUP_BG))
        assertEquals(0xFF2E7D32.toInt(), t.color(ThemeSlot.POPUP_HIGHLIGHT))
    }

    @Test
    fun defaultToolStyleMatchesStable2Chips() {
        val s = KeyboardTheme.DEFAULT.toolStyle(ToolIds.UNDO)

        assertEquals(0xFF37474F.toInt(), s.background)
        assertEquals(0xFFFFFFFF.toInt(), s.icon)
        assertEquals(36, s.heightDp)
        assertEquals(6, s.cornerDp)
        assertEquals(12f, s.textSizeSp, 0f)
        assertEquals(0.4f, s.disabledAlpha, 0f)
    }

    @Test
    fun slotsAreIndependent() {
        val t = KeyboardTheme(
            colors = mapOf(ThemeSlot.LETTER_KEY_BG to 0xFF112233.toInt())
        )

        assertEquals(0xFF112233.toInt(), t.color(ThemeSlot.LETTER_KEY_BG))
        assertEquals(0xFF3A3A3A.toInt(), t.color(ThemeSlot.SPACE_KEY_BG))
        assertEquals(0xFF3A3A3A.toInt(), t.color(ThemeSlot.PUNCTUATION_KEY_BG))
    }

    @Test
    fun slotKeysAreUnique() {
        val keys = ThemeSlot.values().map { it.key }
        assertEquals(keys.size, keys.toSet().size)
    }

    @Test
    fun newToolButtonInheritsBaseStyle() {
        val base = ToolButtonStyle(background = 0xFF010203.toInt(), cornerDp = 10)
        val t = KeyboardTheme(toolBase = base)

        assertEquals(base, t.toolStyle("emoji"))
    }

    @Test
    fun toolOverrideAffectsOnlyThatButton() {
        val t = KeyboardTheme(
            toolOverrides = mapOf(
                ToolIds.SEND to ToolButtonOverride(background = 0xFF445566.toInt())
            )
        )

        assertEquals(0xFF445566.toInt(), t.toolStyle(ToolIds.SEND).background)
        assertEquals(36, t.toolStyle(ToolIds.SEND).heightDp)
        assertNotEquals(
            t.toolStyle(ToolIds.SEND).background,
            t.toolStyle(ToolIds.MODE).background
        )
    }

    @Test
    fun emptyOverrideIsDetected() {
        assertTrue(ToolButtonOverride().isEmpty())
        assertFalse(ToolButtonOverride(cornerDp = 8).isEmpty())
    }

    @Test
    fun overrideWithOneFieldKeepsOtherBaseValues() {
        val base = ToolButtonStyle(heightDp = 40, textSizeSp = 14f)
        val resolved = ToolButtonOverride(heightDp = 50).applyTo(base)

        assertEquals(50, resolved.heightDp)
        assertEquals(14f, resolved.textSizeSp, 0f)
    }

    @Test
    fun knownToolIdsAreListedOnceInOrder() {
        assertEquals(
            listOf(
                ToolIds.UNDO, ToolIds.MODE, ToolIds.STRATEGY, ToolIds.SEND,
                ToolIds.TOOLS, ToolIds.DIRECTION, ToolIds.PAIRS, ToolIds.CODE, ToolIds.CLIPBOARD, ToolIds.RESIZE
            ),
            ToolIds.ALL
        )
    }

    @Test
    fun keyTextSlotsDefaultToWhiteAndAreIndependent() {
        val t = KeyboardTheme(
            colors = mapOf(ThemeSlot.SPACE_KEY_TEXT to 0xFF00FF00.toInt())
        )

        assertEquals(0xFF00FF00.toInt(), t.color(ThemeSlot.SPACE_KEY_TEXT))
        assertEquals(0xFFFFFFFF.toInt(), t.color(ThemeSlot.FUNCTION_KEY_TEXT))
        assertEquals(0xFFFFFFFF.toInt(), t.color(ThemeSlot.PUNCTUATION_KEY_TEXT))
        assertEquals(0xFFFFFFFF.toInt(), t.color(ThemeSlot.KEY_TEXT))
    }
}
