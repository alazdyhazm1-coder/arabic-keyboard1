package com.arabicsmart.keyboard.clip

import android.content.ClipboardManager
import android.content.Context

/**
 * يربط مستمع حافظة النظام بتدفق الالتقاط النقي [CaptureFlow]. لا يقرأ المحتوى إلا عند قرار القراءة،
 * ويقرأ النص فقط، ولا يسجّل شيئًا في السجلات.
 */
class ClipCapture(
    context: Context,
    manager: ClipManager,
    gate: () -> CaptureGate.Action,
    onStatus: (String, Boolean) -> Unit
) {

    private val clipboard =
        context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

    private val listener = ClipboardManager.OnPrimaryClipChangedListener { checkNow() }

    private val flow = CaptureFlow(
        manager.settings,
        AndroidClipSource(clipboard),
        gate,
        { text, done -> manager.run({ repository -> repository.saveCaptured(text) }, done) },
        onStatus,
        { manager.notifyChanged() }
    )

    fun start() {
        clipboard.addPrimaryClipChangedListener(listener)
    }

    fun stop() {
        clipboard.removePrimaryClipChangedListener(listener)
    }

    /** جلسة إدخال جديدة: تُعاد رسائل بلوغ الحدود مرة واحدة لكل جلسة. */
    fun newSession() {
        flow.newSession()
    }

    fun checkNow() {
        flow.check()
    }

    private class AndroidClipSource(private val clipboard: ClipboardManager) : ClipSource {

        override fun descriptionTimestamp(): Long = try {
            clipboard.primaryClipDescription?.timestamp ?: 0L
        } catch (e: Exception) {
            0L
        }

        override fun readClip(): ClipRead? {
            val clip = try {
                clipboard.primaryClip
            } catch (e: Exception) {
                null
            } ?: return null

            val description = clip.description
            val own = description.label?.toString() == ClipCapture.OWN_LABEL

            val sensitive = try {
                description.extras?.getBoolean(ClipCapture.EXTRA_IS_SENSITIVE, false) == true
            } catch (e: Exception) {
                false
            }

            // لا يُستخرج نص مقطع معلَّم حساسًا أو مقطعنا نحن.
            val text: CharSequence? =
                if (!sensitive && !own && clip.itemCount > 0) clip.getItemAt(0).text else null

            return ClipRead(description.timestamp, own, sensitive, text)
        }
    }

    companion object {
        /** تسمية مقاطعنا نحن عند وضعها في حافظة النظام (7.2)، فلا تُلتقط ثانية. */
        const val OWN_LABEL = "arabicsmart.clip"

        /** المفتاح الحرفي لعلامة «حساس» (ClipDescription.EXTRA_IS_SENSITIVE في Android 13). */
        const val EXTRA_IS_SENSITIVE = "android.content.extra.IS_SENSITIVE"
    }
}
