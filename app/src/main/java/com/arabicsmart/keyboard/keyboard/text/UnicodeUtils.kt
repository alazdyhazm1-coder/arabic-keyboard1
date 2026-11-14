package com.arabicsmart.keyboard.keyboard.text

class UnicodeUtils {
    companion object {
        private const val ZWJ = 0x200D
        private const val VARIATION_SELECTOR_16 = 0xFE0F

        /**
         * دالة مساعدة للتحقق مما إذا كان الحرف يعتبر فاصلاً أو مسافة.
         */
        private fun isSeparator(c: Char): Boolean {
            return c.isWhitespace()
        }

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
         * يحسب عدد وحدات UTF-16 المطلوب حذفها عند الحذف المطوّل.
         *
         * المسافة البيضاء هي الحد الفاصل الوحيد بين وحدات الحذف.
         * لا تمييز بين الحروف وعلامات الترقيم.
         *
         * - المحارف المتصلة دون مسافة تُحذف كوحدة واحدة.
         * - علامات الترقيم المتصلة بالكلمات تُحذف معها.
         * - علامات الترقيم المنفصلة بمسافة تُحذف كوحدات مستقلة.
         * - التشكيل يبقى متصلًا بحروفه.
         * - تُحذف المسافات الواقعة بعد الوحدة الأخيرة معها،
         *   وتُحافظ الخوارزمية على المسافة السابقة لها.
         */
        fun lastWordDeleteLength(before: String): Int {
            if (before.isEmpty()) return 0

            // تجاوز المسافات الواقعة في نهاية النص.
            var end = before.length

            while (end > 0 && before[end - 1].isWhitespace()) {
                end--
            }

            // الرجوع إلى بداية آخر وحدة متصلة.
            var start = end

            while (start > 0 && !before[start - 1].isWhitespace()) {
                start--
            }

            // الطول محسوب بوحدات UTF-16.
            return before.length - start
        }
    }
}
