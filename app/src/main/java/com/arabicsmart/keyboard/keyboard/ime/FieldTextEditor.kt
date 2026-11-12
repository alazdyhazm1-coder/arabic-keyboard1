package com.arabicsmart.keyboard.ime

import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection

/** قراءة نص الحقل واستبداله بأمان. لا يُخزَّن أي نص. */
class FieldTextEditor(private val connectionProvider: () -> InputConnection?) {

    class Snapshot(val before: String, val after: String) {
        val text: String get() = before + after
    }

    sealed class Read {
        class Ok(val snapshot: Snapshot) : Read()
        object NoConnection : Read()
        object Unreadable : Read()
        object HasSelection : Read()
    }

    /** الحقل مقسومًا إلى ثلاثة أجزاء حول التحديد. */
    class SelectionContext(val before: String, val selected: String, val after: String)

    sealed class SelectionRead {
        class Ok(val context: SelectionContext) : SelectionRead()
        object None : SelectionRead()
        object Unreadable : SelectionRead()
    }

    fun read(): Read {
        val ic = connectionProvider() ?: return Read.NoConnection
        val selected = ic.getSelectedText(0)
        if (!selected.isNullOrEmpty()) return Read.HasSelection
        val before = ic.getTextBeforeCursor(LIMIT, 0)
        val after = ic.getTextAfterCursor(LIMIT, 0)
        if (before == null || after == null) return Read.Unreadable
        // وصول الطول إلى الحد يعني أن النص قد يكون مقتطعًا
        if (before.length >= LIMIT || after.length >= LIMIT) return Read.Unreadable
        if (looksTruncated(ic, before.length + after.length)) return Read.Unreadable
        return Read.Ok(Snapshot(before.toString(), after.toString()))
    }

    /** يستبدل الحقل كله بنص جديد في دفعة واحدة، ويتحقق من النتيجة. */
    fun replace(snapshot: Snapshot, newText: String): Boolean {
        val ic = connectionProvider() ?: return false
        val current = read()
        if (current !is Read.Ok) return false
        if (current.snapshot.before != snapshot.before ||
            current.snapshot.after != snapshot.after
        ) {
            return false
        }

        ic.beginBatchEdit()
        val deleted = ic.deleteSurroundingText(snapshot.before.length, snapshot.after.length)
        if (!deleted) {
            ic.endBatchEdit()
            return false
        }
        val committed = ic.commitText(newText, 1)
        if (!committed) ic.commitText(snapshot.text, 1)
        ic.endBatchEdit()
        if (!committed) return false

        val check = read()
        return check is Read.Ok && check.snapshot.text == newText
    }

    /** يقرأ النص المحدد وما قبله وما بعده. None إن لم يوجد تحديد. */
    fun readSelection(): SelectionRead {
        val ic = connectionProvider() ?: return SelectionRead.Unreadable
        val selected = ic.getSelectedText(0)
        if (selected.isNullOrEmpty()) return SelectionRead.None
        val before = ic.getTextBeforeCursor(LIMIT, 0)
        val after = ic.getTextAfterCursor(LIMIT, 0)
        if (before == null || after == null) return SelectionRead.Unreadable
        if (before.length >= LIMIT || after.length >= LIMIT || selected.length >= LIMIT) {
            return SelectionRead.Unreadable
        }
        if (looksTruncated(ic, before.length + selected.length + after.length)) {
            return SelectionRead.Unreadable
        }
        return SelectionRead.Ok(
            SelectionContext(before.toString(), selected.toString(), after.toString())
        )
    }

    /** يستبدل المحدد وحده، ويتحقق أن ما قبله وما بعده لم يتغيرا. */
    fun replaceSelection(context: SelectionContext, newText: String): Boolean {
        val ic = connectionProvider() ?: return false
        val current = readSelection()
        if (current !is SelectionRead.Ok) return false
        val now = current.context
        if (now.before != context.before ||
            now.selected != context.selected ||
            now.after != context.after
        ) {
            return false
        }
        if (!ic.commitText(newText, 1)) return false

        val check = read()
        return check is Read.Ok &&
            check.snapshot.before == context.before + newText &&
            check.snapshot.after == context.after
    }

    /**
     * دليل واحد الاتجاه على الاقتطاع: إن أظهر getExtractedText نصًا أطول مما قرأناه.
     * إن لم يُرجع الحقل شيئًا فلا يمكن الجزم، فنفترض عدم الاقتطاع.
     */
    private fun looksTruncated(ic: InputConnection, readLength: Int): Boolean {
        return try {
            val extracted = ic.getExtractedText(ExtractedTextRequest(), 0) ?: return false
            val text = extracted.text ?: return false
            extracted.startOffset == 0 && text.length > readLength
        } catch (e: Exception) {
            false
        }
    }

    private companion object {
        const val LIMIT = 4000
    }
}
