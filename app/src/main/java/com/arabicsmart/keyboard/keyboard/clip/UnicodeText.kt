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
    fun isBoundary(text: CharSequence, index: Int): Boolean = isBoundaryWith(text, index, -1)

    /**
     * كـ[isBoundary] مع عدد الرموز الإقليمية المتتالية قبل [index] جاهزًا في [riBefore]
     * (-1 يعني: احسبه عند الحاجة). يستعمله المسير التدريجي للمعاينة كي لا يعيد العدّ الكامل
     * عند كل موضع في سلاسل الأعلام الطويلة.
     */
    private fun isBoundaryWith(text: CharSequence, index: Int, riBefore: Int): Boolean {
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
            val count = if (riBefore >= 0) riBefore else regionalIndicatorsBefore(text, index)

            return count % 2 == 0
        }

        return true
    }

    /**
     * نهاية مجموعة الحروف التي تبدأ عند [pos] (وهو حدّ)، أو -1 إن زاد عدد نقاطها عن
     * [maxCodePoints]. [riBefore] عدد الرموز الإقليمية المتتالية قبل [pos].
     */
    private fun clusterEnd(text: CharSequence, pos: Int, riBefore: Int, maxCodePoints: Int): Int {
        val n = text.length
        val first = Character.codePointAt(text, pos)
        var i = pos + Character.charCount(first)
        var cps = 1
        var ri = if (isRegionalIndicator(first)) riBefore + 1 else 0

        while (i < n) {
            if (isBoundaryWith(text, i, ri)) {
                return i
            }

            val cp = Character.codePointAt(text, i)

            ri = if (isRegionalIndicator(cp)) ri + 1 else 0
            i += Character.charCount(cp)
            cps++

            if (cps > maxCodePoints) {
                return -1
            }
        }

        return n
    }

    /** عدد الرموز الإقليمية المتتالية قبل [end] بعد معالجة المجموعة [pos, end). */
    private fun riAfter(text: CharSequence, pos: Int, end: Int, riBefore: Int): Int {
        var count = 0
        var i = end

        while (i > pos) {
            val cp = Character.codePointBefore(text, i)

            if (!isRegionalIndicator(cp)) {
                return count
            }

            count++
            i -= Character.charCount(cp)
        }

        return riBefore + count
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

    /** أكبر مجموعة حروف (بنقاط Unicode) تُعرض كاملة في المعاينة؛ الأكبر منها تُمثَّل بعلامة. */
    private const val PREVIEW_CLUSTER_LIMIT = 32

    /** علامة تمثّل مجموعة حروف ضخمة لا تُشطر ولا تُعرض كاملة في المعاينة. */
    const val OVERSIZED_MARK = "[\u2026]"

    private fun isBlankChar(c: Char): Boolean =
        Character.isWhitespace(c) || Character.isSpaceChar(c)

    /**
     * معاينة قصيرة للقائمة، حتى [maxCodePoints] نقطة Unicode، ولا تغيّر النص المخزّن ولا الملصوق.
     *
     * - لا تُضغط المسافات ولا تُدمج الأسطر: المسافات الداخلية والبادئة والأسطر الفارغة
     *   تبقى كما هي (مهمة في الأكواد مثل Python). فقط فواصل الأسطر CRLF وCR تُوحَّد إلى LF
     *   في المعاينة وحدها كي تُعرض صحيحة.
     * - إن بدأ النص ببادئة بيضاء أطول من [PREVIEW_LEADING_LIMIT] يُتجاوز الجزء الزائد منها
     *   (حتى بداية سطر المحتوى أو آخر 100 فراغ منها) وتُوضع «…» في أول المعاينة.
     * - تُبنى المعاينة مجموعةً مجموعةً (بحدود المجموعات المعتمدة، وهي ليست تطبيقًا كاملًا لـUAX 29):
     *   لا تُشطر مجموعة، وتتوقف المعاينة قبل أول مجموعة لا تتسع لما تبقى من الميزانية وتُلحق «…».
     * - المجموعة الأكبر من [PREVIEW_CLUSTER_LIMIT] نقطة (مثل حرف تتبعه آلاف علامات التشكيل)
     *   لا تُشطر ولا تُوسَّع بلا حد: تُمثَّل بالعلامة [OVERSIZED_MARK] ويُتخطى جسمها بمسح خطي واحد،
     *   فتظهر بعدها بقية المحتوى المفيد. الذاكرة محدودة دائمًا بحجم المعاينة.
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

        val out = StringBuilder()
        var pos = start
        var budget = maxCodePoints
        var ri = if (start > 0) regionalIndicatorsBefore(text, start) else 0
        var truncated = false

        while (pos < text.length) {
            if (budget <= 0) {
                truncated = true
                break
            }

            val end = clusterEnd(text, pos, ri, PREVIEW_CLUSTER_LIMIT)

            if (end >= 0) {
                val cps = text.codePointCount(pos, end)

                if (cps > budget) {
                    truncated = true
                    break
                }

                out.append(text, pos, end)
                budget -= cps
                ri = riAfter(text, pos, end, ri)
                pos = end
            } else {
                out.append(OVERSIZED_MARK)
                budget -= 1
                pos = clusterEnd(text, pos, ri, Int.MAX_VALUE)
                ri = 0
            }
        }

        val slice = out.toString()
            .replace("\r\n", "\n")
            .replace('\r', '\n')

        return (if (skipped) "\u2026" else "") + slice + (if (truncated) "\u2026" else "")
    }
}
