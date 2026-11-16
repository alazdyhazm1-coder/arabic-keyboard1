package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.correction.ArabicTokenizer
import com.arabicsmart.keyboard.correction.TokenType
import com.arabicsmart.keyboard.display.CompatibilityProfile
import com.arabicsmart.keyboard.display.Strategy
import com.arabicsmart.keyboard.display.TextProcessingCoordinator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class RegressionPhrasesTest {

    private val phrases: List<String> by lazy {
        File("src/test/data/card_phrases.txt")
            .readLines(Charsets.UTF_8)
            .filter { it.isNotBlank() && !it.startsWith("#") }
    }

    private val strategies = listOf(Strategy.SHAPED_LOGICAL, Strategy.LEGACY_VISUAL_RTL)

    private fun process(text: String, strategy: Strategy): String =
        TextProcessingCoordinator.process(text, CompatibilityProfile("test", strategy)).finalText

    private fun hasArabic(text: String) = text.any { it.code in 0x0600..0x06FF }

    private fun markCount(text: String) = text.count { it.code in 0x064B..0x065F }

    private fun supplementary(text: String) =
        text.codePoints().toArray().filter { it > 0xFFFF }.sorted()

    @Test
    fun theCardPhrasesAreLoaded() {
        assertTrue("phrases: " + phrases.size, phrases.size >= 20)
    }

    @Test
    fun nativeStrategyPassesEverythingThrough() {
        for (phrase in phrases) {
            assertEquals(phrase, process(phrase, Strategy.NATIVE_UNICODE))
        }
    }

    @Test
    fun noCharacterIsLostOrAdded() {
        val failures = ArrayList<String>()
        for (phrase in phrases) {
            for (strategy in strategies) {
                val result = process(phrase, strategy)
                val before = phrase.codePointCount(0, phrase.length)
                val after = result.codePointCount(0, result.length)
                if (before != after) {
                    failures.add("[$phrase] $strategy: $before -> $after")
                }
            }
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    @Test
    fun protectedAndLatinPartsSurviveVerbatim() {
        val failures = ArrayList<String>()
        for (phrase in phrases) {
            for (strategy in strategies) {
                val result = process(phrase, strategy)
                for (token in ArabicTokenizer.tokenize(phrase)) {
                    val mustSurvive = token.type == TokenType.PROTECTED ||
                        token.type == TokenType.LATIN_WORD
                    if (mustSurvive && !result.contains(token.text)) {
                        failures.add("[$phrase] $strategy lost '${token.text}'")
                    }
                }
            }
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    @Test
    fun diacriticsAndEmojiSurvive() {
        val failures = ArrayList<String>()
        for (phrase in phrases) {
            for (strategy in strategies) {
                val result = process(phrase, strategy)
                if (markCount(phrase) != markCount(result)) {
                    failures.add("[$phrase] $strategy marks")
                }
                if (supplementary(phrase) != supplementary(result)) {
                    failures.add("[$phrase] $strategy emoji")
                }
            }
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    @Test
    fun processingTwiceChangesNothing() {
        val failures = ArrayList<String>()
        for (phrase in phrases) {
            for (strategy in strategies) {
                val once = process(phrase, strategy)
                val twice = process(once, strategy)
                if (once != twice) failures.add("[$phrase] $strategy")
            }
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    @Test
    fun textWithoutArabicIsNeverTouchedAndArabicTextIsProcessed() {
        for (phrase in phrases) {
            for (strategy in strategies) {
                val result = process(phrase, strategy)
                if (hasArabic(phrase)) {
                    assertNotEquals("[$phrase] $strategy was not processed", phrase, result)
                } else {
                    assertEquals(phrase, result)
                }
            }
        }
    }
}
