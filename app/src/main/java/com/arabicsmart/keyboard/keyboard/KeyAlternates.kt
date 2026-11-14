package com.arabicsmart.keyboard.keyboard

class KeyPopup(val alternates: List<String>, val marks: List<String>)

object KeyAlternates {

    // fatha, fathatan, damma, dammatan, kasra, kasratan, sukun, shadda
    val MARKS = listOf(
        "\u064E", "\u064B", "\u064F", "\u064C",
        "\u0650", "\u064D", "\u0652", "\u0651"
    )

    private val ALTERNATES = mapOf(
        // alef -> alef with hamza above, below, madda, wasla
        "\u0627" to listOf("\u0623", "\u0625", "\u0622", "\u0671"),
        // waw -> waw with hamza
        "\u0648" to listOf("\u0624"),
        // yeh -> yeh with hamza, alef maksura
        "\u064A" to listOf("\u0626", "\u0649")
    )

    /** محتوى قائمة الضغط المطوّل، أو null إن لم يكن المفتاح حرفًا عربيًا مفردًا. */
    fun forKey(key: Key): KeyPopup? {
        if (key.action != KeyAction.CHAR) return null
        val output = key.output
        if (output.length != 1) return null
        val c = output[0]
        if (c < '\u0621' || c > '\u064A') return null
        return KeyPopup(ALTERNATES[output] ?: emptyList(), MARKS)
    }
}
