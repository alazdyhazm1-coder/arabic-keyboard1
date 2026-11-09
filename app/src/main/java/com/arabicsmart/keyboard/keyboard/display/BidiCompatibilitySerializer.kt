package com.arabicsmart.keyboard.display

import com.arabicsmart.keyboard.correction.ArabicTokenizer
import com.arabicsmart.keyboard.correction.TokenType

/**
 * يحوّل سطرًا منطقيًا إلى ترتيب بصري (من اليسار لليمين) لمحرك لا يطبّق خوارزمية الاتجاه.
 * الروابط والأرقام والبريد وأسماء المستخدمين تُحفظ حرفيًا.
 */
object BidiCompatibilitySerializer {
    private const val PLACEHOLDER_START = 0xE000
    private const val PLACEHOLDER_END = 0xF8FF

    fun toVisual(line: String, forceRtlBase: Boolean = true): String {
        if (line.isEmpty()) return line
        val (masked, protectedTexts) = protect(line)
        val clusters = GraphemeClusters.split(masked)
        val dirs = clusters.map { DirectionalRunAnalyzer.classify(it) }
        if (dirs.none { it == Dir.RTL }) return line
        val rtl = if (forceRtlBase) true else firstStrongIsRtl(dirs)
        val levels = DirectionalRunAnalyzer.levels(dirs, rtl)
        return restore(reorder(clusters, levels), protectedTexts)
    }

    /** ترتيب عرض المقاطع من اليسار لليمين (قاعدة L2 في UAX #9). */
    fun visualOrder(levels: List<Int>): List<Int> {
        val order = ArrayList<Int>(levels.indices.toList())
        val maxLevel = levels.maxOrNull() ?: return order
        val minOdd = levels.filter { it % 2 == 1 }.minOrNull() ?: return order
        var level = maxLevel
        while (level >= minOdd) {
            var i = 0
            while (i < order.size) {
                if (levels[order[i]] >= level) {
                    var j = i
                    while (j < order.size && levels[order[j]] >= level) j++
                    order.subList(i, j).reverse()
                    i = j
                } else {
                    i++
                }
            }
            level--
        }
        return order
    }

    private fun firstStrongIsRtl(dirs: List<Dir>): Boolean {
        for (d in dirs) {
            if (d == Dir.RTL) return true
            if (d == Dir.LTR) return false
        }
        return true
    }

    private fun reorder(clusters: List<String>, levels: IntArray): String {
        val runs = ArrayList<List<String>>()
        val runLevels = ArrayList<Int>()
        var i = 0
        while (i < clusters.size) {
            var j = i
            while (j < clusters.size && levels[j] == levels[i]) j++
            runs.add(clusters.subList(i, j))
            runLevels.add(levels[i])
            i = j
        }
        val builder = StringBuilder()
        for (index in visualOrder(runLevels)) {
            val run = runs[index]
            if (runLevels[index] % 2 == 1) {
                for (k in run.indices.reversed()) builder.append(mirror(run[k]))
            } else {
                for (cluster in run) builder.append(cluster)
            }
        }
        return builder.toString()
    }

    private fun mirror(cluster: String): String {
        if (cluster.length != 1) return cluster
        val mirrored = when (cluster[0]) {
            '(' -> ')'
            ')' -> '('
            '[' -> ']'
            ']' -> '['
            '{' -> '}'
            '}' -> '{'
            '<' -> '>'
            '>' -> '<'
            '\u00AB' -> '\u00BB'
            '\u00BB' -> '\u00AB'
            '\u2039' -> '\u203A'
            '\u203A' -> '\u2039'
            else -> return cluster
        }
        return mirrored.toString()
    }

    private fun protect(line: String): Pair<String, List<String>> {
        if (line.any { it.code in PLACEHOLDER_START..PLACEHOLDER_END }) {
            return Pair(line, emptyList())
        }
        val protectedTexts = ArrayList<String>()
        val builder = StringBuilder(line.length)
        for (token in ArabicTokenizer.tokenize(line)) {
            if (token.type == TokenType.PROTECTED &&
                protectedTexts.size < PLACEHOLDER_END - PLACEHOLDER_START
            ) {
                builder.append((PLACEHOLDER_START + protectedTexts.size).toChar())
                protectedTexts.add(token.text)
            } else {
                builder.append(token.text)
            }
        }
        return Pair(builder.toString(), protectedTexts)
    }

    private fun restore(visual: String, protectedTexts: List<String>): String {
        if (protectedTexts.isEmpty()) return visual
        val builder = StringBuilder(visual.length)
        for (ch in visual) {
            val index = ch.code - PLACEHOLDER_START
            if (ch.code in PLACEHOLDER_START..PLACEHOLDER_END && index < protectedTexts.size) {
                builder.append(protectedTexts[index])
            } else {
                builder.append(ch)
            }
        }
        return builder.toString()
    }
}
