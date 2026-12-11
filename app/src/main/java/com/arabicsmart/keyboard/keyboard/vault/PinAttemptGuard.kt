package com.arabicsmart.keyboard.vault

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

interface AttemptStorage {
    fun read(): ByteArray?
    fun write(data: ByteArray)
}

class FileAttemptStorage(private val file: File) : AttemptStorage {

    override fun read(): ByteArray? = if (file.isFile) file.readBytes() else null

    override fun write(data: ByteArray) {
        AtomicFiles.write(file, data)
    }
}

interface WallClock {
    fun nowMillis(): Long
}

object SystemWallClock : WallClock {
    override fun nowMillis(): Long = System.currentTimeMillis()
}

/**
 * تقييد محاولات الرقم السري. تُحفظ الحالة (عدد الإخفاقات ووقت السماح التالي) في ملف موثَّق بـHMAC من
 * Keystore، فلا تُصفَّر بإعادة تشغيل التطبيق ولا تُعدَّل بتحرير بسيط.
 *
 * السياسة المعتمدة: أول إخفاقين بلا تأخير؛ ومن الإخفاق الثالث 30 ثم 60 ثم 120 ثم 240 ثم 480 ثانية؛ والثامن وما بعده 900.
 * يُسجَّل الإخفاق «قبل» التحقق (مسبقًا) ويُصفَّر عند النجاح، فلا يفيد قتل العملية بين الفحص والتسجيل.
 * تلف السجل أو عدم صحة HMAC يُعامَل كأقصى تأخير (900 ثانية) ولا يصفّر العداد.
 *
 * حدود لا تُدَّعى: ملف محذوف بالكامل يبدو سجلًا جديدًا (لا مرجع ثانٍ في A2)، وتقديم ساعة الجهاز
 * يقصّر التأخير، وجهاز مخترق أو بصلاحيات Root لا تمنعه هذه السياسة.
 */
class PinAttemptGuard(
    private val storage: AttemptStorage,
    private val mac: HmacKey,
    private val clock: WallClock = SystemWallClock
) {

    class State(val failures: Int, val lockedUntilMillis: Long)

    /** ينشئ مفتاح التوثيق إن لم يوجد (عند إعداد الخزنة أو الاستعادة فقط). */
    fun ensureKey() {
        if (!mac.exists()) {
            mac.create()
        }
    }

    /** الحالة الحالية دون كتابة. تلف السجل يُعاد كأقصى تأخير. */
    @Synchronized
    fun snapshot(): State = load(clock.nowMillis()).state

    /** يصفّر العداد (نجاح PIN، أو إعداد/استعادة ناجحة). */
    @Synchronized
    fun recordSuccess() {
        persist(State(0, 0L))
    }

    /**
     * ينفّذ محاولة محروسة: يرفض بـLOCKED_OUT أثناء التأخير؛ يسجّل إخفاقًا مسبقًا؛ عند النجاح يصفّر؛
     * عند WRONG_PIN يُبقي الإخفاق؛ وعند أي خطأ آخر (فقد مفتاح، تلف غلاف...) يعيد الحالة السابقة فلا
     * يُحسب إخفاقًا.
     */
    @Synchronized
    fun <T> guarded(block: () -> T): T {
        val now = clock.nowMillis()
        val loaded = load(now)

        if (loaded.tampered) {
            persist(loaded.state)
        }

        val before = loaded.state

        if (before.lockedUntilMillis > now) {
            throw VaultException(VaultError.LOCKED_OUT, "locked", before.lockedUntilMillis - now)
        }

        val failures = minOf(before.failures + 1, MAX_FAILURES)
        val provisional = State(failures, now + delaySeconds(failures) * 1000L)

        persist(provisional)

        try {
            val result = block()
            persist(State(0, 0L))

            return result
        } catch (e: VaultException) {
            if (e.error != VaultError.WRONG_PIN) {
                persist(before)
            }

            throw e
        } catch (e: RuntimeException) {
            persist(before)
            throw e
        }
    }

    private class Loaded(val state: State, val tampered: Boolean)

    private fun load(now: Long): Loaded {
        val raw = storage.read() ?: return Loaded(State(0, 0L), false)
        val state = decode(raw)

        return if (state != null) {
            Loaded(state, false)
        } else {
            Loaded(State(TAMPERED_FAILURES, now + delaySeconds(TAMPERED_FAILURES) * 1000L), true)
        }
    }

    private fun body(state: State): ByteArray {
        val buffer = ByteBuffer.allocate(BODY_BYTES).order(ByteOrder.BIG_ENDIAN)
        buffer.put(MAGIC)
        buffer.put(VERSION.toByte())
        buffer.putInt(state.failures)
        buffer.putLong(state.lockedUntilMillis)

        return buffer.array()
    }

    private fun persist(state: State) {
        val body = body(state)

        storage.write(body + mac.hmac(body))
    }

    /** null عند أي تلف: طول، رأس، إصدار، قيم سالبة، أو HMAC غير مطابق. */
    private fun decode(raw: ByteArray): State? {
        if (raw.size != BODY_BYTES + MAC_BYTES) {
            return null
        }

        val body = raw.copyOfRange(0, BODY_BYTES)
        val expected = mac.hmac(body)

        if (!MessageDigest.isEqual(expected, raw.copyOfRange(BODY_BYTES, raw.size))) {
            return null
        }

        val buffer = ByteBuffer.wrap(body).order(ByteOrder.BIG_ENDIAN)
        val magic = ByteArray(MAGIC.size)
        buffer.get(magic)

        if (!magic.contentEquals(MAGIC) || buffer.get().toInt() != VERSION) {
            return null
        }

        val failures = buffer.int
        val lockedUntil = buffer.long

        if (failures < 0 || lockedUntil < 0L) {
            return null
        }

        return State(failures, lockedUntil)
    }

    companion object {

        private val MAGIC = "ASKA".toByteArray(Charsets.ISO_8859_1)
        private const val VERSION = 1
        private const val BODY_BYTES = 4 + 1 + 4 + 8
        private const val MAC_BYTES = 32
        private const val MAX_FAILURES = 1_000_000
        private const val TAMPERED_FAILURES = 10

        /** التأخير بالثواني بعد [failures] إخفاقًا متراكمًا. */
        fun delaySeconds(failures: Int): Long = when {
            failures <= 2 -> 0L
            failures == 3 -> 30L
            failures == 4 -> 60L
            failures == 5 -> 120L
            failures == 6 -> 240L
            failures == 7 -> 480L
            else -> 900L
        }
    }
}
