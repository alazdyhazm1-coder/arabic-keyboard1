package com.arabicsmart.keyboard.clip

import com.arabicsmart.keyboard.crypto.AesGcm
import com.arabicsmart.keyboard.vault.AesGcmEnvelopeCipher
import com.arabicsmart.keyboard.vault.VaultEnvelope
import com.arabicsmart.keyboard.vault.VaultError
import com.arabicsmart.keyboard.vault.VaultException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.interfaces.RSAKey
import java.security.interfaces.RSAPublicKey
import java.security.spec.MGF1ParameterSpec
import javax.crypto.BadPaddingException
import javax.crypto.Cipher
import javax.crypto.IllegalBlockSizeException
import javax.crypto.spec.OAEPParameterSpec
import javax.crypto.spec.PSource

/**
 * غلاف مستقل لمفتاح DEK الخاص بمقطع واحد.
 *
 * الصيغة المركبة (كل الأعداد big-endian):
 * magic(8) | version(u16) | vaultId(16) | clipId(i64) |
 * pinLength(u16) | pinWrap(60) | recoveryLength(u16) | recoveryWrap(256).
 *
 * PIN wrap هو AES-256-GCM؛ ويشمل AAD الغرض والإصدار وهوية الخزنة والمقطع.
 * Recovery wrap هو RSA-OAEP مع SHA-256 وMGF1-SHA1 (قيمة MGF1 الافتراضية المتوافقة
 * مع Android Keystore على API 29/30). تُشفّر هوية الغرض والإصدار والخزنة والمقطع داخل
 * حمولة RSA نفسها، ثم تُفحص بعد فكها لأن OAEP لا يوفّر AAD منفصلًا.
 *
 * لا يشتق هذا الكائن مفتاح PIN؛ يجب تمرير مفتاح 256-bit ناتجًا من PinKdf الحالي.
 */
object ClipDekEnvelope {

    const val FORMAT_VERSION = 1
    const val DEK_BYTES = AesGcm.KEY_BYTES
    const val VAULT_ID_BYTES = VaultEnvelope.VAULT_ID_BYTES
    const val PIN_WRAP_BYTES = 12 + DEK_BYTES + 16
    const val RECOVERY_RSA_BITS = 2048
    const val RECOVERY_WRAP_BYTES = RECOVERY_RSA_BITS / 8

    private const val MAGIC_TEXT = "ASKCDEK1"
    private const val RECOVERY_PAYLOAD_MAGIC_TEXT = "ASKCDKR1"
    private const val RECOVERY_PURPOSE_TEXT = "clip-dek/recovery"
    private const val PIN_PURPOSE_TEXT = "clip-dek/pin-wrap"

    private val MAGIC = MAGIC_TEXT.toByteArray(Charsets.US_ASCII)
    private val RECOVERY_PAYLOAD_MAGIC = RECOVERY_PAYLOAD_MAGIC_TEXT.toByteArray(Charsets.US_ASCII)
    private val RECOVERY_PURPOSE = RECOVERY_PURPOSE_TEXT.toByteArray(Charsets.US_ASCII)
    private val PIN_PURPOSE = PIN_PURPOSE_TEXT.toByteArray(Charsets.US_ASCII)

    private const val VERSION_BYTES = 2
    private const val CLIP_ID_BYTES = 8
    private const val LENGTH_BYTES = 2
    private const val BASE_HEADER_BYTES =
        8 + VERSION_BYTES + VAULT_ID_BYTES + CLIP_ID_BYTES

    internal const val PIN_LENGTH_OFFSET = BASE_HEADER_BYTES
    internal const val PIN_BYTES_OFFSET = PIN_LENGTH_OFFSET + LENGTH_BYTES
    internal const val RECOVERY_LENGTH_OFFSET =
        PIN_BYTES_OFFSET + PIN_WRAP_BYTES
    internal const val RECOVERY_BYTES_OFFSET =
        RECOVERY_LENGTH_OFFSET + LENGTH_BYTES
    internal const val ENCODED_BYTES =
        RECOVERY_BYTES_OFFSET + RECOVERY_WRAP_BYTES

    private const val RECOVERY_PAYLOAD_FIXED_BYTES =
        8 + VERSION_BYTES + 1 + VAULT_ID_BYTES + CLIP_ID_BYTES + DEK_BYTES

    private const val RSA_TRANSFORMATION = "RSA/ECB/OAEPWithSHA-256AndMGF1Padding"

    /*
     * Android Keystore exposes configurable MGF1 digest selection only on API 35+.
     * API 29/30 use the documented SHA-1 MGF1 default while the OAEP digest remains SHA-256.
     * Keep this exact parameter set for the public and private operations.
     */
    private val OAEP_PARAMETERS = OAEPParameterSpec(
        "SHA-256",
        "MGF1",
        MGF1ParameterSpec.SHA1,
        PSource.PSpecified.DEFAULT
    )

    internal class Parsed(
        val vaultId: ByteArray,
        val clipId: Long,
        val pinWrap: ByteArray,
        val recoveryWrap: ByteArray
    )

    /**
     * ينشئ الغلاف المركب. لا يمسح [dek] أو [pinWrapKey] لأن ملكيتهما للمستدعي.
     */
    fun create(
        dek: ByteArray,
        pinWrapKey: ByteArray,
        recoveryPublicKey: PublicKey,
        vaultId: ByteArray,
        clipId: Long
    ): ByteArray {
        validateIdentity(vaultId, clipId)
        validateKeyBytes(dek, "DEK")
        validateKeyBytes(pinWrapKey, "PIN wrap key")
        validateRecoveryPublicKey(recoveryPublicKey)

        val pinWrap = encryptPin(dek, pinWrapKey, vaultId, clipId)
        val payload = recoveryPayload(dek, vaultId, clipId)
        val recoveryWrap = try {
            encryptRecovery(payload, recoveryPublicKey)
        } finally {
            payload.fill(0)
        }

        return encode(vaultId, clipId, pinWrap, recoveryWrap)
    }

    /**
     * يفك DEK عبر PIN wrap key بعد أن تتحقق الطبقة الأعلى من PIN بواسطة PinKdf.
     *
     * **ملكية المصفوفة الناتجة تنتقل إلى المستدعي**؛ يجب مسحها فور إصدار منحة الوصول
     * أو فور انتهاء العملية التي تحتاج إليها، بما في ذلك مسار الاستثناءات.
     */
    fun openForPin(
        envelope: ByteArray,
        pinWrapKey: ByteArray,
        expectedVaultId: ByteArray,
        expectedClipId: Long
    ): ByteArray {
        validateKeyBytes(pinWrapKey, "PIN wrap key")
        val parsed = parse(envelope)
        try {
            requireIdentity(parsed, expectedVaultId, expectedClipId)
            return decryptPin(parsed, pinWrapKey)
        } finally {
            parsed.vaultId.fill(0)
            parsed.pinWrap.fill(0)
            parsed.recoveryWrap.fill(0)
        }
    }

    /**
     * يعيد تغليف DEK تحت PIN wrap key جديد دون إرجاع DEK للمستدعي.
     * تبقى بيانات غلاف الاسترداد كما هي.
     */
    fun rewrapPin(
        envelope: ByteArray,
        oldPinWrapKey: ByteArray,
        newPinWrapKey: ByteArray,
        expectedVaultId: ByteArray,
        expectedClipId: Long
    ): ByteArray {
        validateKeyBytes(oldPinWrapKey, "old PIN wrap key")
        validateKeyBytes(newPinWrapKey, "new PIN wrap key")
        val parsed = parse(envelope)
        requireIdentity(parsed, expectedVaultId, expectedClipId)

        val dek = decryptPin(parsed, oldPinWrapKey)
        return try {
            val newPinWrap = encryptPin(dek, newPinWrapKey, parsed.vaultId, parsed.clipId)
            encode(parsed.vaultId, parsed.clipId, newPinWrap, parsed.recoveryWrap)
        } finally {
            dek.fill(0)
        }
    }

    /**
     * مسار استرداد مخصص لإعادة تغليف PIN فقط.
     *
     * يفك حمولة RSA داخليًا، ويفحص الغرض والإصدار وvaultId وclipId المشفرة داخلها،
     * ثم يعيد إنشاء PIN wrap. لا يُعاد DEK أو أي جزء من الحمولة إلى المستدعي.
     */
    fun rewrapPinFromRecovery(
        envelope: ByteArray,
        recoveryPrivateKey: PrivateKey,
        newPinWrapKey: ByteArray,
        expectedVaultId: ByteArray,
        expectedClipId: Long
    ): ByteArray {
        validateKeyBytes(newPinWrapKey, "new PIN wrap key")
        val parsed = parse(envelope)
        requireIdentity(parsed, expectedVaultId, expectedClipId)
        validateRecoveryPrivateKey(recoveryPrivateKey)

        val payload = decryptRecovery(parsed.recoveryWrap, recoveryPrivateKey)
        val dek = try {
            parseAndValidateRecoveryPayload(payload, parsed)
        } finally {
            payload.fill(0)
        }

        return try {
            val newPinWrap = encryptPin(dek, newPinWrapKey, parsed.vaultId, parsed.clipId)
            encode(parsed.vaultId, parsed.clipId, newPinWrap, parsed.recoveryWrap)
        } finally {
            dek.fill(0)
        }
    }

    /** فحص شكلي صارم للصيغة، متاح للاختبارات الداخلية فقط. */
    internal fun parse(envelope: ByteArray): Parsed {
        if (envelope.size < BASE_HEADER_BYTES + LENGTH_BYTES + LENGTH_BYTES) {
            corrupt("truncated DEK envelope")
        }

        val input = ByteBuffer.wrap(envelope).order(ByteOrder.BIG_ENDIAN)
        val magic = ByteArray(MAGIC.size)
        input.get(magic)
        if (!magic.contentEquals(MAGIC)) {
            corrupt("bad DEK envelope magic")
        }

        val version = input.short.toInt() and 0xFFFF
        if (version != FORMAT_VERSION) {
            throw VaultException(VaultError.UNSUPPORTED_VERSION, "unsupported DEK envelope version")
        }

        val vaultId = ByteArray(VAULT_ID_BYTES)
        input.get(vaultId)
        val clipId = input.long
        if (clipId <= 0L) {
            corrupt("invalid clip id in DEK envelope")
        }

        if (input.remaining() < LENGTH_BYTES) {
            corrupt("missing PIN wrap length")
        }
        val pinLength = input.short.toInt() and 0xFFFF
        if (pinLength != PIN_WRAP_BYTES) {
            corrupt("invalid PIN wrap length")
        }
        if (input.remaining() < pinLength + LENGTH_BYTES) {
            corrupt("truncated PIN wrap")
        }
        val pinWrap = ByteArray(pinLength)
        input.get(pinWrap)

        val recoveryLength = input.short.toInt() and 0xFFFF
        if (recoveryLength != RECOVERY_WRAP_BYTES) {
            corrupt("invalid recovery wrap length")
        }
        if (input.remaining() != recoveryLength) {
            corrupt("truncated or trailing recovery data")
        }
        val recoveryWrap = ByteArray(recoveryLength)
        input.get(recoveryWrap)

        if (input.hasRemaining() || envelope.size != ENCODED_BYTES) {
            corrupt("trailing DEK envelope data")
        }

        return Parsed(vaultId, clipId, pinWrap, recoveryWrap)
    }

    /** يبني الصيغة من أغلفة مشفرة؛ داخلي حتى لا يتوسع سطح API العام. */
    internal fun encode(
        vaultId: ByteArray,
        clipId: Long,
        pinWrap: ByteArray,
        recoveryWrap: ByteArray
    ): ByteArray {
        validateIdentity(vaultId, clipId)
        if (pinWrap.size != PIN_WRAP_BYTES || recoveryWrap.size != RECOVERY_WRAP_BYTES) {
            corrupt("invalid wrapped key size")
        }

        return ByteBuffer.allocate(ENCODED_BYTES)
            .order(ByteOrder.BIG_ENDIAN)
            .put(MAGIC)
            .putShort(FORMAT_VERSION.toShort())
            .put(vaultId)
            .putLong(clipId)
            .putShort(pinWrap.size.toShort())
            .put(pinWrap)
            .putShort(recoveryWrap.size.toShort())
            .put(recoveryWrap)
            .array()
    }

    private fun encryptPin(
        dek: ByteArray,
        pinWrapKey: ByteArray,
        vaultId: ByteArray,
        clipId: Long
    ): ByteArray {
        val wrapped = AesGcmEnvelopeCipher(pinWrapKey).seal(pinAad(vaultId, clipId), dek)
        if (wrapped.size != PIN_WRAP_BYTES) {
            throw VaultException(VaultError.CRYPTO_FAILURE, "unexpected PIN wrap size")
        }
        return wrapped
    }

    private fun decryptPin(parsed: Parsed, pinWrapKey: ByteArray): ByteArray {
        val dek = AesGcmEnvelopeCipher(pinWrapKey)
            .open(pinAad(parsed.vaultId, parsed.clipId), parsed.pinWrap)
        if (dek.size != DEK_BYTES) {
            dek.fill(0)
            corrupt("unexpected DEK length")
        }
        return dek
    }

    private fun pinAad(vaultId: ByteArray, clipId: Long): ByteArray =
        ByteBuffer.allocate(MAGIC.size + VERSION_BYTES + PIN_PURPOSE.size + VAULT_ID_BYTES + CLIP_ID_BYTES)
            .order(ByteOrder.BIG_ENDIAN)
            .put(MAGIC)
            .putShort(FORMAT_VERSION.toShort())
            .put(PIN_PURPOSE)
            .put(vaultId)
            .putLong(clipId)
            .array()

    private fun recoveryPayload(dek: ByteArray, vaultId: ByteArray, clipId: Long): ByteArray =
        ByteBuffer.allocate(RECOVERY_PAYLOAD_FIXED_BYTES + RECOVERY_PURPOSE.size)
            .order(ByteOrder.BIG_ENDIAN)
            .put(RECOVERY_PAYLOAD_MAGIC)
            .putShort(FORMAT_VERSION.toShort())
            .put(RECOVERY_PURPOSE.size.toByte())
            .put(RECOVERY_PURPOSE)
            .put(vaultId)
            .putLong(clipId)
            .put(dek)
            .array()

    private fun encryptRecovery(payload: ByteArray, publicKey: PublicKey): ByteArray {
        val cipher = try {
            Cipher.getInstance(RSA_TRANSFORMATION)
        } catch (_: GeneralSecurityException) {
            throw VaultException(VaultError.CRYPTO_FAILURE, "RSA-OAEP is unavailable")
        }

        return try {
            cipher.init(Cipher.ENCRYPT_MODE, publicKey, OAEP_PARAMETERS)
            cipher.doFinal(payload).also {
                if (it.size != RECOVERY_WRAP_BYTES) {
                    throw VaultException(VaultError.CRYPTO_FAILURE, "unexpected RSA recovery size")
                }
            }
        } catch (e: VaultException) {
            throw e
        } catch (_: GeneralSecurityException) {
            throw VaultException(VaultError.CRYPTO_FAILURE, "recovery wrapping failed")
        }
    }

    private fun decryptRecovery(wrapped: ByteArray, privateKey: PrivateKey): ByteArray {
        val cipher = try {
            Cipher.getInstance(RSA_TRANSFORMATION)
        } catch (_: GeneralSecurityException) {
            throw VaultException(VaultError.CRYPTO_FAILURE, "RSA-OAEP is unavailable")
        }

        /*
         * لا نغلف أخطاء cipher.init: قد يكون سببها UserNotAuthenticatedException أو
         * KeyPermanentlyInvalidatedException من Android Keystore، ويجب أن تبقى قابلة للتمييز.
         */
        cipher.init(Cipher.DECRYPT_MODE, privateKey, OAEP_PARAMETERS)
        return try {
            cipher.doFinal(wrapped)
        } catch (_: BadPaddingException) {
            corrupt("recovery authentication failed")
        } catch (_: IllegalBlockSizeException) {
            corrupt("invalid recovery ciphertext")
        }
    }

    private fun parseAndValidateRecoveryPayload(payload: ByteArray, parsed: Parsed): ByteArray {
        val expectedBytes = RECOVERY_PAYLOAD_FIXED_BYTES + RECOVERY_PURPOSE.size
        if (payload.size != expectedBytes) {
            corrupt("invalid recovery payload size")
        }

        val input = ByteBuffer.wrap(payload).order(ByteOrder.BIG_ENDIAN)
        val magic = ByteArray(RECOVERY_PAYLOAD_MAGIC.size)
        input.get(magic)
        if (!magic.contentEquals(RECOVERY_PAYLOAD_MAGIC)) {
            corrupt("bad recovery payload magic")
        }

        val version = input.short.toInt() and 0xFFFF
        if (version != FORMAT_VERSION) {
            throw VaultException(VaultError.UNSUPPORTED_VERSION, "unsupported recovery payload version")
        }

        val purposeLength = input.get().toInt() and 0xFF
        if (purposeLength != RECOVERY_PURPOSE.size) {
            corrupt("invalid recovery purpose length")
        }
        val purpose = ByteArray(purposeLength)
        input.get(purpose)
        if (!purpose.contentEquals(RECOVERY_PURPOSE)) {
            corrupt("recovery purpose mismatch")
        }

        val vaultId = ByteArray(VAULT_ID_BYTES)
        input.get(vaultId)
        val clipId = input.long
        if (!MessageDigest.isEqual(vaultId, parsed.vaultId) || clipId != parsed.clipId) {
            corrupt("recovery payload identity mismatch")
        }

        val dek = ByteArray(DEK_BYTES)
        input.get(dek)
        if (input.hasRemaining()) {
            dek.fill(0)
            corrupt("trailing recovery payload data")
        }
        return dek
    }

    private fun requireIdentity(parsed: Parsed, expectedVaultId: ByteArray, expectedClipId: Long) {
        validateIdentity(expectedVaultId, expectedClipId)
        if (!MessageDigest.isEqual(parsed.vaultId, expectedVaultId) || parsed.clipId != expectedClipId) {
            corrupt("DEK envelope identity mismatch")
        }
    }

    private fun validateIdentity(vaultId: ByteArray, clipId: Long) {
        if (vaultId.size != VAULT_ID_BYTES || clipId <= 0L) {
            throw VaultException(VaultError.INVALID_PARAMS, "invalid vault or clip identity")
        }
    }

    private fun validateKeyBytes(key: ByteArray, label: String) {
        if (key.size != DEK_BYTES) {
            throw VaultException(VaultError.INVALID_PARAMS, "$label must be 32 bytes")
        }
    }

    private fun validateRecoveryPublicKey(publicKey: PublicKey) {
        val rsa = publicKey as? RSAPublicKey
            ?: throw VaultException(VaultError.INVALID_PARAMS, "recovery public key must be RSA")
        if (rsa.modulus.bitLength() != RECOVERY_RSA_BITS) {
            throw VaultException(VaultError.INVALID_PARAMS, "recovery RSA key must be 2048 bits")
        }
    }

    private fun validateRecoveryPrivateKey(privateKey: PrivateKey) {
        if (privateKey.algorithm != "RSA") {
            throw VaultException(VaultError.INVALID_PARAMS, "recovery private key must be RSA")
        }

        val rsa = privateKey as? RSAKey
            ?: throw VaultException(VaultError.INVALID_PARAMS, "recovery private key must expose RSA parameters")
        if (rsa.modulus.bitLength() != RECOVERY_RSA_BITS) {
            throw VaultException(VaultError.INVALID_PARAMS, "recovery RSA key must be 2048 bits")
        }
    }

    private fun corrupt(message: String): Nothing =
        throw VaultException(VaultError.ENVELOPE_CORRUPT, message)
}
