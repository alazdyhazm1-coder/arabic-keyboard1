package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.vault.KdfParams
import com.arabicsmart.keyboard.vault.PinKdf
import com.arabicsmart.keyboard.vault.VaultError
import com.arabicsmart.keyboard.vault.VaultException
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** 8.2-A2 — اشتقاق مفتاح الرقم السري (D6). اختبارات JVM؛ Pepper هنا بديل JCE لا Keystore. */
class PinKdfTest {

    private val random = SecureRandom()
    private val iterations = 100_000

    private fun salt(): ByteArray = ByteArray(16).also { random.nextBytes(it) }

    private fun pepper(): SoftHmacKey = SoftHmacKey().also { it.create() }

    private fun params(salt: ByteArray = salt(), iterations: Int = this.iterations, version: Int = 1) =
        KdfParams(version, iterations, salt)

    private fun fails(error: VaultError, block: () -> Unit) {
        try {
            block()
            fail("expected $error")
        } catch (e: VaultException) {
            assertEquals(error, e.error)
        }
    }

    @Test
    fun theDerivationFollowsTheApprovedPipeline() {
        val pepper = pepper()
        val p = params()
        val pin = "123456".toCharArray()

        val raw = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            .generateSecret(PBEKeySpec("123456".toCharArray(), p.salt, p.iterations, 256)).encoded

        // الخام (Pepper) غير متاح خارج الواجهة، فنقارن بما تعيده الواجهة نفسها للمدخل الوسيط.
        val expected = pepper.hmac(raw)

        assertArrayEquals(expected, PinKdf(pepper).deriveWrapKey(pin, p))
        assertEquals(32, expected.size)
    }

    @Test
    fun theSameInputsGiveTheSameKey() {
        val pepper = pepper()
        val p = params()

        assertArrayEquals(
            PinKdf(pepper).deriveWrapKey("123456".toCharArray(), p),
            PinKdf(pepper).deriveWrapKey("123456".toCharArray(), p)
        )
    }

    @Test
    fun aDifferentSaltGivesADifferentKey() {
        val pepper = pepper()
        val a = PinKdf(pepper).deriveWrapKey("123456".toCharArray(), params())
        val b = PinKdf(pepper).deriveWrapKey("123456".toCharArray(), params())

        assertFalse(a.contentEquals(b))
    }

    @Test
    fun aDifferentPinGivesADifferentKey() {
        val pepper = pepper()
        val p = params()

        assertFalse(
            PinKdf(pepper).deriveWrapKey("123456".toCharArray(), p)
                .contentEquals(PinKdf(pepper).deriveWrapKey("123457".toCharArray(), p))
        )
    }

    @Test
    fun aDifferentPepperGivesADifferentKey() {
        val p = params()

        assertFalse(
            PinKdf(pepper()).deriveWrapKey("123456".toCharArray(), p)
                .contentEquals(PinKdf(pepper()).deriveWrapKey("123456".toCharArray(), p))
        )
    }

    @Test
    fun theIterationCountIsPartOfTheDerivation() {
        val pepper = pepper()
        val s = salt()

        assertFalse(
            PinKdf(pepper).deriveWrapKey("123456".toCharArray(), params(s, 100_000))
                .contentEquals(PinKdf(pepper).deriveWrapKey("123456".toCharArray(), params(s, 100_001)))
        )
    }

    @Test
    fun onlySixDigitPinsAreAccepted() {
        val kdf = PinKdf(pepper())

        for (bad in listOf("", "12345", "1234567", "12345a", "١٢٣٤٥٦", "12 456", "12345\n")) {
            fails(VaultError.INVALID_PIN) { kdf.deriveWrapKey(bad.toCharArray(), params()) }
        }

        assertTrue(PinKdf.isValidPin("000000".toCharArray()))
        assertFalse(PinKdf.isValidPin("00000".toCharArray()))
    }

    @Test
    fun anUnsupportedKdfVersionIsRejected() {
        val kdf = PinKdf(pepper())

        fails(VaultError.UNSUPPORTED_VERSION) { kdf.deriveWrapKey("123456".toCharArray(), params(version = 2)) }
        fails(VaultError.UNSUPPORTED_VERSION) { kdf.deriveWrapKey("123456".toCharArray(), params(version = 0)) }
    }

    @Test
    fun invalidIterationCountsAndSaltsAreRejected() {
        val kdf = PinKdf(pepper())

        for (bad in intArrayOf(0, -1, 1, 99_999, 20_000_001, Int.MIN_VALUE, Int.MAX_VALUE)) {
            fails(VaultError.INVALID_PARAMS) { kdf.deriveWrapKey("123456".toCharArray(), params(iterations = bad)) }
        }

        fails(VaultError.INVALID_PARAMS) { kdf.deriveWrapKey("123456".toCharArray(), params(salt = ByteArray(15))) }
        fails(VaultError.INVALID_PARAMS) { kdf.deriveWrapKey("123456".toCharArray(), params(salt = ByteArray(17))) }
    }

    @Test
    fun aMissingPepperIsADistinctErrorNotAWrongPin() {
        val pepper = pepper()
        val kdf = PinKdf(pepper)

        pepper.lose()

        fails(VaultError.PEPPER_MISSING) { kdf.deriveWrapKey("123456".toCharArray(), params()) }
    }

    @Test
    fun theDefaultIterationCountIsTheApprovedStartingValue() {
        assertEquals(600_000, PinKdf.DEFAULT_ITERATIONS)
        assertEquals(6, PinKdf.PIN_LENGTH)
        assertNotEquals(0, KdfParams.MIN_ITERATIONS)
        assertTrue(PinKdf.DEFAULT_ITERATIONS in KdfParams.MIN_ITERATIONS..KdfParams.MAX_ITERATIONS)
    }

    @Test
    fun theFullApprovedIterationCountWorks() {
        val key = PinKdf(pepper()).deriveWrapKey("123456".toCharArray(), params(iterations = 600_000))

        assertEquals(32, key.size)
        assertNotEquals(0, key.count { it != 0.toByte() })
    }
}
