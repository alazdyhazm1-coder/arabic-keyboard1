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
import java.io.File
import java.security.SecureRandom
import java.security.MessageDigest
import java.nio.ByteBuffer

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

        val snapshotAgain = restored.toSnapshot()
        assertEquals(original, snapshotAgain.original)
        assertEquals(current, snapshotAgain.current)
        assertEquals(3, snapshotAgain.selStart)
        assertEquals(current.length, snapshotAgain.selEnd)
        assertTrue(snapshotAgain.firstTapDone)
        assertFalse(snapshotAgain.hadFocus)
        assertFalse(snapshotAgain.imeShown)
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

    @Test fun readRejectsMalformedUtf8AndTruncatedFieldStreams() {
        val record = ClipDraftRecord.fromSnapshot(
            EditSnapshot(42L, "عربي", "modified 🙂", 0, 4, false), 2L
        )
        val valid = record.openInputStream().use { it.readBytes() }

        val malformed = valid.copyOf()
        malformed[35] = 0xFF.toByte()
        assertThrows(IOException::class.java) {
            ClipDraftRecord.read(ByteArrayInputStream(malformed), 42L)
        }

        assertThrows(IOException::class.java) {
            ClipDraftRecord.read(ByteArrayInputStream(valid.copyOf(valid.size - 1)), 42L)
        }
    }

    @Test fun readDecodesLargeFieldsWithoutWholeFieldByteArrays() {
        val large = "م🙂".repeat(500_000)
        val record = ClipDraftRecord(
            clipId = 43L,
            generation = 3L,
            original = large,
            current = large,
            selStart = 0,
            selEnd = large.length,
            firstTapDone = true
        )

        val restored = record.openInputStream().use { ClipDraftRecord.read(it, 43L) }

        assertEquals(large.length, restored.original.length)
        assertEquals(large, restored.original)
        assertEquals(large, restored.current)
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

    private fun recoveryIdForTemp(file: File): Long {
        val identity = "${file.name}:${file.length()}".toByteArray(Charsets.UTF_8)
        val digest = MessageDigest.getInstance("SHA-256").digest(identity)
        val unsigned = ByteBuffer.wrap(digest, 0, java.lang.Long.BYTES).long and Long.MAX_VALUE
        return Long.MIN_VALUE + 1L + unsigned.coerceAtMost(Long.MAX_VALUE - 1L)
    }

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

    private class SimulatedProcessDeath : Error()

    @Test fun validAbandonedTempIsRecoveredWithoutReplacingTheFinalDraft() {
        val store = EncryptedClipDraftStore(temp.root)
        val wrapper = AesGcmKeyWrapper(key())
        val candidate = ClipDraftRecord.fromSnapshot(
            EditSnapshot(85L, "legacy source", "recover this temporary draft", 0, 7, true), 4L
        )

        assertThrows(SimulatedProcessDeath::class.java) {
            store.write(candidate, wrapper) { throw SimulatedProcessDeath() }
        }
        assertTrue(store.hasPendingTemps())
        assertFalse(store.hasDraft(85L))

        val report = store.reconcileAbandonedTemps(wrapper) { commit -> commit(); true }
        assertEquals(1, report.recovered)
        assertEquals(0, report.quarantined)
        assertEquals(0, report.stillActive)
        assertFalse(store.hasPendingTemps())
        assertFalse(store.hasDraft(85L))
        assertEquals(1, store.listRecoveryFiles().size)
        val recoveredBytes = store.listRecoveryFiles().single().readBytes()
        assertFalse(recoveredBytes.toString(Charsets.ISO_8859_1).contains("recover this temporary draft"))
    }

    @Test fun invalidAbandonedTempIsPreservedAsEncryptedRawRecoveryAfterGcmFailure() {
        val store = EncryptedClipDraftStore(temp.root)
        val wrapper = AesGcmKeyWrapper(key())
        val candidate = ClipDraftRecord.fromSnapshot(
            EditSnapshot(86L, "source", "tag protected", 0, 3, false), 5L
        )
        assertThrows(SimulatedProcessDeath::class.java) {
            store.write(candidate, wrapper) { throw SimulatedProcessDeath() }
        }

        val tempDir = File(temp.root, "drafts_enc_tmp")
        val pending = tempDir.listFiles()!!.single()
        val corrupted = pending.readBytes()
        corrupted[corrupted.lastIndex] = (corrupted.last().toInt() xor 0x01).toByte()
        pending.writeBytes(corrupted)
        val recoveryId = recoveryIdForTemp(pending)

        val report = store.reconcileAbandonedTemps(wrapper) { commit -> commit(); true }
        assertEquals(0, report.recovered)
        assertEquals(1, report.quarantined)
        assertEquals(0, report.stillActive)
        assertFalse(store.hasPendingTemps())
        assertTrue(store.listRejectedTempFiles().isEmpty())
        assertFalse(store.hasDraft(86L))

        val restoredRaw = ByteArrayOutputStream().also { output ->
            store.openRawRecovery(recoveryId, 86L, wrapper).use { it.copyTo(output) }
        }.toByteArray()
        assertTrue(corrupted.contentEquals(restoredRaw))
    }

    @Test fun secondaryValidLegacyDraftCanBeStoredAsIndependentEncryptedRecovery() {
        val store = EncryptedClipDraftStore(temp.root)
        val wrapper = AesGcmKeyWrapper(key())
        val recoveryId = -501L
        val record = ClipDraftRecord.fromSnapshot(
            EditSnapshot(87L, "bin original", "tmp recovery copy", 1, 8, true), 1L
        )

        store.writeRecoveryRecord(recoveryId, record, wrapper) { commit -> commit(); true }

        assertEquals(record, store.readRecoveryRecord(recoveryId, 87L, wrapper))
        assertFalse(store.hasDraft(87L))
    }

    @Test fun corruptLegacySourceCanBePreservedAsEncryptedRawRecoveryCopy() {
        val store = EncryptedClipDraftStore(temp.root)
        val wrapper = AesGcmKeyWrapper(key())
        val sourceClipId = 88L
        val recoveryId = -502L
        val source = File(temp.root, "draft_88.tmp")
        val raw = "ASKDRAFT1\\n88\\nnot-a-valid-header\\nRAW-RECOVERY-SECRET".toByteArray()
        source.writeBytes(raw)

        store.writeRawRecoveryCopy(recoveryId, sourceClipId, source, wrapper) { commit -> commit(); true }

        val restored = ByteArrayOutputStream().also { output ->
            store.openRawRecovery(recoveryId, sourceClipId, wrapper).use { it.copyTo(output) }
        }.toByteArray()
        assertTrue(raw.contentEquals(restored))
        val encrypted = store.listRecoveryFiles().single().readBytes()
        assertFalse(encrypted.toString(Charsets.ISO_8859_1).contains("RAW-RECOVERY-SECRET"))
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
