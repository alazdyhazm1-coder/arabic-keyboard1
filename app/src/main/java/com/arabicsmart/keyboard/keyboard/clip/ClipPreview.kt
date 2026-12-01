package com.arabicsmart.keyboard.clip

/**
 * ذيل المعاينة المخزّن (preview_tail، المرحلة 8.1 §5.3): آخر [TAIL_CLUSTERS] مجموعة محارف مركبة من
 * النص، للمعاينة فقط. لا يُستخدم بديلًا عن ملف النص الكامل. منطق نقي بلا اعتماد على Android.
 */
object ClipPreview {

    const val TAIL_CLUSTERS = 64

    /** عدد نقاط Unicode التي تغطيها معاينة بداية النص (القيمة الافتراضية في UnicodeText.preview). */
    const val PREVIEW_CODE_POINTS = 200

    private const val MARGIN_CLUSTERS = 8
    private const val INITIAL_WINDOW = 1024L
    private const val MAX_WINDOW = 64L * 1024L
    private const val MAX_CLUSTER_UNITS = 4096

    /**
     * هل تغطي المعاينة المخزّنة النص كاملًا فلا يلزم ذيل؟ فحص محافظ من بيانات الصف وحدها (دون قراءة
     * الملف): نص لا يتجاوز حد المعاينة ولا أثر فيها لاقتطاع أو تجاوز بادئة أو مجموعة ضخمة.
     */
    fun previewCoversAll(charCount: Int, preview: String): Boolean =
        charCount <= PREVIEW_CODE_POINTS &&
            !preview.startsWith("\u2026") &&
            !preview.endsWith("\u2026") &&
            !preview.contains(UnicodeText.OVERSIZED_MARK)

    /**
     * قيمة preview_tail لنص كامل في الذاكرة (الحفظ والتعديل): "" إن غطّت المعاينة النص كله،
     * وإلا آخر [TAIL_CLUSTERS] مجموعة. لا تقرأ القرص.
     */
    fun tailForStore(text: String, charCount: Int, preview: String): String =
        if (previewCoversAll(charCount, preview)) "" else lastClusters(text, TAIL_CLUSTERS, 0) ?: ""

    /**
     * آخر [count] مجموعة من [text]. إن كان [margin] > 0 يُشترط وجود [count]+[margin] مجموعة على الأقل
     * (هامش يحمي من خطأ حدود المجموعات في أول نافذة مقطوعة)، وإلا يعيد null. مع هامش 0 يعيد ما وُجد.
     */
    internal fun lastClusters(text: String, count: Int, margin: Int): String? {
        if (text.isEmpty()) {
            return ""
        }

        val need = count + margin
        val starts = ArrayList<Int>(need)
        var index = text.length

        while (index > 0 && starts.size < need) {
            var boundary = UnicodeText.boundaryAtOrBefore(text, index - 1, 0, MAX_CLUSTER_UNITS)

            if (boundary < 0) {
                // مجموعة أطول من الحد الآمن: تُقصّ عند نقطة Unicode كاملة (للمعاينة فقط).
                boundary = maxOf(0, index - MAX_CLUSTER_UNITS)

                if (boundary > 0 && Character.isLowSurrogate(text[boundary])) {
                    boundary--
                }
            }

            starts.add(boundary)
            index = boundary
        }

        if (margin > 0 && starts.size < need) {
            return null
        }

        val keep = minOf(count, starts.size)

        return text.substring(starts[keep - 1])
    }

    /**
     * يستخرج الذيل من ملف بقراءة نطاقية لآخر نافذة (نحو 1KB، وتتوسع حتى 64KB عند الحاجة) دون تحميل
     * الجسم كاملًا. تُحاذى بداية النافذة على بداية تسلسل UTF-8 فلا يُقطع محرف. يعيد "" عند
     * بايتات تالفة أو ملف فارغ (حالة معالجة نهائية، لا إعادة محاولة).
     */
    fun tailFromSource(source: ClipByteSource): String {
        val length = source.length

        if (length <= 0L) {
            return ""
        }

        var window = INITIAL_WINDOW

        while (true) {
            val size = minOf(window, length)
            val start = length - size
            val bytes = try {
                ClipStreams.readRange(source, start, length) { false }
            } catch (e: java.io.IOException) {
                null
            } ?: return ""

            var skip = 0

            if (start > 0L) {
                while (skip < bytes.size && (bytes[skip].toInt() and 0xC0) == 0x80) {
                    skip++
                }
            }

            val text = try {
                Utf8.decodeStrict(bytes, skip, bytes.size - skip)
            } catch (e: java.io.IOException) {
                return ""
            }

            val whole = start == 0L
            val exhausted = window >= MAX_WINDOW
            val result = lastClusters(text, TAIL_CLUSTERS, if (whole) 0 else MARGIN_CLUSTERS)

            if (result != null) {
                return result
            }

            if (exhausted) {
                // أفضل جهد: بلا هامش (للمعاينة فقط).
                return lastClusters(text, TAIL_CLUSTERS, 0) ?: ""
            }

            window *= 4
        }
    }
}
