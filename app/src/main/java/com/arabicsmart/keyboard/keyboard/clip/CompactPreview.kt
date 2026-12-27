package com.arabicsmart.keyboard.clip

/**
 * تركيب المعاينة المختصرة للصف (8.1 §5.2): بداية النص + «...» + نهايته، بحد أقصى 27 مجموعة محارف
 * لكل طرف (57 مع النقاط). منطق نقي: القياس الفعلي للعرض يُمرَّر دالةً ([Fits]) فلا يعتمد على Android.
 * لا يعدّل النصوص المخزنة؛ الدمج للعرض فقط.
 */
object CompactPreview {

    const val MAX_SIDE = 27
    const val MIN_SIDE = 8
    const val DOTS = "..."

    /** أول عزل اتجاه (FSI) وآخره (PDI): يثبّتان موضع «...» مع النص العربي واللاتيني المختلط. */
    private const val FSI = "\u2068"
    private const val PDI = "\u2069"

    /** أقصى إزاحة (بالمجموعات) للوقوف عند حد كلمة. */
    private const val WORD_SLACK = 5

    enum class Mode {
        /** النص كاملًا بلا نقاط حذف. */
        FULL,

        /** بداية + ... + نهاية. */
        COMPACT,

        /** لا ذيل متاح (ملء خلفي لم يكتمل أو تعذر): بداية النص مع ellipsis آمن. */
        HEAD_ONLY,

        /** لم تتسع حتى 8+3+8: معاينة أحادية السطر تُقتطع بـellipsize النظام لا بقص مجموعات. */
        FALLBACK
    }

    class Result(val text: String, val mode: Mode)

    fun interface Fits {
        fun fits(candidate: String): Boolean
    }

    /** يدمج المسافات والأسطر المتتالية في مسافة واحدة ويقص الأطراف (للعرض فقط). */
    fun normalize(text: String): String {
        val out = StringBuilder(text.length)
        var pendingSpace = false

        for (ch in text) {
            if (Character.isWhitespace(ch) || Character.isSpaceChar(ch)) {
                pendingSpace = out.isNotEmpty()
            } else {
                if (pendingSpace) {
                    out.append(' ')
                    pendingSpace = false
                }

                out.append(ch)
            }
        }

        return out.toString()
    }

    /** يقسم النص إلى مجموعات محارف مركبة بمنطق UnicodeText (لا تُشطر مجموعة). */
    fun clusters(text: String): List<String> {
        val out = ArrayList<String>()
        var i = 0

        while (i < text.length) {
            var next = UnicodeText.nextBoundaryAfter(text, i)

            if (next <= i) {
                next = text.offsetByCodePoints(i, 1)
            }

            out.add(text.substring(i, next))
            i = next
        }

        return out
    }

    /** علامات الاقتطاع التي يضعها UnicodeText.preview على طرفي البداية. */
    private fun stripMarkers(preview: String): String {
        var s = preview

        if (s.startsWith("\u2026")) {
            s = s.substring(1)
        }

        if (s.endsWith("\u2026")) {
            s = s.substring(0, s.length - 1)
        }

        return s
    }

    /**
     * يركّب نص الصف.
     * @param preview حقل preview المخزَّن (بداية النص).
     * @param previewTail ذيل النص المخزَّن: null = لم يُملأ، "" = لا ذيل مطلوب/تعذر.
     * @param charCount عدد نقاط Unicode في النص الكامل.
     * @param fits هل يتسع المرشح في عرض الصف فعليًا دون تصغير الخط.
     */
    fun build(preview: String, previewTail: String?, charCount: Int, fits: Fits): Result {
        val covered = ClipPreview.previewCoversAll(charCount, preview)
        val headText = normalize(stripMarkers(preview))

        if (covered) {
            val all = clusters(headText)

            if (all.size <= 2 * MAX_SIDE + DOTS.length && fits.fits(headText)) {
                return Result(headText, Mode.FULL)
            }

            // النص كله معروف: لا يتجاوز k نصف عدد المجموعات كي لا يتداخل طرفا المعاينة.
            return compact(all, all, fits, (all.size - 1) / 2) ?: Result(headText, Mode.FALLBACK)
        }

        val tailText = if (previewTail.isNullOrEmpty()) null else normalize(previewTail)

        if (tailText.isNullOrEmpty()) {
            return headOnly(headText, fits)
        }

        return compact(clusters(headText), clusters(tailText), fits) ?: Result(headText, Mode.FALLBACK)
    }

    /**
     * معاينة بطاقة المقطع المقفل من الإسقاطين المخزنين فقط.
     * أقل من 54 مجموعة مرئية يُعرض كامل الإسقاط؛ ابتداءً من 54 تُعرض 27 + ... + 27.
     * تعيد null عند غياب ذيل موثوق أو تعذر إثبات أن طرفي الإسقاط لا يتداخلان.
     */
    fun buildLockedCardPreview(preview: String, previewTail: String?, charCount: Int): String? {
        if (preview.isEmpty() ||
            preview.startsWith("\u2026") ||
            preview.contains(UnicodeText.OVERSIZED_MARK)
        ) {
            return null
        }

        val headText = stripMarkers(preview)
        if (headText.isEmpty()) return null

        if (ClipPreview.previewCoversAll(charCount, preview)) {
            return formatLockedCardText(headText)
        }

        // preview المقتطع يجب أن يعلن علامة النهاية؛ وإلا لا نثق بإسقاط البداية.
        if (!preview.endsWith("\u2026")) return null
        val tailText = previewTail?.takeIf { it.isNotEmpty() } ?: return null
        if (tailText.contains(UnicodeText.OVERSIZED_MARK)) return null

        val headClusters = clusters(headText)
        val tailClusters = clusters(tailText)
        if (headClusters.isEmpty() || tailClusters.isEmpty()) return null

        val headCodePoints = headText.codePointCount(0, headText.length)
        val tailCodePoints = tailText.codePointCount(0, tailText.length)
        val overlapCodePoints = headCodePoints + tailCodePoints - charCount

        if (overlapCodePoints > 0) {
            var overlapClusters = 0
            val limit = minOf(headClusters.size, tailClusters.size)
            for (count in 1..limit) {
                val suffix = headClusters.takeLast(count).joinToString("")
                val prefix = tailClusters.take(count).joinToString("")
                if (suffix == prefix && suffix.codePointCount(0, suffix.length) == overlapCodePoints) {
                    overlapClusters = count
                    break
                }
            }
            if (overlapClusters == 0) return null

            // الطرفان يغطيان النص كله مع تداخل موثّق بعدد نقاط Unicode؛ أزل التداخل قبل التطبيع.
            return formatLockedCardText(
                headClusters.joinToString("") + tailClusters.drop(overlapClusters).joinToString("")
            )
        }

        if (overlapCodePoints == 0) {
            return formatLockedCardText(headText + tailText)
        }

        // توجد فجوة وسطية لا تغطيها الإسقاطات: نعرض طرفين موثوقين فقط ولا نخمن الوسط.
        val normalizedHead = clusters(normalize(headText))
        val normalizedTail = clusters(normalize(tailText))
        if (normalizedHead.size < MAX_SIDE || normalizedTail.size < MAX_SIDE) return null

        return isolatedLockedSides(
            normalizedHead.take(MAX_SIDE).joinToString(""),
            normalizedTail.takeLast(MAX_SIDE).joinToString("")
        )
    }

    /** عزل كل طرف مستقلًا كي لا تعيد خوارزمية BiDi ترتيب الحروف حول علامة الحذف. */
    private fun isolatedLockedSides(head: String, tail: String): String =
        FSI + head + PDI + DOTS + FSI + tail + PDI

    private fun formatLockedCardText(text: String): String? {
        val normalized = normalize(text)
        val all = clusters(normalized)
        if (all.isEmpty()) return null

        return if (all.size < 2 * MAX_SIDE) {
            all.joinToString("")
        } else {
            isolatedLockedSides(
                all.take(MAX_SIDE).joinToString(""),
                all.takeLast(MAX_SIDE).joinToString("")
            )
        }
    }

    private fun headOnly(headText: String, fits: Fits): Result {
        val all = clusters(headText)
        var k = minOf(all.size, 2 * MAX_SIDE + DOTS.length)

        while (k >= MIN_SIDE) {
            val candidate = all.subList(0, k).joinToString("") + DOTS

            if (fits.fits(candidate)) {
                return Result(candidate, Mode.HEAD_ONLY)
            }

            k--
        }

        return Result(headText, Mode.FALLBACK)
    }

    private fun compact(head: List<String>, tail: List<String>, fits: Fits, maxSide: Int = MAX_SIDE): Result? {
        var k = minOf(MAX_SIDE, maxSide, head.size, tail.size)

        while (k >= MIN_SIDE) {
            val candidate = compose(head, tail, k)

            if (fits.fits(candidate)) {
                return Result(candidate, Mode.COMPACT)
            }

            k--
        }

        return null
    }

    private fun compose(head: List<String>, tail: List<String>, k: Int): String {
        val h = cutHead(head, k)
        val t = cutTail(tail, k)

        return FSI + h + PDI + DOTS + FSI + t + PDI
    }

    private fun isSpace(cluster: String): Boolean = cluster.isNotEmpty() && cluster.all { Character.isWhitespace(it) }

    /** k مجموعة من البداية، مع تفضيل الوقوف عند حد كلمة ضمن [WORD_SLACK] دون الإخلال بالحد. */
    private fun cutHead(head: List<String>, k: Int): String {
        var end = minOf(k, head.size)

        if (end < head.size && !isSpace(head[end]) && !isSpace(head[end - 1])) {
            var probe = end

            while (probe > 0 && end - probe <= WORD_SLACK && !isSpace(head[probe - 1])) {
                probe--
            }

            if (probe > 0 && end - probe <= WORD_SLACK && isSpace(head[probe - 1])) {
                end = probe - 1
            }
        }

        return head.subList(0, maxOf(end, 1)).joinToString("").trimEnd()
    }

    /** k مجموعة من النهاية، بالقاعدة نفسها. */
    private fun cutTail(tail: List<String>, k: Int): String {
        var start = maxOf(tail.size - k, 0)

        if (start > 0 && !isSpace(tail[start - 1]) && !isSpace(tail[start])) {
            var probe = start

            while (probe < tail.size && probe - start <= WORD_SLACK && !isSpace(tail[probe])) {
                probe++
            }

            if (probe < tail.size - 1 && probe - start <= WORD_SLACK && isSpace(tail[probe])) {
                start = probe + 1
            }
        }

        return tail.subList(minOf(start, tail.size - 1), tail.size).joinToString("").trimStart()
    }
}
