package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.clip.ClipDraftRecord
import com.arabicsmart.keyboard.clip.EditSnapshot
import com.arabicsmart.keyboard.clip.EncryptedClipDraftStore
import com.arabicsmart.keyboard.crypto.AesGcm
import com.arabicsmart.keyboard.crypto.AesGcmKeyWrapper
import com.arabicsmart.keyboard.crypto.KeyWrapper
import com.arabicsmart.keyboard.clip.encryptedDraftStreamsEqual
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.SecureRandom

class ClipDraftRecordTest {
    @Rule @JvmField val temp = TemporaryFolder()

    @Test fun roundTripArabicMarksEmojiAndJoiners() {
        val original = "أصل عربيٌ\nEnglish"
        val current = "مَرْحَبًا 👩‍👩‍👧‍👦 ZWJ: \u200D"
        val snapshot = EditSnapshot(41L, original, current, 3, current.length, true)
        val record = ClipDraftRecord.fromSnapshot(snapshot, 9L)
        val bytes = ByteArrayOutputStream().also { record.openInputStream().use { input -> input.copyTo(it) } }.toByteArray()
        val restored = ClipDraftRecord.read(ByteArrayInputStream(bytes), 41L)

        assertEquals(9L, restored.generation)
        assertEquals(original, restored.original)
        assertEquals(current, restored.current)
        assertEquals(3, restored.selStart)
        assertEquals(current.length, restored.selEnd)
        assertTrue(restored.firstTapDone)
    }

    @Test fun rejectsTrailingBytesAndWrongIdentity() {
        val record = ClipDraftRecord.fromSnapshot(EditSnapshot(7L, "a", "b", 0, 1, false), 1L)
        val bytes = ByteArrayOutputStream().also { record.openInputStream().use { input -> input.copyTo(it) } }.toByteArray()
        val withTail = bytes + byteArrayOf(1)
        assertThrows(IOException::class.java) {
            ClipDraftRecord.read(ByteArrayInputStream(withTail), 7L)
        }
        assertThrows(IOException::class.java) {
            ClipDraftRecord.read(ByteArrayInputStream(bytes), 8L)
        }
    }

    @Test fun rejectsUnpairedSurrogates() {
        assertThrows(IllegalArgumentException::class.java) {
            ClipDraftRecord(1L, 1L, "\uD800", "x", 0, 1, false)
        }
    }
    @Test fun rejectsUnpairedSurrogates() {
        assertThrows(IllegalArgumentException::class.java) {
            ClipDraftRecord(1L, 1L, "\uD800", "x", 0, 1, false)
        }
    }

    @Test fun streamComparisonHandlesShortReadsAtHeaderAndTextBoundaries() {
        val original = "عربيّ\n".repeat(1800) + "header-boundary"
        val current = "🙂‍👩‍👧‍👦".repeat(1200) + "modified-boundary"
        val record = ClipDraftRecord.fromSnapshot(
            EditSnapshot(71L, original, current, 11, current.length - 7, true), 14L
        )
        val bytes = ByteArrayOutputStream().also { out ->
            record.openInputStream().use { it.copyTo(out, 257) }
        }.toByteArray()

        assertTrue(encryptedDraftStreamsEqual(ByteArrayInputStream(bytes), ShortReadInputStream(bytes, 1)))
        assertTrue(encryptedDraftStreamsEqual(ShortReadInputStream(bytes, 3), ShortReadInputStream(bytes, 29)))
        assertTrue(encryptedDraftStreamsEqual(ShortReadInputStream(bytes, 8191), ByteArrayInputStream(bytes)))
        assertFalse(encryptedDraftStreamsEqual(ByteArrayInputStream(bytes), ByteArrayInputStream(bytes + byteArrayOf(1))))
    }

    private class ShortReadInputStream(bytes: ByteArray, private val maxChunk: Int) : ByteArrayInputStream(bytes) {
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
            super.read(buffer, offset, minOf(length, maxChunk))
    }
}

class EncryptedClipDraftStoreTest {
    @Rule @JvmField val temp = TemporaryFolder()

    private fun key() = ByteArray(AesGcm.KEY_BYTES).also(SecureRandom()::nextBytes)

    @Test fun encryptedRoundTripAndWrongKeyRejected() {
        val store = EncryptedClipDraftStore(temp.root)
        val first = AesGcmKeyWrapper(key())
        val record = ClipDraftRecord.fromSnapshot(
            EditSnapshot(22L, "النص الأصلي", "نص معدلٌ 🙂", 2, 5, true), 4L
        )
        store.write(record, first) { commit -> commit(); true }
        val read = store.read(22L, first)
        assertEquals(record, read)
        assertThrows(IOException::class.java) {
            store.read(22L, AesGcmKeyWrapper(key()))
        }
        val bytes = store.listFinalFiles().single().readBytes()
        assertFalse(bytes.toString(Charsets.ISO_8859_1).contains("النص الأصلي"))
    }

    @Test fun failedVerificationPreservesPreviousFinal() {
        val store = EncryptedClipDraftStore(temp.root)
        val wrapper = AesGcmKeyWrapper(key())
        val old = ClipDraftRecord.fromSnapshot(EditSnapshot(6L, "stable", "stable edit", 0, 6, false), 1L)
        val candidate = ClipDraftRecord.fromSnapshot(EditSnapshot(6L, "stable", "candidate", 0, 9, true), 2L)

        store.write(old, wrapper) { commit -> commit(); true }
        assertThrows(IOException::class.java) {
            store.write(candidate, FailingUnwrapKeyWrapper(wrapper)) { commit -> commit(); true }
        }
        assertEquals(old, store.read(6L, wrapper))
    }

    private class FailingUnwrapKeyWrapper(private val delegate: KeyWrapper) : KeyWrapper {
        override fun wrap(fileKey: ByteArray, aad: ByteArray): ByteArray = delegate.wrap(fileKey, aad)
        override fun unwrap(wrapped: ByteArray, aad: ByteArray): ByteArray =
            throw IOException("simulated verification failure")
    }

    @Test fun failedCommitPreservesPreviousFinal() {
        val store = EncryptedClipDraftStore(temp.root)
        val wrapper = AesGcmKeyWrapper(key())
        val old = ClipDraftRecord.fromSnapshot(EditSnapshot(5L, "old", "old edit", 0, 3, false), 1L)
        val newer = ClipDraftRecord.fromSnapshot(EditSnapshot(5L, "old", "new edit", 0, 3, false), 2L)
        store.write(old, wrapper) { commit -> commit(); true }
        assertThrows(IOException::class.java) {
            store.write(newer, wrapper) { false }
        }
        assertEquals(old, store.read(5L, wrapper))
    }
}
