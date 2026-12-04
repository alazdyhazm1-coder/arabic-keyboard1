package com.arabicsmart.keyboard.crypto

import java.security.SecureRandom

/**
 * تغليف مفتاح بيانات ملف (32 بايت) بمفتاح أعلى (VMK في الدفعات اللاحقة). الواجهة مستقلة عن مصدر
 * مفتاح التغليف كي يُركَّب فوقها VMK وDEK الفردي لاحقًا دون تغيير صيغة الملف.
 */
interface KeyWrapper {

    /** يعيد [WRAPPED_BYTES] بايتًا: نونس + مفتاح مشفر + وسم. [aad] يربط الغلاف بهوية الملف. */
    fun wrap(fileKey: ByteArray, aad: ByteArray): ByteArray

    /** يعيد المفتاح الأصلي؛ يرمي [CryptoException] عند مفتاح تغليف خاطئ أو غلاف/AAD معدَّل. */
    fun unwrap(wrapped: ByteArray, aad: ByteArray): ByteArray

    companion object {
        const val WRAPPED_BYTES = AesGcm.NONCE_BYTES + AesGcm.KEY_BYTES + AesGcm.TAG_BYTES
    }
}

/**
 * مغلِّف AES-256-GCM بمفتاح تغليف يملكه المستدعي. المرجع يُحتفظ به ولا يُنسخ؛ مسح المفتاح عند
 * القفل مسؤولية مالكه.
 */
class AesGcmKeyWrapper(
    private val wrappingKey: ByteArray,
    private val random: SecureRandom = SecureRandom()
) : KeyWrapper {

    init {
        require(wrappingKey.size == AesGcm.KEY_BYTES) { "wrapping key must be 32 bytes" }
    }

    override fun wrap(fileKey: ByteArray, aad: ByteArray): ByteArray {
        require(fileKey.size == AesGcm.KEY_BYTES) { "file key must be 32 bytes" }

        val nonce = ByteArray(AesGcm.NONCE_BYTES)
        random.nextBytes(nonce)

        val sealed = AesGcm.seal(wrappingKey, nonce, aad, fileKey, 0, fileKey.size)

        return nonce + sealed
    }

    override fun unwrap(wrapped: ByteArray, aad: ByteArray): ByteArray {
        if (wrapped.size != KeyWrapper.WRAPPED_BYTES) {
            throw CryptoException("invalid wrapped key")
        }

        val nonce = wrapped.copyOfRange(0, AesGcm.NONCE_BYTES)

        val key = AesGcm.open(
            wrappingKey,
            nonce,
            aad,
            wrapped,
            AesGcm.NONCE_BYTES,
            wrapped.size - AesGcm.NONCE_BYTES
        )

        if (key.size != AesGcm.KEY_BYTES) {
            key.fill(0)
            throw CryptoException("invalid wrapped key")
        }

        return key
    }
}
