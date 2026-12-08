package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.clip.ClipMetaCodec
import com.arabicsmart.keyboard.clip.ClipMetaPlain
import com.arabicsmart.keyboard.clip.SecureContentHasher
import com.arabicsmart.keyboard.crypto.AesGcm
import com.arabicsmart.keyboard.crypto.CryptoException
import com.arabicsmart.keyboard.vault.KeyPurpose
import com.arabicsmart.keyboard.vault.PinAttemptGuard
import com.arabicsmart.keyboard.vault.PurposeKeys
import com.arabicsmart.keyboard.vault.VaultCore
import com.arabicsmart.keyboard.vault.VaultError
import com.arabicsmart.keyboard.vault.purposeKey
import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** 8.2-B1 — البيانات الوصفية المشفرة، مفاتيح الغرض، وتجزئة المحتوى بمفتاح. اختبارات JVM. */
class ClipMetaCodecTest {

    private val random = SecureRandom()

    private fun bytes(n: Int) = ByteArray(n).also { random.nextBytes(it) }

    private val key = bytes(32)
    private val fileId = bytes(16)
    private val plain = ClipMetaPlain("معاينة 😀 preview", "ذيل tail", 12, 345, 678L, "ab".repeat(32))

    private fun failsIo(block: () -> Unit) {
        try {
            block()
            fail("expected IOException")
        } catch (e: IOException) {
            // المتوقع.
        }
    }

    @Test
    fun metadataRoundTripsIncludingArabicEmojiAndAnAbsentTail() {
        val blob = ClipMetaCodec.seal(plain, key, 7L, fileId)
        val back = ClipMetaCodec.open(blob, key, 7L, fileId)

        assertEquals(plain.preview, back.preview)
        assertEquals(plain.previewTail, back.previewTail)
        assertEquals(12, back.lineCount)
        assertEquals(345, back.charCount)
        assertEquals(678L, back.byteCount)
        assertEquals(plain.contentHash, back.contentHash)

        val noTail = ClipMetaPlain("p", null, 0, 0, 0L, "h")
        assertNull(ClipMetaCodec.open(ClipMetaCodec.seal(noTail, key, 1L, fileId), key, 1L, fileId).previewTail)
    }

    @Test
    fun theBlobNeverContainsThePlainMetadata() {
        val marker = ClipMetaPlain("MARKER-PREVIEW-XYZ", "MARKER-TAIL-XYZ", 1, 2, 3L, "MARKER-HASH-XYZ")
        val blob = ClipMetaCodec.seal(marker, key, 7L, fileId)
        val text = String(blob, Charsets.ISO_8859_1)

        assertFalse(text.contains("MARKER"))
    }

    @Test
    fun aWrongKeyIsRejected() {
        val blob = ClipMetaCodec.seal(plain, key, 7L, fileId)

        failsIo { ClipMetaCodec.open(blob, bytes(32), 7L, fileId) }
    }

    @Test
    fun theBlobIsBoundToTheClipIdAndTheFileId() {
        val blob = ClipMetaCodec.seal(plain, key, 7L, fileId)

        failsIo { ClipMetaCodec.open(blob, key, 8L, fileId) }
        failsIo { ClipMetaCodec.open(blob, key, 7L, bytes(16)) }
    }

    @Test
    fun anyTamperedByteIsRejectedAndNothingPartialIsReturned() {
        val blob = ClipMetaCodec.seal(plain, key, 7L, fileId)

        for (position in blob.indices) {
            val tampered = blob.copyOf()
            tampered[position] = (tampered[position].toInt() xor 0x01).toByte()

            failsIo { ClipMetaCodec.open(tampered, key, 7L, fileId) }
        }
    }

    @Test
    fun aTamperedNonceFormatOrLengthIsRejected() {
        val blob = ClipMetaCodec.seal(plain, key, 7L, fileId)

        val badNonce = blob.copyOf()
        badNonce[3] = (badNonce[3].toInt() xor 0x40).toByte()
        failsIo { ClipMetaCodec.open(badNonce, key, 7L, fileId) }

        val badFormat = blob.copyOf()
        badFormat[0] = 9
        failsIo { ClipMetaCodec.open(badFormat, key, 7L, fileId) }

        failsIo { ClipMetaCodec.open(blob.copyOf(blob.size - 1), key, 7L, fileId) }
        failsIo { ClipMetaCodec.open(blob.copyOf(blob.size + 1), key, 7L, fileId) }
        failsIo { ClipMetaCodec.open(ByteArray(0), key, 7L, fileId) }
    }

    @Test
    fun aChangedAadIsRejected() {
        // يُغلَّف نص الغلاف نفسه بـAAD مختلف (نوع بيانات آخر) ثم يُفتح بالـAAD الصحيح.
        val inner = ClipMetaCodec.seal(plain, key, 7L, fileId)
        val nonce = inner.copyOfRange(1, 13)
        val goodAad = ClipMetaCodec.aad(7L, fileId, ClipMetaCodec.FORMAT, ClipMetaCodec.TYPE_CLIP_META)
        val otherAad = ClipMetaCodec.aad(7L, fileId, ClipMetaCodec.FORMAT, 2)

        assertFalse(goodAad.contentEquals(otherAad))

        val plainBytes = AesGcm.open(key, nonce, goodAad, inner, 13, inner.size - 13)
        val sealedWithOther = byteArrayOf(ClipMetaCodec.FORMAT.toByte()) + nonce +
            AesGcm.seal(key, nonce, otherAad, plainBytes, 0, plainBytes.size)

        failsIo { ClipMetaCodec.open(sealedWithOther, key, 7L, fileId) }
    }

    @Test
    fun everyWriteUsesAFreshNonce() {
        val a = ClipMetaCodec.seal(plain, key, 7L, fileId)
        val b = ClipMetaCodec.seal(plain, key, 7L, fileId)

        assertFalse(a.copyOfRange(1, 13).contentEquals(b.copyOfRange(1, 13)))
        assertFalse(a.contentEquals(b))
    }

    // ---------------- مفاتيح الغرض ----------------

    @Test
    fun purposeKeysAreDeterministicSeparatedAndDifferFromTheParent() {
        val parent = bytes(32)
        val meta1 = PurposeKeys.derive(parent, KeyPurpose.METADATA)
        val meta2 = PurposeKeys.derive(parent, KeyPurpose.METADATA)
        val hash = PurposeKeys.derive(parent, KeyPurpose.CONTENT_HASH)

        assertArrayEquals(meta1, meta2)
        assertFalse(meta1.contentEquals(hash))
        assertFalse(meta1.contentEquals(parent))
        assertFalse(PurposeKeys.derive(bytes(32), KeyPurpose.METADATA).contentEquals(meta1))
        assertEquals(32, meta1.size)
    }

    @Test
    fun aKeyOfTheWrongPurposeCannotOpenMetadata() {
        val parent = bytes(32)
        val metaKey = PurposeKeys.derive(parent, KeyPurpose.METADATA)
        val hashKey = PurposeKeys.derive(parent, KeyPurpose.CONTENT_HASH)
        val blob = ClipMetaCodec.seal(plain, metaKey, 7L, fileId)

        failsIo { ClipMetaCodec.open(blob, hashKey, 7L, fileId) }
        failsIo { ClipMetaCodec.open(blob, parent, 7L, fileId) }
        assertEquals("ab".repeat(32), ClipMetaCodec.open(blob, metaKey, 7L, fileId).contentHash)
    }

    @Test
    fun purposeKeysFromAVaultSessionDifferPerPurposeAndPerVault() {
        fun newSession() = VaultCore(
            MemoryVaultStore(),
            SoftHmacKey().also { it.create() },
            PinAttemptGuard(MemoryAttemptStorage(), SoftHmacKey(VaultError.KEY_MISSING), FakeClock()),
            random,
            100_000
        ).setup("123456".toCharArray(), SoftDeviceCipher())

        val a = newSession()
        val b = newSession()

        assertArrayEquals(a.purposeKey(KeyPurpose.METADATA), a.purposeKey(KeyPurpose.METADATA))
        assertFalse(a.purposeKey(KeyPurpose.METADATA).contentEquals(a.purposeKey(KeyPurpose.CONTENT_HASH)))
        assertFalse(a.purposeKey(KeyPurpose.METADATA).contentEquals(b.purposeKey(KeyPurpose.METADATA)))

        a.close()

        try {
            a.purposeKey(KeyPurpose.METADATA)
            fail("closed session must refuse")
        } catch (e: com.arabicsmart.keyboard.vault.VaultException) {
            assertEquals(VaultError.SESSION_CLOSED, e.error)
        }
    }

    // ---------------- التجزئة بمفتاح ----------------

    @Test
    fun theKeyedHashSeparatesTextsAndIsDeterministicPerKey() {
        val k = bytes(32)

        assertEquals(SecureContentHasher.hash(k, "نص"), SecureContentHasher.hash(k, "نص"))
        assertNotEquals(SecureContentHasher.hash(k, "نص"), SecureContentHasher.hash(k, "نص2"))
        assertEquals(64, SecureContentHasher.hash(k, "x").length)
    }

    @Test
    fun theHashIsNotAPlainShaAndChangesWithTheKey() {
        val text = "secret text"
        val plainSha = MessageDigest.getInstance("SHA-256").digest(text.toByteArray())
            .joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }

        assertNotEquals(plainSha, SecureContentHasher.hash(bytes(32), text))
        assertNotEquals(SecureContentHasher.hash(bytes(32), text), SecureContentHasher.hash(bytes(32), text))
    }
}
