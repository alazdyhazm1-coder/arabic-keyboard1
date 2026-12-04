package com.arabicsmart.keyboard.crypto

import java.io.IOException
import java.security.GeneralSecurityException
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** فشل تشفيري أو فشل مصادقة أو صيغة ملف غير صالحة. لا يحمل أي محتوى نصي في رسالته. */
class CryptoException(message: String) : IOException(message)

/**
 * AES-256-GCM بسيط فوق JCE (منطق نقي بلا اعتماد على Android). كل استدعاء يهيّئ Cipher جديدًا
 * بنونس صريح يحدده المستدعي؛ عدم تكرار (مفتاح، نونس) مسؤولية المستدعي (انظر [EncryptedBlockFormat]).
 */
object AesGcm {

    const val KEY_BYTES = 32
    const val NONCE_BYTES = 12
    const val TAG_BYTES = 16

    private const val TAG_BITS = 128
    private const val TRANSFORMATION = "AES/GCM/NoPadding"

    /** يعيد النص المشفّر متبوعًا بوسم GCM (طوله [length] + [TAG_BYTES]). */
    fun seal(
        key: ByteArray,
        nonce: ByteArray,
        aad: ByteArray,
        plain: ByteArray,
        offset: Int,
        length: Int
    ): ByteArray {
        require(key.size == KEY_BYTES) { "key must be 32 bytes" }
        require(nonce.size == NONCE_BYTES) { "nonce must be 12 bytes" }

        try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, nonce))
            cipher.updateAAD(aad)

            return cipher.doFinal(plain, offset, length)
        } catch (e: GeneralSecurityException) {
            throw CryptoException("encryption failed")
        }
    }

    /**
     * يفك ويتحقق من الوسم؛ يرمي [CryptoException] عند أي فشل ولا يعيد أي بايت غير موثَّق
     * (JCE لا يُخرج بيانات قبل نجاح التحقق في وضع GCM).
     */
    fun open(
        key: ByteArray,
        nonce: ByteArray,
        aad: ByteArray,
        sealed: ByteArray,
        offset: Int,
        length: Int
    ): ByteArray {
        require(key.size == KEY_BYTES) { "key must be 32 bytes" }
        require(nonce.size == NONCE_BYTES) { "nonce must be 12 bytes" }

        if (length < TAG_BYTES) {
            throw CryptoException("authentication failed")
        }

        try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, nonce))
            cipher.updateAAD(aad)

            return cipher.doFinal(sealed, offset, length)
        } catch (e: GeneralSecurityException) {
            throw CryptoException("authentication failed")
        }
    }
}
