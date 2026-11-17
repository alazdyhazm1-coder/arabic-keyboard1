package com.arabicsmart.keyboard.ime

import android.content.Context
import android.content.res.Configuration
import com.arabicsmart.keyboard.keyboard.KeySizes

/**
 * حفظ أحجام اللوحة في ملف إعدادات مستقل (layout_prefs)، منفصلة للوضع
 * العمودي والأفقي. أي خلل في القراءة يعيد الأحجام الافتراضية.
 */
class LayoutPrefs(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun load(orientation: Int): KeySizes {
        val p = prefix(orientation)

        return try {
            KeySizes()
                .withHeight(prefs.getInt(p + "height", KeySizes.DEFAULT_HEIGHT_DP))
                .withScale(prefs.getFloat(p + "scale", 1f))
        } catch (e: Exception) {
            KeySizes.DEFAULT
        }
    }

    fun save(orientation: Int, sizes: KeySizes) {
        val p = prefix(orientation)

        prefs.edit()
            .putInt(p + "height", sizes.keyHeightDp)
            .putFloat(p + "scale", sizes.textScale)
            .apply()
    }

    private fun prefix(orientation: Int): String =
        if (orientation == Configuration.ORIENTATION_LANDSCAPE) "land_" else "port_"

    companion object {
        const val FILE = "layout_prefs"
    }
}
