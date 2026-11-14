package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.keyboard.BackspacePolicy
import com.arabicsmart.keyboard.text.UnicodeUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeletionTest {

    @Test
    fun unitDeletionPreservesTheSeparatorBeforeTheDeletedUnit() {
        assertEquals(
            5,
            UnicodeUtils.lastUnitDeleteLength("hello world")
        )

        assertEquals(
            7,
            UnicodeUtils.lastUnitDeleteLength("hello world  ")
        )

        assertEquals(
            1,
            UnicodeUtils.lastUnitDeleteLength("a")
        )

        assertEquals(
            0,
            UnicodeUtils.lastUnitDeleteLength("")
        )

        assertEquals(
            3,
            UnicodeUtils.lastUnitDeleteLength("   ")
        )

        assertEquals(
            1,
            UnicodeUtils.lastUnitDeleteLength("a\nb")
        )
    }

    @Test
    fun punctuationSeparatedBySpacesIsAnIndependentUnit() {
        assertEquals(
            1,
            UnicodeUtils.lastUnitDeleteLength("مرحبًا ، كيف حالك ؟")
        )

        assertEquals(
            5,
            UnicodeUtils.lastUnitDeleteLength("مرحبًا ، كيف حالك؟")
        )

        assertEquals(
            1,
            UnicodeUtils.lastUnitDeleteLength("مرحبًا بك ،")
        )

        assertEquals(
            3,
            UnicodeUtils.lastUnitDeleteLength("مرحبًا بك،")
        )

        assertEquals(
            2,
            UnicodeUtils.lastUnitDeleteLength("hello !?")
        )

        assertEquals(
            1,
            UnicodeUtils.lastUnitDeleteLength("hello ! ?")
        )
    }

        @Test
    fun diacriticsRemainPartOfTheirConnectedUnit() {
        assertEquals(
            3,
            UnicodeUtils.lastUnitDeleteLength("x \u0628\u064E\u0628")
        )

        // بَ: الحرف وعلامته وحدة واحدة، وطولها وحدتا UTF-16 لا وحدة واحدة
        assertEquals(
            2,
            UnicodeUtils.lastUnitDeleteLength("x \u0628\u064E")
        )
    }
    
    @Test
    fun shortDeletionKeepsExistingEmojiSequenceBehavior() {
        val family = "\uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67\u200D\uD83D\uDC66"
        val thumbsUpWithSkinTone = "\uD83D\uDC4D\uD83C\uDFFD"

        assertEquals(
            family.length,
            UnicodeUtils.lastDeleteLength("x $family")
        )

        assertEquals(
            thumbsUpWithSkinTone.length,
            UnicodeUtils.lastDeleteLength("x $thumbsUpWithSkinTone")
        )
    }

    @Test
    fun whitespaceDefinesLongDeleteUnitsIncludingPunctuation() {

        fun remainingAfterDelete(text: String): String {
            val length = UnicodeUtils.lastWordDeleteLength(text)
            return text.substring(0, text.length - length)
        }

        assertEquals(
            "مرحبًا ، كيف حالك\u0020",
            remainingAfterDelete("مرحبًا ، كيف حالك ؟")
        )

        assertEquals(
            "مرحبًا ، كيف\u0020",
            remainingAfterDelete("مرحبًا ، كيف حالك؟")
        )

        assertEquals(
            "مرحبًا بك\u0020",
            remainingAfterDelete("مرحبًا بك ،")
        )

        assertEquals(
            "مرحبًا\u0020",
            remainingAfterDelete("مرحبًا بك،")
        )
    }

    @Test
    fun wordDeletionStartsOnlyAfterOneSecondOfHolding() {
        assertFalse(
            BackspacePolicy.useWordDelete(0L)
        )

        assertFalse(
            BackspacePolicy.useWordDelete(999L)
        )

        assertTrue(
            BackspacePolicy.useWordDelete(1000L)
        )

        assertTrue(
            BackspacePolicy.useWordDelete(1200L)
        )
    }
}
