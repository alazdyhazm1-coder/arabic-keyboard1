package com.arabicsmart.keyboard.clip

/**
 * جلسة لصق مجزأ (منطق نقي). تتوقف عند تغيّر الحقل أو رفض كتلة أو استثناء أو طلب المستخدم،
 * ولا تعيد المحاولة، ولا تُوصف بالاكتمال إلا إذا أُرسلت كل الكتل.
 * "أُرسلت" تعني قبول النظام لاستدعاء الإدراج فقط، لا أن التطبيق المضيف أبقى النص.
 *
 * رمز الجلسة [startToken] هو الرمز وقت ضغط المستخدم على المقطع (قبل القراءة غير المتزامنة)،
 * لا رمزًا يُلتقط بعد القراءة.
 */
class PasteSession(
    private val chunks: List<String>,
    private val startToken: Int
) {

    enum class State {
        RUNNING,
        COMPLETED,
        STOPPED_FIELD_CHANGED,
        STOPPED_REJECTED,
        STOPPED_BY_USER,
        STOPPED_ERROR
    }

    var state: State = State.RUNNING
        private set

    var sent: Int = 0
        private set

    /**
     * عند STOPPED_ERROR: هل نتيجة الكتلة التالية غير مؤكدة (قد تكون أُدرجت أو لم تُدرج)؟
     * false تعني أن الخطأ وقع قبل أي محاولة إدراج لها.
     */
    var uncertainChunk: Boolean = false
        private set

    val total: Int get() = chunks.size

    /** ينفذ كتلة واحدة. يعيد true إن بقي ما يُرسل. أي استثناء من [commit] يوقف الجلسة. */
    fun step(currentToken: Int, commit: (String) -> Boolean): Boolean {
        if (state != State.RUNNING) {
            return false
        }

        if (currentToken != startToken) {
            state = State.STOPPED_FIELD_CHANGED
            return false
        }

        if (sent >= chunks.size) {
            state = State.COMPLETED
            return false
        }

        val accepted = try {
            commit(chunks[sent])
        } catch (e: ChunkNotSentException) {
            state = State.STOPPED_ERROR
            uncertainChunk = false
            return false
        } catch (e: Exception) {
            // أي استثناء آخر من المنفِّذ: لا نعرف إن أُدرجت الكتلة، فنعدّها غير مؤكدة.
            state = State.STOPPED_ERROR
            uncertainChunk = true
            return false
        }

        if (!accepted) {
            state = State.STOPPED_REJECTED
            return false
        }

        sent++

        if (sent >= chunks.size) {
            state = State.COMPLETED
            return false
        }

        return true
    }

    fun markFieldChanged() {
        if (state == State.RUNNING) {
            state = State.STOPPED_FIELD_CHANGED
        }
    }

    fun markError() {
        if (state == State.RUNNING) {
            state = State.STOPPED_ERROR
        }
    }

    fun stopByUser() {
        if (state == State.RUNNING) {
            state = State.STOPPED_BY_USER
        }
    }

    companion object {
        /**
         * يبدأ جلسة فقط إذا ظل رمز الجلسة الحالي مطابقًا للرمز وقت ضغط المستخدم؛
         * وإلا يعيد null فلا يُرسل شيء إلى الحقل الجديد.
         */
        fun startIfCurrent(
            chunks: List<String>,
            tokenAtClick: Int,
            currentToken: Int
        ): PasteSession? =
            if (tokenAtClick == currentToken) PasteSession(chunks, tokenAtClick) else null
    }
}
