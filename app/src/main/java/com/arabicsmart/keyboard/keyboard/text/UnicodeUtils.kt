package com.arabicsmart.keyboard.text

object UnicodeUtils {
    private const val ZWJ = 0x200D
    private const val VARIATION_SELECTOR_16 = 0xFE0F

    /**
     * Number of UTF-16 units to delete for the last "character" before the cursor.
     * One code point; a composed emoji sequence (ZWJ, skin tone, VS16) goes whole.
     * Arabic diacritics are deleted on their own.
     */
    fun lastDeleteLength(before: CharSequence): Int {
        if (before.isEmpty()) return 0

        var start = before.length -
            Character.charCount(Character.codePointBefore(before, before.length))

        while (start > 0) {
            val current = Character.codePointAt(before, start)

            val prevStart = start -
                Character.charCount(Character.codePointBefore(before, start))

            val previous = Character.codePointAt(before, prevStart)

            val joinsBackward = current == ZWJ ||
                current == VARIATION_SELECTOR_16 ||
                current in 0x1F3FB..0x1F3FF ||
                previous == ZWJ

            if (!joinsBackward) break

            start = prevStart
        }

        return before.length - start
    }

    /**
     * Number of UTF-16 units to delete for the last unit before the cursor.
     * A unit is a run with no whitespace: a word with its attached punctuation
     * and diacritics is one unit; punctuation separated by a space is its own unit.
     * Trailing whitespace goes with the unit; the separator before it stays.
     */
    fun lastUnitDeleteLength(before: CharSequence): Int {
        var i = before.length

        while (i > 0 && isSeparator(before[i - 1])) {
            i--
        }

        // only whitespace: delete it
        if (i == 0) {
            return before.length
        }

        while (i > 0 && !isSeparator(before[i - 1])) {
            i--
        }

        return before.length - i
    }

    /** Old name kept for compatibility. */
    fun lastWordDeleteLength(before: CharSequence): Int {
        return lastUnitDeleteLength(before)
    }

    private fun isSeparator(character: Char): Boolean {
        return character.isWhitespace() || Character.isSpaceChar(character)
    }
}
