package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.clip.ClipByteSource
import com.arabicsmart.keyboard.clip.ClipLineIndexer
import com.arabicsmart.keyboard.clip.ClipStreams
import com.arabicsmart.keyboard.clip.IndexResult
import com.arabicsmart.keyboard.clip.Utf8
import com.arabicsmart.keyboard.crypto.AesGcm
import com.arabicsmart.keyboard.crypto.AesGcmKeyWrapper
import com.arabicsmart.keyboard.crypto.CryptoException
import com.arabicsmart.keyboard.crypto.EncryptedBlockByteSource
import com.arabicsmart.keyboard.crypto.EncryptedBlockFormat
import com.arabicsmart.keyboard.crypto.EncryptedBlockWriter
import com.arabicsmart.keyboard.crypto.KeyWrapper
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.security.SecureRandom
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** مصدر بايتات يعدّ البايتات المسلَّمة فعليًا (لإثبات عدم فك الملف كاملًا). */
private class CountingSource(private val bytes: ByteArray) : ClipByteSource {
    var delivered = 0L
    override val length: Long get() = bytes.size.toLong()

    override fun read(position: Long, buffer: ByteArray, offset: Int, count: Int): Int {
        if (position >= bytes.size) return -1
        val n = minOf(count, bytes.size - position.toInt())
        System.arraycopy(bytes, position.toInt(), buffer, offset, n)
        delivered += n
        return n
    }

    override fun close() {}
}

/**
 * 8.2-A1 — صيغة الملف المشفر المجزّأ والقراءة النطاقية المشفرة (اختبارات JVM على JCE).
 * هذه الاختبارات لا تثبت سلوك Android Keystore ولا تثبت شيئًا عن التخزين أو الترحيل (دفعات لاحقة).
 */
class EncryptedBlockFormatTest {

    private val random = SecureRandom()

    private fun key(): ByteArray = ByteArray(32).also { random.nextBytes(it) }

    private val wrapper: KeyWrapper = AesGcmKeyWrapper(key())

    private fun encrypt(
        plain: ByteArray,
        w: KeyWrapper = wrapper,
        clipId: Long = 7L,
        blockSize: Int = EncryptedBlockFormat.DEFAULT_BLOCK_SIZE
    ): ByteArray {
        val out = ByteArrayOutputStream()
        val writer = EncryptedBlockWriter(w, random, blockSize)
        writer.writeBytes(out, clipId, writer.newFileId(), plain)

        return out.toByteArray()
    }

    private fun open(file: ByteArray, w: KeyWrapper = wrapper, clipId: Long = 7L): EncryptedBlockByteSource =
        EncryptedBlockByteSource.open(BytesSource(file), w, clipId)

    private fun readAll(source: ClipByteSource): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8 * 1024)
        var position = 0L

        while (true) {
            val n = source.read(position, buffer, 0, buffer.size)

            if (n < 0) break

            out.write(buffer, 0, n)
            position += n
        }

        return out.toByteArray()
    }

    private fun roundTrip(text: String, blockSize: Int = EncryptedBlockFormat.DEFAULT_BLOCK_SIZE) {
        val plain = text.toByteArray(Charsets.UTF_8)
        val file = encrypt(plain, blockSize = blockSize)

        open(file).use { source ->
            assertEquals(plain.size.toLong(), source.length)
            assertArrayEquals(plain, readAll(source))
            assertEquals(text, String(readAll(source), Charsets.UTF_8))
        }
    }

    private fun assertFailsIo(block: () -> Unit) {
        try {
            block()
            fail("expected IOException")
        } catch (e: IOException) {
            // المتوقع.
        }
    }

    // ---------------- بنود الدفعة 1–4 ----------------

    @Test
    fun shortTextRoundTrips() {
        roundTrip("hello")
    }

    @Test
    fun mixedArabicAndEnglishRoundTrips() {
        roundTrip("مرحبًا Hello بالعالم World ١٢٣ 456 — «اختبار» test\nسطر ثانٍ second line")
    }

    @Test
    fun veryLongTextRoundTripsAndKeepsLength() {
        val unit = "نص عربي طويل مع English words 😀 و١٢٣٤٥\n"
        val sb = StringBuilder()
        var codePoints = 0

        while (codePoints < 1_000_000) {
            sb.append(unit)
            codePoints += unit.codePointCount(0, unit.length)
        }

        roundTrip(sb.toString())
    }

    @Test
    fun diacriticsAndComposedEmojiSurviveAndStayValidUtf8() {
        val text = "بِسْمِ اللَّهِ الرَّحْمَنِ\u200F e\u0301 👨‍👩‍👧‍👦 🇸🇦 ❤\uFE0F ١٢"
        val plain = text.toByteArray(Charsets.UTF_8)
        val file = encrypt(plain, blockSize = 7)

        open(file).use { source ->
            val back = readAll(source)

            assertEquals(text, Utf8.decodeStrict(back, 0, back.size))
        }
    }

    // ---------------- القراءة النطاقية ----------------

    @Test
    fun readsCrossingBlockBoundariesMatchThePlaintext() {
        val plain = ByteArray(5_000) { (it * 31 + 7).toByte() }

        for (blockSize in intArrayOf(1, 7, 64, 1000, 4096, 5000, 5001)) {
            val file = encrypt(plain, blockSize = blockSize)

            open(file).use { source ->
                val starts = longArrayOf(0, 1, 63, 64, 65, 999, 1000, 4095, 4096, 4999)

                for (start in starts) {
                    if (start >= plain.size) continue

                    for (size in intArrayOf(1, 2, 63, 64, 65, 1500)) {
                        val end = minOf(plain.size.toLong(), start + size)
                        val got = ClipStreams.readRange(source, start, end) { false }!!

                        assertArrayEquals(
                            "blockSize=$blockSize start=$start size=$size",
                            plain.copyOfRange(start.toInt(), end.toInt()),
                            got
                        )
                    }
                }
            }
        }
    }

    @Test
    fun readingFromTheMiddleDoesNotDecryptTheWholeFile() {
        val plain = ByteArray(2_000_000) { (it % 251).toByte() }
        val file = encrypt(plain)
        val counting = CountingSource(file)
        val source = EncryptedBlockByteSource.open(counting, wrapper, 7L)

        val buffer = ByteArray(100)
        val n = source.read(1_000_000L, buffer, 0, 100)

        assertEquals(100, n)
        assertArrayEquals(plain.copyOfRange(1_000_000, 1_000_100), buffer)

        val oneBlock = EncryptedBlockFormat.DEFAULT_BLOCK_SIZE + AesGcm.TAG_BYTES
        assertTrue(counting.delivered <= EncryptedBlockFormat.HEADER_BYTES + oneBlock)
        assertTrue(counting.delivered < file.size / 50)
        source.close()
    }

    @Test
    fun aSequentialPassDecryptsEachBlockOnce() {
        val plain = ByteArray(200_000) { (it % 13).toByte() }
        val file = encrypt(plain)
        val counting = CountingSource(file)

        EncryptedBlockByteSource.open(counting, wrapper, 7L).use { source ->
            assertArrayEquals(plain, readAll(source))
        }

        assertEquals(file.size.toLong(), counting.delivered)
    }

    @Test
    fun fileSizeIsHeaderPlusPlaintextPlusOneTagPerBlock() {
        for (size in intArrayOf(0, 1, 100, 16_384, 16_385, 40_000)) {
            val file = encrypt(ByteArray(size))
            val blocks = if (size == 0) 0 else (size - 1) / 16_384 + 1

            assertEquals(EncryptedBlockFormat.HEADER_BYTES + size + blocks * 16, file.size)
        }
    }

    @Test
    fun edgeSizesAndOutOfRangeReads() {
        // نص فارغ.
        open(encrypt(ByteArray(0))).use { source ->
            assertEquals(0L, source.length)
            assertEquals(-1, source.read(0L, ByteArray(4), 0, 4))
        }

        // بايت واحد وحجم يساوي ضعف الكتلة تمامًا.
        for (size in intArrayOf(1, 32_768)) {
            val plain = ByteArray(size) { 9 }

            open(encrypt(plain)).use { source ->
                assertArrayEquals(plain, readAll(source))
                assertEquals(-1, source.read(size.toLong(), ByteArray(4), 0, 4))
                assertEquals(-1, source.read(size.toLong() + 50, ByteArray(4), 0, 4))
                assertEquals(0, source.read(0L, ByteArray(4), 0, 0))
            }
        }
    }

    // ---------------- مفتاح/نونس/AAD/سلامة ----------------

    @Test
    fun wrongKeyIsRejectedAtOpen() {
        val file = encrypt(ByteArray(100) { 1 })
        val other = AesGcmKeyWrapper(key())

        assertFailsIo { open(file, w = other) }
    }

    @Test
    fun aWrongNonceFailsAuthentication() {
        val k = key()
        val aad = "aad".toByteArray()
        val plain = ByteArray(50) { 3 }
        val n1 = EncryptedBlockFormat.blockNonce(1L)
        val n2 = EncryptedBlockFormat.blockNonce(2L)
        val sealed = AesGcm.seal(k, n1, aad, plain, 0, plain.size)

        assertArrayEquals(plain, AesGcm.open(k, n1, aad, sealed, 0, sealed.size))
        assertFailsIo { AesGcm.open(k, n2, aad, sealed, 0, sealed.size) }
    }

    @Test
    fun blockNoncesAreUniquePerBlockAndTwelveBytes() {
        val seen = HashSet<String>()

        for (i in 0L until 1000L) {
            val nonce = EncryptedBlockFormat.blockNonce(i)

            assertEquals(12, nonce.size)
            assertTrue(seen.add(nonce.joinToString(",")))
        }
    }

    @Test
    fun swappingTwoBlocksIsDetected() {
        val plain = ByteArray(3 * 100) { (it % 200).toByte() }
        val file = encrypt(plain, blockSize = 100)
        val cipherBlock = 100 + 16
        val h = EncryptedBlockFormat.HEADER_BYTES
        val swapped = file.copyOf()

        System.arraycopy(file, h, swapped, h + cipherBlock, cipherBlock)
        System.arraycopy(file, h + cipherBlock, swapped, h, cipherBlock)

        open(swapped).use { source ->
            assertFailsIo { source.read(0L, ByteArray(10), 0, 10) }
            assertFailsIo { source.read(100L, ByteArray(10), 0, 10) }
            // الكتلة الثالثة لم تُمس.
            val b = ByteArray(10)
            assertEquals(10, source.read(200L, b, 0, 10))
            assertArrayEquals(plain.copyOfRange(200, 210), b)
        }
    }

    @Test
    fun aFlippedCiphertextByteFailsOnlyItsBlockAndReturnsNoData() {
        val plain = ByteArray(5 * 100) { (it % 97).toByte() }
        val file = encrypt(plain, blockSize = 100)
        val tampered = file.copyOf()
        val target = EncryptedBlockFormat.HEADER_BYTES + 2 * 116 + 10

        tampered[target] = (tampered[target].toInt() xor 0x01).toByte()

        open(tampered).use { source ->
            val ok = ByteArray(10)
            assertEquals(10, source.read(0L, ok, 0, 10))
            assertArrayEquals(plain.copyOfRange(0, 10), ok)

            val sentinel = ByteArray(10) { 0x55 }
            assertFailsIo { source.read(200L, sentinel, 0, 10) }
            assertTrue(sentinel.all { it == 0x55.toByte() })

            // محاولة ثانية تفشل أيضًا (لا تُخزَّن كتلة فاسدة في المخزن).
            assertFailsIo { source.read(250L, ByteArray(10), 0, 10) }
        }
    }

    @Test
    fun aFlippedTagByteFails() {
        val plain = ByteArray(100) { 4 }
        val file = encrypt(plain, blockSize = 100)
        val tampered = file.copyOf()

        tampered[tampered.size - 1] = (tampered[tampered.size - 1].toInt() xor 0x80).toByte()

        open(tampered).use { source ->
            assertFailsIo { source.read(0L, ByteArray(10), 0, 10) }
        }
    }

    @Test
    fun tamperingWithAnyHeaderFieldIsRejected() {
        val file = encrypt(ByteArray(300) { 2 }, blockSize = 100)

        // magic(0..7) version(8..9) blockSize(10..13) plainLength(14..21) clipId(22..29) fileId(30..45)
        for (position in intArrayOf(0, 7, 9, 13, 21, 29, 30, 45)) {
            val tampered = file.copyOf()
            tampered[position] = (tampered[position].toInt() xor 0x01).toByte()

            assertFailsIo {
                open(tampered).use { it.read(0L, ByteArray(10), 0, 10) }
            }
        }
    }

    @Test
    fun aFileMovedToAnotherClipIsRejected() {
        val file = encrypt(ByteArray(100) { 6 }, clipId = 7L)

        assertFailsIo { open(file, clipId = 8L) }
    }

    @Test
    fun aCorruptedWrappedFileKeyIsRejected() {
        val file = encrypt(ByteArray(100) { 6 })

        for (offset in intArrayOf(0, 11, 12, 30, 43, 59)) {
            val tampered = file.copyOf()
            val position = EncryptedBlockFormat.FIXED_HEADER_BYTES + offset
            tampered[position] = (tampered[position].toInt() xor 0x01).toByte()

            assertFailsIo { open(tampered) }
        }

        // طول المفتاح المغلَّف المعلن خاطئ.
        val badLength = file.copyOf()
        badLength[47] = (badLength[47].toInt() xor 0x01).toByte()
        assertFailsIo { open(badLength) }
    }

    @Test
    fun truncatedOrExtendedFilesAreRejected() {
        val file = encrypt(ByteArray(500) { 8 }, blockSize = 100)

        assertFailsIo { open(file.copyOf(file.size - 116)) }
        assertFailsIo { open(file.copyOf(file.size - 1)) }
        assertFailsIo { open(file.copyOf(file.size + 1)) }
        assertFailsIo { open(file.copyOf(EncryptedBlockFormat.FIXED_HEADER_BYTES - 1)) }
        assertFailsIo { open(ByteArray(0)) }
    }

    @Test
    fun anUnsupportedVersionIsRejectedWithoutTouchingData() {
        val file = encrypt(ByteArray(10))
        val future = file.copyOf()
        future[9] = 2

        assertFailsIo { open(future) }
    }

    @Test
    fun failedOpenClosesTheRawSource() {
        var closed = false

        val raw = object : ClipByteSource {
            val inner = BytesSource(encrypt(ByteArray(10)))
            override val length: Long get() = inner.length
            override fun read(position: Long, buffer: ByteArray, offset: Int, count: Int) =
                inner.read(position, buffer, offset, count)
            override fun close() {
                closed = true
            }
        }

        assertFailsIo { EncryptedBlockByteSource.open(raw, AesGcmKeyWrapper(key()), 7L) }
        assertTrue(closed)
    }

    @Test
    fun closingWipesAndRejectsFurtherReads() {
        val source = open(encrypt(ByteArray(10) { 1 }))
        source.close()

        assertFailsIo { source.read(0L, ByteArray(4), 0, 4) }
        source.close()
    }

    // ---------------- الكاتب والمفاتيح ----------------

    @Test
    fun everyFileGetsAFreshKeyHeaderAndCiphertextAndHidesThePlaintext() {
        val marker = "SECRET-MARKER-نص-سري-0123456789"
        val plain = marker.repeat(50).toByteArray(Charsets.UTF_8)
        val a = encrypt(plain)
        val b = encrypt(plain)

        assertNotEquals(a.toList(), b.toList())
        assertFalse(String(a, Charsets.ISO_8859_1).contains("SECRET-MARKER"))
        assertFalse(String(b, Charsets.ISO_8859_1).contains("SECRET-MARKER"))
    }

    @Test
    fun theWriterRejectsAWrongDeclaredLength() {
        val writer = EncryptedBlockWriter(wrapper, random, 100)
        val data = ByteArray(250)

        assertFailsIo {
            writer.write(ByteArrayOutputStream(), 7L, writer.newFileId(), ByteArrayInputStream(data), 300L)
        }

        assertFailsIo {
            writer.write(ByteArrayOutputStream(), 7L, writer.newFileId(), ByteArrayInputStream(data), 200L)
        }
    }

    @Test
    fun theKeyWrapperRoundTripsAndBindsKeyAndAad() {
        val w = AesGcmKeyWrapper(key())
        val fileKey = key()
        val aad = "identity".toByteArray()
        val wrapped = w.wrap(fileKey, aad)

        assertEquals(KeyWrapper.WRAPPED_BYTES, wrapped.size)
        assertArrayEquals(fileKey, w.unwrap(wrapped, aad))
        assertNotEquals(wrapped.toList(), w.wrap(fileKey, aad).toList())

        assertFailsIo { w.unwrap(wrapped, "other".toByteArray()) }
        assertFailsIo { AesGcmKeyWrapper(key()).unwrap(wrapped, aad) }
        assertFailsIo { w.unwrap(wrapped.copyOf(wrapped.size - 1), aad) }
    }

    // ---------------- التوافق مع العارض وفهرس الأسطر ----------------

    @Test
    fun theLineIndexOverAnEncryptedSourceEqualsTheOneOverPlaintext() {
        val text = "سطر أول\r\nsecond line\nثالث\rرابع 😀\n\nlast"
        val plain = text.toByteArray(Charsets.UTF_8)
        val plainIndex = (ClipLineIndexer.build(BytesSource(plain)) as IndexResult.Built).index

        for (blockSize in intArrayOf(3, 16, 16 * 1024)) {
            open(encrypt(plain, blockSize = blockSize)).use { source ->
                val index = (ClipLineIndexer.build(source) as IndexResult.Built).index

                assertEquals(plainIndex.lineCount, index.lineCount)
                assertEquals(plainIndex.length, index.length)

                for (line in 0 until index.lineCount) {
                    assertEquals(plainIndex.lineStart(line), index.lineStart(line))
                    assertEquals(plainIndex.lineContentEnd(line), index.lineContentEnd(line))
                }
            }
        }
    }

    @Test
    fun aTamperedFileMakesTheIndexerReportUnreadableNotPartialData() {
        val plain = ByteArray(1000) { 'a'.code.toByte() }
        val file = encrypt(plain, blockSize = 100)
        val tampered = file.copyOf()
        val target = EncryptedBlockFormat.HEADER_BYTES + 3 * 116 + 5

        tampered[target] = (tampered[target].toInt() xor 0x01).toByte()

        open(tampered).use { source ->
            assertTrue(ClipLineIndexer.build(source) is IndexResult.Unreadable)
        }
    }

    // ---------------- فحوص نصية (لا تثبت سلوك Android) ----------------

    private fun cryptoSources(): List<java.io.File> =
        java.io.File("src/main/java/com/arabicsmart/keyboard/keyboard/crypto")
            .listFiles { f -> f.extension == "kt" }!!.toList()

    @Test
    fun structuralCryptoLayerIsPureJvmAndNeverLogs() {
        val files = cryptoSources()

        assertTrue(files.size >= 5)

        for (file in files) {
            val text = file.readText(Charsets.UTF_8)

            assertFalse(file.name, text.contains("import android."))
            assertFalse(file.name, text.contains("Log."))
            assertFalse(file.name, text.contains("println"))
            assertFalse(file.name, text.contains("printStackTrace"))
        }
    }

    @Test
    fun structuralNoNewPermissionWasAdded() {
        val manifest = java.io.File("src/main/AndroidManifest.xml").readText(Charsets.UTF_8)

        assertFalse(manifest.contains("android.permission.INTERNET"))
    }
}
