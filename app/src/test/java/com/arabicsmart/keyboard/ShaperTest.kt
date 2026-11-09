package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.display.ArabicGlyphShaper
import com.arabicsmart.keyboard.display.ArabicJoining
import com.arabicsmart.keyboard.display.LogicalTextModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class ShaperTest {

    private fun shape(text: String) = ArabicGlyphShaper.shape(text)

    @Test
    fun formsTableMatchesUnicodeNames() {
        assertEquals(36, ArabicJoining.letters.size)
        for (base in ArabicJoining.letters) {
            val f = ArabicJoining.formsOf(base)
            assertNotNull(f)
            val name = Character.getName(base)
            assertEquals(name + " ISOLATED FORM", Character.getName(f!!.isolatedForm))
            if (f.count >= 2) {
                assertEquals(name + " FINAL FORM", Character.getName(f.finalForm))
            }
            if (f.count == 4) {
                assertEquals(name + " INITIAL FORM", Character.getName(f.initialForm))
                assertEquals(name + " MEDIAL FORM", Character.getName(f.medialForm))
            }
        }
    }

    @Test
    fun lamAlefFormsMatchUnicodeNames() {
        val names = mapOf(
            0x0627 to "ARABIC LIGATURE LAM WITH ALEF",
            0x0622 to "ARABIC LIGATURE LAM WITH ALEF WITH MADDA ABOVE",
            0x0623 to "ARABIC LIGATURE LAM WITH ALEF WITH HAMZA ABOVE",
            0x0625 to "ARABIC LIGATURE LAM WITH ALEF WITH HAMZA BELOW"
        )
        for ((alef, name) in names) {
            val pair = ArabicGlyphShaper.lamAlefForms(alef)!!
            assertEquals(name + " ISOLATED FORM", Character.getName(pair[0]))
            assertEquals(name + " FINAL FORM", Character.getName(pair[1]))
        }
    }

    @Test
    fun basicJoining() {
        assertEquals("\uFE8F", shape("\u0628"))
        assertEquals("\uFE91\uFE90", shape("\u0628\u0628"))
        assertEquals("\uFE91\uFE92\uFE90", shape("\u0628\u0628\u0628"))
        assertEquals("\uFE80", shape("\u0621"))
        assertEquals("\uFE83", shape("\u0623"))
    }

    @Test
    fun wordsFromTheCard() {
        // مرحبا
        assertEquals("\uFEE3\uFEAE\uFEA3\uFE92\uFE8E", shape("\u0645\u0631\u062D\u0628\u0627"))
        // سلام
        assertEquals("\uFEB3\uFEE0\uFE8E\uFEE1", shape("\u0633\u0644\u0627\u0645"))
        // محمد
        assertEquals("\uFEE3\uFEA4\uFEE4\uFEAA", shape("\u0645\u062D\u0645\u062F"))
        // استقبال
        assertEquals(
            "\uFE8D\uFEB3\uFE98\uFED8\uFE92\uFE8E\uFEDD",
            shape("\u0627\u0633\u062A\u0642\u0628\u0627\u0644")
        )
        // مدرسة
        assertEquals("\uFEE3\uFEAA\uFEAD\uFEB3\uFE94", shape("\u0645\u062F\u0631\u0633\u0629"))
    }

    @Test
    fun marksStayWithTheirLetters() {
        assertEquals("\uFE91\u064E\uFE90", shape("\u0628\u064E\u0628"))
        // السَّلَامُ: ثلاث علامات يجب أن تبقى
        val shaped = shape("\u0627\u0644\u0633\u0651\u064E\u0644\u0627\u0645\u064F")
        val marks = shaped.count { it.code in 0x064B..0x065F }
        assertEquals(3, marks)
    }

    @Test
    fun joinControlsAndTatweel() {
        assertEquals("\uFE91", shape("\u0628\u200D"))
        assertEquals("\uFE8F\uFE8F", shape("\u0628\u200C\u0628"))
        assertEquals("\uFE91\u0640\uFE90", shape("\u0628\u0640\u0628"))
        val family = "\uD83D\uDC68\u200D\uD83D\uDC69"
        assertEquals(family, shape(family))
    }

    @Test
    fun nonArabicAndUnsupportedLettersPassThrough() {
        val plain = "hello 123 https://x.com \uD83D\uDE00"
        assertEquals(plain, shape(plain))
        assertEquals("\uFE8F1\uFE8F", shape("\u06281\u0628"))
        assertEquals("\u067E", shape("\u067E"))
        assertEquals("\uFE8F\u067E", shape("\u0628\u067E"))
    }

    @Test
    fun shapingTwiceChangesNothing() {
        val text = "\u0645\u0631\u062D\u0628\u0627 \u0628\u064E\u0628 abc 123"
        val once = shape(text)
        assertEquals(once, shape(once))
    }

    @Test
    fun lamAlefOptionIsOffByDefault() {
        // بلا
        assertEquals("\uFE91\uFEE0\uFE8E", shape("\u0628\u0644\u0627"))
        assertEquals("\uFE91\uFEFC", ArabicGlyphShaper.shape("\u0628\u0644\u0627", lamAlefLigature = true))
        assertEquals("\uFEDF\uFE8E", shape("\u0644\u0627"))
        assertEquals("\uFEFB", ArabicGlyphShaper.shape("\u0644\u0627", lamAlefLigature = true))
    }

    @Test
    fun logicalModelKeepsOffsets() {
        val units = LogicalTextModel.parse("\u0628\u064E\u0628")
        assertEquals(2, units.size)
        assertEquals(listOf(0x064E), units[0].marks)
        assertEquals(0, units[0].sourceStart)
        assertEquals(2, units[0].sourceEnd)
        assertEquals(2, units[1].sourceStart)
        assertEquals(3, units[1].sourceEnd)
    }
}
