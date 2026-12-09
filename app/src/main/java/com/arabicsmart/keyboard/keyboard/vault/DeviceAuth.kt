package com.arabicsmart.keyboard.vault

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal

/**
 * نتيجة مصادقة الجهاز. الإلغاء وعدم التوفر والفشل حالات منفصلة، ولا تُحوَّل أي منها إلى «رقم سري خاطئ».
 * نجاح المصادقة يفتح فقط نافذة صلاحية مفتاح الجهاز (30 ثانية) لمسار إعداد الخزنة/إعادة تعيين الرقم؛
 * لا يمنح إذنًا عامًا لأي عملية أخرى.
 */
enum class AuthOutcome {
    SUCCESS,
    CANCELED,
    UNAVAILABLE,
    FAILED
}

/**
 * مساعدات التحقق من قفل الجهاز واستدعاء مصادقة النظام.
 *  - API 29: تأكيد بيانات اعتماد الجهاز عبر KeyguardManager (Activity + onActivityResult).
 *  - API 30+: BiometricPrompt الأصلي (android.hardware.biometrics) بوسائل BIOMETRIC_STRONG أو بيانات
 *    اعتماد الجهاز، بلا CryptoObject (يُستعمل مفتاح الجهاز ضمن مدة صلاحيته بعد النجاح) وبلا مكتبة إضافية.
 */
object DeviceAuth {

    // رموز أخطاء BiometricPrompt (android.hardware.biometrics.BiometricPrompt.BIOMETRIC_ERROR_*).
    private const val ERROR_HW_UNAVAILABLE = 1
    private const val ERROR_NO_SPACE = 4
    private const val ERROR_CANCELED = 5
    private const val ERROR_LOCKOUT = 7
    private const val ERROR_LOCKOUT_PERMANENT = 9
    private const val ERROR_USER_CANCELED = 10
    private const val ERROR_NO_BIOMETRICS = 11
    private const val ERROR_HW_NOT_PRESENT = 12
    private const val ERROR_NEGATIVE_BUTTON = 13
    private const val ERROR_NO_DEVICE_CREDENTIAL = 14

    // Activity.RESULT_OK / RESULT_CANCELED.
    private const val RESULT_OK = -1

    /** هل يوجد قفل شاشة آمن؟ يجب إعادة التحقق عند العودة من الإعدادات (لا افتراض). */
    fun isDeviceSecure(context: Context): Boolean {
        val manager = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager ?: return false

        return manager.isDeviceSecure
    }

    /** نية تأكيد بيانات اعتماد الجهاز (مسار API 29)؛ null إن لم يوجد قفل آمن. */
    fun confirmCredentialIntent(context: Context, title: CharSequence?, description: CharSequence?): Intent? {
        val manager = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager ?: return null

        if (!manager.isDeviceSecure) {
            return null
        }

        return manager.createConfirmDeviceCredentialIntent(title, description)
    }

    /**
     * نتيجة مسار API 29. الواجهة لا تفرّق بين إلغاء المستخدم وفشل التأكيد: RESULT_CANCELED لكليهما،
     * فيُعاد CANCELED (ولا يُعدّ نجاحًا).
     */
    fun outcomeForCredentialResult(resultCode: Int): AuthOutcome =
        if (resultCode == RESULT_OK) AuthOutcome.SUCCESS else AuthOutcome.CANCELED

    /** يفصل أخطاء BiometricPrompt النهائية: إلغاء، عدم توفر، أو فشل. */
    fun outcomeForBiometricError(errorCode: Int): AuthOutcome = when (errorCode) {
        ERROR_CANCELED, ERROR_USER_CANCELED, ERROR_NEGATIVE_BUTTON -> AuthOutcome.CANCELED

        ERROR_HW_UNAVAILABLE,
        ERROR_NO_BIOMETRICS,
        ERROR_HW_NOT_PRESENT,
        ERROR_NO_DEVICE_CREDENTIAL,
        ERROR_LOCKOUT,
        ERROR_LOCKOUT_PERMANENT,
        ERROR_NO_SPACE -> AuthOutcome.UNAVAILABLE

        else -> AuthOutcome.FAILED
    }

    /**
     * مسار API 30+: يعرض BiometricPrompt ويعيد النتيجة النهائية مرة واحدة على الخيط الرئيسي. محاولة
     * بصمة فاشلة غير نهائية لا تُبلَّغ (النافذة تبقى مفتوحة). يعيد null إن كان الإصدار أقل من 30 (لا يُستدعى
     * هناك). [CancellationSignal] المُعاد يُلغي النافذة عند مغادرة الشاشة.
     */
    fun authenticate(
        activity: Activity,
        title: CharSequence,
        description: CharSequence?,
        onResult: (AuthOutcome) -> Unit
    ): CancellationSignal? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return null
        }

        val signal = CancellationSignal()
        val builder = BiometricPrompt.Builder(activity)
            .setTitle(title)
            .setAllowedAuthenticators(
                BiometricManager.Authenticators.BIOMETRIC_STRONG or
                    BiometricManager.Authenticators.DEVICE_CREDENTIAL
            )

        if (description != null) {
            builder.setDescription(description)
        }

        val callback = object : BiometricPrompt.AuthenticationCallback() {

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                onResult(outcomeForBiometricError(errorCode))
            }

            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                onResult(AuthOutcome.SUCCESS)
            }
        }

        try {
            builder.build().authenticate(signal, activity.mainExecutor, callback)
        } catch (e: Exception) {
            onResult(AuthOutcome.UNAVAILABLE)
        }

        return signal
    }
}
