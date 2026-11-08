package com.arabicsmart.keyboard.correction

/**
 * يعالج المسافات حول علامات الترقيم العربية فقط، بين كلمتين عربيتين.
 * لا يلمس الروابط ولا الأرقام ولا النصوص اللاتينية.
 */
class PunctuationCorrector {

    fun check(tokens: List<Token>): List<Change> {
        val out = ArrayList<Change>()
        for (i in tokens.indices) {
            val token = tokens[i]
            val prev = tokens.getOrNull(i - 1)
            val next = tokens.getOrNull(i + 1)

            if (token.type == TokenType.SPACE) {
                val plain = !token.text.contains('\n') && !token.text.contains('\r')
                val afterWord = prev != null && prev.type == TokenType.ARABIC_WORD
                if (plain && afterWord && next != null) {
                    if (next.type == TokenType.SYMBOL && isMarkBefore(next.text)) {
                        out.add(
                            Change(token.start, token.end, token.text, "", Confidence.HIGH, "SPACE_BEFORE_MARK")
                        )
                    } else if (next.type == TokenType.ARABIC_WORD && token.text.length > 1) {
                        out.add(
                            Change(token.start, token.end, token.text, " ", Confidence.HIGH, "REPEATED_SPACES")
                        )
                    }
                }
            } else if (token.type == TokenType.SYMBOL) {
                val single = token.text.length == 1 && token.text[0] in MARKS_NEEDING_SPACE_AFTER
                val between = prev != null && prev.type == TokenType.ARABIC_WORD &&
                    next != null && next.type == TokenType.ARABIC_WORD
                if (single && between) {
                    out.add(
                        Change(token.end, token.end, "", " ", Confidence.HIGH, "SPACE_AFTER_MARK")
                    )
                }
            }
        }
        return out
    }

    private fun isMarkBefore(symbol: String): Boolean {
        val first = symbol[0]
        if (first !in MARKS_WITHOUT_SPACE_BEFORE) return false
        return !(first == '.' && symbol.length > 1)
    }

    private companion object {
        // ، ؛ ؟ . !
        const val MARKS_WITHOUT_SPACE_BEFORE = "\u060C\u061B\u061F.!"
        // ، ؛ ؟
        const val MARKS_NEEDING_SPACE_AFTER = "\u060C\u061B\u061F"
    }
}
