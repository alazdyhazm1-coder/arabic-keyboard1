package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.vault.FileAttemptStorage
import com.arabicsmart.keyboard.vault.PinAttemptGuard
import com.arabicsmart.keyboard.vault.VaultError
import com.arabicsmart.keyboard.vault.VaultException
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 8.2-A2 — تقييد محاولات الرقم السري: التدرج المعتمد، الاستمرار عبر إعادة الإنشاء، والتلاعب. */
class PinAttemptGuardTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val storage = MemoryAttemptStorage()
    private val mac = SoftHmacKey(VaultError.KEY_MISSING).also { it.create() }
    private val clock = FakeClock()

    private fun guard(
        s: com.arabicsmart.keyboard.vault.AttemptStorage = storage,
        key: SoftHmacKey = mac
    ) = PinAttemptGuard(s, key, clock)

    private fun wrong(g: PinAttemptGuard): VaultException {
        try {
            g.guarded<Unit> { throw VaultException(VaultError.WRONG_PIN) }
        } catch (e: VaultException) {
            return e
        }

        fail("expected VaultException")
        throw IllegalStateException()
    }

    // ---------------- الجدول المعتمد ----------------

    @Test
    fun theDelayTableMatchesTheApprovedPolicy() {
        val expected = mapOf(
            0 to 0L, 1 to 0L, 2 to 0L,
            3 to 30L, 4 to 60L, 5 to 120L, 6 to 240L, 7 to 480L,
            8 to 900L, 9 to 900L, 10 to 900L, 11 to 900L, 50 to 900L, 1_000_000 to 900L
        )

        for ((failures, seconds) in expected) {
            assertEquals("failures=$failures", seconds, PinAttemptGuard.delaySeconds(failures))
        }
    }

    @Test
    fun theFullEscalationSequenceIsEnforcedEndToEnd() {
        val g = guard()

        // الإخفاقان الأول والثاني بلا تأخير؛ يبدأ الحظر عند الثالث.
        repeat(2) {
            assertEquals(VaultError.WRONG_PIN, wrong(g).error)
        }

        val schedule = longArrayOf(30, 60, 120, 240, 480, 900, 900, 900)

        for (seconds in schedule) {
            // المحاولة التي تُنفَّذ (غير محجوبة) وتفشل.
            assertEquals(VaultError.WRONG_PIN, wrong(g).error)

            // أثناء التأخير: رفض فوري بـLOCKED_OUT مع المدة المتبقية.
            val blocked = wrong(g)

            assertEquals(VaultError.LOCKED_OUT, blocked.error)
            assertEquals(seconds * 1000L, blocked.retryAfterMillis)

            // قبل الانتهاء بميلي ثانية: ما زال محجوبًا.
            clock.now += seconds * 1000L - 1L
            assertEquals(VaultError.LOCKED_OUT, wrong(g).error)

            // عند الانتهاء: المحاولة التالية تُنفَّذ.
            clock.now += 1L
        }
    }

    @Test
    fun theTenthAndLaterFailuresStayCappedAtNineHundredSeconds() {
        val g = guard()

        repeat(2) { wrong(g) }

        for (round in 0 until 12) {
            wrong(g)

            val blocked = wrong(g)

            assertEquals(VaultError.LOCKED_OUT, blocked.error)
            assertTrue(blocked.retryAfterMillis <= 900_000L)

            clock.now += 900_000L
        }

        assertEquals(900_000L, run {
            wrong(g)
            wrong(g).retryAfterMillis
        })
    }

    @Test
    fun aCorrectPinResetsTheCounter() {
        val g = guard()

        repeat(3) { wrong(g) }

        assertEquals(VaultError.LOCKED_OUT, wrong(g).error)

        clock.now += 30_000L

        assertEquals("ok", g.guarded { "ok" })
        assertEquals(0, g.snapshot().failures)

        // بعد التصفير يعود الإخفاقان الأول والثاني بلا تأخير.
        repeat(2) {
            assertEquals(VaultError.WRONG_PIN, wrong(g).error)
        }
        assertEquals(VaultError.WRONG_PIN, wrong(g).error) // الثالثة تُسجَّل وتبدأ المهلة.
        assertEquals(30_000L, wrong(g).retryAfterMillis)
    }

    // ---------------- الاستمرار ----------------

    @Test
    fun theLockoutSurvivesRecreatingTheGuardAndItsStorage() {
        val file = File(tmp.root, "attempts.bin")

        val first = guard(FileAttemptStorage(file))

        repeat(3) { wrong(first) }

        // «إعادة تشغيل التطبيق»: كائنات جديدة فوق الملف نفسه ومفتاح Keystore نفسه.
        val second = guard(FileAttemptStorage(File(tmp.root, "attempts.bin")))
        val blocked = wrong(second)

        assertEquals(VaultError.LOCKED_OUT, blocked.error)
        assertEquals(30_000L, blocked.retryAfterMillis)
        assertEquals(3, second.snapshot().failures)
    }

    @Test
    fun theFailureIsRecordedBeforeVerificationSoKillingTheProcessDoesNotHelp() {
        val g = guard()
        var seenDuringBlock = -1

        try {
            g.guarded<Unit> {
                seenDuringBlock = guard().snapshot().failures
                throw VaultException(VaultError.WRONG_PIN)
            }
        } catch (e: VaultException) {
            // متوقع.
        }

        assertEquals(1, seenDuringBlock)
    }

    @Test
    fun errorsOtherThanAWrongPinAreNotCounted() {
        val g = guard()

        repeat(2) { wrong(g) }

        for (error in listOf(VaultError.PEPPER_MISSING, VaultError.ENVELOPE_CORRUPT, VaultError.CRYPTO_FAILURE)) {
            try {
                g.guarded<Unit> { throw VaultException(error) }
                fail("expected exception")
            } catch (e: VaultException) {
                assertEquals(error, e.error)
            }

            assertEquals(2, g.snapshot().failures)
        }

        try {
            g.guarded<Unit> { throw IllegalStateException("boom") }
            fail("expected exception")
        } catch (e: IllegalStateException) {
            // متوقع.
        }

        assertEquals(2, g.snapshot().failures)
    }

    @Test
    fun aLockedOutAttemptDoesNotRunTheVerificationBlock() {
        val g = guard()

        repeat(3) { wrong(g) }

        var ran = false

        try {
            g.guarded { ran = true }
        } catch (e: VaultException) {
            assertEquals(VaultError.LOCKED_OUT, e.error)
        }

        assertFalse(ran)
    }

    // ---------------- التلاعب والتلف ----------------

    @Test
    fun aModifiedRecordIsTreatedAsTheMaximumDelayNotAReset() {
        val g = guard()

        repeat(3) { wrong(g) }

        val tampered = storage.data!!.copyOf()
        // محاولة تصفير العداد بتحرير الحقل (بايتات 5..8) دون إعادة حساب HMAC.
        for (i in 5..8) {
            tampered[i] = 0
        }

        storage.data = tampered

        val blocked = wrong(guard())

        assertEquals(VaultError.LOCKED_OUT, blocked.error)
        assertEquals(900_000L, blocked.retryAfterMillis)
        assertTrue(guard().snapshot().failures >= 10)
    }

    @Test
    fun truncatedGarbageAndWrongMacRecordsAreAllTreatedAsTampered() {
        val g = guard()
        wrong(g)

        val good = storage.data!!

        val variants = listOf(
            ByteArray(0),
            good.copyOf(good.size - 1),
            good.copyOf(good.size + 1),
            ByteArray(good.size) { 1 },
            good.copyOf().also { it[it.size - 1] = (it[it.size - 1].toInt() xor 1).toByte() },
            good.copyOf().also { it[0] = 0 }
        )

        for (bad in variants) {
            val s = MemoryAttemptStorage()
            s.data = bad.copyOf()

            val blocked = wrong(guard(s))

            assertEquals(VaultError.LOCKED_OUT, blocked.error)
            assertEquals(900_000L, blocked.retryAfterMillis)
        }
    }

    @Test
    fun aRecordSignedByAnotherKeyIsTampered() {
        val g = guard()
        wrong(g)

        val otherKey = SoftHmacKey(VaultError.KEY_MISSING).also { it.create() }
        val blocked = wrong(guard(storage, otherKey))

        assertEquals(VaultError.LOCKED_OUT, blocked.error)
    }

    @Test
    fun aMissingMacKeyIsAKeyMissingErrorNotAWrongPinAndKeepsTheRecord() {
        val g = guard()
        wrong(g)
        val snapshot = storage.data!!.copyOf()

        mac.lose()

        try {
            g.guarded { "x" }
            fail("expected exception")
        } catch (e: VaultException) {
            assertEquals(VaultError.KEY_MISSING, e.error)
        }

        assertTrue(snapshot.contentEquals(storage.data))
    }

    @Test
    fun replacingTheFileWithAnOlderSignedRecordIsAKnownLimitation() {
        val g = guard()

        repeat(3) { wrong(g) }

        val before = storage.data!!.copyOf()
        val older = MemoryAttemptStorage()
        val early = guard(older)

        repeat(2) { wrong(early) }

        // استبدال الملف بسجل «أقدم» موقَّع بالمفتاح نفسه صالح تقنيًا؛ هذا حد معروف (لا مرجع ثانٍ).
        storage.data = older.data!!.copyOf()

        assertNotNull(guard().snapshot())
        assertFalse(before.contentEquals(storage.data))
    }

    @Test
    fun thePersistentStorageRoundTripsThroughFiles() {
        val file = File(tmp.root, "sub/attempts.bin")
        val s = FileAttemptStorage(file)

        assertEquals(null, s.read())

        s.write(byteArrayOf(1, 2, 3))

        assertTrue(byteArrayOf(1, 2, 3).contentEquals(s.read()))

        s.write(byteArrayOf(9))

        assertTrue(byteArrayOf(9).contentEquals(s.read()))
        assertEquals(listOf("attempts.bin"), file.parentFile!!.list()!!.toList())
    }
}
