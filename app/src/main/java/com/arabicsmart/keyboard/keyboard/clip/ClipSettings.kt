package com.arabicsmart.keyboard.clip

import java.io.File
import java.util.Properties

/**
 * إعدادات الحافظة في ملف داخل مجلد الحافظة المستبعد من النسخ الاحتياطي (لا SharedPreferences)،
 * كي لا تُستعاد حالة «الالتقاط مفعّل» على جهاز جديد دون المرور بنص الإفصاح.
 * القيم الافتراضية: الالتقاط معطّل.
 */
class ClipSettings(private val file: File) : CaptureSettings {

    private val props = Properties()
    private var loaded = false

    private fun ensureLoaded() {
        if (loaded) {
            return
        }

        loaded = true

        try {
            if (file.isFile) {
                file.inputStream().use { props.load(it) }
            }
        } catch (e: Exception) {
            // ملف تالف: نبدأ بالافتراضي.
        }

        migrateLegacyPaused()
    }

    /**
     * ترحيل 8.1 (§7.3): وظيفة الإيقاف المؤقت أُزيلت. paused=1 تعني enabled=0 ولا يُستأنف الالتقاط
     * تلقائيًا؛ وإلا تبقى قيمة enabled كما هي. يُزال المفتاح القديم في الحالتين. متكرر بأمان: يعمل
     * فقط إن وُجد المفتاح، فلا أثر له في التشغيلات التالية.
     */
    private fun migrateLegacyPaused() {
        if (!props.containsKey(KEY_LEGACY_PAUSED)) {
            return
        }

        if (props.getProperty(KEY_LEGACY_PAUSED) == "1") {
            props.setProperty(KEY_ENABLED, "0")
        }

        props.remove(KEY_LEGACY_PAUSED)
        persist()
    }

    private fun persist() {
        try {
            file.parentFile?.mkdirs()
            file.outputStream().use { props.store(it, null) }
        } catch (e: Exception) {
            // تعذر الحفظ: تبقى القيمة في الذاكرة لهذه الجلسة.
        }
    }

    @Synchronized
    private fun getString(key: String): String? {
        ensureLoaded()
        return props.getProperty(key)
    }

    @Synchronized
    private fun put(key: String, value: String) {
        ensureLoaded()
        props.setProperty(key, value)
        persist()
    }

    override var enabled: Boolean
        get() = getString(KEY_ENABLED) == "1"
        set(value) = put(KEY_ENABLED, if (value) "1" else "0")

    /** طابع آخر مقطع نظام عولج، كي لا يُلتقط المقطع نفسه ثانية بعد حذفه. */
    override var lastClipTimestamp: Long
        get() = getString(KEY_TIMESTAMP)?.toLongOrNull() ?: 0L
        set(value) = put(KEY_TIMESTAMP, value.toString())

    /** طابع آخر مقطع تُجوهل عمدًا؛ منفصل عن lastClipTimestamp المخصص لنتائج الحفظ النهائية. */
    override var lastSkippedTimestamp: Long
        get() = getString(KEY_SKIPPED)?.toLongOrNull() ?: 0L
        set(value) = put(KEY_SKIPPED, value.toString())

    companion object {
        private const val KEY_SKIPPED = "last_skipped_timestamp"
        private const val KEY_ENABLED = "enabled"
        /** مفتاح قديم يُقرأ لغرض الترحيل فقط ثم يُحذف. */
        private const val KEY_LEGACY_PAUSED = "paused"
        private const val KEY_TIMESTAMP = "last_clip_timestamp"
    }
}
