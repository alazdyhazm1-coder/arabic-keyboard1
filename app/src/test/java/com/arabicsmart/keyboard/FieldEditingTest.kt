package com.arabicsmart.keyboard

import android.text.InputType
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import com.arabicsmart.keyboard.ime.FieldTextEditor
import com.arabicsmart.keyboard.ime.SendSupport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy

class FieldEditingTest {

    /** حقل نصي وهمي يحاكي InputConnection بنص ومؤشر. */
    private class FakeField(var text: String, var cursor: Int) {
        var commitFailures = 0
        var transform: (String) -> String = { it }

        fun connection(): InputConnection = Proxy.newProxyInstance(
            InputConnection::class.java.classLoader,
            arrayOf<Class<*>>(InputConnection::class.java)
        ) { _, method, args ->
            when (method.name) {
                "getSelectedText" -> null
                "getTextBeforeCursor" ->
                    text.substring(maxOf(0, cursor - (args!![0] as Int)), cursor)
                "getTextAfterCursor" ->
                    text.substring(cursor, minOf(text.length, cursor + (args!![0] as Int)))
                "deleteSurroundingText" -> {
                    val before = args!![0] as Int
                    val after = args[1] as Int
                    text = text.substring(0, cursor - before) + text.substring(cursor + after)
                    cursor -= before
                    true
                }
                "commitText" -> {
                    if (commitFailures > 0) {
                        commitFailures--
                        false
                    } else {
                        val added = transform((args!![0] as CharSequence).toString())
                        text = text.substring(0, cursor) + added + text.substring(cursor)
                        cursor += added.length
                        true
                    }
                }
                "beginBatchEdit", "endBatchEdit" -> true
                else -> null
            }
        } as InputConnection
    }

    private fun editorFor(field: FakeField) = FieldTextEditor({ field.connection() })

    @Test
    fun replaceSwapsTheWholeFieldAndVerifies() {
        val field = FakeField("hello world", 5)
        val editor = editorFor(field)
        val read = editor.read() as FieldTextEditor.Read.Ok
        assertEquals("hello world", read.snapshot.text)
        assertTrue(editor.replace(read.snapshot, "HELLO"))
        assertEquals("HELLO", field.text)
    }

    @Test
    fun aFieldThatChangedInBetweenIsRefused() {
        val field = FakeField("abc", 3)
        val editor = editorFor(field)
        val read = editor.read() as FieldTextEditor.Read.Ok
        field.text = "abcd"
        field.cursor = 4
        assertFalse(editor.replace(read.snapshot, "X"))
        assertEquals("abcd", field.text)
    }

    @Test
    fun aFailedCommitRestoresTheOriginalText() {
        val field = FakeField("hello world", 11)
        field.commitFailures = 1
        val editor = editorFor(field)
        val read = editor.read() as FieldTextEditor.Read.Ok
        assertFalse(editor.replace(read.snapshot, "other"))
        assertEquals("hello world", field.text)
    }

    @Test
    fun aFieldThatAltersTheTextIsNotTrusted() {
        val field = FakeField("abc", 3)
        field.transform = { it.uppercase() }
        val editor = editorFor(field)
        val read = editor.read() as FieldTextEditor.Read.Ok
        assertFalse(editor.replace(read.snapshot, "xyz"))
    }

    @Test
    fun sendDecision() {
        val text = InputType.TYPE_CLASS_TEXT
        assertTrue(SendSupport.canSend(text, EditorInfo.IME_ACTION_SEND, false))
        assertFalse(SendSupport.canSend(text, EditorInfo.IME_ACTION_DONE, false))
        assertTrue(SendSupport.canSend(text, EditorInfo.IME_ACTION_DONE, true))
        assertFalse(
            SendSupport.canSend(
                text or InputType.TYPE_TEXT_FLAG_MULTI_LINE,
                EditorInfo.IME_ACTION_SEND,
                false
            )
        )
        assertFalse(
            SendSupport.canSend(
                text,
                EditorInfo.IME_ACTION_SEND or EditorInfo.IME_FLAG_NO_ENTER_ACTION,
                true
            )
        )
    }
}
