package com.arabicsmart.keyboard.keyboard

object EnglishLayout {
    val lower = build("qwertyuiop", "asdfghjkl", "zxcvbnm", "⇧")
    val upper = build("QWERTYUIOP", "ASDFGHJKL", "ZXCVBNM", "⬆")

    private fun build(r1: String, r2: String, r3: String, shift: String) =
        KeyboardLayout(
            id = "en",
            rtl = false,
            rows = listOf(
                keysOf(r1),
                keysOf(r2),
                listOf(Key(shift, KeyAction.SHIFT, weight = 1.5f)) + keysOf(r3),
                bottomRow("ع", "space", ",", ".")
            )
        )
}
