package com.arabicsmart.keyboard.display

enum class Dir { RTL, LTR, NEUTRAL }

object DirectionalRunAnalyzer {

    fun classify(cluster: String): Dir {
        val cp = cluster.codePointAt(0)
        return when (Character.getDirectionality(cp)) {
            Character.DIRECTIONALITY_RIGHT_TO_LEFT,
            Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC -> Dir.RTL
            Character.DIRECTIONALITY_LEFT_TO_RIGHT,
            Character.DIRECTIONALITY_EUROPEAN_NUMBER,
            Character.DIRECTIONALITY_ARABIC_NUMBER -> Dir.LTR
            else -> Dir.NEUTRAL
        }
    }

    /**
     * مستوى العرض لكل وحدة:
     * يمينية = 1، ولاتينية/رقمية = 2 في فقرة يمينية و0 في فقرة يسارية.
     * المحايد بين اتجاهين متطابقين يتبعهما، وإلا يتبع اتجاه الفقرة.
     */
    fun levels(dirs: List<Dir>, paragraphRtl: Boolean): IntArray {
        val n = dirs.size
        val levels = IntArray(n)
        val paragraphDir = if (paragraphRtl) Dir.RTL else Dir.LTR
        var i = 0
        while (i < n) {
            if (dirs[i] != Dir.NEUTRAL) {
                levels[i] = levelFor(dirs[i], paragraphRtl)
                i++
                continue
            }
            var j = i
            while (j < n && dirs[j] == Dir.NEUTRAL) j++
            val before = if (i > 0) dirs[i - 1] else paragraphDir
            val after = if (j < n) dirs[j] else paragraphDir
            val resolved = if (before == after) before else paragraphDir
            for (k in i until j) levels[k] = levelFor(resolved, paragraphRtl)
            i = j
        }
        return levels
    }

    private fun levelFor(dir: Dir, paragraphRtl: Boolean): Int =
        if (dir == Dir.RTL) 1 else if (paragraphRtl) 2 else 0
}
