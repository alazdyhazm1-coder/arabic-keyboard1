package com.arabicsmart.keyboard.clip

import com.arabicsmart.keyboard.crypto.AesGcm
import com.arabicsmart.keyboard.crypto.CryptoException
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.SecureRandom

/** البيانات الوصفية الحساسة لمقطع (تُحفظ مشفرة في meta_blob ولا تُحفظ صراحةً في أعمدة SQLite). */
class ClipMetaPlain(
    val preview: String,
    val previewTail: String?,
    val lineCount: Int,
    val charCount: Int,
    val byteCount: Long,
    val contentHash: String
)

/**
 * تشفير البيانات الوصفية بـAES-256-GCM (طبقة A1).
 *
 * الصيغة: format u8 | nonce(12) | نص مشفر + وسم(16).
 * AAD: وسم نطاق + معرّف المقطع + معرّف الملف + إصدار التنسيق + نوع البيانات؛ فنقل الـblob بين مقاطع أو
 * تغيير معرّفاتها يُفشل المصادقة. كل كتابة تستعمل نونس عشوائيًا جديدًا (12 بايتًا). الفشل يرمي
 * [CryptoException] ولا يعيد بيانات جزئية ولا قيمًا افتراضية.
 * المفتاح مفتاح غرض METADATA (من VMK أو من DEK للمقطع المقفل) وليس VMK/DEK نفسه.
 */
object ClipMetaCodec {

    const val FORMAT = 1
    const val TYPE_CLIP_META = 1

    private const val MAX_FIELD_BYTES = 8 * 1024 * 1024
    private val TAG = "ASKM1".toByteArray(Charsets.US_ASCII)

    fun aad(clipId: Long, fileId: ByteArray, format: Int, type: Int): ByteArray {
        require(fileId.size == 16) { "fileId must be 16 bytes" }

        val buffer = ByteBuffer.allocate(TAG.size + 8 + 16 + 2 + 1).order(ByteOrder.BIG_ENDIAN)
        buffer.put(TAG)
        buffer.putLong(clipId)
        buffer.put(fileId)
        buffer.putShort(format.toShort())
        buffer.put(type.toByte())

        return buffer.array()
    }

    fun seal(
        plain: ClipMetaPlain,
        key: ByteArray,
        clipId: Long,
        fileId: ByteArray,
        random: SecureRandom = SecureRandom()
    ): ByteArray {
        val bytes = serialize(plain)

        try {
            val nonce = ByteArray(AesGcm.NONCE_BYTES)
            random.nextBytes(nonce)

            val sealed = AesGcm.seal(key, nonce, aad(clipId, fileId, FORMAT, TYPE_CLIP_META), bytes, 0, bytes.size)

            return byteArrayOf(FORMAT.toByte()) + nonce + sealed
        } finally {
            bytes.fill(0)
        }
    }

    /** يرمي [CryptoException] عند مفتاح خاطئ أو AAD/نونس/نص معدَّل أو صيغة غير مدعومة. */
    fun open(blob: ByteArray, key: ByteArray, clipId: Long, fileId: ByteArray): ClipMetaPlain {
        if (blob.size < 1 + AesGcm.NONCE_BYTES + AesGcm.TAG_BYTES) {
            throw CryptoException("metadata too short")
        }

        if ((blob[0].toInt() and 0xFF) != FORMAT) {
            throw CryptoException("unsupported metadata format")
        }

        val nonce = blob.copyOfRange(1, 1 + AesGcm.NONCE_BYTES)

        val bytes = AesGcm.open(
            key,
            nonce,
            aad(clipId, fileId, FORMAT, TYPE_CLIP_META),
            blob,
            1 + AesGcm.NONCE_BYTES,
            blob.size - 1 - AesGcm.NONCE_BYTES
        )

        try {
            return parse(bytes)
        } finally {
            bytes.fill(0)
        }
    }

    private fun serialize(plain: ClipMetaPlain): ByteArray {
        val out = ByteArrayOutputStream()
        val data = DataOutputStream(out)

        data.writeInt(plain.lineCount)
        data.writeInt(plain.charCount)
        data.writeLong(plain.byteCount)
        writeString(data, plain.preview)
        data.writeBoolean(plain.previewTail != null)
        writeString(data, plain.previewTail ?: "")
        writeString(data, plain.contentHash)
        data.flush()

        return out.toByteArray()
    }

    private fun parse(bytes: ByteArray): ClipMetaPlain {
        try {
            val input = ByteArrayInputStream(bytes)
            val data = DataInputStream(input)

            val lines = data.readInt()
            val chars = data.readInt()
            val byteCount = data.readLong()
            val preview = readString(data)
            val hasTail = data.readBoolean()
            val tail = readString(data)
            val hash = readString(data)

            if (input.available() != 0) {
                throw CryptoException("invalid metadata")
            }

            return ClipMetaPlain(preview, if (hasTail) tail else null, lines, chars, byteCount, hash)
        } catch (e: CryptoException) {
            throw e
        } catch (e: IOException) {
            throw CryptoException("invalid metadata")
        } catch (e: RuntimeException) {
            throw CryptoException("invalid metadata")
        }
    }

    private fun writeString(data: DataOutputStream, value: String) {
        val bytes = value.toByteArray(Charsets.UTF_8)

        data.writeInt(bytes.size)
        data.write(bytes)
    }

    private fun readString(data: DataInputStream): String {
        val length = data.readInt()

        if (length < 0 || length > MAX_FIELD_BYTES) {
            throw CryptoException("invalid metadata")
        }

        val bytes = ByteArray(length)
        data.readFully(bytes)

        return String(bytes, Charsets.UTF_8)
    }
}

/**
 * تجزئة محتوى موثقة بمفتاح: HMAC-SHA256 بمفتاح الغرض CONTENT_HASH (مشتق من VMK/DEK، لا Pepper ولا
 * مفتاح تغليف PIN). تُحفظ داخل meta_blob المشفر فقط، فلا يمكن لمن يملك القاعدة وحدها تخمين النصوص
 * بها. تكشف تساوي مقطعين لمن يملك المفتاح فقط (لاكتشاف التكرار في المقاطع المسموح بالوصول إليها).
 */
object SecureContentHasher {

    fun hash(hashKey: ByteArray, text: String): String {
        val mac = javax.crypto.Mac.getInstance("HmacSHA256")
        mac.init(javax.crypto.spec.SecretKeySpec(hashKey, "HmacSHA256"))

        val out = mac.doFinal(text.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder(out.size * 2)

        for (b in out) {
            sb.append((b.toInt() and 0xFF).toString(16).padStart(2, '0'))
        }

        return sb.toString()
    }
}
