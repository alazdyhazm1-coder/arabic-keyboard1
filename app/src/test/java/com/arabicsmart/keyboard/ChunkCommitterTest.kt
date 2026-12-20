package com.arabicsmart.keyboard

import android.view.inputmethod.InputConnection
import com.arabicsmart.keyboard.clip.ChunkCommitter
import com.arabicsmart.keyboard.clip.ClipAccessDeniedException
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
    private val commitResult: Boolean = true,
    private val beginFalseAt: Int = 0,
    private val endFalseAt: Int = 0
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
                    begins != beginFalseAt
                }

                "commitText" -> {
                    commits++
                    if (commits == failCommitAt) throw IllegalStateException("commit")
                    commitResult
                }

                "endBatchEdit" -> {
                    ends++
                    if (ends == failEndAt) throw IllegalStateException("end")
                    ends != endFalseAt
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

    @Test
    fun beginReturningFalseSendsNothingAndDoesNotEndTheBatch() {
        val ic = FakeIc(beginFalseAt = 1)

        val e = assertThrows(ChunkNotSentException::class.java) {
            ChunkCommitter.commit(ic.connection, "x")
        }

        assertEquals("beginBatchEdit returned false", e.cause?.message)
        assertEquals(listOf("beginBatchEdit"), ic.log)
    }

    @Test
    fun endReturningFalseMakesTheChunkUncertain() {
        val ic = FakeIc(endFalseAt = 1)

        val e = assertThrows(ChunkUncertainException::class.java) {
            ChunkCommitter.commit(ic.connection, "x")
        }

        assertEquals("endBatchEdit returned false", e.cause?.message)
        assertEquals(listOf("beginBatchEdit", "commitText", "endBatchEdit"), ic.log)
    }

    @Test
    fun endReturningFalseAfterARejectedCommitStillFails() {
        val ic = FakeIc(commitResult = false, endFalseAt = 1)

        assertThrows(ChunkUncertainException::class.java) {
            ChunkCommitter.commit(ic.connection, "x")
        }
    }

    @Test
    fun beginReturningFalseOnTheFirstChunkStopsTheSessionWithNoCommit() {
        val ic = FakeIc(beginFalseAt = 1)
        val session = PasteSession(listOf("a", "b", "c"), 1)

        while (session.step(1) { ChunkCommitter.commit(ic.connection, it) }) {
            // يتوقف عند أول خطأ
        }

        assertEquals(PasteSession.State.STOPPED_ERROR, session.state)
        assertFalse(session.uncertainChunk)
        assertEquals(0, session.sent)
        assertEquals(0, ic.count("commitText"))
        assertEquals(0, ic.count("endBatchEdit"))
    }

    @Test
    fun endReturningFalseOnTheSecondChunkStopsTheSessionAndNeverCompletes() {
        val ic = FakeIc(endFalseAt = 2)
        val session = PasteSession(listOf("a", "b", "c"), 1)

        while (session.step(1) { ChunkCommitter.commit(ic.connection, it) }) {
            // يتوقف عند أول خطأ
        }

        assertEquals(PasteSession.State.STOPPED_ERROR, session.state)
        assertTrue(session.uncertainChunk)
        assertEquals(1, session.sent)
        assertEquals(2, ic.count("commitText"))
        assertFalse(session.step(1) { true })
        assertEquals(1, session.sent)
    }

    @Test
    fun callOrderIsBeginCommitEndForEveryChunk() {
        val ic = FakeIc()
        val session = PasteSession(listOf("a", "b", "c"), 1)

        while (session.step(1) { ChunkCommitter.commit(ic.connection, it) }) {
            // يكتمل
        }

        assertEquals(
            listOf(
                "beginBatchEdit", "commitText", "endBatchEdit",
                "beginBatchEdit", "commitText", "endBatchEdit",
                "beginBatchEdit", "commitText", "endBatchEdit"
            ),
            ic.log
        )
    }

    @Test
    fun theBatchIsEndedExactlyOnceWhenCommitThrows() {
        val ic = FakeIc(failCommitAt = 1)

        assertThrows(ChunkUncertainException::class.java) {
            ChunkCommitter.commit(ic.connection, "x")
        }

        assertEquals(1, ic.count("beginBatchEdit"))
        assertEquals(1, ic.count("endBatchEdit"))
    }


    @Test
    fun authorizationIsCheckedImmediatelyBeforeEveryChunkCommit() {
        val ic = FakeIc()
        val session = PasteSession(listOf("a", "b", "c"), 1)
        var authorizationChecks = 0

        while (session.step(1) { chunk ->
            ChunkCommitter.commit(ic.connection, chunk) { effect ->
                authorizationChecks++
                assertEquals(authorizationChecks - 1, ic.count("commitText"))
                effect()
            }
        }) {
        }

        assertEquals(PasteSession.State.COMPLETED, session.state)
        assertEquals(3, authorizationChecks)
        assertEquals(3, ic.count("commitText"))
    }

    @Test
    fun authorizationDenialDoesNotCallCommitTextOrRetryTheChunk() {
        val ic = FakeIc()
        val session = PasteSession(listOf("a", "b", "c"), 1)

        assertFalse(session.step(1) { chunk ->
            ChunkCommitter.commit(ic.connection, chunk) {
                throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NO_SESSION)
            }
        })
        assertFalse(session.step(1) { true })

        assertEquals(PasteSession.State.STOPPED_ERROR, session.state)
        assertFalse(session.uncertainChunk)
        assertEquals(0, ic.count("commitText"))
        assertEquals(1, ic.count("beginBatchEdit"))
        assertEquals(1, ic.count("endBatchEdit"))
    }

    @Test
    fun failureMessagesNeverContainTheChunkText() {
        val ic = FakeIc(failCommitAt = 1)

        val e = assertThrows(ChunkUncertainException::class.java) {
            ChunkCommitter.commit(ic.connection, "SECRET-TEXT")
        }

        assertFalse((e.message ?: "").contains("SECRET"))
        assertFalse((e.cause?.message ?: "").contains("SECRET"))
    }
}
