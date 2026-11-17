package com.arabicsmart.keyboard.ime

import android.content.Context
import com.arabicsmart.keyboard.keyboard.KeyboardTheme
import com.arabicsmart.keyboard.keyboard.ThemeSlot
import com.arabicsmart.keyboard.keyboard.ToolButtonOverride
import com.arabicsmart.keyboard.keyboard.ToolButtonStyle

/**
 * حفظ المظهر في SharedPreferences مستقل (theme_prefs).
 * لا يُحفظ إلا ما غيّره المستخدم؛ غياب القيمة يعني «الافتراضي».
 * أي خلل في القراءة يعيد المظهر الافتراضي بدل أن يتعطل الإدخال.
 */
class ThemeStore(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun load(): KeyboardTheme {
        return try {
            readTheme()
        } catch (e: Exception) {
            KeyboardTheme.DEFAULT
        }
    }

    private fun readTheme(): KeyboardTheme {
        val colors = HashMap<ThemeSlot, Int>()

        for (slot in ThemeSlot.values()) {
            val key = COLOR_PREFIX + slot.key

            if (prefs.contains(key)) {
                colors[slot] = prefs.getInt(key, slot.default)
            }
        }

        val d = ToolButtonStyle()

        val base = ToolButtonStyle(
            background = prefs.getInt(TOOL_PREFIX + "background", d.background),
            icon = prefs.getInt(TOOL_PREFIX + "icon", d.icon),
            selectedBackground = prefs.getInt(
                TOOL_PREFIX + "selected_background",
                d.selectedBackground
            ),
            heightDp = prefs.getInt(TOOL_PREFIX + "height_dp", d.heightDp),
            cornerDp = prefs.getInt(TOOL_PREFIX + "corner_dp", d.cornerDp),
            textSizeSp = prefs.getFloat(
                TOOL_PREFIX + "text_size_sp",
                d.textSizeSp
            ),
            disabledAlpha = prefs.getFloat(
                TOOL_PREFIX + "disabled_alpha",
                d.disabledAlpha
            )
        )

        return KeyboardTheme(
            colors = colors,
            toolBase = base,
            toolOverrides = readOverrides()
        )
    }

    /** مفاتيح التخصيص بصيغة: tool_ov.<id>.<field> */
    private fun readOverrides(): Map<String, ToolButtonOverride> {
        val ids = HashSet<String>()

        for (key in prefs.all.keys) {
            if (key.startsWith(OVERRIDE_PREFIX)) {
                val rest = key.removePrefix(OVERRIDE_PREFIX)
                val dot = rest.lastIndexOf('.')

                if (dot > 0) {
                    ids.add(rest.substring(0, dot))
                }
            }
        }

        val result = HashMap<String, ToolButtonOverride>()

        for (id in ids) {
            val p = "$OVERRIDE_PREFIX$id."

            result[id] = ToolButtonOverride(
                background = optInt(p + "background"),
                icon = optInt(p + "icon"),
                selectedBackground = optInt(p + "selected_background"),
                heightDp = optInt(p + "height_dp"),
                cornerDp = optInt(p + "corner_dp"),
                textSizeSp = optFloat(p + "text_size_sp"),
                disabledAlpha = optFloat(p + "disabled_alpha")
            )
        }

        return result
    }

    private fun optInt(key: String): Int? =
        if (prefs.contains(key)) prefs.getInt(key, 0) else null

    private fun optFloat(key: String): Float? =
        if (prefs.contains(key)) prefs.getFloat(key, 0f) else null

    /**
     * يحفظ المظهر كاملًا في عملية واحدة: يمسح القديم ثم يكتب ما يخالف
     * القيم الافتراضية فقط، فلا يبقى حفظ جزئي إن انقطعت العملية.
     */
    fun save(theme: KeyboardTheme) {
        val editor = prefs.edit()
        editor.clear()

        for ((slot, value) in theme.colors) {
            if (value != slot.default) {
                editor.putInt(COLOR_PREFIX + slot.key, value)
            }
        }

        val d = ToolButtonStyle()
        val b = theme.toolBase

        if (b.background != d.background) {
            editor.putInt(TOOL_PREFIX + "background", b.background)
        }
        if (b.icon != d.icon) {
            editor.putInt(TOOL_PREFIX + "icon", b.icon)
        }
        if (b.selectedBackground != d.selectedBackground) {
            editor.putInt(TOOL_PREFIX + "selected_background", b.selectedBackground)
        }
        if (b.heightDp != d.heightDp) {
            editor.putInt(TOOL_PREFIX + "height_dp", b.heightDp)
        }
        if (b.cornerDp != d.cornerDp) {
            editor.putInt(TOOL_PREFIX + "corner_dp", b.cornerDp)
        }
        if (b.textSizeSp != d.textSizeSp) {
            editor.putFloat(TOOL_PREFIX + "text_size_sp", b.textSizeSp)
        }
        if (b.disabledAlpha != d.disabledAlpha) {
            editor.putFloat(TOOL_PREFIX + "disabled_alpha", b.disabledAlpha)
        }

        for ((id, o) in theme.toolOverrides) {
            val p = "$OVERRIDE_PREFIX$id."

            o.background?.let { editor.putInt(p + "background", it) }
            o.icon?.let { editor.putInt(p + "icon", it) }
            o.selectedBackground?.let {
                editor.putInt(p + "selected_background", it)
            }
            o.heightDp?.let { editor.putInt(p + "height_dp", it) }
            o.cornerDp?.let { editor.putInt(p + "corner_dp", it) }
            o.textSizeSp?.let { editor.putFloat(p + "text_size_sp", it) }
            o.disabledAlpha?.let { editor.putFloat(p + "disabled_alpha", it) }
        }

        editor.apply()
    }

    fun setColor(slot: ThemeSlot, value: Int) {
        prefs.edit().putInt(COLOR_PREFIX + slot.key, value).apply()
    }

    /** يعيد عنصرًا واحدًا إلى قيمته الافتراضية. */
    fun resetColor(slot: ThemeSlot) {
        prefs.edit().remove(COLOR_PREFIX + slot.key).apply()
    }

    /** يمسح كل التخصيصات فيعود المظهر إلى stable-2. */
    fun resetAll() {
        prefs.edit().clear().apply()
    }

    companion object {
        const val FILE = "theme_prefs"

        private const val COLOR_PREFIX = "color."
        private const val TOOL_PREFIX = "tool."
        private const val OVERRIDE_PREFIX = "tool_ov."
    }
}
