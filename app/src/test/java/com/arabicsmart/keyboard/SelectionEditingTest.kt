package com.arabicsmart.keyboard

import android.view.inputmethod.InputConnection
import com.arabicsmart.keyboard.ime.FieldTextEditor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy

class SelectionEditingTest {

    /** حقل وهمي بتحديد من selStart إلى selEnd. */
    private class SelectionField(var text: String, var selStart: Int, var selEnd: Int) {
        var commitFailures = 0
        var transform: (String) -> String = { it }

        fun connection(): InputConnection = Proxy.newProxyInstance(
            InputConnection::class.java.classLoader,
            arrayOf<Class<*>>(InputConnection::class.java)
        ) { _, method, args ->
            when (method.name) {
                "getSelectedText" ->
                    if (selEnd > selStart) text.substring(selStart, selEnd) else null
                "getTextBeforeCursor" ->
                    text.substring(maxOf(0, selStart - (args!![0] as Int)), selStart)
                "getTextAfterCursor" ->
                    text.substring(selEnd, minOf(text.length, selEnd + (args!![0] as Int)))
                "deleteSurroundingText" -> {
                    val before = args!![0] as Int
                    val after = args[1] as Int
                    text = text.substring(0, selStart - before) + text.substring(selEnd + after)
                    selStart -= before
                    selEnd = selStart
                    true
                }
                "commitText" -> {
                    if (commitFailures > 0) {
                        commitFailures--
                        false
                    } else {
                        val added = transform((args!![0] as CharSequence).toString())
                        text = text.substring(0, selStart) + added + text.substring(selEnd)
                        selStart += added.length
                        selEnd = selStart
                        true
                    }
                }
                "beginBatchEdit", "endBatchEdit" -> true
                else -> null
            }
        } as InputConnection
    }

    private fun editorFor(field: SelectionField) = FieldTextEditor({ field.connection() })

    @Test
    fun theFieldIsSplitIntoThreeParts() {
        val field = SelectionField("aaa bbb ccc", 4, 7)
        val read = editorFor(field).readSelection() as FieldTextEditor.SelectionRead.Ok
        assertEquals("aaa ", read.context.before)
        assertEquals("bbb", read.context.selected)
        assertEquals(" ccc", read.context.after)
    }

    @Test
    fun noSelectionIsReportedAsNone() {
        val field = SelectionField("abc", 3, 3)
        assertTrue(editorFor(field).readSelection() is FieldTextEditor.SelectionRead.None)
    }

    @Test
    fun replacingTheSelectionLeavesTheRestUntouched() {
        val field = SelectionField("aaa bbb ccc", 4, 7)
        val editor = editorFor(field)
        val read = editor.readSelection() as FieldTextEditor.SelectionRead.Ok
        assertTrue(editor.replaceSelection(read.context, "XXXX"))
        assertEquals("aaa XXXX ccc", field.text)
    }

    @Test
    fun aFieldChangedInBetweenIsRefused() {
        val field = SelectionField("aaa bbb ccc", 4, 7)
        val editor = editorFor(field)
        val read = editor.readSelection() as FieldTextEditor.SelectionRead.Ok
        field.text = "aaa bbb cccd"
        assertFalse(editor.replaceSelection(read.context, "XXXX"))
        assertEquals("aaa bbb cccd", field.text)
    }

    @Test
    fun aFailedCommitChangesNothing() {
        val field = SelectionField("aaa bbb ccc", 4, 7)
        field.commitFailures = 1
        val editor = editorFor(field)
        val read = editor.readSelection() as FieldTextEditor.SelectionRead.Ok
        assertFalse(editor.replaceSelection(read.context, "XXXX"))
        assertEquals("aaa bbb ccc", field.text)
    }

    @Test
    fun aFieldThatAltersTheTextIsNotTrusted() {
        val field = SelectionField("aaa bbb ccc", 4, 7)
        field.transform = { it.uppercase() }
        val editor = editorFor(field)
        val read = editor.readSelection() as FieldTextEditor.SelectionRead.Ok
        assertFalse(editor.replaceSelection(read.context, "xy"))
    }
}
