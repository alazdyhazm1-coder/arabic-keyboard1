package com.arabicsmart.keyboard.settings

import com.arabicsmart.keyboard.vault.AuthOutcome
import com.arabicsmart.keyboard.vault.VaultError
import com.arabicsmart.keyboard.vault.VaultFault
import com.arabicsmart.keyboard.vault.VaultPhase
import com.arabicsmart.keyboard.vault.VaultState

/**
 * نصوص شاشة الحماية. «حالة الخزنة» و«حماية محتويات الحافظة» سطران منفصلان دائمًا: في B2-1 لم يُربط
 * ClipManager بالمستودع المشفر ولم تُرحَّل المقاطع، فلا يجوز أن يوحي أي نص بأن المحتوى محمي.
 */
object ProtectionMessages {

    const val TITLE = "حماية الحافظة"

    /** سطر ثابت في B2-1: لا يتغير بنجاح إعداد الخزنة. */
    const val CONTENT_PROTECTION_LINE =
        "حماية محتويات الحافظة: غير مفعّلة بعد. إعداد الخزنة لا يشفّر أي مقطع حاليًا، " +
            "والنصوص القديمة والجديدة تُحفظ كما كانت إلى أن تكتمل مراحل الحماية اللاحقة."

    const val VAULT_NOTE =
        "الخزنة تحفظ مفتاحًا مغلّفًا بالرقم السري وبقفل شاشة الجهاز، تمهيدًا لتشفير المحتوى لاحقًا."

    fun vaultLine(state: VaultState): String {
        val text = when (state.phase) {
            VaultPhase.UNINITIALIZED -> "غير مهيأة"
            VaultPhase.LOCKED -> "مهيأة ومقفلة"
            VaultPhase.UNLOCKED -> "مهيأة ومفتوحة"
            VaultPhase.FAULT -> "خطأ: " + faultText(state.fault)
        }

        return "حالة الخزنة: $text"
    }

    fun faultText(fault: VaultFault): String = when (fault) {
        VaultFault.NONE -> ""
        VaultFault.STORAGE_UNUSABLE -> "ملف الخزنة غير صالح للاستعمال (ليس ملفًا عاديًا أو لا يمكن قراءته). لم يُغيَّر شيء."
        VaultFault.ENVELOPE_CORRUPT -> "سجل الخزنة تالف أو غير مدعوم. لم تُنشأ خزنة جديدة ولم يُغيَّر شيء."
        VaultFault.PEPPER_MISSING -> "مفتاح الاشتقاق في Android Keystore مفقود. يمكن الاستعادة بإعادة تعيين الرقم بمصادقة قفل الجهاز."
        VaultFault.ATTEMPTS_KEY_MISSING -> "مفتاح توثيق سجل المحاولات مفقود. يمكن الاستعادة بإعادة تعيين الرقم بمصادقة قفل الجهاز."
        VaultFault.DEVICE_KEY_MISSING -> "مفتاح الجهاز مفقود: الرقم السري يعمل، لكن إعادة التعيين بقفل الجهاز غير متاحة."
        VaultFault.DEVICE_KEY_INVALIDATED -> "مفتاح الجهاز أُبطل: الرقم السري يعمل، لكن إعادة التعيين بقفل الجهاز غير متاحة."
    }

    fun lockoutLine(retryAfterMillis: Long): String =
        "محاولات خاطئة كثيرة. أعد المحاولة بعد ${secondsCeil(retryAfterMillis)} ثانية."

    fun errorText(error: VaultError, retryAfterMillis: Long = 0L): String = when (error) {
        VaultError.INVALID_PIN -> "الرقم السري يجب أن يكون 6 أرقام."
        VaultError.WRONG_PIN -> "الرقم السري غير صحيح."
        VaultError.LOCKED_OUT -> lockoutLine(retryAfterMillis)
        VaultError.ALREADY_INITIALIZED -> "توجد خزنة (أو سجل تالف) بالفعل؛ لا يمكن إنشاء خزنة جديدة فوقها."
        VaultError.NOT_INITIALIZED -> "الخزنة غير مهيأة."
        VaultError.AUTH_REQUIRED -> "انتهت صلاحية مصادقة الجهاز (30 ثانية). أعد المحاولة."
        VaultError.AUTH_CANCELED -> "أُلغيت مصادقة الجهاز."
        VaultError.AUTH_FAILED -> "فشلت مصادقة الجهاز."
        VaultError.KEY_INVALIDATED -> "مفتاح الجهاز أُبطل (تغيّر قفل الشاشة أو بيانات الاعتماد)."
        VaultError.KEY_MISSING -> "مفتاح مطلوب غير موجود في Android Keystore. لم يُنشأ بديل تلقائيًا."
        VaultError.PEPPER_MISSING -> "مفتاح الاشتقاق مفقود. لم يُنشأ بديل تلقائيًا."
        VaultError.NO_SECURE_LOCK_SCREEN -> "يلزم تفعيل قفل شاشة آمن (رقم أو نمط أو كلمة مرور) في إعدادات الجهاز أولًا."
        VaultError.ENVELOPE_CORRUPT -> "سجل الخزنة تالف."
        VaultError.UNSUPPORTED_VERSION -> "إصدار سجل الخزنة غير مدعوم."
        VaultError.INVALID_PARAMS -> "معاملات الخزنة غير صالحة."
        VaultError.SESSION_CLOSED -> "الجلسة مغلقة."
        VaultError.STORE_FAILURE -> "تعذرت قراءة ملف الخزنة أو كتابته. لم يُغيَّر شيء."
        VaultError.CRYPTO_FAILURE -> "فشلت عملية تشفير. لم يُغيَّر شيء."
        VaultError.LOCK_PREPARATION_FAILED -> "تعذر حفظ المسودات المشفّرة بأمان؛ بقيت الخزنة مفتوحة ولم يُمسح مفتاحها."
    }

    /** نتيجة مصادقة الجهاز غير الناجحة؛ منفصلة عن الرقم الخاطئ. */
    fun authText(outcome: AuthOutcome): String = when (outcome) {
        AuthOutcome.SUCCESS -> ""
        AuthOutcome.CANCELED -> "أُلغيت مصادقة الجهاز. لم يتغير شيء."
        AuthOutcome.UNAVAILABLE -> "مصادقة الجهاز غير متاحة الآن (لا قفل شاشة آمن، أو قفل مؤقت بعد محاولات فاشلة). لم يتغير شيء."
        AuthOutcome.FAILED -> "فشلت مصادقة الجهاز. لم يتغير شيء."
    }

    const val PIN_MISMATCH = "تأكيد الرقم لا يطابق الرقم المدخل."
    const val BUSY = "جارٍ التحقق… قد يستغرق ذلك عدة ثوانٍ."
    const val AUTH_LOST = "انقطعت العملية أثناء مصادقة الجهاز. أعد إدخال الرقم وحاول مجددًا."
    const val SETUP_DONE = "تم إنشاء الخزنة وفتحها. لا يعني ذلك أن محتويات الحافظة مشفّرة."
    const val RESET_DONE = "تمت إعادة تعيين الرقم وفتح الخزنة."
    const val CHANGE_DONE = "تم تغيير الرقم السري."

    private fun secondsCeil(millis: Long): Long = if (millis <= 0L) 0L else (millis + 999L) / 1000L
}
