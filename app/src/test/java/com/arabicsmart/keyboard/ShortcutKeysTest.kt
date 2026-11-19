package com.arabicsmart.keyboard

import android.view.KeyEvent
import com.arabicsmart.keyboard.keyboard.ShortcutKeys
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ShortcutKeysTest {

    @Test
    fun lettersMapToTheirKeyCodes() {
        assertEquals(KeyEvent.KEYCODE_A, ShortcutKeys.keyCodeFor('a'))
        assertEquals(KeyEvent.KEYCODE_Z, ShortcutKeys.keyCodeFor('z'))
        assertEquals(KeyEvent.KEYCODE_C, ShortcutKeys.keyCodeFor('c'))
        assertEquals(KeyEvent.KEYCODE_V, ShortcutKeys.keyCodeFor('v'))
    }

    @Test
    fun upperCaseUsesTheSameCodeButNeedsShift() {
        assertEquals(KeyEvent.KEYCODE_Z, ShortcutKeys.keyCodeFor('Z'))
        assertTrue(ShortcutKeys.needsShift('Z'))
        assertFalse(ShortcutKeys.needsShift('z'))
        assertFalse(ShortcutKeys.needsShift('5'))
    }

    @Test
    fun digitsMapToTheirKeyCodes() {
        assertEquals(KeyEvent.KEYCODE_0, ShortcutKeys.keyCodeFor('0'))
        assertEquals(KeyEvent.KEYCODE_9, ShortcutKeys.keyCodeFor('9'))
        assertEquals(KeyEvent.KEYCODE_5, ShortcutKeys.keyCodeFor('5'))
    }

    @Test
    fun symbolsAndNonLatinCharactersHaveNoCode() {
        for (c in listOf(';', '(', '{', '"', ' ', '\u0628', '\u00E9')) {
            assertNull(ShortcutKeys.keyCodeFor(c))
        }
    }

    @Test
    fun shortcutIdsAreUnique() {
        assertEquals(ShortcutKeys.ALL_IDS.size, ShortcutKeys.ALL_IDS.toSet().size)
    }
}
