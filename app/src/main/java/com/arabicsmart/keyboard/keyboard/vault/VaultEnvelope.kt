package com.arabicsmart.keyboard.vault

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** معاملات اشتقاق مفتاح الرقم السري. كلها موثَّقة داخل AAD الغلاف فلا يمكن تعديلها دون اكتشاف. */
class KdfParams(val version: Int, val iterations: Int, val salt: ByteArray) {

    /** يرمي UNSUPPORTED_VERSION أو INVALID_PARAMS. */
    fun validate() {
        if (version != VERSION_1) {
            throw VaultException(VaultError.UNSUPPORTED_VERSION, "unsupported kdf version")
        }

        if (iterations < MIN_ITERATIONS || iterations > MAX_ITERATIONS) {
            throw VaultException(VaultError.INVALID_PARAMS, "invalid iteration count")
        }

        if (salt.size != SALT_BYTES) {
            throw VaultException(VaultError.INVALID_PARAMS, "invalid salt")
        }
    }

    companion object {
        const val VERSION_1 = 1
        const val SALT_BYTES = 16

        /** حد أدنى لرفض خفض التكرارات (تلاعب/تلف)، وحد أعلى لرفض قيم تعطّل الجهاز. */
        const val MIN_ITERATIONS = 100_000
        const val MAX_ITERATIONS = 20_000_000
    }
}

/**
 * صيغة غلاف VMK (مستقلة عن ملفات المقاطع). كل الأعداد big-endian.
 *
 *   magic(8) | version u16 | type u8 | vaultId(16)
 *   [نوع PIN فقط]: kdfVersion u16 | iterations u32 | salt(16)
 *   sealed(60) = iv(12) || VMK مشفرًا(32) || وسم(16)
 *
 * AAD = كل ما سبق «sealed» (الإصدار والنوع ومعرّف الخزنة ومعاملات KDF والملح).
 * غلاف الرقم السري يُفتح بمفتاح مشتق؛ غلاف الجهاز يُفتح بمفتاح Keystore.
 */
object VaultEnvelope {

    const val FORMAT_VERSION = 1
    const val TYPE_PIN = 1
    const val TYPE_DEVICE = 2
    const val VAULT_ID_BYTES = 16
    const val VMK_BYTES = 32
    const val SEALED_BYTES = 12 + VMK_BYTES + 16

    private const val DEVICE_HEADER_BYTES = 8 + 2 + 1 + VAULT_ID_BYTES
    private const val PIN_HEADER_BYTES = DEVICE_HEADER_BYTES + 2 + 4 + KdfParams.SALT_BYTES

    private val MAGIC = "ASKVLT1\u0000".toByteArray(Charsets.ISO_8859_1)

    class Parsed(
        val type: Int,
        val vaultId: ByteArray,
        val kdf: KdfParams?,
        val aad: ByteArray,
        val sealed: ByteArray
    )

    fun build(type: Int, vaultId: ByteArray, kdf: KdfParams?, cipher: EnvelopeCipher, vmk: ByteArray): ByteArray {
        require(vaultId.size == VAULT_ID_BYTES) { "vaultId must be 16 bytes" }
        require(vmk.size == VMK_BYTES) { "vmk must be 32 bytes" }

        val header = when (type) {
            TYPE_PIN -> {
                if (kdf == null) {
                    throw VaultException(VaultError.INVALID_PARAMS, "pin envelope needs kdf params")
                }

                kdf.validate()

                val buffer = ByteBuffer.allocate(PIN_HEADER_BYTES).order(ByteOrder.BIG_ENDIAN)
                putCommon(buffer, type, vaultId)
                buffer.putShort(kdf.version.toShort())
                buffer.putInt(kdf.iterations)
                buffer.put(kdf.salt)
                buffer.array()
            }

            TYPE_DEVICE -> {
                if (kdf != null) {
                    throw VaultException(VaultError.INVALID_PARAMS, "device envelope has no kdf params")
                }

                val buffer = ByteBuffer.allocate(DEVICE_HEADER_BYTES).order(ByteOrder.BIG_ENDIAN)
                putCommon(buffer, type, vaultId)
                buffer.array()
            }

            else -> throw VaultException(VaultError.INVALID_PARAMS, "unknown envelope type")
        }

        val sealed = cipher.seal(header, vmk)

        if (sealed.size != SEALED_BYTES) {
            throw VaultException(VaultError.CRYPTO_FAILURE, "unexpected sealed size")
        }

        return header + sealed
    }

    private fun putCommon(buffer: ByteBuffer, type: Int, vaultId: ByteArray) {
        buffer.put(MAGIC)
        buffer.putShort(FORMAT_VERSION.toShort())
        buffer.put(type.toByte())
        buffer.put(vaultId)
    }

    /** يحلل الغلاف شكليًا (لا يتحقق من الأصالة؛ هذه تأتي من فك GCM). */
    fun parse(blob: ByteArray): Parsed {
        if (blob.size < DEVICE_HEADER_BYTES + SEALED_BYTES) {
            throw VaultException(VaultError.ENVELOPE_CORRUPT, "envelope too short")
        }

        val buffer = ByteBuffer.wrap(blob).order(ByteOrder.BIG_ENDIAN)
        val magic = ByteArray(MAGIC.size)
        buffer.get(magic)

        if (!magic.contentEquals(MAGIC)) {
            throw VaultException(VaultError.ENVELOPE_CORRUPT, "bad magic")
        }

        val version = buffer.short.toInt() and 0xFFFF

        if (version != FORMAT_VERSION) {
            throw VaultException(VaultError.UNSUPPORTED_VERSION, "unsupported envelope version")
        }

        val type = buffer.get().toInt() and 0xFF
        val vaultId = ByteArray(VAULT_ID_BYTES)
        buffer.get(vaultId)

        val headerBytes: Int
        var kdf: KdfParams? = null

        when (type) {
            TYPE_PIN -> {
                if (blob.size != PIN_HEADER_BYTES + SEALED_BYTES) {
                    throw VaultException(VaultError.ENVELOPE_CORRUPT, "bad envelope size")
                }

                val kdfVersion = buffer.short.toInt() and 0xFFFF
                val iterations = buffer.int
                val salt = ByteArray(KdfParams.SALT_BYTES)
                buffer.get(salt)

                kdf = KdfParams(kdfVersion, iterations, salt)
                kdf.validate()
                headerBytes = PIN_HEADER_BYTES
            }

            TYPE_DEVICE -> {
                if (blob.size != DEVICE_HEADER_BYTES + SEALED_BYTES) {
                    throw VaultException(VaultError.ENVELOPE_CORRUPT, "bad envelope size")
                }

                headerBytes = DEVICE_HEADER_BYTES
            }

            else -> throw VaultException(VaultError.ENVELOPE_CORRUPT, "unknown envelope type")
        }

        return Parsed(
            type,
            vaultId,
            kdf,
            blob.copyOfRange(0, headerBytes),
            blob.copyOfRange(headerBytes, blob.size)
        )
    }

    /** يفك VMK بالمُشفِّر المعطى؛ يرمي ENVELOPE_CORRUPT عند فشل المصادقة. */
    fun openVmk(parsed: Parsed, cipher: EnvelopeCipher): ByteArray {
        val vmk = cipher.open(parsed.aad, parsed.sealed)

        if (vmk.size != VMK_BYTES) {
            vmk.fill(0)
            throw VaultException(VaultError.ENVELOPE_CORRUPT, "unexpected key size")
        }

        return vmk
    }
}
