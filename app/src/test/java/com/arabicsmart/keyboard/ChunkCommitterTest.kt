package com.arabicsmart.keyboard

import android.view.inputmethod.InputConnection
import com.arabicsmart.keyboard.clip.ChunkCommitter
import com.arabicsmart.keyboard.clip.ChunkNotSentException
import com.arabicsmart.keyboard.clip.ChunkUncertainException
import com.arabicsmart.keyboard.clip.PasteSession
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** اتصال إدخال وهمي يسجل الاستدعاءات ويفشل عند رقم استدعاء محدد (يبدأ العدّ من 1). */
private class FakeIc(
    private val failBeginAt: Int = 0,
    private val failCommitAt: Int = 0,
    private val failEndAt: Int = 0,
    private val commitResult: Boolean = true
) {
    val log = ArrayList<String>()
    private var begins = 0
    private var commits = 0
    private var ends = 0

    val connection: InputConnection = Proxy.newProxyInstance(
        InputConnection::class.java.classLoader,
        arrayOf(InputConnection::class.java),
        InvocationHandler { _, method, _ ->
            log.add(method.name)

            when (method.name) {
                "beginBatchEdit" -> {
                    begins++
                    if (begins == failBeginAt) throw IllegalStateException("begin")
                    true
                }

                "commitText" -> {
                    commits++
                    if (commits == failCommitAt) throw IllegalStateException("commit")
                    commitResult
                }

                "endBatchEdit" -> {
                    ends++
                    if (ends == failEndAt) throw IllegalStateException("end")
                    true
                }

                else -> null
            }
        }
    ) as InputConnection

    fun count(name: String): Int = log.count { it == name }
}

class ChunkCommitterTest {

    @Test
    fun successfulChunkIsBeginCommitEnd() {
        val ic = FakeIc()

        assertTrue(ChunkCommitter.commit(ic.connection, "x"))
        assertEquals(listOf("beginBatchEdit", "commitText", "endBatchEdit"), ic.log)
    }

    @Test
    fun rejectedChunkReturnsFalseAndStillEndsTheBatch() {
        val ic = FakeIc(commitResult = false)

        assertFalse(ChunkCommitter.commit(ic.connection, "x"))
        assertEquals(listOf("beginBatchEdit", "commitText", "endBatchEdit"), ic.log)
    }

    @Test
    fun beginFailureMeansNothingWasAttempted() {
        val ic = FakeIc(failBeginAt = 1)

        assertThrows(ChunkNotSentException::class.java) {
            ChunkCommitter.commit(ic.connection, "x")
        }

        assertEquals(listOf("beginBatchEdit"), ic.log)
    }

    @Test
    fun commitFailureIsUncertainAndTheBatchIsStillEnded() {
        val ic = FakeIc(failCommitAt = 1)

        val e = assertThrows(ChunkUncertainException::class.java) {
            ChunkCommitter.commit(ic.connection, "x")
        }

        assertEquals("commit", e.cause?.message)
        assertEquals(listOf("beginBatchEdit", "commitText", "endBatchEdit"), ic.log)
    }

    @Test
    fun endFailureAfterACommitIsNotSwallowed() {
        val ic = FakeIc(failEndAt = 1)

        val e = assertThrows(ChunkUncertainException::class.java) {
            ChunkCommitter.commit(ic.connection, "x")
        }

        assertEquals("end", e.cause?.message)
    }

    @Test
    fun bothFailuresKeepTheCommitErrorAndSuppressTheEndError() {
        val ic = FakeIc(failCommitAt = 1, failEndAt = 1)

        val e = assertThrows(ChunkUncertainException::class.java) {
            ChunkCommitter.commit(ic.connection, "x")
        }

        assertEquals("commit", e.cause?.message)
        assertEquals(1, e.suppressed.size)
    }

    @Test
    fun endFailureOnTheSecondChunkStopsTheSessionAndSendsNothingMore() {
        val ic = FakeIc(failEndAt = 2)
        val session = PasteSession(listOf("a", "b", "c"), 1)

        while (session.step(1) { ChunkCommitter.commit(ic.connection, it) }) {
            // يتوقف عند أول خطأ
        }

        assertEquals(PasteSession.State.STOPPED_ERROR, session.state)
        assertTrue(session.uncertainChunk)
        assertEquals(1, session.sent)
        assertEquals(2, ic.count("commitText"))
    }

    @Test
    fun beginFailureOnTheFirstChunkStopsWithoutAnyCommit() {
        val ic = FakeIc(failBeginAt = 1)
        val session = PasteSession(listOf("a", "b"), 1)

        while (session.step(1) { ChunkCommitter.commit(ic.connection, it) }) {
            // يتوقف عند أول خطأ
        }

        assertEquals(PasteSession.State.STOPPED_ERROR, session.state)
        assertFalse(session.uncertainChunk)
        assertEquals(0, session.sent)
        assertEquals(0, ic.count("commitText"))
    }

    @Test
    fun healthySessionSendsEveryChunkInOrder() {
        val ic = FakeIc()
        val session = PasteSession(listOf("a", "b", "c"), 1)

        while (session.step(1) { ChunkCommitter.commit(ic.connection, it) }) {
            // يكتمل
        }

        assertEquals(PasteSession.State.COMPLETED, session.state)
        assertEquals(3, session.sent)
        assertEquals(3, ic.count("beginBatchEdit"))
        assertEquals(3, ic.count("endBatchEdit"))
    }
}
