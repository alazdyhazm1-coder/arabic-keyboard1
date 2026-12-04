package com.arabicsmart.keyboard.crypto

import java.io.ByteArrayInputStream
import java.io.InputStream
import java.io.OutputStream
import java.security.SecureRandom

/**
 * يكتب ملفًا مشفرًا بصيغة [EncryptedBlockFormat]: ترويسة ثم كتل، بالتدفق (كتلة واحدة في الذاكرة).
 * يُنشئ مفتاح بيانات عشوائيًا لكل ملف ويغلّفه بـ[KeyWrapper]. لا يكتب أي نص صريح إلى [OutputStream].
 *
 * الطول الكلي يجب أن يكون معلومًا مسبقًا (يُحفظ موثَّقًا في الترويسة): نص في الذاكرة أو
 * مصدر معروف الطول. عدم تطابق الطول المعلن مع ما يُقرأ يرمي [CryptoException] والمستدعي يحذف
 * الملف الناقص. المزامنة (fsync) والنقل الذري مسؤولية المستدعي.
 */
class EncryptedBlockWriter(
    private val wrapper: KeyWrapper,
    private val random: SecureRandom = SecureRandom(),
    private val blockSize: Int = EncryptedBlockFormat.DEFAULT_BLOCK_SIZE
) {

    init {
        require(blockSize in 1..EncryptedBlockFormat.MAX_BLOCK_SIZE) { "invalid block size" }
    }

    fun newFileId(): ByteArray {
        val id = ByteArray(EncryptedBlockFormat.FILE_ID_BYTES)
        random.nextBytes(id)

        return id
    }

    fun writeBytes(out: OutputStream, clipId: Long, fileId: ByteArray, plain: ByteArray) {
        write(out, clipId, fileId, ByteArrayInputStream(plain), plain.size.toLong())
    }

    fun write(out: OutputStream, clipId: Long, fileId: ByteArray, plain: InputStream, plainLength: Long) {
        require(fileId.size == EncryptedBlockFormat.FILE_ID_BYTES) { "fileId must be 16 bytes" }

        if (plainLength < 0L || plainLength > EncryptedBlockFormat.MAX_PLAIN_LENGTH) {
            throw CryptoException("invalid length")
        }

        if (EncryptedBlockFormat.blockCountFor(plainLength, blockSize) > EncryptedBlockFormat.MAX_BLOCKS) {
            throw CryptoException("invalid length")
        }

        val fileKey = ByteArray(AesGcm.KEY_BYTES)
        random.nextBytes(fileKey)

        val buffer = ByteArray(blockSize)

        try {
            val identity = EncryptedBlockFormat.identityBytes(
                EncryptedBlockFormat.VERSION,
                blockSize,
                plainLength,
                clipId,
                fileId
            )

            val wrapped = wrapper.wrap(fileKey, EncryptedBlockFormat.keyWrapAad(identity))

            val header = EncryptedBlockFormat.Header(
                EncryptedBlockFormat.VERSION,
                blockSize,
                plainLength,
                clipId,
                fileId,
                wrapped
            )

            out.write(EncryptedBlockFormat.encodeHeader(header))

            var remaining = plainLength
            var index = 0L

            while (remaining > 0L) {
                val want = minOf(blockSize.toLong(), remaining).toInt()

                readFully(plain, buffer, want)

                val sealed = AesGcm.seal(
                    fileKey,
                    EncryptedBlockFormat.blockNonce(index),
                    EncryptedBlockFormat.blockAad(identity, index),
                    buffer,
                    0,
                    want
                )

                out.write(sealed)

                remaining -= want
                index++
            }

            if (plain.read() != -1) {
                throw CryptoException("source longer than declared length")
            }
        } finally {
            fileKey.fill(0)
            buffer.fill(0)
        }
    }

    private fun readFully(input: InputStream, buffer: ByteArray, size: Int) {
        var done = 0

        while (done < size) {
            val n = input.read(buffer, done, size - done)

            if (n < 0) {
                throw CryptoException("source shorter than declared length")
            }

            done += n
        }
    }
}
