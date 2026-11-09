package com.arabicsmart.keyboard.display

import com.arabicsmart.keyboard.correction.ArabicNormalizer

/**
 * يحوّل الحروف العربية إلى صورها السياقية (Presentation Forms-B) بالترتيب المنطقي.
 * لا يعكس شيئًا. النص المُشكَّل سابقًا يمر دون إعادة تشكيل.
 */
object ArabicGlyphShaper {

    // لام ألف: (منفصلة، نهائية)، وهي مطفأة افتراضيًا بحسب البطاقة
    private val lamAlef = mapOf(
        0x0622 to intArrayOf(0xFEF5, 0xFEF6),
        0x0623 to intArrayOf(0xFEF7, 0xFEF8),
        0x0625 to intArrayOf(0xFEF9, 0xFEFA),
        0x0627 to intArrayOf(0xFEFB, 0xFEFC)
    )

    private const val LAM = 0x0644

    fun lamAlefForms(alef: Int): IntArray? = lamAlef[alef]

    fun assignForms(units: List<LogicalUnit>): List<JoinForm> {
        val result = ArrayList<JoinForm>(units.size)
        for (i in units.indices) {
            val unit = units[i]
            val letter = ArabicJoining.formsOf(unit.base)
            if (letter == null) {
                result.add(JoinForm.OTHER)
                continue
            }
            val prev = significant(units, i, -1)
            val next = significant(units, i, 1)
            val canAcceptPrev = unit.joinType == JoinType.DUAL_JOINING ||
                unit.joinType == JoinType.RIGHT_JOINING
            val connectPrev = canAcceptPrev && prev != null &&
                (prev.joinType == JoinType.DUAL_JOINING || prev.joinType == JoinType.JOIN_CAUSING)
            val connectNext = unit.joinType == JoinType.DUAL_JOINING && next != null &&
                (next.joinType == JoinType.DUAL_JOINING ||
                    next.joinType == JoinType.RIGHT_JOINING ||
                    next.joinType == JoinType.JOIN_CAUSING)
            result.add(
                when {
                    connectPrev && connectNext -> JoinForm.MEDIAL
                    connectPrev -> JoinForm.FINAL
                    connectNext -> JoinForm.INITIAL
                    else -> JoinForm.ISOLATED
                }
            )
        }
        return result
    }

    fun shape(text: String, lamAlefLigature: Boolean = false): String {
        if (text.isEmpty()) return text
        val composed = ArabicNormalizer.nfc(text)
        val units = LogicalTextModel.parse(composed)
        val forms = assignForms(units)
        val out = StringBuilder(composed.length)
        var i = 0
        while (i < units.size) {
            val unit = units[i]
            val letter = ArabicJoining.formsOf(unit.base)

            if (unit.base == ArabicJoining.ZWJ || unit.base == ArabicJoining.ZWNJ) {
                if (touchesArabicLetter(units, i)) {
                    for (mark in unit.marks) out.appendCodePoint(mark)
                } else {
                    out.append(composed, unit.sourceStart, unit.sourceEnd)
                }
                i++
                continue
            }

            if (letter == null) {
                out.append(composed, unit.sourceStart, unit.sourceEnd)
                i++
                continue
            }

            if (lamAlefLigature && unit.base == LAM && unit.marks.isEmpty() && i + 1 < units.size) {
                val pair = lamAlef[units[i + 1].base]
                if (pair != null) {
                    val connectPrev = forms[i] == JoinForm.FINAL || forms[i] == JoinForm.MEDIAL
                    out.appendCodePoint(if (connectPrev) pair[1] else pair[0])
                    for (mark in units[i + 1].marks) out.appendCodePoint(mark)
                    i += 2
                    continue
                }
            }

            val chosen = when (forms[i]) {
                JoinForm.MEDIAL -> letter.medialForm
                JoinForm.FINAL -> letter.finalForm
                JoinForm.INITIAL -> letter.initialForm
                else -> letter.isolatedForm
            }
            out.appendCodePoint(chosen)
            for (mark in unit.marks) out.appendCodePoint(mark)
            i++
        }
        return out.toString()
    }

    private fun significant(units: List<LogicalUnit>, index: Int, step: Int): LogicalUnit? {
        var k = index + step
        while (k >= 0 && k < units.size) {
            if (units[k].joinType != JoinType.TRANSPARENT) return units[k]
            k += step
        }
        return null
    }

    // يُحذف ZWJ/ZWNJ بعد استخدامه في الاتصال فقط إذا جاور حرفًا عربيًا،
    // وإلا يبقى (مثل تسلسلات الإيموجي).
    private fun touchesArabicLetter(units: List<LogicalUnit>, index: Int): Boolean {
        val prev = significant(units, index, -1)
        val next = significant(units, index, 1)
        return (prev != null && ArabicJoining.formsOf(prev.base) != null) ||
            (next != null && ArabicJoining.formsOf(next.base) != null)
    }
}
