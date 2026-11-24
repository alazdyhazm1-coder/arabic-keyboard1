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

    fun commit(ic: InputConnection, chunk: String): Boolean {
        try {
            ic.beginBatchEdit()
        } catch (e: Exception) {
            throw ChunkNotSentException(e)
        }

        var accepted = false
        var commitError: Exception? = null

        try {
            accepted = ic.commitText(chunk, 1)
        } catch (e: Exception) {
            commitError = e
        }

        try {
            ic.endBatchEdit()
        } catch (e: Exception) {
            // فشل إنهاء الدفعة: نتيجة إدراج هذه الكتلة غير مؤكدة، فلا نواصل ولا نخفي السبب.
            val failure = ChunkUncertainException(commitError ?: e)

            if (commitError != null) {
                failure.addSuppressed(e)
            }

            throw failure
        }

        if (commitError != null) {
            throw ChunkUncertainException(commitError)
        }

        return accepted
    }
}
