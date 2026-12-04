package com.arabicsmart.keyboard.crypto

import com.arabicsmart.keyboard.clip.ClipByteSource
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * صيغة الملف المشفر المجزّأ (الإصدار 1). كل الأعداد big-endian.
 *
 * الترويسة (نص صريح لكنه موثَّق، فأي تعديل فيه يُفشل فك المفتاح أو الكتل):
 *   magic(8) | version u16 | blockSize u32 | plainLength u64 | clipId u64 | fileId(16)   <- «الهوية» 46 بايتًا
 *   wrappedKeyLength u16 | wrappedKey(60)                                                 <- مفتاح الملف مغلَّفًا
 *
 * الجسم: n كتلة، n = ceil(plainLength / blockSize) (صفر للنص الفارغ). كل كتلة = نص مشفر + وسم GCM(16).
 * كل الكتل كاملة الحجم عدا الأخيرة. حجم الملف الكلي مشتق تمامًا من الترويسة، فأي بتر أو زيادة يُكشف.
 *
 * النونس: 4 بايتات صفرية + رقم الكتلة u64. مفتاح بيانات الملف عشوائي ومستقل لكل ملف، فلا يتكرر
 * (مفتاح، نونس). AAD كل كتلة: وسم نطاق + الهوية كاملة (الإصدار والحجم والطول والمقطع والملف) + رقم
 * الكتلة u32، فلا يمكن نقل كتلة بين مواضع أو ملفات أو مقاطع.
 */
object EncryptedBlockFormat {

    const val VERSION = 1
    const val DEFAULT_BLOCK_SIZE = 16 * 1024
    const val MAX_BLOCK_SIZE = 1 shl 20
    const val FILE_ID_BYTES = 16

    /** 8 + 2 + 4 + 8 + 8 + 16. */
    const val IDENTITY_BYTES = 46

    /** الهوية + طول المفتاح المغلَّف (u16). */
    const val FIXED_HEADER_BYTES = IDENTITY_BYTES + 2

    const val HEADER_BYTES = FIXED_HEADER_BYTES + KeyWrapper.WRAPPED_BYTES

    const val MAX_PLAIN_LENGTH = 1L shl 40
    const val MAX_BLOCKS = 0xFFFFFFFFL

    private val MAGIC = "ASKENC1\u0000".toByteArray(Charsets.ISO_8859_1)
    private val WRAP_TAG = "ASKW1".toByteArray(Charsets.US_ASCII)
    private val BLOCK_TAG = "ASKB1".toByteArray(Charsets.US_ASCII)

    class Header(
        val version: Int,
        val blockSize: Int,
        val plainLength: Long,
        val clipId: Long,
        val fileId: ByteArray,
        val wrappedKey: ByteArray
    ) {
        val blockCount: Long get() = EncryptedBlockFormat.blockCountFor(plainLength, blockSize)

        val headerBytes: Int get() = EncryptedBlockFormat.FIXED_HEADER_BYTES + wrappedKey.size

        /** الحجم الكلي المتوقع للملف الصالح. */
        val expectedFileSize: Long
            get() = headerBytes.toLong() + plainLength + blockCount * AesGcm.TAG_BYTES

        fun identity(): ByteArray =
            EncryptedBlockFormat.identityBytes(version, blockSize, plainLength, clipId, fileId)

        /** حجم نص الكتلة [index] قبل التشفير. */
        fun blockPlainSize(index: Long): Int =
            if (index == blockCount - 1) (plainLength - index * blockSize).toInt() else blockSize
    }

    fun blockCountFor(plainLength: Long, blockSize: Int): Long =
        if (plainLength == 0L) 0L else (plainLength - 1) / blockSize + 1

    fun identityBytes(version: Int, blockSize: Int, plainLength: Long, clipId: Long, fileId: ByteArray): ByteArray {
        require(fileId.size == FILE_ID_BYTES) { "fileId must be 16 bytes" }

        val buffer = ByteBuffer.allocate(IDENTITY_BYTES).order(ByteOrder.BIG_ENDIAN)
        buffer.put(MAGIC)
        buffer.putShort(version.toShort())
        buffer.putInt(blockSize)
        buffer.putLong(plainLength)
        buffer.putLong(clipId)
        buffer.put(fileId)

        return buffer.array()
    }

    fun encodeHeader(header: Header): ByteArray {
        val identity = header.identity()
        val buffer = ByteBuffer.allocate(header.headerBytes).order(ByteOrder.BIG_ENDIAN)
        buffer.put(identity)
        buffer.putShort(header.wrappedKey.size.toShort())
        buffer.put(header.wrappedKey)

        return buffer.array()
    }

    /** AAD تغليف مفتاح الملف. */
    fun keyWrapAad(identity: ByteArray): ByteArray = WRAP_TAG + identity

    /** AAD الكتلة [index]. */
    fun blockAad(identity: ByteArray, index: Long): ByteArray {
        val tail = ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(index.toInt()).array()

        return BLOCK_TAG + identity + tail
    }

    /** نونس الكتلة [index]: 4 بايتات صفرية ثم الرقم u64. */
    fun blockNonce(index: Long): ByteArray =
        ByteBuffer.allocate(AesGcm.NONCE_BYTES).order(ByteOrder.BIG_ENDIAN).putInt(0).putLong(index).array()

    /** يقرأ الترويسة ويتحقق من سلامة حقولها الشكلية (لا من الأصالة؛ هذه تأتي من فك المفتاح). */
    fun readHeader(raw: ClipByteSource): Header {
        val fixed = readExactly(raw, 0L, FIXED_HEADER_BYTES)
        val buffer = ByteBuffer.wrap(fixed).order(ByteOrder.BIG_ENDIAN)

        val magic = ByteArray(MAGIC.size)
        buffer.get(magic)

        if (!magic.contentEquals(MAGIC)) {
            throw CryptoException("not an encrypted clip file")
        }

        val version = buffer.short.toInt() and 0xFFFF

        if (version != VERSION) {
            throw CryptoException("unsupported format version")
        }

        val blockSize = buffer.int
        val plainLength = buffer.long
        val clipId = buffer.long
        val fileId = ByteArray(FILE_ID_BYTES)
        buffer.get(fileId)
        val wrappedLength = buffer.short.toInt() and 0xFFFF

        if (blockSize < 1 || blockSize > MAX_BLOCK_SIZE) {
            throw CryptoException("invalid block size")
        }

        if (plainLength < 0L || plainLength > MAX_PLAIN_LENGTH) {
            throw CryptoException("invalid length")
        }

        if (blockCountFor(plainLength, blockSize) > MAX_BLOCKS) {
            throw CryptoException("invalid length")
        }

        if (wrappedLength != KeyWrapper.WRAPPED_BYTES) {
            throw CryptoException("invalid wrapped key")
        }

        val wrapped = readExactly(raw, FIXED_HEADER_BYTES.toLong(), wrappedLength)

        return Header(version, blockSize, plainLength, clipId, fileId, wrapped)
    }

    /** يقرأ [size] بايتًا بالضبط من [position]؛ [CryptoException] عند نقص أو خطأ قراءة. */
    fun readExactly(raw: ClipByteSource, position: Long, size: Int): ByteArray {
        val out = ByteArray(size)
        var done = 0

        try {
            while (done < size) {
                val n = raw.read(position + done, out, done, size - done)

                if (n <= 0) {
                    throw CryptoException("truncated file")
                }

                done += n
            }
        } catch (e: CryptoException) {
            throw e
        } catch (e: java.io.IOException) {
            throw CryptoException("read failed")
        }

        return out
    }
}
