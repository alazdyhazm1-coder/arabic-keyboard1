package com.arabicsmart.keyboard.vault

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent

/**
 * مساعدات التحقق من قفل الجهاز (الإصدار A2: بلا واجهات).
 * استدعاء واجهة المصادقة نفسها (تأكيد بيانات اعتماد الجهاز على API 29، وBiometricPrompt على API 30+
 * بلا CryptoObject) يُنفَّذ مع واجهات القفل في الدفعة C لأنه يحتاج Activity وتجربة جهاز.
 */
object DeviceAuth {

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
}
