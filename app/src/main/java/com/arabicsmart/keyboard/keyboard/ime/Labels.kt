package com.arabicsmart.keyboard.ime

import com.arabicsmart.keyboard.display.Strategy

/** كل النصوص العربية هنا بصيغة رموز Unicode حتى لا يفسدها النسخ واللصق. */
object Labels {
    const val MODE = "\u0648\u0636\u0639 "
    const val FIX = "\u062A\u0635\u062D\u064A\u062D"
    const val SEND_ON = "\u0625\u0631\u0633\u0627\u0644 \u2713"
    const val SEND_OFF = "\u0625\u0631\u0633\u0627\u0644 \u2717"

    const val FIXED = "\u062A\u0645 \u0627\u0644\u0625\u0635\u0644\u0627\u062D"
    const val UNDONE = "\u062A\u0645 \u0627\u0644\u062A\u0631\u0627\u062C\u0639"
    const val NOTHING = "\u0644\u0627 \u062D\u0627\u062C\u0629 \u0644\u0644\u0625\u0635\u0644\u0627\u062D"
    const val READ_FAILED =
        "\u062A\u0639\u0630\u0631\u062A \u0642\u0631\u0627\u0621\u0629 \u0627\u0644\u0646\u0635\u060C \u0644\u0645 \u064A\u0631\u0633\u0644 \u0634\u064A\u0621"
    const val REPLACE_FAILED =
        "\u062A\u0639\u0630\u0631 \u0627\u0633\u062A\u0628\u062F\u0627\u0644 \u0627\u0644\u0646\u0635\u060C \u0644\u0645 \u064A\u0631\u0633\u0644 \u0634\u064A\u0621"
    const val ENGINE_FAILED =
        "\u062A\u0639\u0630\u0631\u062A \u0645\u0639\u0627\u0644\u062C\u0629 \u0627\u0644\u0646\u0635\u060C \u0644\u0645 \u064A\u0631\u0633\u0644 \u0634\u064A\u0621"
    const val SELECTION =
        "\u064A\u0648\u062C\u062F \u0646\u0635 \u0645\u062D\u062F\u062F\u060C \u0623\u0644\u063A \u0627\u0644\u062A\u062D\u062F\u064A\u062F \u0623\u0648\u0644\u0627"
    const val UNDO_FAILED =
        "\u062A\u0639\u0630\u0631 \u0627\u0644\u062A\u0631\u0627\u062C\u0639 \u0644\u0623\u0646 \u0627\u0644\u0646\u0635 \u062A\u063A\u064A\u0631"
    const val MODE1_UNAVAILABLE =
        "\u0627\u0644\u0648\u0636\u0639 1 \u063A\u064A\u0631 \u0645\u062A\u0627\u062D \u0641\u064A \u0647\u0630\u0627 \u0627\u0644\u062D\u0642\u0644\u060C \u0627\u0633\u062A\u062E\u062F\u0645 \u0627\u0644\u0648\u0636\u0639 2"

    fun strategy(s: Strategy): String = when (s) {
        Strategy.NATIVE_UNICODE -> "\u0639\u0627\u062F\u064A"
        Strategy.SHAPED_LOGICAL -> "\u0648\u0635\u0644"
        Strategy.LEGACY_VISUAL_RTL -> "\u0643\u0627\u0645\u0644"
    }

    fun send(verified: Boolean): String = if (verified) SEND_ON else SEND_OFF
}
