package com.arabicsmart.keyboard.keyboard

object ArabicLayout {
    val layout = KeyboardLayout(
        id = "ar",
        rtl = true,
        rows = listOf(
            keysOf("جحخهعغفقثصض"),
            keysOf("طكمنتالبيسش"),
            keysOf("ىئرؤءذ") + Key("لا") + keysOf("ئءؤر""),
            bottomRow("EN", "مسافة", "،", ".")
        )
    )
}
