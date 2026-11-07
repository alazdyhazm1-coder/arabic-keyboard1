package com.arabicsmart.keyboard.text

object UnicodeUtils {
    private const val ZWJ = 0x200D
    private const val VARIATION_SELECTOR_16 = 0xFE0F

    /**
     * عدد وحدات UTF-16 التي يجب حذفها لإزالة "الحرف" الأخير قبل المؤشر.
     * يحذف نقطة Unicode واحدة، وإن كانت جزءًا من رمز تعبيري مركّب
     * (ZWJ أو درجة لون أو VS16) يحذف التسلسل كاملًا.
     * علامات التشكيل العربية تُحذف وحدها.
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
}
