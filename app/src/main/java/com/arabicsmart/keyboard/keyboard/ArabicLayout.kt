package com.arabicsmart.keyboard.keyboard

object ArabicLayout {

    // Row 1, left to right: ض ص ث ق ف غ ع ه خ ح ج
    private const val ROW1 =
        "\u0636\u0635\u062B\u0642\u0641\u063A\u0639\u0647\u062E\u062D\u062C"

    // Row 2: ش س ي ب ل ا ت ن م ك ط
    private const val ROW2 =
        "\u0634\u0633\u064A\u0628\u0644\u0627\u062A\u0646\u0645\u0643\u0637"

    // Row 3: ذ ء ؤ ر ى ة و ز ظ د
    private const val ROW3 =
        "\u0630\u0621\u0624\u0631\u0649\u0629\u0648\u0632\u0638\u062F"

    // Temporary keys until long-press alternates exist: ئ and لا
    private const val HAMZA_YEH = "\u0626"
    private const val LAM_ALEF = "\u0644\u0627"

    private const val SPACE_LABEL = "\u0645\u0633\u0627\u0641\u0629"
    private const val ARABIC_COMMA = "\u060C"

    val layout = KeyboardLayout(
        id = "ar",
        rtl = false,
        rows = listOf(
            keysOf(ROW1),
            keysOf(ROW2),
            keysOf(ROW3) + Key(HAMZA_YEH) + Key(LAM_ALEF),
            bottomRow("EN", SPACE_LABEL, ARABIC_COMMA, ".")
        )
    )
}
