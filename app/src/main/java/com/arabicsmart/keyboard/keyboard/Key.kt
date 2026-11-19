package com.arabicsmart.keyboard.keyboard

enum class KeyAction {
    CHAR, SPACE, BACKSPACE, ENTER, SHIFT,
    SWITCH_LANGUAGE, SHOW_SYMBOLS, SHOW_LETTERS,
    TAB, CTRL, SHORTCUT
}

data class Key(
    val label: String,
    val action: KeyAction = KeyAction.CHAR,
    val output: String = label,
    val weight: Float = 1f
) {
    val isFunction: Boolean
        get() = action != KeyAction.CHAR && action != KeyAction.SPACE
}

data class KeyboardLayout(
    val id: String,
    val rtl: Boolean,
    val rows: List<List<Key>>
)

fun keysOf(chars: String): List<Key> = chars.map { Key(it.toString()) }

fun bottomRow(
    languageLabel: String,
    spaceLabel: String,
    comma: String,
    period: String
): List<Key> = listOf(
    Key("123", KeyAction.SHOW_SYMBOLS, weight = 1.3f),
    Key(languageLabel, KeyAction.SWITCH_LANGUAGE, weight = 1.3f),
    Key(comma),
    Key(spaceLabel, KeyAction.SPACE, weight = 4f),
    Key(period),
    Key("⌫", KeyAction.BACKSPACE, weight = 1.3f),
    Key("↵", KeyAction.ENTER, weight = 1.3f)
)
