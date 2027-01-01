package com.arabicsmart.keyboard.vault

import android.content.Context
import android.content.Intent
import com.arabicsmart.keyboard.settings.ProtectionActivity

/**
 * بوابة واجهة IME إلى حالة الخزنة. تبقي InputMethodService منفصلة عن VaultManager،
 * وتعيد استخدام ProtectionActivity القائمة بوصفها مضيفًا لمطالبة Android الرسمية عند الاستعادة.
 * لا ينتقل PIN عبر Intent أو Bundle؛ ينتقل معرّف طلب غير سري فقط، وتبقى المصفوفة في الذاكرة.
 */
object VaultImeBridge {

    const val ACTION_DEVICE_VERIFIED_RESET =
        "com.arabicsmart.keyboard.action.DEVICE_VERIFIED_VAULT_RESET"
    const val EXTRA_REQUEST_ID = "com.arabicsmart.keyboard.extra.VAULT_RESET_REQUEST_ID"

    data class ResetResult(
        val authOutcome: AuthOutcome? = null,
        val vaultOutcome: VaultOutcome? = null
    )

    private val lock = Any()
    private var pendingPin: CharArray? = null
    private var pendingCallback: ((ResetResult) -> Unit)? = null
    private var activeRequestId: Long? = null
    private var nextRequestId = 0L

    fun refresh(context: Context, callback: (VaultOutcome) -> Unit) {
        VaultManager.get(context.applicationContext).refresh(callback)
    }

    fun unlock(context: Context, pin: CharArray, callback: (VaultOutcome) -> Unit) {
        VaultManager.get(context.applicationContext).unlock(pin, callback)
    }

    fun verifyPinForCurrentSession(context: Context, pin: CharArray, callback: (VaultOutcome) -> Unit) {
        VaultManager.get(context.applicationContext).verifyPinForCurrentSession(pin, callback)
    }

    /** تملك هذه البوابة مرجع Activity؛ تبقى خدمة IME منفصلة عن شاشة الإعدادات. */
    fun openProtectionSettings(context: Context) {
        val intent = Intent(context, ProtectionActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }

    fun blockAccessUntilLock(context: Context, preserveOnFailure: Boolean = true): Boolean =
        VaultManager.get(context.applicationContext).blockAccessUntilLock(preserveOnFailure)

    fun isAccessBlockedUntilLock(context: Context): Boolean =
        VaultManager.get(context.applicationContext).isAccessBlockedUntilLock()

    fun isUnlocked(context: Context): Boolean =
        VaultManager.get(context.applicationContext).isUnlocked()

    fun clearAccessBlockAfterRejectedManualLock(context: Context): Boolean =
        VaultManager.get(context.applicationContext).clearAccessBlockAfterRejectedManualLock()

    fun shouldPreserveAccessBlockOnLockFailure(context: Context): Boolean =
        VaultManager.get(context.applicationContext).shouldPreserveAccessBlockOnLockFailure()

    fun lock(context: Context, callback: (VaultOutcome) -> Unit) {
        VaultManager.get(context.applicationContext).lock(callback)
    }

    /** يحتفظ بنسخة مؤقتة من PIN ثم يفتح Activity الموجودة لمصادقة النظام فقط. */
    fun requestDeviceVerifiedReset(
        context: Context,
        pin: CharArray,
        callback: (ResetResult) -> Unit
    ) {
        var rejected = false
        var requestId = 0L
        synchronized(lock) {
            if (activeRequestId != null) {
                rejected = true
            } else {
                nextRequestId = if (nextRequestId == Long.MAX_VALUE) 1L else nextRequestId + 1L
                requestId = nextRequestId
                activeRequestId = requestId
                pendingPin = pin.copyOf()
                pendingCallback = callback
            }
        }
        pin.fill('\u0000')

        if (rejected) {
            callback(ResetResult(authOutcome = AuthOutcome.FAILED))
            return
        }

        try {
            val intent = Intent(context, ProtectionActivity::class.java)
                .setAction(ACTION_DEVICE_VERIFIED_RESET)
                .putExtra(EXTRA_REQUEST_ID, requestId)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        } catch (e: Exception) {
            finishAuthentication(context, requestId, AuthOutcome.UNAVAILABLE)
        }
    }

    internal fun hasPendingReset(requestId: Long): Boolean = synchronized(lock) {
        activeRequestId == requestId && pendingPin != null
    }

    /** تُستدعى من Activity بعد نتيجة مطالبة Android؛ requestId يمنع Activity قديمة من استهلاك طلب أحدث. */
    internal fun finishAuthentication(context: Context, requestId: Long, outcome: AuthOutcome) {
        var pin: CharArray? = null
        var callback: ((ResetResult) -> Unit)? = null
        synchronized(lock) {
            if (activeRequestId != requestId) return
            callback = pendingCallback
            pendingCallback = null
            if (outcome == AuthOutcome.SUCCESS) {
                pin = pendingPin
            } else {
                pendingPin?.fill('\u0000')
            }
            pendingPin = null
            if (outcome != AuthOutcome.SUCCESS || pin == null) {
                activeRequestId = null
            }
        }

        if (outcome != AuthOutcome.SUCCESS) {
            callback?.invoke(ResetResult(authOutcome = outcome))
            return
        }

        val pinForReset = pin
        if (pinForReset == null) {
            callback?.invoke(ResetResult(authOutcome = AuthOutcome.UNAVAILABLE))
            return
        }

        VaultManager.get(context.applicationContext).resetPin(pinForReset) { result ->
            synchronized(lock) {
                if (activeRequestId == requestId) activeRequestId = null
            }
            callback?.invoke(ResetResult(vaultOutcome = result))
        }
    }

    /** إلغاء آمن عند إنهاء IME؛ لا تبقى PIN أو callback يحتفظ بالخدمة. */
    fun cancelPendingReset() {
        synchronized(lock) {
            val requestWasPending = pendingPin != null
            pendingPin?.fill('\u0000')
            pendingPin = null
            pendingCallback = null
            // إذا لم تبدأ إعادة التعيين بعد، ألغِ المعرّف أيضًا؛ أي نتيجة Activity قديمة
            // ستُرفض بمقارنة requestId ولن تستهلك PIN تابعًا لطلب أحدث.
            if (requestWasPending) activeRequestId = null
        }
    }
}
