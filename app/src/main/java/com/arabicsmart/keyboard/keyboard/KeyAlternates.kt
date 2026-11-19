package com.arabicsmart.keyboard.keyboard

class KeyPopup(
    val alternates: List<String>,
    val marks: List<String>,
    /** نصوص العرض للبدائل التي لا تُرى (مثل الفراغات). */
    val labels: Map<String, String> = emptyMap(),
    /** (نص العرض، معرّف الاختصار) لعناصر تنفّذ اختصارًا لا إدراج نص. */
    val shortcuts: List<Pair<String, String>> = emptyList()
)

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

    // period: question mark, exclamation, colon, Arabic semicolon, ellipsis
    // Arabic comma: Arabic semicolon, Arabic question mark, exclamation, colon
    // Latin comma: semicolon, question mark, exclamation, colon
    private val PUNCTUATION = mapOf(
        "." to listOf("\u061F", "!", ":", "\u061B", "\u2026"),
        "\u060C" to listOf("\u061B", "\u061F", "!", ":"),
        "," to listOf(";", "?", "!", ":"),
        // شرطات طويلة عند الضغط المطوّل على الشرطة
        "-" to listOf("\u2013", "\u2014", "\uFE49"),
        // علامات اقتباس عربية: فتح وإغلاق
        "\"" to listOf("\u00AB", "\u00BB", "\u201C", "\u201D")
    )

    /** محتوى قائمة الضغط المطوّل، أو null إن لم يكن للمفتاح قائمة. */
    // Tab: الضغط المطوّل يستبدل محرف الجدولة بفراغات.
    private val TAB_POPUP = KeyPopup(
        listOf("    ", "  "),
        emptyList(),
        mapOf("    " to "4sp", "  " to "2sp")
    )

    // Undo: الضغط المطوّل يعرض Redo.
    private val REDO_POPUP = KeyPopup(
        emptyList(),
        emptyList(),
        emptyMap(),
        listOf("Redo" to ShortcutKeys.REDO)
    )

    fun forKey(key: Key): KeyPopup? {
        if (key.action == KeyAction.TAB) return TAB_POPUP
        if (key.action == KeyAction.SHORTCUT && key.output == ShortcutKeys.UNDO) return REDO_POPUP

        if (key.action != KeyAction.CHAR) return null
        val output = key.output

        val punctuation = PUNCTUATION[output]
        if (punctuation != null) return KeyPopup(punctuation, emptyList())

        if (output.length != 1) return null
        val c = output[0]
        if (c < '\u0621' || c > '\u064A') return null
        return KeyPopup(ALTERNATES[output] ?: emptyList(), MARKS)
    }
}
