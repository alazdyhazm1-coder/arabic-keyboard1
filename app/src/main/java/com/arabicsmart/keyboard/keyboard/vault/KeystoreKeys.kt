package com.arabicsmart.keyboard.vault

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.security.keystore.UserNotAuthenticatedException
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.UnrecoverableKeyException
import java.security.KeyStore
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.PublicKey
import java.security.spec.MGF1ParameterSpec
import java.security.spec.RSAKeyGenParameterSpec
import com.arabicsmart.keyboard.clip.ClipDekEnvelope
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.OAEPParameterSpec
import javax.crypto.spec.PSource

/** أسماء مفاتيح Android Keystore (بإصدار صريح). لكل منها وظيفة واحدة ولا يُستخدم أحدها لغرض آخر. */
object VaultAliases {

    /** Pepper: HMAC-SHA256 غير قابل للتصدير، بلا مصادقة مستخدم (جزء من اشتقاق الرقم اليومي). */
    const val PEPPER = "askb_vault_pepper_v1"

    /** مفتاح الجهاز: AES-256-GCM مشروط بمصادقة المستخدم (صلاحية 30 ثانية)؛ لاستعادة VMK فقط. */
    const val DEVICE = "askb_vault_device_v1"

    /** توثيق سجل المحاولات الخاطئة: HMAC-SHA256 مستقل عن Pepper. */
    const val ATTEMPTS = "askb_vault_attempts_v1"

    /** RSA-OAEP مستقل؛ يغلف DEK للمقاطع ولا يحل محل مفتاح استرداد VMK. */
    const val CLIP_DEK_RECOVERY = "askb_clip_dek_recovery_v1"
}

private const val ANDROID_KEYSTORE = "AndroidKeyStore"

private fun keyStore(): KeyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }

/** يحوّل استثناءات Keystore إلى أنواع [VaultError] مميزة بتتبّع سلسلة الأسباب. */
internal fun mapKeystoreException(e: Throwable): VaultException {
    var cause: Throwable? = e
    var depth = 0
    var keyCannotBeRecovered = false

    while (cause != null && depth < 8) {
        when (cause) {
            is VaultException -> return cause
            is KeyPermanentlyInvalidatedException ->
                return VaultException(VaultError.KEY_INVALIDATED, "key permanently invalidated")
            is UserNotAuthenticatedException ->
                return VaultException(VaultError.AUTH_REQUIRED, "user authentication required")
            is AEADBadTagException ->
                return VaultException(VaultError.ENVELOPE_CORRUPT, "authentication failed")
            is UnrecoverableKeyException -> keyCannotBeRecovered = true
        }

        cause = cause.cause
        depth++
    }

    // AndroidKeyStore distinguishes an absent alias (getKey() returns null, handled as KEY_MISSING)
    // from an existing entry whose key blob cannot be recovered (UnrecoverableKeyException).
    // The latter occurs, for example, after the secure lock screen is removed and its protected
    // key material is discarded. Do not collapse this state into a generic CRYPTO_FAILURE.
    if (keyCannotBeRecovered) {
        return VaultException(VaultError.KEY_INVALIDATED, "keystore key is no longer recoverable")
    }

    return VaultException(VaultError.CRYPTO_FAILURE, "keystore operation failed")
}

/** مفتاح HMAC-SHA256 في Keystore (Pepper أو توثيق المحاولات). غير قابل للتصدير؛ لا استبدال صامت. */
class KeystoreHmacKey(private val alias: String, private val missingError: VaultError) : HmacKey {

    override fun exists(): Boolean = try {
        keyStore().containsAlias(alias)
    } catch (e: GeneralSecurityException) {
        false
    }

    override fun create() {
        if (exists()) {
            throw VaultException(VaultError.ALREADY_INITIALIZED, "key already exists")
        }

        try {
            val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_HMAC_SHA256, ANDROID_KEYSTORE)

            generator.init(
                KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
                    .setDigests(KeyProperties.DIGEST_SHA256)
                    .build()
            )
            generator.generateKey()
        } catch (e: Exception) {
            throw VaultException(VaultError.CRYPTO_FAILURE, "cannot create hmac key")
        }
    }

    override fun hmac(data: ByteArray): ByteArray {
        try {
            val key = keyStore().getKey(alias, null) as? SecretKey
                ?: throw VaultException(missingError, "hmac key missing")

            val mac = Mac.getInstance("HmacSHA256")
            mac.init(key)

            return mac.doFinal(data)
        } catch (e: VaultException) {
            throw e
        } catch (e: Exception) {
            throw VaultException(VaultError.CRYPTO_FAILURE, "hmac failed")
        }
    }

    /** للاختبارات والإدارة: يحذف المفتاح. */
    fun delete() {
        try {
            keyStore().deleteEntry(alias)
        } catch (e: GeneralSecurityException) {
            // لا شيء.
        }
    }

    companion object {
        fun pepper() = KeystoreHmacKey(VaultAliases.PEPPER, VaultError.PEPPER_MISSING)
        fun attempts() = KeystoreHmacKey(VaultAliases.ATTEMPTS, VaultError.KEY_MISSING)
    }
}

/**
 * مفتاح الجهاز: AES-256-GCM في Keystore مشروط بمصادقة المستخدم.
 *  - API 29: setUserAuthenticationRequired(true) + setUserAuthenticationValidityDurationSeconds(N) (مهمل في 30).
 *  - API 30+: setUserAuthenticationParameters(N, AUTH_DEVICE_CREDENTIAL | AUTH_BIOMETRIC_STRONG).
 * بلا كائن تشفير مرافق لنافذة المصادقة: بعد نجاح مصادقة النظام تُنفَّذ العملية ضمن مدة الصلاحية [validitySeconds].
 * IV يولّده Keystore عند التشفير ويُحفظ داخل الغلاف.
 */
class KeystoreDeviceKey(
    private val alias: String = VaultAliases.DEVICE,
    private val validitySeconds: Int = DEFAULT_VALIDITY_SECONDS
) {

    fun exists(): Boolean = try {
        keyStore().containsAlias(alias)
    } catch (e: GeneralSecurityException) {
        false
    }

    /** ينشئ المفتاح؛ يرمي NO_SECURE_LOCK_SCREEN إن لم يوجد قفل شاشة آمن. لا استبدال صامت. */
    fun create() {
        if (exists()) {
            throw VaultException(VaultError.ALREADY_INITIALIZED, "key already exists")
        }

        try {
            val builder = KeyGenParameterSpec.Builder(
                alias,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setUserAuthenticationRequired(true)

            applyAuthenticationValidity(builder)

            val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)

            generator.init(builder.build())
            generator.generateKey()
        } catch (e: Exception) {
            val message = e.message ?: ""

            if (e is IllegalStateException || message.contains("lock screen", ignoreCase = true)) {
                throw VaultException(VaultError.NO_SECURE_LOCK_SCREEN, "secure lock screen required")
            }

            throw VaultException(VaultError.CRYPTO_FAILURE, "cannot create device key")
        }
    }

    @Suppress("DEPRECATION")
    private fun applyAuthenticationValidity(builder: KeyGenParameterSpec.Builder) {
        if (Build.VERSION.SDK_INT >= 30) {
            builder.setUserAuthenticationParameters(
                validitySeconds,
                KeyProperties.AUTH_DEVICE_CREDENTIAL or KeyProperties.AUTH_BIOMETRIC_STRONG
            )
        } else {
            builder.setUserAuthenticationValidityDurationSeconds(validitySeconds)
        }
    }

    fun delete() {
        try {
            keyStore().deleteEntry(alias)
        } catch (e: GeneralSecurityException) {
            // لا شيء.
        }
    }

    /** مُشفِّر الأغلفة بهذا المفتاح. أخطاء الاستعمال تُترجم إلى أنواع [VaultError] المميزة. */
    fun cipher(): EnvelopeCipher = KeystoreEnvelopeCipher(alias)

    companion object {
        const val DEFAULT_VALIDITY_SECONDS = 30
    }
}

private class KeystoreEnvelopeCipher(private val alias: String) : EnvelopeCipher {

    private fun loadKey(): SecretKey {
        try {
            return keyStore().getKey(alias, null) as? SecretKey
                ?: throw VaultException(VaultError.KEY_MISSING, "device key missing")
        } catch (e: VaultException) {
            throw e
        } catch (e: Exception) {
            throw mapKeystoreException(e)
        }
    }

    override fun seal(aad: ByteArray, plain: ByteArray): ByteArray {
        val key = loadKey()

        try {
            val cipher = Cipher.getInstance(TRANSFORMATION)

            cipher.init(Cipher.ENCRYPT_MODE, key)
            cipher.updateAAD(aad)

            val encrypted = cipher.doFinal(plain)

            return cipher.iv + encrypted
        } catch (e: Exception) {
            throw mapKeystoreException(e)
        }
    }

    override fun open(aad: ByteArray, sealed: ByteArray): ByteArray {
        if (sealed.size < IV_BYTES + TAG_BYTES) {
            throw VaultException(VaultError.ENVELOPE_CORRUPT, "envelope too short")
        }

        val key = loadKey()

        try {
            val cipher = Cipher.getInstance(TRANSFORMATION)

            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BYTES * 8, sealed, 0, IV_BYTES))
            cipher.updateAAD(aad)

            return cipher.doFinal(sealed, IV_BYTES, sealed.size - IV_BYTES)
        } catch (e: Exception) {
            throw mapKeystoreException(e)
        }
    }

    companion object {
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val IV_BYTES = 12
        private const val TAG_BYTES = 16
    }
}


/**
 * زوج RSA مستقل لاسترداد DEK للمقاطع.
 *
 * يُقرأ المفتاح العام من شهادة Keystore ويُستخدم للتغليف بلا مصادقة. المفتاح الخاص يبقى
 * غير قابل للتصدير ومشروطًا بمصادقة الجهاز لمدة 30 ثانية؛ لا يُنشأ بديل عند وجود alias.
 */
class KeystoreClipDekRecoveryKey(
    private val alias: String = VaultAliases.CLIP_DEK_RECOVERY,
    private val validitySeconds: Int = DEFAULT_VALIDITY_SECONDS
) {

    fun exists(): Boolean = try {
        keyStore().containsAlias(alias)
    } catch (error: Exception) {
        throw mapKeystoreException(error)
    }

    /** إنشاء صريح لمرة واحدة؛ وجود alias، حتى لو كان مفتاحه تالفًا، يمنع الاستبدال. */
    fun create() {
        val store = try {
            keyStore()
        } catch (error: Exception) {
            throw mapKeystoreException(error)
        }

        if (store.containsAlias(alias)) {
            throw VaultException(VaultError.ALREADY_INITIALIZED, "recovery key already exists")
        }

        try {
            val builder = KeyGenParameterSpec.Builder(
                alias,
                KeyProperties.PURPOSE_DECRYPT
            )
                .setAlgorithmParameterSpec(RSAKeyGenParameterSpec(RECOVERY_RSA_BITS, RSAKeyGenParameterSpec.F4))
                .setKeySize(RECOVERY_RSA_BITS)
                .setDigests(KeyProperties.DIGEST_SHA256)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_RSA_OAEP)
                .setUserAuthenticationRequired(true)

            applyAuthenticationValidity(builder)

            val generator = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, ANDROID_KEYSTORE)
            generator.initialize(builder.build())
            generator.generateKeyPair()

            val createdStore = keyStore()
            if (!createdStore.containsAlias(alias) || createdStore.getCertificate(alias)?.publicKey == null) {
                throw VaultException(VaultError.KEY_INVALIDATED, "recovery key was not persisted")
            }
        } catch (error: VaultException) {
            throw error
        } catch (error: Exception) {
            val message = error.message ?: ""
            if (error is IllegalStateException || message.contains("lock screen", ignoreCase = true)) {
                throw VaultException(VaultError.NO_SECURE_LOCK_SCREEN, "secure lock screen required")
            }
            throw mapKeystoreException(error)
        }
    }

    /**
     * إنشاء غلاف DEK لا يُعتمد إلا بعد إثبات اقتران المفتاحين فعليًا.
     * يتطلب التحقق عملية فك خاصة داخل Keystore؛ لا يُعاد التحدي أو أي ناتج وسيط.
     */
    fun createEnvelope(
        dek: ByteArray,
        pinWrapKey: ByteArray,
        vaultId: ByteArray,
        clipId: Long
    ): ByteArray {
        val publicKey = validateKeyPairForEnvelopeCreation()
        return ClipDekEnvelope.create(dek, pinWrapKey, publicKey, vaultId, clipId)
    }

    /**
     * يشفّر تحديًا عشوائيًا بالمفتاح العام ثم يفكه بالمفتاح الخاص داخل Keystore.
     * لا يكفي وجود الشهادة: نجاح العملية يثبت أن المفتاح الخاص المقابل حاضر وقابل للاستخدام.
     */
    private fun validateKeyPairForEnvelopeCreation(): PublicKey {
        val publicKey = loadPublicKey()
        val privateKey = loadPrivateKey()
        val challenge = ByteArray(PAIR_VALIDATION_CHALLENGE_BYTES)
        SecureRandom().nextBytes(challenge)
        var encryptedChallenge: ByteArray? = null
        var decryptedChallenge: ByteArray? = null

        try {
            val cipher = Cipher.getInstance(RECOVERY_TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, publicKey, RECOVERY_OAEP_PARAMETERS)
            val encrypted = cipher.doFinal(challenge)
            encryptedChallenge = encrypted

            // هذه هي العملية الخاصة التي تفرض مصادقة الجهاز وتتحقق من صلاحية الزوج.
            cipher.init(Cipher.DECRYPT_MODE, privateKey, RECOVERY_OAEP_PARAMETERS)
            val decrypted = cipher.doFinal(encrypted)
            decryptedChallenge = decrypted

            if (!MessageDigest.isEqual(challenge, decrypted)) {
                throw VaultException(
                    VaultError.KEY_INVALIDATED,
                    "clip DEK recovery public/private key pair mismatch"
                )
            }

            return publicKey
        } catch (error: VaultException) {
            throw error
        } catch (error: Exception) {
            throw mapKeystoreException(error)
        } finally {
            challenge.fill(0)
            encryptedChallenge?.fill(0)
            decryptedChallenge?.fill(0)
        }
    }

    /** تحميل الشهادة العامة فقط؛ لا يُستخدم هذا المسار وحده لإنشاء أي غلاف. */
    private fun loadPublicKey(): PublicKey {
        val store = try {
            keyStore()
        } catch (error: Exception) {
            throw mapKeystoreException(error)
        }

        if (!store.containsAlias(alias)) {
            throw VaultException(VaultError.KEY_MISSING, "clip DEK recovery key missing")
        }

        val publicKey = try {
            store.getCertificate(alias)?.publicKey
        } catch (error: Exception) {
            throw mapKeystoreException(error)
        } ?: throw VaultException(VaultError.KEY_INVALIDATED, "clip DEK recovery certificate missing")

        if (publicKey.algorithm != KeyProperties.KEY_ALGORITHM_RSA) {
            throw VaultException(VaultError.KEY_INVALIDATED, "clip DEK recovery key type changed")
        }
        return publicKey
    }

    /**
     * إعادة تغليف PIN عبر مصادقة الجهاز. لا يُعاد المفتاح الخاص أو DEK إلى المستدعي.
     * فشل المصادقة أو فقد المفتاح أو إبطاله يمر بأنواعه المميزة.
     */
    fun rewrapPinFromRecovery(
        envelope: ByteArray,
        newPinWrapKey: ByteArray,
        vaultId: ByteArray,
        clipId: Long
    ): ByteArray {
        val privateKey = loadPrivateKey()
        return try {
            ClipDekEnvelope.rewrapPinFromRecovery(
                envelope,
                privateKey,
                newPinWrapKey,
                vaultId,
                clipId
            )
        } catch (error: VaultException) {
            throw error
        } catch (error: Exception) {
            throw mapKeystoreException(error)
        }
    }

    /** للاختبارات/الإدارة فقط؛ لا حاجة إلى استخدام المفتاح الخاص خارج مسار إعادة التغليف. */
    private fun loadPrivateKey(): PrivateKey {
        val store = try {
            keyStore()
        } catch (error: Exception) {
            throw mapKeystoreException(error)
        }

        if (!store.containsAlias(alias)) {
            throw VaultException(VaultError.KEY_MISSING, "clip DEK recovery key missing")
        }

        val key = try {
            store.getKey(alias, null)
        } catch (error: Exception) {
            throw mapKeystoreException(error)
        }

        return key as? PrivateKey
            ?: throw VaultException(VaultError.KEY_INVALIDATED, "clip DEK recovery private key unavailable")
    }

    fun delete() {
        try {
            keyStore().deleteEntry(alias)
        } catch (_: GeneralSecurityException) {
            // للاختبارات والإدارة فقط؛ لا استبدال عند فشل الحذف.
        }
    }

    @Suppress("DEPRECATION")
    private fun applyAuthenticationValidity(builder: KeyGenParameterSpec.Builder) {
        if (Build.VERSION.SDK_INT >= 30) {
            builder.setUserAuthenticationParameters(
                validitySeconds,
                KeyProperties.AUTH_DEVICE_CREDENTIAL or KeyProperties.AUTH_BIOMETRIC_STRONG
            )
        } else {
            builder.setUserAuthenticationValidityDurationSeconds(validitySeconds)
        }
    }

    companion object {
        const val DEFAULT_VALIDITY_SECONDS = 30
        private const val RECOVERY_RSA_BITS = ClipDekEnvelope.RECOVERY_RSA_BITS
        private const val PAIR_VALIDATION_CHALLENGE_BYTES = 32
        private const val RECOVERY_TRANSFORMATION = "RSA/ECB/OAEPWithSHA-256AndMGF1Padding"
        private val RECOVERY_OAEP_PARAMETERS = OAEPParameterSpec(
            "SHA-256",
            "MGF1",
            MGF1ParameterSpec.SHA1,
            PSource.PSpecified.DEFAULT
        )
    }
}
