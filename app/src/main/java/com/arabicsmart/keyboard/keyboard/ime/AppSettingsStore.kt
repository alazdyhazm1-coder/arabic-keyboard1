package com.arabicsmart.keyboard.ime

import android.content.Context
import com.arabicsmart.keyboard.display.Strategy
import com.arabicsmart.keyboard.display.TargetAppProfileRegistry

data class AppSettings(
    val mode: Int,
    val strategy: Strategy,
    val sendVerified: Boolean,
    val autoPairs: Boolean = false
)

/**
 * ترميز إعدادات التطبيق كنص: "الوضع|النمط|تثبيت الإرسال|الأقواس".
 * القيمة القديمة ذات الأجزاء الثلاثة تُقرأ والأقواس فيها معطلة.
 */
object AppSettingsCodec {

    fun parse(raw: String, default: AppSettings): AppSettings {
        val parts = raw.split("|")

        if (parts.size != 3 && parts.size != 4) return default

        val mode = parts[0].toIntOrNull() ?: return default

        val strategy = try {
            Strategy.valueOf(parts[1])
        } catch (e: IllegalArgumentException) {
            return default
        }

        val pairs = parts.size == 4 && parts[3] == "1"

        return AppSettings(mode.coerceIn(0, 2), strategy, parts[2] == "1", pairs)
    }

    fun format(settings: AppSettings): String {
        val send = if (settings.sendVerified) "1" else "0"
        val pairs = if (settings.autoPairs) "1" else "0"

        return settings.mode.toString() + "|" + settings.strategy.name + "|" + send + "|" + pairs
    }
}

/** يحفظ لكل تطبيق: الوضع والنمط وتثبيت الإرسال والأقواس التلقائية. لا يحفظ أي نص. */
class AppSettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("app_settings", Context.MODE_PRIVATE)
    private val registry = TargetAppProfileRegistry(TargetAppProfileRegistry.DEFAULTS)

    fun load(packageName: String?): AppSettings {
        val default = AppSettings(0, Strategy.NATIVE_UNICODE, registry.profileFor(packageName).sendVerified)
        if (packageName == null) return default
        val raw = prefs.getString(packageName, null) ?: return default
        return AppSettingsCodec.parse(raw, default)
    }

    fun save(packageName: String?, settings: AppSettings) {
        if (packageName == null) return
        prefs.edit()
            .putString(packageName, AppSettingsCodec.format(settings))
            .apply()
    }
}
