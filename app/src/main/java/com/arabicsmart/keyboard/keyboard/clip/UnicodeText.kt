package com.arabicsmart.keyboard.clip

/**
 * عدّ النصوص وقطعها لأغراض الحافظة (منطق نقي بلا Android، فيُختبر على JVM).
 *
 * - الطول بنقاط Unicode (code points) لا بوحدات UTF-16.
 * - الأسطر: LF أو CRLF (فاصل واحد) أو CR منفردة؛ عدد الأسطر = عدد الفواصل + 1.
 * - حدود مجموعات الحروف (grapheme clusters) بدالة مبسطة من كتابتنا، وليست
 *   تطبيقًا كاملًا لمعيار UAX 29. تغطي: أزواج البدائل، والعلامات المركبة
 *   (Mn وMe وMc ومنها تشكيل العربية)، وZWJ وما يليه من رموز تعبيرية، ومحددات
 *   الشكل، ومعدِّلات البشرة، وأزواج المؤشرات الإقليمية (الأعلام)، وCRLF.
 *   ولا تغطي كل الكتابات (مثل تسلسلات Hangul وبعض الكتابات الهندية).
 */
object UnicodeText {

    private const val ZWJ = 0x200D
    private const val ZWNJ = 0x200C
    private const val MAX_SCAN = 64
    private const val MAX_BACK = 4096

    fun codePointCount(text: CharSequence): Int =
        Character.codePointCount(text, 0, text.length)

    fun lineCount(text: CharSequence): Int {
        if (text.isEmpty()) {
            return 0
        }

        var breaks = 0
        var i = 0
        val n = text.length

        while (i < n) {
            val c = text[i]

            if (c == '\r') {
                breaks++

                if (i + 1 < n && text[i + 1] == '\n') {
                    i++
                }
            } else if (c == '\n') {
                breaks++
            }

            i++
        }

        return breaks + 1
    }

    /** حجم النص بصيغة UTF-8 بالبايت؛ البديل غير المزدوج يُعدّ بايتًا واحدًا (كما يكتبه Java: ?). */
    fun utf8Length(text: CharSequence): Long {
        var total = 0L
        var i = 0
        val n = text.length

        while (i < n) {
            val c = text[i]

            if (c.code < 0x80) {
                total += 1
            } else if (c.code < 0x800) {
                total += 2
            } else if (Character.isHighSurrogate(c) &&
                i + 1 < n &&
                Character.isLowSurrogate(text[i + 1])
            ) {
                total += 4
                i++
            } else if (Character.isSurrogate(c)) {
                total += 1
            } else {
                total += 3
            }

            i++
        }

        return total
    }

    // ------------------------------------------------------------------
    // حدود مجموعات الحروف
    // ------------------------------------------------------------------

    private fun isRegionalIndicator(cp: Int): Boolean = cp in 0x1F1E6..0x1F1FF

    private fun isControl(cp: Int): Boolean =
        cp == 0x0D || cp == 0x0A || Character.getType(cp) == Character.CONTROL.toInt()

    private fun isExtend(cp: Int): Boolean {
        val type = Character.getType(cp)

        return type == Character.NON_SPACING_MARK.toInt() ||
            type == Character.ENCLOSING_MARK.toInt() ||
            cp == ZWNJ ||
            cp in 0xFE00..0xFE0F ||
            cp in 0x1F3FB..0x1F3FF ||
            cp in 0xE0020..0xE007F
    }

    private fun isSpacingMark(cp: Int): Boolean =
        Character.getType(cp) == Character.COMBINING_SPACING_MARK.toInt()

    private fun isPictographic(cp: Int): Boolean {
        if (isRegionalIndicator(cp)) {
            return false
        }

        return cp in 0x1F000..0x1FAFF ||
            cp in 0x2600..0x27BF ||
            cp in 0x2300..0x23FF ||
            cp in 0x2B00..0x2BFF ||
            cp == 0x00A9 ||
            cp == 0x00AE ||
            cp == 0x203C ||
            cp == 0x2049 ||
            cp == 0x2122 ||
            cp == 0x2139
    }

    private fun regionalIndicatorsBefore(text: CharSequence, index: Int): Int {
        // عدّ كامل للرموز الإقليمية المتتالية قبل الموضع بلا سقف: الفردية والزوجية هما
        // ما يحدد صحة الحد. التكلفة متناسبة مع طول السلسلة المتصلة، ولا تُستدعى إلا عند
        // موضع بين رمزين إقليميين (المواضع داخل أزواج البدائل تُرفض قبل العدّ).
        var count = 0
        var i = index

        while (i > 0) {
            val cp = Character.codePointBefore(text, i)

            if (!isRegionalIndicator(cp)) {
                break
            }

            count++
            i -= Character.charCount(cp)
        }

        return count
    }

    /** هل قبل ZWJ (الواقع عند [zwjIndex]) رمز تصويري، متجاوزًا العلامات الممتدة؟ */
    private fun pictographicBeforeZwj(text: CharSequence, zwjIndex: Int): Boolean {
        var i = zwjIndex
        var steps = 0

        while (i > 0 && steps < MAX_SCAN) {
            val cp = Character.codePointBefore(text, i)

            if (isExtend(cp)) {
                i -= Character.charCount(cp)
                steps++
                continue
            }

            return isPictographic(cp)
        }

        return false
    }

    /** هل الفاصل عند [index] (بين المحرف قبله والمحرف عنده) حدّ مجموعة حروف؟ */
    fun isBoundary(text: CharSequence, index: Int): Boolean {
        val n = text.length

        if (index <= 0 || index >= n) {
            return true
        }

        if (Character.isHighSurrogate(text[index - 1]) &&
            Character.isLowSurrogate(text[index])
        ) {
            return false
        }

        val prev = Character.codePointBefore(text, index)
        val next = Character.codePointAt(text, index)

        if (prev == 0x0D && next == 0x0A) {
            return false
        }

        if (isControl(prev) || isControl(next)) {
            return true
        }

        if (isExtend(next) || next == ZWJ || isSpacingMark(next)) {
            return false
        }

        if (prev == ZWJ &&
            isPictographic(next) &&
            pictographicBeforeZwj(text, index - Character.charCount(prev))
        ) {
            return false
        }

        if (isRegionalIndicator(prev) && isRegionalIndicator(next)) {
            // داخل الزوج (عدد فردي قبل الفاصل) لا حدّ، وبعد زوج كامل حدّ.
            return regionalIndicatorsBefore(text, index) % 2 == 0
        }

        return true
    }

    /**
     * أكبر حدّ لا يتجاوز [index] ويكون أكبر من أو يساوي [floor]،
     * أو -1 إن لم يوجد حدّ في هذا المدى.
     */
    fun boundaryAtOrBefore(
        text: CharSequence,
        index: Int,
        floor: Int = 0,
        maxSteps: Int = MAX_BACK
    ): Int {
        var i = index.coerceIn(0, text.length)
        var steps = 0

        while (i >= floor && steps < maxSteps) {
            if (isBoundary(text, i)) {
                return i
            }

            i--
            steps++
        }

        return -1
    }

    /** أصغر حدّ أكبر من [from] (أو طول النص). */
    fun nextBoundaryAfter(text: CharSequence, from: Int): Int {
        var i = from + 1

        while (i < text.length) {
            if (isBoundary(text, i)) {
                return i
            }

            i++
        }

        return text.length
    }

    // ------------------------------------------------------------------
    // المعاينة
    // ------------------------------------------------------------------

    /** أطول بادئة بيضاء تُعرض كما هي في المعاينة؛ ما زاد عنها يُتجاوز (للمعاينة فقط). */
    private const val PREVIEW_LEADING_LIMIT = 100

    private fun isBlankChar(c: Char): Boolean =
        Character.isWhitespace(c) || Character.isSpaceChar(c)

    /**
     * معاينة قصيرة للقائمة، حتى [maxCodePoints] نقطة Unicode، ولا تغيّر النص المخزّن ولا الملصوق.
     *
     * - لا تُضغط المسافات ولا تُدمج الأسطر: المسافات الداخلية والبادئة والأسطر الفارغة
     *   تبقى كما هي (مهمة في الأكواد مثل Python). فقط فواصل الأسطر CRLF وCR تُوحَّد إلى LF
     *   في المعاينة وحدها كي تُعرض صحيحة.
     * - إن بدأ النص ببادئة بيضاء أطول من [PREVIEW_LEADING_LIMIT] يُتجاوز الجزء الزائد منها
     *   (بحد أقصى حتى بداية سطر المحتوى أو آخر 100 فراغ منها) وتُوضع «…» في أول المعاينة
     *   للدلالة على الجزء المتجاوز، فلا تكون المعاينة فارغة وهناك محتوى.
     * - يُقطع الطول عند حد مجموعة حروف كاملة (لا في وسط زوج بدائل ولا رمز تعبيري ولا تشكيل)
     *   وتُلحق «…» إن حدث اقتطاع.
     */
    fun preview(text: String, maxCodePoints: Int = 200): String {
        var first = 0

        while (first < text.length && isBlankChar(text[first])) {
            first++
        }

        if (first >= text.length) {
            return ""
        }

        var start = 0
        var skipped = false

        if (first > PREVIEW_LEADING_LIMIT) {
            var lineStart = first

            while (lineStart > 0 && text[lineStart - 1] != '\n' && text[lineStart - 1] != '\r') {
                lineStart--
            }

            start = maxOf(lineStart, first - PREVIEW_LEADING_LIMIT)
            skipped = true
        }

        var end = text.length
        var truncated = false

        if (text.codePointCount(start, text.length) > maxCodePoints) {
            end = text.offsetByCodePoints(start, maxCodePoints)

            val boundary = boundaryAtOrBefore(text, end, start + 1)

            end = if (boundary > start) boundary else nextBoundaryAfter(text, start)
            truncated = true
        }

        val slice = text.substring(start, end)
            .replace("\r\n", "\n")
            .replace('\r', '\n')

        return (if (skipped) "\u2026" else "") + slice + (if (truncated) "\u2026" else "")
    }
}
