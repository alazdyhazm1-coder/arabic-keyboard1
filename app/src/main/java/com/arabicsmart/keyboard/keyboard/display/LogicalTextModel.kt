package com.arabicsmart.keyboard.display

/** وحدة منطقية: حرف أساسي مع علاماته التابعة، وموضعها في النص الأصلي. */
data class LogicalUnit(
    val base: Int,
    val marks: List<Int>,
    val joinType: JoinType,
    val sourceStart: Int,
    val sourceEnd: Int
)

object LogicalTextModel {
    fun parse(text: String): List<LogicalUnit> {
        val units = ArrayList<LogicalUnit>()
        var i = 0
        while (i < text.length) {
            val base = text.codePointAt(i)
            var j = i + Character.charCount(base)
            val marks = ArrayList<Int>()
            while (j < text.length) {
                val next = text.codePointAt(j)
                if (!ArabicJoining.isMark(next)) break
                marks.add(next)
                j += Character.charCount(next)
            }
            units.add(LogicalUnit(base, marks, ArabicJoining.joinTypeOf(base), i, j))
            i = j
        }
        return units
    }
}
