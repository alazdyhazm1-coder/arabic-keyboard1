package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.display.BidiCompatibilitySerializer
import com.arabicsmart.keyboard.display.CompatibilityProfile
import com.arabicsmart.keyboard.display.Strategy
import com.arabicsmart.keyboard.display.TargetAppProfileRegistry
import com.arabicsmart.keyboard.display.TextProcessingCoordinator
import com.arabicsmart.keyboard.display.TextProcessingSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DirectionTest {

    private fun visual(text: String) = BidiCompatibilitySerializer.toVisual(text)

    @Test
    fun visualOrderFollowsLevels() {
        assertEquals(listOf(3, 2, 1, 0), BidiCompatibilitySerializer.visualOrder(listOf(1, 2, 1, 2)))
        assertEquals(listOf(0, 1, 2), BidiCompatibilitySerializer.visualOrder(listOf(0, 1, 0)))
        assertEquals(listOf(0, 2, 1, 3), BidiCompatibilitySerializer.visualOrder(listOf(0, 1, 1, 0)))
    }

    @Test
    fun arabicWordIsReversedAsClusters() {
        assertEquals("\u0628\u0627", visual("\u0627\u0628"))
        // بَب: العلامة تبقى بعد حرفها
        assertEquals("\u0628\u0628\u064E", visual("\u0628\u064E\u0628"))
    }

    @Test
    fun mixedSentenceKeepsLatinAndNumbers() {
        // اشتريت MWT اليوم بسعر 2500
        val input = "\u0627\u0634\u062A\u0631\u064A\u062A MWT \u0627\u0644\u064A\u0648\u0645 \u0628\u0633\u0639\u0631 2500"
        val expected = "2500 \u0631\u0639\u0633\u0628 \u0645\u0648\u064A\u0644\u0627 MWT \u062A\u064A\u0631\u062A\u0634\u0627"
        assertEquals(expected, visual(input))
    }

    @Test
    fun bracketsAreMirroredInReversedRuns() {
        assertEquals("(\u0628)", visual("(\u0628)"))
        // MWT (لعبة) 2026
        val input = "MWT (\u0644\u0639\u0628\u0629) 2026"
        assertEquals("2026 (\u0629\u0628\u0639\u0644) MWT", visual(input))
    }

    @Test
    fun urlsAreKeptWhole() {
        // زر https://x.com/a?b=1 الآن
        val input = "\u0632\u0631 https://x.com/a?b=1 \u0627\u0644\u0622\u0646"
        assertEquals("\u0646\u0622\u0644\u0627 https://x.com/a?b=1 \u0631\u0632", visual(input))
    }

    @Test
    fun nonArabicLinesAndEmojiClustersSurvive() {
        assertEquals("hello world 123", visual("hello world 123"))
        assertEquals("\uD83D\uDE00 \u0627", visual("\u0627 \uD83D\uDE00"))
    }

    @Test
    fun reorderingKeepsEveryCharacter() {
        val text = "\u0645\u0631\u062D\u0628\u0627 hello 123 \u0628\u0643\u0645 \uD83D\uDE00 .!"
        val before = text.codePoints().toArray().sorted()
        val after = visual(text).codePoints().toArray().sorted()
        assertEquals(before, after)
    }

    @Test
    fun strategiesProduceTheExpectedStages() {
        val beh2 = "\u0628\u0628"
        assertEquals(beh2, TextProcessingCoordinator.process(beh2, CompatibilityProfile("a")).finalText)
        val shaped = CompatibilityProfile("a", Strategy.SHAPED_LOGICAL)
        assertEquals("\uFE91\uFE90", TextProcessingCoordinator.process(beh2, shaped).finalText)
        val legacy = CompatibilityProfile("a", Strategy.LEGACY_VISUAL_RTL)
        assertEquals("\uFE90\uFE91", TextProcessingCoordinator.process(beh2, legacy).finalText)
        assertEquals(
            "\uFE8F\n\uFE8F",
            TextProcessingCoordinator.process("\u0628\n\u0628", legacy).finalText
        )
    }

    @Test
    fun processingTwiceDoesNotReverseAgain() {
        val legacy = CompatibilityProfile("a", Strategy.LEGACY_VISUAL_RTL)
        val once = TextProcessingCoordinator.process("\u0628\u0628", legacy)
        val twice = TextProcessingCoordinator.process(once.finalText, legacy)
        assertEquals(once.finalText, twice.finalText)
        assertTrue(twice.warnings.contains("ALREADY_PROCESSED"))

        val session = TextProcessingSession()
        val first = session.process("\u0628\u0628", legacy)
        val second = session.process(first.finalText, legacy)
        assertEquals(first.finalText, second.finalText)
        assertTrue(second.warnings.isNotEmpty())
    }

    @Test
    fun unknownAppsStayNative() {
        val registry = TargetAppProfileRegistry(TargetAppProfileRegistry.DEFAULTS)
        assertEquals(Strategy.NATIVE_UNICODE, registry.profileFor("some.other.app").strategy)
        assertEquals(Strategy.NATIVE_UNICODE, registry.profileFor(null).strategy)
        assertTrue(registry.profileFor("com.gaijingames.wtm").sendVerified)
    }
}
