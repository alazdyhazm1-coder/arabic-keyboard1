package com.arabicsmart.keyboard.correction

enum class TokenType { ARABIC_WORD, LATIN_WORD, PROTECTED, SPACE, SYMBOL }

data class Token(val text: String, val type: TokenType, val start: Int) {
    val end: Int get() = start + text.length
}

/** تقسيم بلا فقد: ضمّ نصوص الرموز يعيد النص الأصلي حرفيًا. */
object ArabicTokenizer {

    private val pattern = Regex(
        "(https?://\\S+" +
            "|www\\.\\S+" +
            "|[A-Za-z0-9._%+\\-]+@[A-Za-z0-9.\\-]+\\.[A-Za-z]{2,}" +
            "|@[A-Za-z0-9_]+" +
            "|[0-9\\u0660-\\u0669]+(?:[.,:/\\-][0-9\\u0660-\\u0669]+)*)" +
            "|(\\s+)" +
            "|([\\u0621-\\u065F\\u0670-\\u06D3]+)" +
            "|([A-Za-z]+(?:'[A-Za-z]+)?)"
    )

    fun tokenize(text: String): List<Token> {
        val tokens = ArrayList<Token>()
        var cursor = 0
        for (match in pattern.findAll(text)) {
            val first = match.range.first
            if (first > cursor) {
                tokens.add(Token(text.substring(cursor, first), TokenType.SYMBOL, cursor))
            }
            val type = when {
                match.groups[1] != null -> TokenType.PROTECTED
                match.groups[2] != null -> TokenType.SPACE
                match.groups[3] != null -> TokenType.ARABIC_WORD
                else -> TokenType.LATIN_WORD
            }
            tokens.add(Token(match.value, type, first))
            cursor = match.range.last + 1
        }
        if (cursor < text.length) {
            tokens.add(Token(text.substring(cursor), TokenType.SYMBOL, cursor))
        }
        return tokens
    }
}
