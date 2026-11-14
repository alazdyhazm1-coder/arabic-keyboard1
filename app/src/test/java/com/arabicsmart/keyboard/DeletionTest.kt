package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.keyboard.BackspacePolicy
import com.arabicsmart.keyboard.text.UnicodeUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeletionTest {

    // marhaban (with tanween), kayf, haluk, bika, Arabic comma, Arabic question mark
    private val hello = "\u0645\u0631\u062D\u0628\u064B\u0627"
    private val kayf = "\u0643\u064A\u0641"
    private val haluk = "\u062D\u0627\u0644\u0643"
    private val bika = "\u0628\u0643"
    private val comma = "\u060C"
    private val question = "\u061F"

    private fun remainingAfterUnitDelete(text: String): String {
        val length = UnicodeUtils.lastUnitDeleteLength(text)
        return text.substring(0, text.length - length)
    }

    @Test
    fun unitDeletionPreservesTheSeparatorBeforeTheDeletedUnit() {
        assertEquals(5, UnicodeUtils.lastUnitDeleteLength("hello world"))
        assertEquals(7, UnicodeUtils.lastUnitDeleteLength("hello world  "))
        assertEquals(1, UnicodeUtils.lastUnitDeleteLength("a"))
        assertEquals(0, UnicodeUtils.lastUnitDeleteLength(""))
        assertEquals(3, UnicodeUtils.lastUnitDeleteLength("   "))
        assertEquals(1, UnicodeUtils.lastUnitDeleteLength("a\nb"))
    }

    @Test
    fun punctuationSeparatedBySpacesIsAnIndependentUnit() {
        assertEquals(
            "$hello $comma $kayf $haluk ",
            remainingAfterUnitDelete("$hello $comma $kayf $haluk $question")
        )
        assertEquals(
            "$hello $comma $kayf ",
            remainingAfterUnitDelete("$hello $comma $kayf $haluk$question")
        )
        assertEquals(
            "$hello $bika ",
            remainingAfterUnitDelete("$hello $bika $comma")
        )
        assertEquals(
            "$hello ",
            remainingAfterUnitDelete("$hello $bika$comma")
        )
        assertEquals(2, UnicodeUtils.lastUnitDeleteLength("hello !?"))
        assertEquals(1, UnicodeUtils.lastUnitDeleteLength("hello ! ?"))
    }

    @Test
    fun diacriticsRemainPartOfTheirConnectedUnit() {
        assertEquals(3, UnicodeUtils.lastUnitDeleteLength("x \u0628\u064E\u0628"))
        // beh + fatha: one unit made of two UTF-16 units
        assertEquals(2, UnicodeUtils.lastUnitDeleteLength("x \u0628\u064E"))
    }

    @Test
    fun consecutiveEmojiWithoutSpacesFormOneUnit() {
        assertEquals(4, UnicodeUtils.lastUnitDeleteLength("hi \uD83D\uDE00\uD83D\uDE00"))
    }

    @Test
    fun shortDeletionKeepsExistingEmojiSequenceBehavior() {
        val family = "\uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67\u200D\uD83D\uDC66"
        val thumbs = "\uD83D\uDC4D\uD83C\uDFFD"
        assertEquals(family.length, UnicodeUtils.lastDeleteLength("x $family"))
        assertEquals(thumbs.length, UnicodeUtils.lastDeleteLength("x $thumbs"))
    }

    @Test
    fun wordDeletionStartsOnlyAfterOneSecondOfHolding() {
        assertFalse(BackspacePolicy.useWordDelete(0L))
        assertFalse(BackspacePolicy.useWordDelete(999L))
        assertTrue(BackspacePolicy.useWordDelete(1000L))
        assertTrue(BackspacePolicy.useWordDelete(1200L))
    }
}
