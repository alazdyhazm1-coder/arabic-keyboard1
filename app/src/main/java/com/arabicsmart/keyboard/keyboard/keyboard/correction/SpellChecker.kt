package com.arabicsmart.keyboard.correction

class SpellChecker(
    private val dictionary: WordDictionary,
    private val knownCorrections: Map<String, String>,
    private val userWords: UserWords = UserWords()
) {

    data class Verdict(
        val replacement: String? = null,
        val confidence: Confidence? = null,
        val reason: String? = null,
        val suggestions: List<String> = emptyList()
    )

    /**
     * الترتيب مقصود:
     * قصيرة أو مشكولة أو في قاموس المستخدم: لا تغيير.
     * خطأ شائع معروف: ثقة مرتفعة.
     * كلمة موجودة في القاموس: لا تغيير.
     * كلمة مجهولة: تُقترح بديلًا بثقة متوسطة فقط إذا كان فرق الإملاء
     * بين حروف متشابهة (ه/ة، ا/أ، ي/ى) وبديلًا واحدًا فقط.
     * غير ذلك: لا تعديل، وتبقى الاقتراحات للشريط فقط.
     */
    fun check(word: String): Verdict {
        val key = ArabicNormalizer.lookupKey(word)
        if (key.length < 2) return Verdict()
        if (ArabicNormalizer.hasDiacritics(word)) return Verdict()
        if (userWords.contains(key)) return Verdict()

        val known = knownCorrections[key]
        if (known != null) {
            return Verdict(known, Confidence.HIGH, "COMMON_MISTAKE", listOf(known))
        }
        if (dictionary.contains(key)) return Verdict()

        val near = dictionary.suggest(key, MAX_SUGGESTION_DISTANCE, MAX_SUGGESTIONS)
        val words = near.map { it.word }
        val close = near.filter { it.distance <= MEDIUM_DISTANCE }
        if (key.length >= MIN_LENGTH_FOR_SUGGESTION && close.size == 1) {
            return Verdict(close[0].word, Confidence.MEDIUM, "POSSIBLE_SPELLING", words)
        }
        return Verdict(suggestions = words)
    }

    private companion object {
        const val MAX_SUGGESTION_DISTANCE = 1.0
        const val MEDIUM_DISTANCE = 0.45
        const val MAX_SUGGESTIONS = 3
        const val MIN_LENGTH_FOR_SUGGESTION = 4
    }
}
