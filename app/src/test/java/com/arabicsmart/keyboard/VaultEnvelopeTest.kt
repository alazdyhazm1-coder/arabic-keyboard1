package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.vault.AesGcmEnvelopeCipher
import com.arabicsmart.keyboard.vault.KdfParams
import com.arabicsmart.keyboard.vault.VaultEnvelope
import com.arabicsmart.keyboard.vault.VaultError
import com.arabicsmart.keyboard.vault.VaultException
import java.security.SecureRandom
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** 8.2-A2 — صيغة غلاف VMK: بناء، تحليل، توثيق الترويسة (AAD)، ورفض التالف. */
class VaultEnvelopeTest {

    private val random = SecureRandom()

    private fun bytes(n: Int) = ByteArray(n).also { random.nextBytes(it) }

    private val key = bytes(32)
    private val vaultId = bytes(16)
    private val vmk = bytes(32)
    private val kdf = KdfParams(1, 150_000, bytes(16))

    private fun pinEnvelope(): ByteArray =
        VaultEnvelope.build(VaultEnvelope.TYPE_PIN, vaultId, kdf, AesGcmEnvelopeCipher(key), vmk)

    private fun deviceEnvelope(): ByteArray =
        VaultEnvelope.build(VaultEnvelope.TYPE_DEVICE, vaultId, null, AesGcmEnvelopeCipher(key), vmk)

    private fun errorOf(block: () -> Unit): VaultError {
        try {
            block()
        } catch (e: VaultException) {
            return e.error
        }

        fail("expected VaultException")
        throw IllegalStateException()
    }

    private fun openPin(blob: ByteArray): ByteArray {
        val parsed = VaultEnvelope.parse(blob)

        return VaultEnvelope.openVmk(parsed, AesGcmEnvelopeCipher(key))
    }

    @Test
    fun aPinEnvelopeRoundTripsAndCarriesTheKdfMetadata() {
        val blob = pinEnvelope()
        val parsed = VaultEnvelope.parse(blob)

        assertEquals(VaultEnvelope.TYPE_PIN, parsed.type)
        assertArrayEquals(vaultId, parsed.vaultId)
        assertEquals(1, parsed.kdf!!.version)
        assertEquals(150_000, parsed.kdf!!.iterations)
        assertArrayEquals(kdf.salt, parsed.kdf!!.salt)
        assertArrayEquals(vmk, VaultEnvelope.openVmk(parsed, AesGcmEnvelopeCipher(key)))
    }

    @Test
    fun aDeviceEnvelopeRoundTripsWithoutKdfMetadata() {
        val parsed = VaultEnvelope.parse(deviceEnvelope())

        assertEquals(VaultEnvelope.TYPE_DEVICE, parsed.type)
        assertNull(parsed.kdf)
        assertArrayEquals(vmk, VaultEnvelope.openVmk(parsed, AesGcmEnvelopeCipher(key)))
    }

    @Test
    fun theEnvelopeNeverContainsThePlainVmk() {
        for (blob in listOf(pinEnvelope(), deviceEnvelope())) {
            val text = String(blob, Charsets.ISO_8859_1)

            assertTrue(!text.contains(String(vmk, Charsets.ISO_8859_1)))
        }
    }

    @Test
    fun everyEnvelopeGetsAFreshIvSoTwoBuildsDiffer() {
        assertTrue(!pinEnvelope().contentEquals(pinEnvelope()))
    }

    @Test
    fun anyChangeToAHeaderFieldBreaksAuthenticationOrParsing() {
        val blob = pinEnvelope()
        // magic(0..7) version(8..9) type(10) vaultId(11..26) kdfVersion(27..28) iterations(29..32) salt(33..48)
        val header = 49

        for (position in 0 until header) {
            val tampered = blob.copyOf()
            tampered[position] = (tampered[position].toInt() xor 0x01).toByte()

            val outcome = try {
                openPin(tampered)
                null
            } catch (e: VaultException) {
                e.error
            }

            assertTrue("position $position must be rejected", outcome != null)
        }
    }

    @Test
    fun changingIterationsToAnotherValidValueFailsAuthenticationNotParsing() {
        val blob = pinEnvelope()
        val tampered = blob.copyOf()
        // iterations u32 في 29..32: 150000 = 0x000249F0 ⇒ ارفع البايت الأخير.
        tampered[32] = (tampered[32].toInt() xor 0x01).toByte()

        val parsed = VaultEnvelope.parse(tampered)

        assertEquals(VaultError.ENVELOPE_CORRUPT, errorOf { VaultEnvelope.openVmk(parsed, AesGcmEnvelopeCipher(key)) })
    }

    @Test
    fun aFlippedSealedByteFails() {
        val blob = pinEnvelope()

        for (offset in intArrayOf(0, 11, 12, 30, 43, 59)) {
            val tampered = blob.copyOf()
            val position = blob.size - VaultEnvelope.SEALED_BYTES + offset
            tampered[position] = (tampered[position].toInt() xor 0x01).toByte()

            assertEquals(VaultError.ENVELOPE_CORRUPT, errorOf { openPin(tampered) })
        }
    }

    @Test
    fun aWrongKeyFails() {
        val blob = pinEnvelope()
        val parsed = VaultEnvelope.parse(blob)

        assertEquals(
            VaultError.ENVELOPE_CORRUPT,
            errorOf { VaultEnvelope.openVmk(parsed, AesGcmEnvelopeCipher(bytes(32))) }
        )
    }

    @Test
    fun anUnsupportedEnvelopeVersionIsRejected() {
        val blob = pinEnvelope()
        blob[9] = 2

        assertEquals(VaultError.UNSUPPORTED_VERSION, errorOf { VaultEnvelope.parse(blob) })
    }

    @Test
    fun anUnsupportedKdfVersionInsideTheEnvelopeIsRejected() {
        val blob = pinEnvelope()
        blob[28] = 2

        assertEquals(VaultError.UNSUPPORTED_VERSION, errorOf { VaultEnvelope.parse(blob) })
    }

    @Test
    fun invalidIterationCountsInsideTheEnvelopeAreRejected() {
        for (bad in intArrayOf(0, 99_999, 20_000_001, -5)) {
            val blob = pinEnvelope()
            java.nio.ByteBuffer.wrap(blob).putInt(29, bad)

            assertEquals(VaultError.INVALID_PARAMS, errorOf { VaultEnvelope.parse(blob) })
        }
    }

    @Test
    fun truncatedExtendedOrUnknownEnvelopesAreRejected() {
        val blob = pinEnvelope()

        assertEquals(VaultError.ENVELOPE_CORRUPT, errorOf { VaultEnvelope.parse(blob.copyOf(blob.size - 1)) })
        assertEquals(VaultError.ENVELOPE_CORRUPT, errorOf { VaultEnvelope.parse(blob.copyOf(blob.size + 1)) })
        assertEquals(VaultError.ENVELOPE_CORRUPT, errorOf { VaultEnvelope.parse(ByteArray(0)) })
        assertEquals(VaultError.ENVELOPE_CORRUPT, errorOf { VaultEnvelope.parse(ByteArray(200)) })

        val unknownType = blob.copyOf()
        unknownType[10] = 9

        assertEquals(VaultError.ENVELOPE_CORRUPT, errorOf { VaultEnvelope.parse(unknownType) })
    }

    @Test
    fun theBuilderRejectsInconsistentTypeAndKdfCombinations() {
        val cipher = AesGcmEnvelopeCipher(key)

        assertEquals(
            VaultError.INVALID_PARAMS,
            errorOf { VaultEnvelope.build(VaultEnvelope.TYPE_PIN, vaultId, null, cipher, vmk) }
        )

        assertEquals(
            VaultError.INVALID_PARAMS,
            errorOf { VaultEnvelope.build(VaultEnvelope.TYPE_DEVICE, vaultId, kdf, cipher, vmk) }
        )

        assertEquals(
            VaultError.INVALID_PARAMS,
            errorOf { VaultEnvelope.build(7, vaultId, null, cipher, vmk) }
        )

        assertEquals(
            VaultError.INVALID_PARAMS,
            errorOf {
                VaultEnvelope.build(VaultEnvelope.TYPE_PIN, vaultId, KdfParams(1, 10, bytes(16)), cipher, vmk)
            }
        )
    }
}
