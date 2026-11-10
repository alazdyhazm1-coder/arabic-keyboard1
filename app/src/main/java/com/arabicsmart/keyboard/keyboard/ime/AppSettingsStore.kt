package com.arabicsmart.keyboard.ime

import android.content.Context
import com.arabicsmart.keyboard.display.Strategy
import com.arabicsmart.keyboard.display.TargetAppProfileRegistry

data class AppSettings(val mode: Int, val strategy: Strategy, val sendVerified: Boolean)

/** يحفظ لكل تطبيق: الوضع والنمط وتثبيت الإرسال. لا يحفظ أي نص. */
class AppSettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("app_settings", Context.MODE_PRIVATE)
    private val registry = TargetAppProfileRegistry(TargetAppProfileRegistry.DEFAULTS)

    fun load(packageName: String?): AppSettings {
        val default = AppSettings(0, Strategy.NATIVE_UNICODE, registry.profileFor(packageName).sendVerified)
        if (packageName == null) return default
        val raw = prefs.getString(packageName, null) ?: return default
        val parts = raw.split("|")
        if (parts.size != 3) return default
        val mode = parts[0].toIntOrNull() ?: return default
        val strategy = try {
            Strategy.valueOf(parts[1])
        } catch (e: IllegalArgumentException) {
            return default
        }
        return AppSettings(mode.coerceIn(0, 2), strategy, parts[2] == "1")
    }

    fun save(packageName: String?, settings: AppSettings) {
        if (packageName == null) return
        val flag = if (settings.sendVerified) "1" else "0"
        prefs.edit()
            .putString(packageName, settings.mode.toString() + "|" + settings.strategy.name + "|" + flag)
            .apply()
    }
}
