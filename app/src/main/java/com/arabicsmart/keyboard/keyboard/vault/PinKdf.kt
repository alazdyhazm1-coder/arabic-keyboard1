package com.arabicsmart.keyboard.vault

import java.security.GeneralSecurityException
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * مفتاح HMAC-SHA256 غير قابل للتصدير (Pepper، ومفتاح توثيق سجل المحاولات). التنفيذ الفعلي في
 * Android Keystore؛ والاختبارات البرمجية تستخدم بديلًا JCE.
 */
interface HmacKey {

    fun exists(): Boolean

    /** ينشئ المفتاح؛ يرمي إن كان موجودًا (لا استبدال صامت). */
    fun create()

    /** يرمي [VaultException] (PEPPER_MISSING/KEY_MISSING/CRYPTO_FAILURE) عند تعذر الاستعمال. */
    fun hmac(data: ByteArray): ByteArray
}

/**
 * اشتقاق مفتاح تغليف VMK من الرقم السري (D6):
 *   raw  = PBKDF2-HMAC-SHA256(pin, salt, iterations, 256 بت)
 *   wrap = HMAC-SHA256(Pepper في Keystore, raw)
 * الرقم السري لا يُحوَّل إلى String. [PBEKeySpec.clearPassword] تُستدعى في كل المسارات، ويُمسح
 * الناتج الوسيط. مصفوفة الرقم المعطاة يمسحها المستدعي الأعلى (VaultCore).
 */
class PinKdf(private val pepper: HmacKey) {

    fun deriveWrapKey(pin: CharArray, params: KdfParams): ByteArray {
        if (!isValidPin(pin)) {
            throw VaultException(VaultError.INVALID_PIN, "pin must be 6 digits")
        }

        params.validate()

        val spec = PBEKeySpec(pin, params.salt, params.iterations, KEY_BITS)

        try {
            val raw = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded

            try {
                val wrapKey = pepper.hmac(raw)

                if (wrapKey.size != KEY_BITS / 8) {
                    wrapKey.fill(0)
                    throw VaultException(VaultError.CRYPTO_FAILURE, "unexpected pepper output")
                }

                return wrapKey
            } finally {
                raw.fill(0)
            }
        } catch (e: GeneralSecurityException) {
            throw VaultException(VaultError.CRYPTO_FAILURE, "key derivation failed")
        } finally {
            spec.clearPassword()
        }
    }

    companion object {
        const val PIN_LENGTH = 6
        const val DEFAULT_ITERATIONS = 600_000
        private const val KEY_BITS = 256

        fun isValidPin(pin: CharArray): Boolean = pin.size == PIN_LENGTH && pin.all { it in '0'..'9' }
    }
}
