package com.arabicsmart.keyboard.ime

import android.os.SystemClock
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.inputmethod.InputConnection
import com.arabicsmart.keyboard.keyboard.ShortcutKeys

/**
 * اختصارات التحرير. النتيجة المعادة تعني أن النظام قبل الطلب فقط، ولا تعني
 * أن التطبيق نفّذ العملية فعلًا؛ التأكد من التنفيذ يكون بالاختبار العملي.
 *
 * - All/Copy/Cut/Paste: performContextMenuAction أولًا، ولا يُستخدم Ctrl إلا إذا رُفض الطلب.
 * - Undo: Ctrl+Z، وRedo: Ctrl+Shift+Z فقط، دون تجربة بدائل.
 */
class EditShortcuts(
    private val connectionProvider: () -> InputConnection?
) {

    fun perform(id: String): Boolean {
        val ic = connectionProvider() ?: return false

        return when (id) {
            ShortcutKeys.ALL ->
                menuThenCtrl(ic, android.R.id.selectAll, KeyEvent.KEYCODE_A)

            ShortcutKeys.COPY ->
                menuThenCtrl(ic, android.R.id.copy, KeyEvent.KEYCODE_C)

            ShortcutKeys.CUT ->
                menuThenCtrl(ic, android.R.id.cut, KeyEvent.KEYCODE_X)

            ShortcutKeys.PASTE ->
                menuThenCtrl(ic, android.R.id.paste, KeyEvent.KEYCODE_V)

            ShortcutKeys.UNDO -> sendCombo(ic, KeyEvent.KEYCODE_Z, false)

            ShortcutKeys.REDO -> sendCombo(ic, KeyEvent.KEYCODE_Z, true)

            else -> false
        }
    }

    /** Ctrl (مع Shift اختياريًا) + مفتاح، من مفتاح Ctrl الذي يُستهلك مع المفتاح التالي. */
    fun sendCtrlCombo(keyCode: Int, shift: Boolean): Boolean {
        val ic = connectionProvider() ?: return false
        return sendCombo(ic, keyCode, shift)
    }

    private fun menuThenCtrl(ic: InputConnection, menuId: Int, keyCode: Int): Boolean {
        if (ic.performContextMenuAction(menuId)) {
            return true
        }

        return sendCombo(ic, keyCode, false)
    }

    /**
     * يرسل التسلسل الكامل: Ctrl↓ [Shift↓] المفتاح↓ المفتاح↑ [Shift↑] Ctrl↑
     * مع Meta State الصحيح في كل حدث. تُرسل أحداث الرفع دائمًا حتى لا يبقى معدّل عالقًا.
     */
    private fun sendCombo(ic: InputConnection, keyCode: Int, shift: Boolean): Boolean {
        val ctrlMeta = KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
        val shiftMeta = KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON
        val keyMeta = if (shift) ctrlMeta or shiftMeta else ctrlMeta

        val ctrlTime = SystemClock.uptimeMillis()
        var ok = key(ic, ctrlTime, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_CTRL_LEFT, ctrlMeta)

        var shiftTime = 0L

        if (shift) {
            shiftTime = SystemClock.uptimeMillis()
            ok = key(ic, shiftTime, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_SHIFT_LEFT, keyMeta) && ok
        }

        val keyTime = SystemClock.uptimeMillis()
        ok = key(ic, keyTime, KeyEvent.ACTION_DOWN, keyCode, keyMeta) && ok
        ok = key(ic, keyTime, KeyEvent.ACTION_UP, keyCode, keyMeta) && ok

        if (shift) {
            ok = key(ic, shiftTime, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_SHIFT_LEFT, ctrlMeta) && ok
        }

        ok = key(ic, ctrlTime, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_CTRL_LEFT, 0) && ok

        return ok
    }

    private fun key(
        ic: InputConnection,
        downTime: Long,
        action: Int,
        keyCode: Int,
        meta: Int
    ): Boolean {
        val event = KeyEvent(
            downTime,
            SystemClock.uptimeMillis(),
            action,
            keyCode,
            0,
            meta,
            KeyCharacterMap.VIRTUAL_KEYBOARD,
            0,
            KeyEvent.FLAG_SOFT_KEYBOARD or KeyEvent.FLAG_KEEP_TOUCH_MODE
        )

        return ic.sendKeyEvent(event)
    }
}
