package com.arabicsmart.keyboard.clip

import android.view.inputmethod.InputConnection

/** فشل قبل أي محاولة إدراج (beginBatchEdit): الكتلة مؤكد أنها لم تُرسل. */
class ChunkNotSentException(cause: Throwable?) : RuntimeException(cause)

/** فشل بعد بدء الإدراج (commitText أو endBatchEdit): لا يُعرف إن أُدرجت الكتلة أم لا. */
class ChunkUncertainException(cause: Throwable?) : RuntimeException(cause)

/**
 * يدرج كتلة واحدة داخل دفعة تحرير. لا يبتلع أي فشل: كل استثناء يُحوَّل إلى استثناء
 * مصنَّف يوقف جلسة اللصق، وتُحاول endBatchEdit دائمًا بعد beginBatchEdit كتنظيف.
 */
object ChunkCommitter {

    fun commit(
        ic: InputConnection,
        chunk: String,
        authorizeCommit: ((() -> Boolean) -> Boolean) = { effect -> effect() }
    ): Boolean {
        // beginBatchEdit: عند IME ترجع true دائمًا ما دام الطلب أُرسل، وfalse فقط إن لم يعد الاتصال صالحًا.
        // false تعني أن الدفعة لم تبدأ: لا commitText ولا endBatchEdit (لا دفعة لإنهائها).
        val began = try {
            ic.beginBatchEdit()
        } catch (e: Exception) {
            throw ChunkNotSentException(e)
        }

        if (!began) {
            throw ChunkNotSentException(IllegalStateException("beginBatchEdit returned false"))
        }

        var accepted = false
        var commitAttempted = false
        var commitError: Exception? = null

        try {
            accepted = authorizeCommit {
                commitAttempted = true
                ic.commitText(chunk, 1)
            }
        } catch (e: Exception) {
            commitError = e
        }

        // endBatchEdit: عند IME ترجع true ما دام الطلب أُرسل، وfalse فقط إن لم يعد الاتصال صالحًا.
        // أي استثناء أو false يعني أن إنهاء الدفعة فشل، فنتيجة إدراج هذه الكتلة غير مؤكدة
        // (قد تكون أُدرجت)، فنوقف ولا نواصل ولا نخفي السبب الأصلي.
        var endError: Exception? = null
        var ended = false

        try {
            ended = ic.endBatchEdit()
        } catch (e: Exception) {
            endError = e
        }

        if (endError != null || !ended) {
            val end = endError ?: IllegalStateException("endBatchEdit returned false")
            if (!commitAttempted) {
                val failure = ChunkNotSentException(commitError ?: end)
                if (commitError != null) failure.addSuppressed(end)
                throw failure
            }
            val failure = ChunkUncertainException(commitError ?: end)
            if (commitError != null) failure.addSuppressed(end)
            throw failure
        }

        if (commitError != null) {
            if (!commitAttempted) throw ChunkNotSentException(commitError)
            throw ChunkUncertainException(commitError)
        }

        return accepted
    }
}
