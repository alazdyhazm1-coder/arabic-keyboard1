package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.keyboard.Key
import com.arabicsmart.keyboard.keyboard.KeyAction
import com.arabicsmart.keyboard.keyboard.KeyAlternates
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyAlternatesTest {

    private fun popup(output: String) = KeyAlternates.forKey(Key(output))

    @Test
    fun alefWawAndYehHaveTheirAlternates() {
        assertEquals(
            listOf("\u0623", "\u0625", "\u0622", "\u0671"),
            popup("\u0627")!!.alternates
        )
        assertEquals(listOf("\u0624"), popup("\u0648")!!.alternates)
        assertEquals(listOf("\u0626", "\u0649"), popup("\u064A")!!.alternates)
    }

    @Test
    fun everyArabicLetterGetsTheEightMarks() {
        val beh = popup("\u0628")
        assertNotNull(beh)
        assertTrue(beh!!.alternates.isEmpty())
        assertEquals(8, beh.marks.size)
        assertEquals(8, beh.marks.toSet().size)
        for (mark in beh.marks) {
            assertEquals(
                Character.NON_SPACING_MARK.toInt(),
                Character.getType(mark[0])
            )
        }
    }

    @Test
    fun otherKeysHaveNoPopup() {
        assertNull(popup("a"))
        assertNull(popup("1"))
        assertNull(popup("\u060C"))
        assertNull(popup("\u0644\u0627"))
        assertNull(KeyAlternates.forKey(Key("\u21B5", KeyAction.ENTER)))
        assertNull(KeyAlternates.forKey(Key("\u232B", KeyAction.BACKSPACE)))
    }
}
