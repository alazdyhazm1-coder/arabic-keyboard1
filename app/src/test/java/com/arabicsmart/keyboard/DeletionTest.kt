package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.ime.BackspacePolicy
import com.arabicsmart.keyboard.text.UnicodeUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeletionTest {

    @Test
    fun wordLengthSkipsTrailingSpacesThenTakesTheWord() {
        assertEquals(5, UnicodeUtils.lastWordDeleteLength("hello world"))
        assertEquals(7, UnicodeUtils.lastWordDeleteLength("hello world  "))
        assertEquals(1, UnicodeUtils.lastWordDeleteLength("a"))
        assertEquals(0, UnicodeUtils.lastWordDeleteLength(""))
        assertEquals(3, UnicodeUtils.lastWordDeleteLength("   "))
        assertEquals(1, UnicodeUtils.lastWordDeleteLength("a\nb"))
    }

    @Test
    fun arabicMarksAndEmojiStayInsideTheirWord() {
        // مرحبا بكم
        assertEquals(
            3,
            UnicodeUtils.lastWordDeleteLength("\u0645\u0631\u062D\u0628\u0627 \u0628\u0643\u0645")
        )
        // بَب: العلامة جزء من الكلمة
        assertEquals(3, UnicodeUtils.lastWordDeleteLength("x \u0628\u064E\u0628"))
        // رمزان تعبيريان: أربع وحدات UTF-16 لا تنقسم
        assertEquals(4, UnicodeUtils.lastWordDeleteLength("hi \uD83D\uDE00\uD83D\uDE00"))
    }

    @Test
    fun holdingBackspaceSwitchesToWordDeletion() {
        assertFalse(BackspacePolicy.useWordDelete(1))
        assertFalse(BackspacePolicy.useWordDelete(BackspacePolicy.WORD_DELETE_AFTER - 1))
        assertTrue(BackspacePolicy.useWordDelete(BackspacePolicy.WORD_DELETE_AFTER))
    }
}
