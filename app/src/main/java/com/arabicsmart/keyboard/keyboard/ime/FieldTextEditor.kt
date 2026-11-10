package com.arabicsmart.keyboard.ime

import android.view.inputmethod.InputConnection

/** قراءة نص الحقل كاملًا واستبداله بأمان. لا يُخزَّن أي نص. */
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

    fun read(): Read {
        val ic = connectionProvider() ?: return Read.NoConnection
        val selected = ic.getSelectedText(0)
        if (!selected.isNullOrEmpty()) return Read.HasSelection
        val before = ic.getTextBeforeCursor(LIMIT, 0)
        val after = ic.getTextAfterCursor(LIMIT, 0)
        if (before == null || after == null) return Read.Unreadable
        // وصول الطول إلى الحد يعني أن النص قد يكون مقتطعًا
        if (before.length >= LIMIT || after.length >= LIMIT) return Read.Unreadable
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

    private companion object {
        const val LIMIT = 4000
    }
}
