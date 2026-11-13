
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

    /**
     * عدد وحدات UTF-16 اللازمة لحذف الوحدة الأخيرة قبل المؤشر.
     *
     * الوحدة هي كل مجموعة متصلة لا يفصلها فراغ:
     * - الكلمة وعلامة الترقيم المتصلة بها وحدة واحدة.
     * - علامة الترقيم المنفصلة بمسافة وحدة مستقلة.
     * - علامات التشكيل تبقى ضمن الوحدة المتصلة بحروفها.
     *
     * يتجاوز الفراغات الموجودة مباشرة قبل المؤشر، ثم يحذف
     * الوحدة السابقة لها دون حذف الفاصل الذي يسبق تلك الوحدة.
     */
    fun lastUnitDeleteLength(before: CharSequence): Int {
        var i = before.length

        // تجاوز الفراغات الموجودة عند نهاية النص قبل المؤشر.
        while (i > 0 && isSeparator(before[i - 1])) {
            i--
        }

        // إن كان النص كله فراغات، تُحذف الفراغات.
        if (i == 0) {
            return before.length
        }

        // الرجوع حتى بداية آخر وحدة متصلة.
        while (i > 0 && !isSeparator(before[i - 1])) {
            i--
        }

        // لا نحذف الفاصل الذي يسبق الوحدة.
        return before.length - i
    }

    /**
     * اسم قديم أبقيناه للتوافق مع الاختبارات والاستدعاءات السابقة.
     */
    fun lastWordDeleteLength(before: CharSequence): Int {
        return lastUnitDeleteLength(before)
    }

    private fun isSeparator(character: Char): Boolean {
        return character.isWhitespace() || Character.isSpaceChar(character)
    }
}
