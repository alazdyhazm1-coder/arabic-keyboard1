package com.arabicsmart.keyboard.vault

import com.arabicsmart.keyboard.crypto.AesGcm
import com.arabicsmart.keyboard.crypto.CryptoException
import java.security.SecureRandom

/**
 * تشفير مصادَق لحزمة صغيرة (VMK). الصيغة الناتجة: iv(12) || نص مشفر || وسم(16).
 * التنفيذ البرمجي هنا لمسار الرقم السري؛ مسار الجهاز ينفّذه Android Keystore (يولّد IV بنفسه).
 */
interface EnvelopeCipher {

    fun seal(aad: ByteArray, plain: ByteArray): ByteArray

    /** يرمي [VaultException] بنوع ENVELOPE_CORRUPT عند فشل المصادقة؛ ولا يعيد بيانات جزئية. */
    fun open(aad: ByteArray, sealed: ByteArray): ByteArray
}

/** AES-256-GCM بمفتاح يملكه المستدعي (يُمسح بعد الاستعمال من قِبَله). IV عشوائي لكل تغليف. */
class AesGcmEnvelopeCipher(
    private val key: ByteArray,
    private val random: SecureRandom = SecureRandom()
) : EnvelopeCipher {

    init {
        require(key.size == AesGcm.KEY_BYTES) { "key must be 32 bytes" }
    }

    override fun seal(aad: ByteArray, plain: ByteArray): ByteArray {
        val iv = ByteArray(AesGcm.NONCE_BYTES)
        random.nextBytes(iv)

        try {
            return iv + AesGcm.seal(key, iv, aad, plain, 0, plain.size)
        } catch (e: CryptoException) {
            throw VaultException(VaultError.CRYPTO_FAILURE, "encryption failed")
        }
    }

    override fun open(aad: ByteArray, sealed: ByteArray): ByteArray {
        if (sealed.size < AesGcm.NONCE_BYTES + AesGcm.TAG_BYTES) {
            throw VaultException(VaultError.ENVELOPE_CORRUPT, "envelope too short")
        }

        val iv = sealed.copyOfRange(0, AesGcm.NONCE_BYTES)

        try {
            return AesGcm.open(key, iv, aad, sealed, AesGcm.NONCE_BYTES, sealed.size - AesGcm.NONCE_BYTES)
        } catch (e: CryptoException) {
            throw VaultException(VaultError.ENVELOPE_CORRUPT, "authentication failed")
        }
    }
}
