package com.arabicsmart.keyboard.keyboard

object SymbolsLayout {
    fun layout(returnLabel: String) = KeyboardLayout(
        id = "symbols",
        rtl = false,
        rows = listOf(
            keysOf("1234567890"),
            keysOf("@#\$%&*-+()"),
            // ! " ' : ; / ?  then Arabic comma, semicolon, question mark  then [ ]
            keysOf("!\"':;/?") + keysOf("\u060C\u061B\u061F") + keysOf("[]"),
            listOf(
                Key(returnLabel, KeyAction.SHOW_LETTERS, weight = 1.5f),
                Key(","),
                Key("space", KeyAction.SPACE, weight = 4f),
                Key("."),
                Key("\u232B", KeyAction.BACKSPACE, weight = 1.3f),
                Key("\u21B5", KeyAction.ENTER, weight = 1.3f)
            )
        )
    )
}
