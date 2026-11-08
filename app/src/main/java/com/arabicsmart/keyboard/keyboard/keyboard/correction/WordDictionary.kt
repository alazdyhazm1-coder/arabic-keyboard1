package com.arabicsmart.keyboard.correction

data class Suggestion(val word: String, val distance: Double)

/** مسافة تحرير (Damerau-Levenshtein) بتكلفة مخفضة للحروف المتشابهة إملائيًا. */
object EditDistance {
    private val groups = listOf(
        "\u0627\u0623\u0625\u0622\u0671", // ا أ إ آ ٱ
        "\u0647\u0629",                   // ه ة
        "\u064A\u0649\u0626",             // ي ى ئ
        "\u0648\u0624",                   // و ؤ
        "\u0636\u0638",                   // ض ظ
        "\u0630\u0632",                   // ذ ز
        "\u0633\u0635",                   // س ص
        "\u062A\u0637"                    // ت ط
    )

    private fun substitutionCost(a: Char, b: Char): Double {
        if (a == b) return 0.0
        for (group in groups) {
            if (group.indexOf(a) >= 0 && group.indexOf(b) >= 0) return 0.4
        }
        return 1.0
    }

    fun distance(a: String, b: String): Double {
        val n = a.length
        val m = b.length
        val d = Array(n + 1) { DoubleArray(m + 1) }
        for (i in 0..n) d[i][0] = i.toDouble()
        for (j in 0..m) d[0][j] = j.toDouble()
        for (i in 1..n) {
            for (j in 1..m) {
                val substitution = d[i - 1][j - 1] + substitutionCost(a[i - 1], b[j - 1])
                var best = minOf(d[i - 1][j] + 1.0, d[i][j - 1] + 1.0, substitution)
                if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) {
                    best = minOf(best, d[i - 2][j - 2] + 1.0)
                }
                d[i][j] = best
            }
        }
        return d[n][m]
    }
}

class WordDictionary(words: Collection<String>) {
    private val keys = LinkedHashSet<String>()

    init {
        for (word in words) {
            val key = ArabicNormalizer.lookupKey(word)
            if (key.isNotEmpty()) keys.add(key)
        }
    }

    val size: Int get() = keys.size

    fun contains(word: String): Boolean = ArabicNormalizer.lookupKey(word) in keys

    fun suggest(word: String, maxDistance: Double, limit: Int): List<Suggestion> {
        val key = ArabicNormalizer.lookupKey(word)
        val found = ArrayList<Suggestion>()
        for (candidate in keys) {
            if (Math.abs(candidate.length - key.length) > 1) continue
            val d = EditDistance.distance(key, candidate)
            if (d <= maxDistance + 1e-9) found.add(Suggestion(candidate, d))
        }
        return found
            .sortedWith(compareBy<Suggestion>({ it.distance }, { it.word }))
            .take(limit)
    }
}

/** قاموس المستخدم. التخزين الدائم يأتي في 2ب. */
class UserWords(initial: Collection<String> = emptyList()) {
    private val words = LinkedHashSet<String>()

    init {
        for (word in initial) add(word)
    }

    fun add(word: String): Boolean {
        val key = ArabicNormalizer.lookupKey(word.trim())
        return key.isNotEmpty() && words.add(key)
    }

    fun remove(word: String): Boolean =
        words.remove(ArabicNormalizer.lookupKey(word.trim()))

    fun contains(word: String): Boolean = ArabicNormalizer.lookupKey(word) in words

    fun all(): List<String> = words.toList()
}
