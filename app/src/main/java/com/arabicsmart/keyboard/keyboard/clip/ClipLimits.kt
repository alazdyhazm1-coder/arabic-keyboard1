package com.arabicsmart.keyboard.clip

/** حدود الحافظة وفحصها (منطق نقي). لا اقتطاع ولا حذف تلقائي: الفحص يرفض فقط. */
object ClipLimits {

    const val MAX_CLIPS = 300
    const val MAX_LINES = 10_000
    const val MAX_CODE_POINTS = 1_000_000
    const val MAX_TOTAL_BYTES: Long = 100L * 1024L * 1024L

    enum class Violation {
        TOO_MANY_CLIPS,
        TOO_MANY_LINES,
        TOO_LONG,
        STORAGE_FULL
    }

    data class TextStats(val lines: Int, val codePoints: Int, val bytes: Long)

    fun statsOf(text: String): TextStats = TextStats(
        UnicodeText.lineCount(text),
        UnicodeText.codePointCount(text),
        UnicodeText.utf8Length(text)
    )

    /** الحدود الفردية للمقطع (الأسطر ونقاط Unicode). */
    fun checkPerClip(stats: TextStats): Violation? {
        if (stats.lines > MAX_LINES) {
            return Violation.TOO_MANY_LINES
        }

        if (stats.codePoints > MAX_CODE_POINTS) {
            return Violation.TOO_LONG
        }

        return null
    }

    /**
     * حدود السعة: عدد المقاطع والمساحة الإجمالية.
     * [replacingBytes] حجم المقطع الذي سيُستبدل (للتعديل)، و[isNew] true لمقطع جديد.
     */
    fun checkCapacity(
        stats: TextStats,
        clipCount: Int,
        usedBytes: Long,
        isNew: Boolean,
        replacingBytes: Long = 0L
    ): Violation? {
        if (isNew && clipCount >= MAX_CLIPS) {
            return Violation.TOO_MANY_CLIPS
        }

        if (usedBytes - replacingBytes + stats.bytes > MAX_TOTAL_BYTES) {
            return Violation.STORAGE_FULL
        }

        return null
    }
}
