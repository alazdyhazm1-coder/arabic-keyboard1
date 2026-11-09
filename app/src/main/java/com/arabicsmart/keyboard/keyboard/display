package com.arabicsmart.keyboard.display

import com.arabicsmart.keyboard.correction.ArabicNormalizer

enum class JoinType {
    NON_JOINING, RIGHT_JOINING, DUAL_JOINING, JOIN_CAUSING, TRANSPARENT, NOT_ARABIC
}

enum class JoinForm { ISOLATED, INITIAL, MEDIAL, FINAL, OTHER }

class LetterForms(
    val isolatedForm: Int,
    val finalForm: Int,
    val initialForm: Int,
    val medialForm: Int,
    val count: Int
)

object ArabicJoining {
    const val TATWEEL = 0x0640
    const val ZWJ = 0x200D
    const val ZWNJ = 0x200C

    // (الحرف الأساسي، عدد أشكاله) بترتيب كتلة Presentation Forms-B ابتداءً من U+FE80.
    // 1 = لا يتصل، 2 = يتصل بما قبله فقط، 4 = يتصل من الجهتين.
    private val layout = intArrayOf(
        0x0621, 1, 0x0622, 2, 0x0623, 2, 0x0624, 2, 0x0625, 2, 0x0626, 4, 0x0627, 2,
        0x0628, 4, 0x0629, 2, 0x062A, 4, 0x062B, 4, 0x062C, 4, 0x062D, 4, 0x062E, 4,
        0x062F, 2, 0x0630, 2, 0x0631, 2, 0x0632, 2, 0x0633, 4, 0x0634, 4, 0x0635, 4,
        0x0636, 4, 0x0637, 4, 0x0638, 4, 0x0639, 4, 0x063A, 4, 0x0641, 4, 0x0642, 4,
        0x0643, 4, 0x0644, 4, 0x0645, 4, 0x0646, 4, 0x0647, 4, 0x0648, 2, 0x0649, 2,
        0x064A, 4
    )

    private val forms = HashMap<Int, LetterForms>()

    init {
        var next = 0xFE80
        var i = 0
        while (i < layout.size) {
            val base = layout[i]
            val count = layout[i + 1]
            val form = when (count) {
                1 -> LetterForms(next, next, next, next, 1)
                2 -> LetterForms(next, next + 1, next, next + 1, 2)
                else -> LetterForms(next, next + 1, next + 2, next + 3, 4)
            }
            forms[base] = form
            next += count
            i += 2
        }
    }

    val letters: Set<Int> get() = forms.keys

    fun formsOf(base: Int): LetterForms? = forms[base]

    fun isMark(cp: Int): Boolean =
        ArabicNormalizer.isDiacritic(cp) ||
            Character.getType(cp) == Character.NON_SPACING_MARK.toInt()

    fun isPresentationForm(cp: Int): Boolean =
        cp in 0xFB50..0xFDFF || cp in 0xFE70..0xFEFF

    fun joinTypeOf(cp: Int): JoinType {
        if (isMark(cp)) return JoinType.TRANSPARENT
        if (cp == TATWEEL || cp == ZWJ) return JoinType.JOIN_CAUSING
        val f = forms[cp]
        if (f != null) {
            return when (f.count) {
                4 -> JoinType.DUAL_JOINING
                2 -> JoinType.RIGHT_JOINING
                else -> JoinType.NON_JOINING
            }
        }
        if (cp == ZWNJ || isPresentationForm(cp)) return JoinType.NON_JOINING
        if (cp in 0x0600..0x06FF || cp in 0x0750..0x077F) return JoinType.NON_JOINING
        return JoinType.NOT_ARABIC
    }
}
