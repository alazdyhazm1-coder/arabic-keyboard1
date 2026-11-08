package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.correction.ArabicTokenizer
import com.arabicsmart.keyboard.correction.CorrectionStatus
import com.arabicsmart.keyboard.correction.EditDistance
import com.arabicsmart.keyboard.correction.TextCorrector
import com.arabicsmart.keyboard.correction.TokenType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class CorrectionTest {

    private fun lines(path: String): List<String> =
        File(path).readLines(Charsets.UTF_8)

    private val corrector: TextCorrector by lazy {
        TextCorrector.fromData(
            words = lines("src/main/assets/ar_words.txt"),
            corrections = lines("src/main/assets/ar_corrections.txt"),
            phrases = lines("src/main/assets/ar_phrases.txt")
        )
    }

    @Test
    fun casesFromFile() {
        val failures = ArrayList<String>()
        var count = 0
        for (line in lines("src/test/data/spell_cases.txt")) {
            if (line.isBlank() || line.startsWith("#")) continue
            val parts = line.split("|")
            val input = parts[0].replace("\\n", "\n")
            val expected = parts[1].replace("\\n", "\n")
            val actual = corrector.correct(input).suggested
            count++
            if (actual != expected) failures.add("[$input] expected [$expected] got [$actual]")
        }
        assertTrue("no cases were loaded", count > 10)
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    @Test
    fun statusReflectsConfidence() {
        assertEquals(
            CorrectionStatus.NO_CHANGE,
            corrector.correct("\u0645\u0631\u062D\u0628\u0627").status
        )
        assertEquals(
            CorrectionStatus.CONFIRMED,
            corrector.correct("\u0647\u0627\u0630\u0627 \u0643\u062A\u0627\u0628").status
        )
        assertEquals(
            CorrectionStatus.SUGGESTION,
            corrector.correct("\u0645\u062F\u0631\u0633\u0647 \u0643\u0628\u064A\u0631\u0629").status
        )
    }

    @Test
    fun longTextIsStable() {
        val base = "\u0647\u0630\u0627 \u0643\u062A\u0627\u0628 "
        val text = base.repeat(3000)
        assertEquals(text, corrector.correct(text).suggested)
    }

    @Test
    fun tokenizerIsLossless() {
        val samples = listOf(
            "",
            "a\n\nb  c",
            "\u0645\u0631\u062D\u0628\u0627 hello 123, https://x.com/a?b=1 u@e.com @name \uD83D\uDE00!",
            "  \t ",
            "\u0645\u064E\u0627"
        )
        for (s in samples) {
            assertEquals(s, ArabicTokenizer.tokenize(s).joinToString("") { it.text })
        }
    }

    @Test
    fun urlAndEmailStayWhole() {
        val tokens = ArabicTokenizer.tokenize("see https://x.com/a?b=1 and u@e.com")
        assertTrue(tokens.any { it.type == TokenType.PROTECTED && it.text == "https://x.com/a?b=1" })
        assertTrue(tokens.any { it.type == TokenType.PROTECTED && it.text == "u@e.com" })
    }

    @Test
    fun editDistanceWeights() {
        // مدرسه / مدرسة: ه و ة متشابهتان
        assertEquals(0.4, EditDistance.distance("\u0645\u062F\u0631\u0633\u0647", "\u0645\u062F\u0631\u0633\u0629"), 1e-9)
        // هاذا / هذا: حذف حرف
        assertEquals(1.0, EditDistance.distance("\u0647\u0627\u0630\u0627", "\u0647\u0630\u0627"), 1e-9)
        // كتاب / كاتب: تبديل حرفين متجاورين
        assertEquals(1.0, EditDistance.distance("\u0643\u062A\u0627\u0628", "\u0643\u0627\u062A\u0628"), 1e-9)
    }
}
