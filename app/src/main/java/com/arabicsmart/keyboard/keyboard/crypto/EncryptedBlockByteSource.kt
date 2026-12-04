package com.arabicsmart.keyboard.crypto

import com.arabicsmart.keyboard.clip.ClipByteSource
import java.io.IOException

/**
 * قارئ نطاقي فوق ملف مشفر بصيغة [EncryptedBlockFormat]، ينفّذ عقد [ClipByteSource] نفسه الذي يعتمده
 * العارض وفهرس الأسطر والمعاينة والمشاركة؛ فالمواضع والأطوال هنا بايتات النص الصريح.
 *
 * كل [read] يخدم ضمن كتلة واحدة (قراءة جزئية مسموحة في العقد): تُفك الكتلة وتُتحقق من وسمها أولًا ثم
 * يُنسخ منها، فلا يخرج بايت غير موثَّق أبدًا. تُفك الكتل المطلوبة فقط، ويُحتفظ بعدد صغير ثابت منها في
 * الذاكرة (مخزن محدود). أي فشل مصادقة يرمي [CryptoException] (وهي IOException، فيتعامل معها
 * ClipLineIndexer وغيره كملف غير مقروء).
 */
class EncryptedBlockByteSource private constructor(
    private val raw: ClipByteSource,
    private val header: EncryptedBlockFormat.Header,
    private val identity: ByteArray,
    private var fileKey: ByteArray?,
    cacheBlocks: Int
) : ClipByteSource {

    private val cacheKeys = LongArray(cacheBlocks) { -1L }
    private val cacheData = arrayOfNulls<ByteArray>(cacheBlocks)
    private var nextSlot = 0
    private var closed = false

    override val length: Long get() = header.plainLength

    @Synchronized
    override fun read(position: Long, buffer: ByteArray, offset: Int, count: Int): Int {
        if (closed) {
            throw CryptoException("source closed")
        }

        require(offset >= 0 && count >= 0 && offset + count <= buffer.size) { "bad range" }

        if (count == 0) {
            return 0
        }

        if (position < 0L) {
            throw CryptoException("negative position")
        }

        if (position >= header.plainLength) {
            return -1
        }

        val blockSize = header.blockSize.toLong()
        val index = position / blockSize
        val inBlock = (position - index * blockSize).toInt()
        val block = blockAt(index)
        val n = minOf(count, block.size - inBlock)

        System.arraycopy(block, inBlock, buffer, offset, n)

        return n
    }

    private fun blockAt(index: Long): ByteArray {
        for (i in cacheKeys.indices) {
            if (cacheKeys[i] == index) {
                return cacheData[i]!!
            }
        }

        val key = fileKey ?: throw CryptoException("source closed")
        val plainSize = header.blockPlainSize(index)
        val cipherSize = plainSize + AesGcm.TAG_BYTES
        val start = header.headerBytes.toLong() + index * (header.blockSize.toLong() + AesGcm.TAG_BYTES)
        val sealed = EncryptedBlockFormat.readExactly(raw, start, cipherSize)

        val plain = AesGcm.open(
            key,
            EncryptedBlockFormat.blockNonce(index),
            EncryptedBlockFormat.blockAad(identity, index),
            sealed,
            0,
            sealed.size
        )

        if (plain.size != plainSize) {
            plain.fill(0)
            throw CryptoException("invalid block length")
        }

        cacheData[nextSlot]?.fill(0)
        cacheKeys[nextSlot] = index
        cacheData[nextSlot] = plain
        nextSlot = (nextSlot + 1) % cacheKeys.size

        return plain
    }

    /** يمسح المفتاح والمخزن (بأفضل جهد؛ لا ضمان على نسخ JVM الأخرى) ويغلق المصدر الخام. */
    @Synchronized
    override fun close() {
        if (closed) {
            return
        }

        closed = true
        fileKey?.fill(0)
        fileKey = null

        for (i in cacheData.indices) {
            cacheData[i]?.fill(0)
            cacheData[i] = null
            cacheKeys[i] = -1L
        }

        raw.close()
    }

    companion object {

        /** عدد الكتل المحتفظ بها (4 × 16 KiB افتراضيًا). */
        const val DEFAULT_CACHE_BLOCKS = 4

        /**
         * يفتح الملف المشفر: يقرأ الترويسة، يتحقق من تطابق المقطع المتوقع وحجم الملف، ثم يفك مفتاح الملف
         * (وهذا يوثّق الترويسة كلها). عند أي فشل يُغلق [raw] ويُرمى [CryptoException].
         * [expectedClipId]: معرّف المقطع الذي يجب أن يخصه الملف؛ ملف منقول إلى مقطع آخر يُرفض.
         */
        fun open(
            raw: ClipByteSource,
            wrapper: KeyWrapper,
            expectedClipId: Long,
            cacheBlocks: Int = DEFAULT_CACHE_BLOCKS
        ): EncryptedBlockByteSource {
            require(cacheBlocks >= 1) { "cacheBlocks must be >= 1" }

            var key: ByteArray? = null

            try {
                val header = EncryptedBlockFormat.readHeader(raw)

                if (header.clipId != expectedClipId) {
                    throw CryptoException("file belongs to another clip")
                }

                if (raw.length != header.expectedFileSize) {
                    throw CryptoException("file size mismatch")
                }

                val identity = header.identity()
                key = wrapper.unwrap(header.wrappedKey, EncryptedBlockFormat.keyWrapAad(identity))

                return EncryptedBlockByteSource(raw, header, identity, key, cacheBlocks)
            } catch (e: IOException) {
                key?.fill(0)
                closeQuietly(raw)

                throw if (e is CryptoException) e else CryptoException("open failed")
            } catch (e: RuntimeException) {
                key?.fill(0)
                closeQuietly(raw)

                throw e
            }
        }

        private fun closeQuietly(raw: ClipByteSource) {
            try {
                raw.close()
            } catch (e: Exception) {
                // لا شيء.
            }
        }
    }
}
