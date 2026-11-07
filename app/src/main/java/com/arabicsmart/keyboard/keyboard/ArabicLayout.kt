package com.arabicsmart.keyboard.keyboard

object ArabicLayout {
    val layout = KeyboardLayout(
        id = "ar",
        rtl = true,
        rows = listOf(
            keysOf("ضصثقفغعهخحجد"),
            keysOf("شسيبلاتنمكط"),
            keysOf("ئءؤر") + Key("لا") + keysOf("ىةوزظذ"),
            bottomRow("EN", "مسافة", "،", ".")
        )
    )
}
