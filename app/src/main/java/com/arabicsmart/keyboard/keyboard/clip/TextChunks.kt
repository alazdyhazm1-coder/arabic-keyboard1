package com.arabicsmart.keyboard.clip

/** تقسيم النص إلى كتل للصق، كل كتلة تنتهي عند حد مجموعة حروف كاملة ولا تتجاوز حدًا أقصى آمنًا. */
object TextChunks {

    /** الحجم المستهدف للكتلة (وحدات UTF-16). */
    const val DEFAULT_CHUNK = 30_000

    /** أقصى حجم مسموح لأي كتلة (وحدات UTF-16)، أقل بكثير من حد Binder. */
    const val MAX_CHUNK = 60_000

    sealed class ChunkPlan {
        /** كل الكتل جاهزة، وربطها بالترتيب يعيد النص الأصلي كما هو. */
        data class Ready(val chunks: List<String>) : ChunkPlan()

        /**
         * مجموعة حروف واحدة تبدأ عند [start] وطولها [length] وحدة، أكبر من الحد الأقصى.
         * لا تُقسَّم (فتفسد) ولا تُرسل كتلة غير محدودة، فيُرفض اللصق قبل إرسال أي كتلة.
         */
        data class ClusterTooLarge(val start: Int, val length: Int) : ChunkPlan()
    }

    /**
     * يخطط تقسيم [text] إلى كتل حجمها المستهدف [target] وحدها الأقصى [max].
     * وإن اضطُرت كتلة للتوسع إلى نهاية مجموعة حروف فلا تتجاوز [max]، وإلا يُرجَع ClusterTooLarge.
     */
    fun plan(text: String, target: Int = DEFAULT_CHUNK, max: Int = MAX_CHUNK): ChunkPlan {
        val limit = if (max < 2) 2 else max
        val size = minOf(if (target < 2) 2 else target, limit)

        val chunks = ArrayList<String>()
        var start = 0

        while (start < text.length) {
            var end = minOf(start + size, text.length)

            if (end < text.length) {
                // بحث للخلف بلا حد خطوات، كي لا نقطع مقطعًا إلى قطعة صغيرة بسبب مجموعة طويلة.
                val boundary =
                    UnicodeText.boundaryAtOrBefore(text, end, start + 1, Int.MAX_VALUE)

                end = if (boundary > start) {
                    boundary
                } else {
                    UnicodeText.nextBoundaryAfter(text, start)
                }

                if (end - start > limit) {
                    return ChunkPlan.ClusterTooLarge(start, end - start)
                }
            }

            chunks.add(text.substring(start, end))
            start = end
        }

        return ChunkPlan.Ready(chunks)
    }
}
