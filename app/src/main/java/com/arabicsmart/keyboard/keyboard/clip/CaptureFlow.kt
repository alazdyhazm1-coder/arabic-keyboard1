package com.arabicsmart.keyboard.clip

/** إعدادات الالتقاط وطوابع المقاطع المعالَجة (واجهة ليسهل اختبار التدفق دون Android). */
interface CaptureSettings {
    val enabled: Boolean
    val paused: Boolean

    /** طابع آخر مقطع بلغ نتيجة حفظ نهائية معروفة (حُفظ أو تكرر أو رُفض بحد). لا يُسجَّل عند الفشل. */
    var lastClipTimestamp: Long

    /** طابع آخر مقطع تُجوهل عمدًا (حقل حساس، أو التقاط معطّل/موقوف، أو سياسة). منفصل عمدًا. */
    var lastSkippedTimestamp: Long
}

data class ClipRead(
    val timestamp: Long,
    val own: Boolean,
    val sensitive: Boolean,
    val text: CharSequence?
)

interface ClipSource {
    /** طابع المقطع الحالي من وصفه فقط، دون قراءة محتواه. */
    fun descriptionTimestamp(): Long

    /** يقرأ المقطع الحالي (محتواه)؛ لا يُستدعى إلا عند قرار القراءة والحفظ. */
    fun readClip(): ClipRead?
}

/**
 * تدفق معالجة إشعارات الحافظة (منطق نقي). الترتيب: بوابة الجلسة والحساسية، فإعدادات التفعيل،
 * فالقراءة. لا يقرأ المحتوى إطلاقًا في DEFER أو MARK_SKIPPED، ولا يسجّل فشل الحفظ كنجاح.
 */
class CaptureFlow(
    private val settings: CaptureSettings,
    private val source: ClipSource,
    private val gate: () -> CaptureGate.Action,
    private val save: (String, (SaveResult?) -> Unit) -> Unit,
    private val onStatus: (String, Boolean) -> Unit,
    /** يُستدعى بعد اكتمال التخزين فقط، وفقط إن تغيّرت القائمة (Saved أو Duplicate). */
    private val onChanged: () -> Unit = { }
) {

    private val shownViolations = HashSet<ClipLimits.Violation>()

    /** طابع المقطع الذي يُحفظ الآن، كي لا يُعالَج مرتين أثناء الانتظار. */
    private var inFlightTimestamp = 0L

    fun newSession() {
        shownViolations.clear()
    }

    fun check() {
        when (CaptureGate.step(gate(), settings.enabled, settings.paused)) {
            CaptureGate.Step.DEFER -> return

            CaptureGate.Step.MARK_SKIPPED -> {
                markSkipped(source.descriptionTimestamp())
                return
            }

            CaptureGate.Step.READ_AND_SAVE -> Unit
        }

        if (isHandled(source.descriptionTimestamp())) {
            return
        }

        val clip = source.readClip() ?: return
        val timestamp = clip.timestamp

        if (isHandled(timestamp)) {
            return
        }

        val skip = ClipPolicy.decide(
            enabled = true,
            paused = false,
            passwordField = false,
            sensitive = clip.sensitive,
            own = clip.own,
            text = clip.text
        )

        if (skip != null) {
            markSkipped(timestamp)
            return
        }

        val value = clip.text?.toString() ?: return

        inFlightTimestamp = timestamp

        save(value) { result ->
            inFlightTimestamp = 0L

            // لا يُسجَّل الطابع عند فشل الحفظ أو غياب النتيجة، فتبقى إعادة المحاولة ممكنة.
            if (timestamp != 0L && ClipPolicy.recordsTimestamp(result)) {
                settings.lastClipTimestamp = timestamp
            }

            // بعد اكتمال التخزين: تحديث القائمة المفتوحة عبر مراقبي ClipManager.
            if (ClipPolicy.changesList(result)) {
                onChanged()
            }

            ClipMessages.captureStatus(result, shownViolations)?.let {
                onStatus(it, true)
            }
        }
    }

    private fun isHandled(timestamp: Long): Boolean =
        timestamp != 0L &&
            (timestamp == settings.lastClipTimestamp ||
                timestamp == settings.lastSkippedTimestamp ||
                timestamp == inFlightTimestamp)

    private fun markSkipped(timestamp: Long) {
        if (timestamp != 0L) {
            settings.lastSkippedTimestamp = timestamp
        }
    }
}
