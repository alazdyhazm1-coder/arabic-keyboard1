package com.arabicsmart.keyboard.keyboard

/**
 * مواضع الألوان القابلة للتخصيص. القيمة الافتراضية لكل موضع تطابق
 * اللون المكتوب سابقًا في KeyboardView (إصدار stable-2)، فلا يتغير
 * المظهر ما لم يغيّر المستخدم شيئًا.
 *
 * لإضافة عنصر لوني جديد مستقبلًا يكفي إضافة موضع هنا.
 */
enum class ThemeSlot(val key: String, val default: Int) {
    KEYBOARD_BG("keyboard_bg", 0xFF1E1E1E.toInt()),
    KEY_TEXT("key_text", 0xFFFFFFFF.toInt()),
    SPACE_KEY_TEXT("space_key_text", 0xFFFFFFFF.toInt()),
    FUNCTION_KEY_TEXT("function_key_text", 0xFFFFFFFF.toInt()),
    PUNCTUATION_KEY_TEXT("punctuation_key_text", 0xFFFFFFFF.toInt()),

    LETTER_KEY_BG("letter_key_bg", 0xFF3A3A3A.toInt()),
    PUNCTUATION_KEY_BG("punctuation_key_bg", 0xFF3A3A3A.toInt()),
    SPACE_KEY_BG("space_key_bg", 0xFF3A3A3A.toInt()),
    FUNCTION_KEY_BG("function_key_bg", 0xFF505050.toInt()),
    BACKSPACE_KEY_BG("backspace_key_bg", 0xFF505050.toInt()),
    ENTER_KEY_BG("enter_key_bg", 0xFF505050.toInt()),

    BACKSPACE_ICON("backspace_icon", 0xFFFFFFFF.toInt()),
    ENTER_ICON("enter_icon", 0xFFFFFFFF.toInt()),

    STATUS_TEXT("status_text", 0xFFB0B0B0.toInt()),
    WARNING_TEXT("warning_text", 0xFFFFC107.toInt()),

    POPUP_BG("popup_bg", 0xFF263238.toInt()),
    POPUP_TEXT("popup_text", 0xFFFFFFFF.toInt()),
    POPUP_HIGHLIGHT("popup_highlight", 0xFF2E7D32.toInt())
}

/** معرّفات أزرار شريط الأدوات؛ الأزرار الجديدة تضيف معرّفها هنا أو تستخدم نصًا حرًّا. */
object ToolIds {
    const val UNDO = "undo"
    const val MODE = "mode"
    const val STRATEGY = "strategy"
    const val SEND = "send"
    const val TOOLS = "tools"
    const val DIRECTION = "direction"
    const val RESIZE = "resize"
    const val PAIRS = "pairs"
    const val CODE = "code"
    const val CLIPBOARD = "clipboard"
    const val STOP_PASTE = "stop_paste"

    /**
     * كل أزرار الأدوات المعروفة بترتيب ظهورها. شاشة المظهر تبني قائمتها منها،
     * فيكفي أن يضيف أي زر جديد معرّفه هنا ليظهر فيها ويرث التنسيق العام.
     */
    val ALL: List<String> = listOf(UNDO, MODE, STRATEGY, SEND, TOOLS, DIRECTION, PAIRS, CODE, CLIPBOARD, RESIZE)
}

/** التنسيق العام لأزرار الأدوات؛ ترثه كل الأزرار ما لم يكن لها تخصيص. */
data class ToolButtonStyle(
    val background: Int = 0xFF37474F.toInt(),
    val icon: Int = 0xFFFFFFFF.toInt(),
    val selectedBackground: Int = 0xFF2E7D32.toInt(),
    val heightDp: Int = 36,
    val cornerDp: Int = 6,
    val textSizeSp: Float = 12f,
    val disabledAlpha: Float = 0.4f
)

/** تخصيص زر واحد؛ كل حقل null يعني «ورث القيمة من التنسيق العام». */
data class ToolButtonOverride(
    val background: Int? = null,
    val icon: Int? = null,
    val selectedBackground: Int? = null,
    val heightDp: Int? = null,
    val cornerDp: Int? = null,
    val textSizeSp: Float? = null,
    val disabledAlpha: Float? = null
) {
    /** true إذا لم يغيّر هذا التخصيص أي قيمة (فلا حاجة لحفظه). */
    fun isEmpty(): Boolean =
        background == null && icon == null && selectedBackground == null &&
            heightDp == null && cornerDp == null && textSizeSp == null &&
            disabledAlpha == null

    fun applyTo(base: ToolButtonStyle): ToolButtonStyle = ToolButtonStyle(
        background = background ?: base.background,
        icon = icon ?: base.icon,
        selectedBackground = selectedBackground ?: base.selectedBackground,
        heightDp = heightDp ?: base.heightDp,
        cornerDp = cornerDp ?: base.cornerDp,
        textSizeSp = textSizeSp ?: base.textSizeSp,
        disabledAlpha = disabledAlpha ?: base.disabledAlpha
    )
}

/**
 * المظهر الكامل. أي موضع غير موجود في [colors] يأخذ قيمته الافتراضية،
 * فالمظهر الفارغ [DEFAULT] يطابق مظهر stable-2 تمامًا.
 */
data class KeyboardTheme(
    val colors: Map<ThemeSlot, Int> = emptyMap(),
    val toolBase: ToolButtonStyle = ToolButtonStyle(),
    val toolOverrides: Map<String, ToolButtonOverride> = emptyMap()
) {
    fun color(slot: ThemeSlot): Int = colors[slot] ?: slot.default

    fun toolStyle(id: String): ToolButtonStyle {
        val override = toolOverrides[id] ?: return toolBase
        return override.applyTo(toolBase)
    }

    companion object {
        val DEFAULT = KeyboardTheme()
    }
}
