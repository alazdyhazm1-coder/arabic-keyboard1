package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.clip.ClipDekEnvelope
import com.arabicsmart.keyboard.vault.VaultError
import com.arabicsmart.keyboard.vault.VaultException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.SecureRandom
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** اختبارات JVM لغلاف DEK المركب ومساري إعادة تغليف PIN. */
class ClipDekEnvelopeTest {

    private val random = SecureRandom()

    companion object {
        private val recoveryPair: KeyPair by lazy {
            KeyPairGenerator.getInstance("RSA").apply {
                initialize(ClipDekEnvelope.RECOVERY_RSA_BITS)
            }.generateKeyPair()
        }
    }

    private fun randomBytes(size: Int) = ByteArray(size).also(random::nextBytes)
    private fun freshVaultId() = randomBytes(ClipDekEnvelope.VAULT_ID_BYTES)
    private fun freshDek() = randomBytes(ClipDekEnvelope.DEK_BYTES)
    private fun freshWrapKey() = randomBytes(ClipDekEnvelope.DEK_BYTES)

    private fun envelope(
        dek: ByteArray = freshDek(),
        pinKey: ByteArray = freshWrapKey(),
        vaultId: ByteArray = freshVaultId(),
        clipId: Long = 7L
    ): ByteArray = ClipDekEnvelope.create(
        dek,
        pinKey,
        recoveryPair.public,
        vaultId,
        clipId
    )

    private fun expect(error: VaultError, block: () -> Unit) {
        try {
            block()
            fail("expected $error")
        } catch (actual: VaultException) {
            assertEquals(error, actual.error)
        }
    }

    private fun contains(haystack: ByteArray, needle: ByteArray): Boolean {
        if (needle.isEmpty() || needle.size > haystack.size) return false
        for (start in 0..(haystack.size - needle.size)) {
            var match = true
            for (offset in needle.indices) {
                if (haystack[start + offset] != needle[offset]) {
                    match = false
                    break
                }
            }
            if (match) return true
        }
        return false
    }

    @Test
    fun createsPinAndRecoveryWrapsAndStoresNoPlaintextDek() {
        val dek = freshDek()
        val pinKey = freshWrapKey()
        val vaultId = freshVaultId()
        val encoded = envelope(dek, pinKey, vaultId, 41L)

        assertEquals(ClipDekEnvelope.ENCODED_BYTES, encoded.size)
        assertFalse("DEK bytes must not occur in the stored envelope", contains(encoded, dek))

        val opened = ClipDekEnvelope.openForPin(encoded, pinKey, vaultId, 41L)
        try {
            assertArrayEquals(dek, opened)
        } finally {
            opened.fill(0)
        }

        val newPinKey = freshWrapKey()
        val fromRecovery = ClipDekEnvelope.rewrapPinFromRecovery(
            encoded,
            recoveryPair.private,
            newPinKey,
            vaultId,
            41L
        )
        val openedAfterRecovery = ClipDekEnvelope.openForPin(fromRecovery, newPinKey, vaultId, 41L)
        try {
            assertArrayEquals(dek, openedAfterRecovery)
        } finally {
            openedAfterRecovery.fill(0)
        }

        dek.fill(0)
        pinKey.fill(0)
        newPinKey.fill(0)
    }

    @Test
    fun openForPinRejectsMalformedEnvelopeWithoutReturningDek() {
        val pinKey = freshWrapKey()
        val vault = freshVaultId()
        expect(VaultError.ENVELOPE_CORRUPT) {
            ClipDekEnvelope.openForPin(byteArrayOf(1, 2, 3), pinKey, vault, 127L)
        }
        pinKey.fill(0)
        vault.fill(0)
    }

    @Test
    fun rejectsAnIncorrectPinWrapKey() {
        val dek = freshDek()
        val pinKey = freshWrapKey()
        val vault = freshVaultId()
        val encoded = envelope(dek = dek, pinKey = pinKey, vaultId = vault, clipId = 7L)
        expect(VaultError.ENVELOPE_CORRUPT) {
            ClipDekEnvelope.openForPin(encoded, freshWrapKey(), vault, 7L)
        }
        dek.fill(0)
        pinKey.fill(0)
    }

    @Test
    fun rejectsVaultIdAndClipIdSubstitution() {
        val dek = freshDek()
        val pinKey = freshWrapKey()
        val vault = freshVaultId()
        val encoded = envelope(dek, pinKey, vault, 52L)

        expect(VaultError.ENVELOPE_CORRUPT) {
            ClipDekEnvelope.openForPin(encoded, pinKey, freshVaultId(), 52L)
        }
        expect(VaultError.ENVELOPE_CORRUPT) {
            ClipDekEnvelope.openForPin(encoded, pinKey, vault, 53L)
        }
        expect(VaultError.ENVELOPE_CORRUPT) {
            ClipDekEnvelope.rewrapPinFromRecovery(
                encoded,
                recoveryPair.private,
                freshWrapKey(),
                vault,
                53L
            )
        }

        dek.fill(0)
        pinKey.fill(0)
    }

    @Test
    fun rejectsARecoveryPayloadWhoseEmbeddedIdentityDiffersFromTheCompositeHeader() {
        val vault = freshVaultId()
        val pinKey = freshWrapKey()
        val dek = freshDek()
        val first = envelope(dek, pinKey, vault, 61L)
        val otherClip = envelope(dek, pinKey, vault, 62L)
        val parsedFirst = ClipDekEnvelope.parse(first)
        val parsedOther = ClipDekEnvelope.parse(otherClip)

        val mixed = ClipDekEnvelope.encode(
            parsedFirst.vaultId,
            parsedFirst.clipId,
            parsedFirst.pinWrap,
            parsedOther.recoveryWrap
        )

        expect(VaultError.ENVELOPE_CORRUPT) {
            ClipDekEnvelope.rewrapPinFromRecovery(
                mixed,
                recoveryPair.private,
                freshWrapKey(),
                vault,
                61L
            )
        }

        dek.fill(0)
        pinKey.fill(0)
    }

    @Test
    fun rejectsTamperingInEitherWrappedKey() {
        val dek = freshDek()
        val pinKey = freshWrapKey()
        val vault = freshVaultId()
        val encoded = envelope(dek, pinKey, vault, 71L)

        val pinTampered = encoded.copyOf().also {
            it[ClipDekEnvelope.PIN_BYTES_OFFSET + 5] =
                (it[ClipDekEnvelope.PIN_BYTES_OFFSET + 5].toInt() xor 0x40).toByte()
        }
        expect(VaultError.ENVELOPE_CORRUPT) {
            ClipDekEnvelope.openForPin(pinTampered, pinKey, vault, 71L)
        }

        val recoveryTampered = encoded.copyOf().also {
            it[ClipDekEnvelope.RECOVERY_BYTES_OFFSET + 7] =
                (it[ClipDekEnvelope.RECOVERY_BYTES_OFFSET + 7].toInt() xor 0x20).toByte()
        }
        expect(VaultError.ENVELOPE_CORRUPT) {
            ClipDekEnvelope.rewrapPinFromRecovery(
                recoveryTampered,
                recoveryPair.private,
                freshWrapKey(),
                vault,
                71L
            )
        }

        dek.fill(0)
        pinKey.fill(0)
    }

    @Test
    fun parserRejectsTruncationInvalidLengthsUnsupportedVersionsAndTrailingBytes() {
        val encoded = envelope()
        expect(VaultError.ENVELOPE_CORRUPT) {
            ClipDekEnvelope.parse(encoded.copyOf(encoded.size - 1))
        }
        expect(VaultError.ENVELOPE_CORRUPT) {
            ClipDekEnvelope.parse(encoded + byteArrayOf(0))
        }

        val badPinLength = encoded.copyOf()
        ByteBuffer.wrap(badPinLength).order(ByteOrder.BIG_ENDIAN)
            .putShort(ClipDekEnvelope.PIN_LENGTH_OFFSET, (ClipDekEnvelope.PIN_WRAP_BYTES + 1).toShort())
        expect(VaultError.ENVELOPE_CORRUPT) { ClipDekEnvelope.parse(badPinLength) }

        val badRecoveryLength = encoded.copyOf()
        ByteBuffer.wrap(badRecoveryLength).order(ByteOrder.BIG_ENDIAN)
            .putShort(ClipDekEnvelope.RECOVERY_LENGTH_OFFSET, 0)
        expect(VaultError.ENVELOPE_CORRUPT) { ClipDekEnvelope.parse(badRecoveryLength) }

        val unsupported = encoded.copyOf()
        ByteBuffer.wrap(unsupported).order(ByteOrder.BIG_ENDIAN).putShort(8, 2.toShort())
        expect(VaultError.UNSUPPORTED_VERSION) { ClipDekEnvelope.parse(unsupported) }

        val badMagic = encoded.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() }
        expect(VaultError.ENVELOPE_CORRUPT) { ClipDekEnvelope.parse(badMagic) }
    }

    @Test
    fun rewrapPinMovesAccessToTheNewKeyAndRejectsTheOldKey() {
        val dek = freshDek()
        val oldKey = freshWrapKey()
        val newKey = freshWrapKey()
        val vault = freshVaultId()
        val encoded = envelope(dek, oldKey, vault, 81L)

        val updated = ClipDekEnvelope.rewrapPin(encoded, oldKey, newKey, vault, 81L)
        val opened = ClipDekEnvelope.openForPin(updated, newKey, vault, 81L)
        try {
            assertArrayEquals(dek, opened)
        } finally {
            opened.fill(0)
        }

        expect(VaultError.ENVELOPE_CORRUPT) {
            ClipDekEnvelope.openForPin(updated, oldKey, vault, 81L)
        }

        dek.fill(0)
        oldKey.fill(0)
        newKey.fill(0)
    }

    @Test
    fun recoveryRewrapReturnsOnlyAnEnvelopeAndDoesNotReturnDek() {
        val dek = freshDek()
        val oldKey = freshWrapKey()
        val newKey = freshWrapKey()
        val vault = freshVaultId()
        val encoded = envelope(dek, oldKey, vault, 91L)

        // The API returns the replacement envelope only; recovery plaintext is scoped internally.
        val updated: ByteArray = ClipDekEnvelope.rewrapPinFromRecovery(
            encoded,
            recoveryPair.private,
            newKey,
            vault,
            91L
        )
        assertEquals(ClipDekEnvelope.ENCODED_BYTES, updated.size)
        assertFalse(contains(updated, dek))

        val opened = ClipDekEnvelope.openForPin(updated, newKey, vault, 91L)
        try {
            assertArrayEquals(dek, opened)
        } finally {
            opened.fill(0)
        }

        expect(VaultError.ENVELOPE_CORRUPT) {
            ClipDekEnvelope.openForPin(updated, oldKey, vault, 91L)
        }

        dek.fill(0)
        oldKey.fill(0)
        newKey.fill(0)
    }

    @Test
    fun rejectsARecoveryPrivateKeyFromAnotherPair() {
        val otherPair = KeyPairGenerator.getInstance("RSA").apply {
            initialize(ClipDekEnvelope.RECOVERY_RSA_BITS)
        }.generateKeyPair()
        val vault = freshVaultId()
        val encoded = envelope(vaultId = vault, clipId = 101L)

        expect(VaultError.ENVELOPE_CORRUPT) {
            ClipDekEnvelope.rewrapPinFromRecovery(
                encoded,
                otherPair.private,
                freshWrapKey(),
                vault,
                101L
            )
        }
    }

    @Test
    fun rejectsInvalidKeyAndIdentityLengths() {
        expect(VaultError.INVALID_PARAMS) {
            ClipDekEnvelope.create(
                ByteArray(31),
                freshWrapKey(),
                recoveryPair.public,
                freshVaultId(),
                111L
            )
        }
        expect(VaultError.INVALID_PARAMS) {
            ClipDekEnvelope.create(
                freshDek(),
                ByteArray(31),
                recoveryPair.public,
                freshVaultId(),
                111L
            )
        }
        expect(VaultError.INVALID_PARAMS) {
            ClipDekEnvelope.create(
                freshDek(),
                freshWrapKey(),
                recoveryPair.public,
                ByteArray(15),
                111L
            )
        }
    }
}
