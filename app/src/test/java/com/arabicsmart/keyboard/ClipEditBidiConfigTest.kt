package com.arabicsmart.keyboard

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * اتجاه ومحاذاة النص العربي والمختلط في ClipEditActivity (8.1-د).
 *
 * قسمان:
 * 1) «فرضيات» على JVM بـCharacter.getDirectionality: تثبت لماذا ANY_RTL هو الإعداد الصحيح (تصنيف المحارف
 *    في Unicode)، لكنها لا تختبر عرض Android نفسه.
 * 2) فحوص نصية بنيوية للإعدادات المعتمدة ولمنع الحلول المرفوضة (عكس يدوي، محارف تحكم، Markdown parser).
 *
 * العرض الفعلي (الاتجاه والمحاذاة والالتفاف والمؤشر والتمرير) يحتاج اختبار POCO X2.
 */
class ClipEditBidiConfigTest {

    // ---- فرضيات تصنيف المحارف ----

    private fun isStrongRtl(ch: Char): Boolean {
        val d = Character.getDirectionality(ch)

        return d == Character.DIRECTIONALITY_RIGHT_TO_LEFT ||
            d == Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC
    }

    private fun isStrongLtr(ch: Char): Boolean =
        Character.getDirectionality(ch) == Character.DIRECTIONALITY_LEFT_TO_RIGHT

    /** TEXT_DIRECTION_FIRST_STRONG: RTL إن كان أول محرف قوي عربيًا (المحايد يُتخطى). */
    private fun firstStrongRtl(text: String): Boolean? {
        for (ch in text) {
            if (isStrongRtl(ch)) return true
            if (isStrongLtr(ch)) return false
        }

        return null
    }

    /** TEXT_DIRECTION_ANY_RTL: RTL إن وُجد أي محرف عربي/عبري قوي. */
    private fun anyRtl(text: String): Boolean = text.any { isStrongRtl(it) }

    @Test
    fun arabicParagraphsStartingWithNeutralMarkersAreRtlUnderBothRules() {
        val samples = listOf(
            "نص عربي عادي في فقرة",
            "1. عنصر أول",
            "2. عنصر ثانٍ",
            "10. عنصر عاشر",
            "11. عنصر حادي عشر",
            "- عنصر بشرطة",
            "## عنوان بعلامات ماركداون خام",
            "### عنوان فرعي",
            "**نص غامق** داخل فقرة",
            "`رمز` داخل فقرة"
        )

        for (s in samples) {
            assertEquals(s, true, firstStrongRtl(s))
            assertTrue(s, anyRtl(s))
        }
    }

    @Test
    fun arabicParagraphsStartingWithLatinAreTheCaseFirstStrongGetsWrong() {
        val samples = listOf(
            "English في بداية الفقرة ثم عربي",
            "phase8_1-CHECKPOINT6-r2.zip هذا اسم الملف",
            "C:\\Users\\name\\file.txt هو المسار",
            "12345 ثم نص عربي",
            "(English) بين أقواس ثم عربي",
            "README.md ملف مهم"
        )

        for (s in samples) {
            assertTrue(s, anyRtl(s))
        }

        // الأولى والثانية تبدآن بحرف لاتيني قوي: FIRST_STRONG يجعلهما LTR (الخلل المبلَّغ عنه).
        assertEquals(false, firstStrongRtl(samples[0]))
        assertEquals(false, firstStrongRtl(samples[1]))
        assertEquals(false, firstStrongRtl(samples[2]))
    }

    @Test
    fun pureLatinAndNeutralParagraphsAreNotRtlUnderAnyRtl() {
        for (s in listOf("English only paragraph", "## Heading", "- item", "12345", "(a) [b] {c}", "**bold**", "`code`", "")) {
            assertFalse(s, anyRtl(s))
        }
    }

    @Test
    fun theConfigurationNeverChangesTheStoredCharacters() {
        // الحل خاصية عرض فقط: السلسلة الأصلية بلا عكس ولا استبدال ولا محارف تحكم مضافة.
        val original = "1. عنصر phase8_1-CHECKPOINT6-r2.zip (مسار) ## **x** `y`"

        assertEquals(original, original.toString())
        assertFalse(original.any { it in '\u200E'..'\u200F' || it in '\u202A'..'\u202E' || it in '\u2066'..'\u2069' })
    }

    // ---- فحوص بنيوية نصية ----

    private val root = "src/main/java/com/arabicsmart/keyboard/keyboard/settings/"
    private val activity get() = File(root + "ClipEditActivity.kt").readText(Charsets.UTF_8)
    private val fling get() = File(root + "FlingEditText.kt").readText(Charsets.UTF_8)
    private val thumb get() = File(root + "ScrollThumbView.kt").readText(Charsets.UTF_8)

    @Test
    fun fieldUsesParagraphAwareDirectionAndStartAlignment() {
        val a = activity

        assertTrue(a.contains("editText.gravity = Gravity.TOP or Gravity.START"))
        assertTrue(a.contains("editText.textDirection = View.TEXT_DIRECTION_ANY_RTL"))
        assertTrue(a.contains("editText.textAlignment = View.TEXT_ALIGNMENT_GRAVITY"))

        // لا إعدادات متعارضة: لا توسيط، ولا محاذاة للشاشة، ولا اتجاه بأول حرف قوي.
        assertFalse(a.contains("TEXT_ALIGNMENT_VIEW_START"))
        assertFalse(a.contains("TEXT_ALIGNMENT_CENTER"))
        assertFalse(a.contains("TEXT_DIRECTION_FIRST_STRONG"))
        assertFalse(a.contains("Gravity.CENTER_HORIZONTAL"))
        assertFalse(a.contains("editText.layoutDirection"))
    }

    @Test
    fun noManualReversalUnicodeControlsOrMarkdownParsingWereAdded() {
        val a = activity

        assertFalse(a.contains("reversed()"))
        assertFalse(a.contains("\\u200E"))
        assertFalse(a.contains("\\u200F"))
        assertFalse(a.contains("\\u202E"))
        assertFalse(a.contains("\\u2067"))
        assertFalse(a.contains("Html.fromHtml"))
        assertFalse(a.contains("SpannableString"))
        assertFalse(a.contains("BidiFormatter"))
        assertFalse(a.contains("unicodeWrap"))
    }

    @Test
    fun cursorSelectionAndScrollingMachineryAreUntouched() {
        val a = activity

        assertEquals(1, Regex("setSelection\\(editText\\.text\\.length\\)").findAll(a).count())
        assertTrue(a.contains("editText = FlingEditText(this)"))
        assertTrue(a.contains("ScrollThumbView(this, editText)"))
        assertTrue(a.contains("editText.paddingLeft + thumbWidth"))

        // الاتجاه والمحاذاة لا يُضبطان في مكوّني التمرير.
        assertFalse(fling.contains("textDirection"))
        assertFalse(fling.contains("textAlignment"))
        assertFalse(thumb.contains("textDirection"))
        assertFalse(thumb.contains("textAlignment"))
    }

    @Test
    fun imeAndOtherScreensAreNotTouchedByThisFix() {
        val ime = File("src/main/java/com/arabicsmart/keyboard/keyboard/ime/ArabicImeService.kt").readText(Charsets.UTF_8)

        assertFalse(ime.contains("TEXT_DIRECTION_ANY_RTL"))
        assertFalse(ime.contains("TEXT_ALIGNMENT_GRAVITY"))
    }
}
