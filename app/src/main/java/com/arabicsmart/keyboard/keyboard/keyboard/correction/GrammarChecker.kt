package com.arabicsmart.keyboard.correction

data class PhraseRule(
    val words: List<String>,
    val replacement: String,
    val confidence: Confidence
)

/** قواعد عبارات صريحة فقط، وليس مدققًا نحويًا. */
class GrammarChecker(rules: List<PhraseRule>) {

    private val ordered = rules.sortedByDescending { it.words.size }

    fun check(tokens: List<Token>): List<Change> {
        val out = ArrayList<Change>()
        var i = 0
        while (i < tokens.size) {
            var hitRule: PhraseRule? = null
            var hitEnd = -1
            for (rule in ordered) {
                val end = matchAt(tokens, i, rule)
                if (end >= 0) {
                    hitRule = rule
                    hitEnd = end
                    break
                }
            }
            val rule = hitRule
            if (rule != null) {
                val original = tokens.subList(i, hitEnd + 1).joinToString("") { it.text }
                if (original != rule.replacement) {
                    out.add(
                        Change(
                            tokens[i].start,
                            tokens[hitEnd].end,
                            original,
                            rule.replacement,
                            rule.confidence,
                            "COMMON_PHRASE"
                        )
                    )
                }
                i = hitEnd + 1
            } else {
                i++
            }
        }
        return out
    }

    private fun matchAt(tokens: List<Token>, start: Int, rule: PhraseRule): Int {
        var pos = start
        for ((index, key) in rule.words.withIndex()) {
            if (index > 0) {
                if (pos >= tokens.size) return -1
                val gap = tokens[pos]
                if (gap.type != TokenType.SPACE || gap.text.contains('\n')) return -1
                pos++
            }
            if (pos >= tokens.size) return -1
            val token = tokens[pos]
            if (token.type != TokenType.ARABIC_WORD) return -1
            if (ArabicNormalizer.lookupKey(token.text) != key) return -1
            pos++
        }
        return pos - 1
    }
}
