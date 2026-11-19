package com.arabicsmart.keyboard.keyboard

/**
 * تخطيط وضع المبرمج: لاتيني من اليسار لليمين، في صفحتين مستقلتين عن تخطيط الكتابة العادي.
 * - صفحة الحروف: صف أدوات (Tab وCtrl واختصارات التحرير) ثم أرقام وحروف.
 * - صفحة الرموز: الأقواس وعلامات الاقتباس والمعاملات.
 * مفتاح الصفحة يبدّل بين الصفحتين (SHOW_SYMBOLS / SHOW_LETTERS)،
 * ومفتاح SWITCH_LANGUAGE وحده يخرج من الوضع.
 */
object CodeLayout {

    const val ID_LETTERS = "code_letters"
    const val ID_SYMBOLS = "code_symbols"

    fun letters(shifted: Boolean, ctrlOn: Boolean): KeyboardLayout {
        val r2 = if (shifted) "QWERTYUIOP" else "qwertyuiop"
        val r3 = if (shifted) "ASDFGHJKL" else "asdfghjkl"
        val r4 = if (shifted) "ZXCVBNM" else "zxcvbnm"

        return KeyboardLayout(
            id = ID_LETTERS,
            rtl = false,
            rows = listOf(
                toolsRow(ctrlOn),
                keysOf("1234567890"),
                keysOf(r2),
                keysOf(r3),
                listOf(Key(if (shifted) "\u2B06" else "\u21E7", KeyAction.SHIFT, weight = 1.5f)) +
                    keysOf(r4) +
                    listOf(Key("\u232B", KeyAction.BACKSPACE, weight = 1.5f)),
                listOf(
                    Key("{ }", KeyAction.SHOW_SYMBOLS, weight = 1.3f),
                    Key("\u062E\u0631\u0648\u062C", KeyAction.SWITCH_LANGUAGE, weight = 1.3f),
                    Key(","),
                    Key("space", KeyAction.SPACE, weight = 4f),
                    Key("."),
                    Key("\u21B5", KeyAction.ENTER, weight = 1.3f)
                )
            )
        )
    }

    fun symbols(): KeyboardLayout = KeyboardLayout(
        id = ID_SYMBOLS,
        rtl = false,
        rows = listOf(
            keysOf("()[]{}<>`~"),
            keysOf("!@#\$%^&*_\\"),
            keysOf("+-=/|?:;'\""),
            listOf("==", "!=", "<=", ">=", "&&", "||", "=>", "->", "::", "//")
                .map { Key(it) },
            listOf(
                Key("ABC", KeyAction.SHOW_LETTERS, weight = 1.5f),
                Key(","),
                Key("space", KeyAction.SPACE, weight = 4f),
                Key("."),
                Key("\u232B", KeyAction.BACKSPACE, weight = 1.5f),
                Key("\u21B5", KeyAction.ENTER, weight = 1.5f)
            )
        )
    )

    private fun toolsRow(ctrlOn: Boolean): List<Key> = listOf(
        Key("Tab", KeyAction.TAB, "\t", 1.5f),
        Key(if (ctrlOn) "Ctrl \u25CF" else "Ctrl", KeyAction.CTRL, "ctrl", 1.5f),
        Key("All", KeyAction.SHORTCUT, ShortcutKeys.ALL, 1.3f),
        Key("Copy", KeyAction.SHORTCUT, ShortcutKeys.COPY, 1.3f),
        Key("Cut", KeyAction.SHORTCUT, ShortcutKeys.CUT, 1.3f),
        Key("Paste", KeyAction.SHORTCUT, ShortcutKeys.PASTE, 1.3f),
        Key("Undo", KeyAction.SHORTCUT, ShortcutKeys.UNDO, 1.3f)
    )
}
