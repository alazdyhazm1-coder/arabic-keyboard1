package com.arabicsmart.keyboard.correction

object CorrectionData {

    private fun cleanLines(lines: List<String>): List<String> =
        lines.map { it.trim().trimStart('\uFEFF') }
            .filter { it.isNotEmpty() && !it.startsWith("#") }

    fun parseWords(lines: List<String>): List<String> = cleanLines(lines)

    /** سطر: الخطأ|الصواب */
    fun parseCorrections(lines: List<String>): Map<String, String> {
        val map = HashMap<String, String>()
        for (line in cleanLines(lines)) {
            val parts = line.split("|")
            if (parts.size < 2) continue
            val wrong = ArabicNormalizer.lookupKey(parts[0].trim())
            val right = parts[1].trim()
            if (wrong.isNotEmpty() && right.isNotEmpty() && wrong != right) map[wrong] = right
        }
        return map
    }

    /** سطر: العبارة الخاطئة|العبارة الصحيحة|M (اختياري: M للثقة المتوسطة) */
    fun parsePhrases(lines: List<String>): List<PhraseRule> {
        val rules = ArrayList<PhraseRule>()
        for (line in cleanLines(lines)) {
            val parts = line.split("|")
            if (parts.size < 2) continue
            val words = parts[0].trim().split(" ")
                .filter { it.isNotEmpty() }
                .map { ArabicNormalizer.lookupKey(it) }
            val replacement = parts[1].trim()
            if (words.isEmpty() || replacement.isEmpty()) continue
            val confidence =
                if (parts.size > 2 && parts[2].trim() == "M") Confidence.MEDIUM else Confidence.HIGH
            rules.add(PhraseRule(words, replacement, confidence))
        }
        return rules
    }
}

class TextCorrector(
    private val spellChecker: SpellChecker,
    private val grammarChecker: GrammarChecker,
    private val punctuationCorrector: PunctuationCorrector = PunctuationCorrector()
) {

    fun correct(text: String): CorrectionResult {
        if (text.isEmpty()) return CorrectionResult.of(text, emptyList())

        val tokens = ArabicTokenizer.tokenize(text)
        val changes = ArrayList<Change>()

        val phraseChanges = grammarChecker.check(tokens)
        changes.addAll(phraseChanges)

        for (token in tokens) {
            if (token.type != TokenType.ARABIC_WORD) continue
            if (overlapsAny(token.start, token.end, phraseChanges)) continue
            val verdict = spellChecker.check(token.text)
            val replacement = verdict.replacement ?: continue
            val confidence = verdict.confidence ?: continue
            if (replacement != token.text) {
                changes.add(
                    Change(
                        token.start,
                        token.end,
                        token.text,
                        replacement,
                        confidence,
                        verdict.reason ?: "SPELLING"
                    )
                )
            }
        }

        for (change in punctuationCorrector.check(tokens)) {
            if (!overlapsAny(change.start, change.end, phraseChanges)) changes.add(change)
        }

        return CorrectionResult.of(text, changes.sortedBy { it.start })
    }

    private fun overlapsAny(start: Int, end: Int, list: List<Change>): Boolean =
        list.any { start < it.end && it.start < end }

    companion object {
        fun fromData(
            words: List<String>,
            corrections: List<String>,
            phrases: List<String>,
            userWords: UserWords = UserWords()
        ): TextCorrector {
            val dictionary = WordDictionary(CorrectionData.parseWords(words))
            val spell = SpellChecker(dictionary, CorrectionData.parseCorrections(corrections), userWords)
            val grammar = GrammarChecker(CorrectionData.parsePhrases(phrases))
            return TextCorrector(spell, grammar)
        }
    }
}
