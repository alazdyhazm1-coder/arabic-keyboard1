package com.arabicsmart.keyboard.vault

/** مراحل الخزنة كما تراها الواجهة: غير مهيأة، مقفلة، مفتوحة، أو خطأ يمنع الفتح. */
enum class VaultPhase {
    UNINITIALIZED,
    LOCKED,
    UNLOCKED,
    FAULT
}

/**
 * أسباب الخطأ المحددة. [STORAGE_UNUSABLE] وENVELOPE_CORRUPT وPEPPER_MISSING وATTEMPTS_KEY_MISSING
 * تجعل المرحلة FAULT (لا فتح بالرقم). أما [DEVICE_KEY_MISSING] وDEVICE_KEY_INVALIDATED فتُعرَضان
 * تنبيهًا مع بقاء مرحلة LOCKED/UNLOCKED: الرقم السري وحده ما زال يفتح الخزنة، لكن مسار الاستعادة
 * بمصادقة الجهاز غير متاح (لا يُنشأ مفتاح بديل بصمت).
 */
enum class VaultFault {
    NONE,
    STORAGE_UNUSABLE,
    ENVELOPE_CORRUPT,
    PEPPER_MISSING,
    ATTEMPTS_KEY_MISSING,
    DEVICE_KEY_MISSING,
    DEVICE_KEY_INVALIDATED;

    /** تُعاد إنشاء المفتاح المفقود فقط عبر إعادة التعيين الصريحة بمصادقة الجهاز. */
    val recoverableByDeviceReset: Boolean
        get() = this == PEPPER_MISSING || this == ATTEMPTS_KEY_MISSING

    val deviceRecoveryUnavailable: Boolean
        get() = this == DEVICE_KEY_MISSING || this == DEVICE_KEY_INVALIDATED
}

/** حالة الخزنة. [retryAfterMillis] > 0 أثناء تأخير المحاولات الخاطئة (مرحلة LOCKED فقط). */
data class VaultState(
    val phase: VaultPhase,
    val fault: VaultFault = VaultFault.NONE,
    val retryAfterMillis: Long = 0L
)

/** نتيجة عملية: [error] null عند النجاح، والحالة المحدّثة ترافقها دائمًا. لا تحمل أسرارًا. */
class VaultOutcome(val error: VaultError?, val retryAfterMillis: Long, val state: VaultState) {
    val ok: Boolean get() = error == null
}
