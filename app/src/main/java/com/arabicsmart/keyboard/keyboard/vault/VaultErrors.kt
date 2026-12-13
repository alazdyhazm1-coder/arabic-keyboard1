package com.arabicsmart.keyboard.vault

/** أنواع الأخطاء المميزة. لا تُحوَّل إلغاء المصادقة أو فقد المفتاح إلى «رقم سري خاطئ» أبدًا. */
enum class VaultError {
    INVALID_PIN,
    WRONG_PIN,
    LOCKED_OUT,
    ALREADY_INITIALIZED,
    NOT_INITIALIZED,
    AUTH_REQUIRED,
    AUTH_CANCELED,
    AUTH_FAILED,
    KEY_INVALIDATED,
    KEY_MISSING,
    PEPPER_MISSING,
    NO_SECURE_LOCK_SCREEN,
    ENVELOPE_CORRUPT,
    UNSUPPORTED_VERSION,
    INVALID_PARAMS,
    SESSION_CLOSED,
    STORE_FAILURE,
    CRYPTO_FAILURE,
    LOCK_PREPARATION_FAILED
}

/** استثناء الخزنة. الرسائل لا تحمل رقمًا سريًا ولا مفتاحًا ولا نص حافظة. */
class VaultException(
    val error: VaultError,
    message: String? = null,
    /** عند LOCKED_OUT: المدة المتبقية بالميلي ثانية. */
    val retryAfterMillis: Long = 0L
) : Exception(message ?: error.name)

/** حالات الخزنة كما تُعرض للطبقات الأعلى. */
enum class VaultStatus {
    UNINITIALIZED,
    LOCKED,
    UNLOCKED,
    PEPPER_MISSING,
    DEVICE_KEY_MISSING,
    DEVICE_KEY_INVALIDATED,
    ENVELOPE_CORRUPT,
    AUTH_REQUIRED
}
