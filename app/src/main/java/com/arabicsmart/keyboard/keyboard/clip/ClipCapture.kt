package com.arabicsmart.keyboard.clip

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context

/**
 * يلتقط ما ينسخه المستخدم إلى حافظة النظام. لا يقرأ الحافظة أصلًا إن كان الالتقاط
 * معطلًا أو موقوفًا أو كان الحقل الحالي حقل كلمة مرور. النص فقط، ولا سجلات.
 */
class ClipCapture(
    context: Context,
    private val manager: ClipManager,
    private val gate: () -> CaptureGate.Action,
    private val onStatus: (String, Boolean) -> Unit
) {

    private val clipboard =
        context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

    private val listener = ClipboardManager.OnPrimaryClipChangedListener { checkNow() }

    private val shownViolations = HashSet<ClipLimits.Violation>()

    /** طابع المقطع الذي يُحفظ الآن، كي لا يُعالَج مرتين أثناء الانتظار. */
    private var inFlightTimestamp = 0L

    fun start() {
        clipboard.addPrimaryClipChangedListener(listener)
    }

    fun stop() {
        clipboard.removePrimaryClipChangedListener(listener)
    }

    /** جلسة إدخال جديدة: تُعاد رسائل بلوغ الحدود مرة واحدة لكل جلسة. */
    fun newSession() {
        shownViolations.clear()
    }

    fun checkNow() {
        val settings = manager.settings

        if (!settings.enabled || settings.paused) {
            return
        }

        // البوابة تُحسب من جلسة الإدخال الحالية: بلا جلسة صالحة أو بحقل غير معروف لا نقرأ شيئًا،
        // وفي حقل حساس لا نقرأ المحتوى ونتجاهل هذا المقطع نهائيًا.
        when (gate()) {
            CaptureGate.Action.DEFER -> return

            CaptureGate.Action.SKIP -> {
                markSkipped()
                return
            }

            CaptureGate.Action.CAPTURE -> Unit
        }

        val clip: ClipData = try {
            clipboard.primaryClip
        } catch (e: Exception) {
            null
        } ?: return

        val description = clip.description
        val timestamp = description.timestamp

        if (timestamp != 0L &&
            (timestamp == settings.lastClipTimestamp || timestamp == inFlightTimestamp)
        ) {
            return
        }

        val own = description.label?.toString() == OWN_LABEL

        val sensitive = try {
            description.extras?.getBoolean(EXTRA_IS_SENSITIVE, false) == true
        } catch (e: Exception) {
            false
        }

        val text: CharSequence? = if (clip.itemCount > 0) clip.getItemAt(0).text else null

        val skip = ClipPolicy.decide(
            enabled = true,
            paused = false,
            passwordField = false,
            sensitive = sensitive,
            own = own,
            text = text
        )

        if (skip != null) {
            // قرار تجاهل نهائي: لا حاجة لإعادة فحص المقطع نفسه.
            if (timestamp != 0L) {
                settings.lastClipTimestamp = timestamp
            }

            return
        }

        val value = text?.toString() ?: return

        inFlightTimestamp = timestamp

        manager.run({ repository -> repository.save(value) }) { result ->
            inFlightTimestamp = 0L

            // لا يُسجَّل الطابع عند فشل الحفظ أو غياب النتيجة، فتبقى إعادة المحاولة ممكنة.
            if (timestamp != 0L && ClipPolicy.recordsTimestamp(result)) {
                settings.lastClipTimestamp = timestamp
            }

            ClipMessages.captureStatus(result, shownViolations)?.let {
                onStatus(it, true)
            }
        }
    }

    /** يسجّل طابع المقطع الحالي كمتجاهَل دون قراءة محتواه (الوصف فقط). */
    private fun markSkipped() {
        val timestamp = try {
            clipboard.primaryClipDescription?.timestamp ?: 0L
        } catch (e: Exception) {
            0L
        }

        if (timestamp != 0L) {
            manager.settings.lastClipTimestamp = timestamp
        }
    }

    companion object {
        /** تسمية مقاطعنا نحن عند وضعها في حافظة النظام (7.2)، فلا تُلتقط ثانية. */
        const val OWN_LABEL = "arabicsmart.clip"

        /** المفتاح الحرفي لعلامة «حساس» (ClipDescription.EXTRA_IS_SENSITIVE في Android 13). */
        const val EXTRA_IS_SENSITIVE = "android.content.extra.IS_SENSITIVE"
    }
}
