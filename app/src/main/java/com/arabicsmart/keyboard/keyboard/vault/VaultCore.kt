package com.arabicsmart.keyboard.vault

import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * منطق الخزنة: VMK، غلاف الرقم السري، غلاف الجهاز، فتح/استعادة/تغيير/إعادة تعيين، دون إعادة تشفير أي
 * محتوى (الأغلفة فقط تتغير؛ VMK نفسه ثابت).
 *
 * قواعد ثابتة:
 * - لا إنشاء لخزنة جديدة إلا في [setup] وعند غياب أي سجل؛ فشل فك التشفير لا يتحول أبدًا إلى إنشاء.
 * - فقد Pepper لا يُعدّ رقمًا خاطئًا ولا يُحسب إخفاقًا؛ يُعاد PEPPER_MISSING ويبقى مسار الجهاز متاحًا.
 * - لا يُستبدل غلاف قبل التحقق من فتح البديل ومطابقة VMK؛ والاستبدال بكتابة ذرية.
 * - مصفوفات الرقم السري المعطاة تُمسح (تُستهلك) في كل المسارات.
 * - لا يُكتب شيء في السجلات.
 *
 * الاشتقاق (PBKDF2) ثقيل عمدًا: على المستدعي تنفيذ هذه الدوال على منفّذ خلفي لا على خيط الواجهة.
 */

/** نوع انتقال PIN الذي يحدد مصدر مفتاح إعادة تغليف DEK. */
enum class PinRotationMode { CHANGE, RESET }

/** حد التكامل بين VaultCore ومنسق أغلفة DEK؛ لا تستقبل الواجهة VMK أو DEK. */
interface PinEnvelopeRotationCoordinator {
    /** استرداد سجل سابق قبل أي عملية PIN أو منح وصول للمقاطع. false تعني حالة غير محسومة. */
    fun recover(currentPinEnvelope: ByteArray?): Boolean

    /** يجهّز أغلفة DEK أولًا ثم يستدعي commitVaultEnvelope كنقطة تبديل PIN الفعلية. */
    fun rotate(
        sourcePinEnvelope: ByteArray,
        targetPinEnvelope: ByteArray,
        vaultId: ByteArray,
        oldPinWrapKey: ByteArray?,
        newPinWrapKey: ByteArray,
        mode: PinRotationMode,
        commitVaultEnvelope: () -> Unit
    )
}

class VaultCore(
    private val store: VaultStore,
    private val pepper: HmacKey,
    private val guard: PinAttemptGuard,
    private val random: SecureRandom = SecureRandom(),
    private val iterations: Int = PinKdf.DEFAULT_ITERATIONS
) {

    private val kdf = PinKdf(pepper)


    private class VerifiedPinMaterial(
        val vaultId: ByteArray,
        val pinWrapKey: ByteArray
    ) {
        fun wipe() {
            vaultId.fill(0)
            pinWrapKey.fill(0)
        }
    }

    /**
     * حالة الخزنة من السجل ومفتاح Pepper. [open]: هل توجد جلسة مفتوحة. [deviceKeyExists]: إن عُلم
     * (من Keystore) أن مفتاح الجهاز غير موجود يُعاد DEVICE_KEY_MISSING. الإبطال وطلب المصادقة
     * يظهران كاستثناء عند الاستعمال (انظر [VaultStatus] وVaultError).
     */
    fun status(open: Boolean = false, deviceKeyExists: Boolean? = null): VaultStatus {
        val raw = try {
            store.read()
        } catch (e: IOException) {
            return VaultStatus.ENVELOPE_CORRUPT
        }

        if (raw == null) {
            return VaultStatus.UNINITIALIZED
        }

        try {
            decodeRecord(raw)
        } catch (e: VaultException) {
            return VaultStatus.ENVELOPE_CORRUPT
        }

        if (!pepper.exists()) {
            return VaultStatus.PEPPER_MISSING
        }

        if (deviceKeyExists == false) {
            return VaultStatus.DEVICE_KEY_MISSING
        }

        return if (open) VaultStatus.UNLOCKED else VaultStatus.LOCKED
    }

    /**
     * يُنشئ الخزنة أول مرة: VMK عشوائي، وغلاف PIN، وغلاف جهاز عبر [deviceCipher] (يتطلب مصادقة
     * الجهاز حديثة). يتحقق من فتح الغلافين ومطابقتهما قبل الحفظ. يرمي ALREADY_INITIALIZED إن وُجد
     * سجل (حتى التالف)، فلا استبدال صامتًا.
     */
    fun setup(pin: CharArray, deviceCipher: EnvelopeCipher): VaultSession {
        try {
            requireValidPin(pin)

            if (readRaw() != null) {
                throw VaultException(VaultError.ALREADY_INITIALIZED, "vault already exists")
            }

            if (!pepper.exists()) {
                pepper.create()
            }

            guard.ensureKey()

            val vaultId = randomBytes(VaultEnvelope.VAULT_ID_BYTES)
            val vmk = randomBytes(VaultEnvelope.VMK_BYTES)

            try {
                // الترتيب مقصود: عمليتا غلاف الجهاز (الختم ثم الفتح للتحقق) تحتاجان مصادقة جهاز حديثة
                // (نافذة محدودة)، فتُنفَّذان مباشرةً قبل أي اشتقاق PBKDF2 للرقم؛ فاشتقاق الرقم (مرتان:
                // بناء ثم تحقق) قد يستغرق ثوانيَ على أجهزة بطيئة فيستهلك النافذة قبل أن يُفتح الغلاف.
                // لا يُحذف أي تحقق: يُتحقق من الغلافين كليهما، ولا يُكتب السجل إلا بعد نجاحهما.
                val deviceBlob = VaultEnvelope.build(VaultEnvelope.TYPE_DEVICE, vaultId, null, deviceCipher, vmk)

                verifyDeviceEnvelope(deviceBlob, deviceCipher, vmk)

                val pinBlob = buildPinEnvelope(vaultId, vmk, pin)

                verifyPinEnvelope(pinBlob, pin, vmk)

                write(VaultRecord(pinBlob, deviceBlob))
                guard.recordSuccess()

                return VaultSession(vmk.copyOf(), vaultId)
            } finally {
                vmk.fill(0)
            }
        } finally {
            pin.fill('\u0000')
        }
    }

    /** يفتح بالرقم السري. WRONG_PIN يُحسب إخفاقًا؛ غيره من الأخطاء لا. LOCKED_OUT أثناء التأخير. */
    fun unlockWithPin(pin: CharArray): VaultSession {
        try {
            requireValidPin(pin)

            val record = readRecord()
            val parsed = parsePin(record)

            if (!pepper.exists()) {
                throw VaultException(VaultError.PEPPER_MISSING, "pepper key missing")
            }

            val vmk = guard.guarded { openWithPin(parsed, pin) }

            return VaultSession(vmk, parsed.vaultId)
        } finally {
            pin.fill('\u0000')
        }
    }

    /**
     * يثبت PIN الحالي ثم يتيح مفتاح التغليف ومعرّف الخزنة مؤقتًا داخل callback فقط.
     * تُسجّل محاولة PIN ضمن guard؛ ويقع callback بعد نجاح guard كي لا تُعامل أخطاء العمل اللاحق
     * بوصفها إخفاق مصادقة.
     */
    internal fun <T> withVerifiedPinWrapKey(
        pin: CharArray,
        block: (vaultId: ByteArray, pinWrapKey: ByteArray) -> T
    ): T {
        var callbackMaterial: VerifiedPinMaterial? = null
        var guardedCandidate: VerifiedPinMaterial? = null
        var record: VaultRecord? = null
        var parsed: VaultEnvelope.Parsed? = null
        try {
            requireValidPin(pin)
            record = readRecord()
            parsed = parsePin(checkNotNull(record))

            if (!pepper.exists()) {
                throw VaultException(VaultError.PEPPER_MISSING, "pepper key missing")
            }

            val verified = try {
                guard.guarded {
                    val current = checkNotNull(parsed)
                    val params = current.kdf
                        ?: throw VaultException(VaultError.ENVELOPE_CORRUPT, "missing kdf params")
                    val pinWrapKey = kdf.deriveWrapKey(pin, params)
                    try {
                        val vmk = try {
                            VaultEnvelope.openVmk(current, AesGcmEnvelopeCipher(pinWrapKey, random))
                        } catch (error: VaultException) {
                            if (error.error == VaultError.ENVELOPE_CORRUPT) {
                                throw VaultException(VaultError.WRONG_PIN, "wrong pin")
                            }
                            throw error
                        }
                        try {
                            VerifiedPinMaterial(current.vaultId.copyOf(), pinWrapKey.copyOf())
                                .also { guardedCandidate = it }
                        } finally {
                            // لا يصل VMK إلى callback؛ تُمسح النسخة فور اكتمال إثبات PIN.
                            vmk.fill(0)
                        }
                    } finally {
                        pinWrapKey.fill(0)
                    }
                }
            } catch (error: Throwable) {
                // قد يفشل حفظ حالة guard بعد نجاح فك الغلاف؛ لا نترك مادة الإثبات معلّقة.
                guardedCandidate?.wipe()
                guardedCandidate = null
                throw error
            }

            callbackMaterial = verified
            guardedCandidate = null
            return block(verified.vaultId, verified.pinWrapKey)
        } finally {
            callbackMaterial?.wipe()
            guardedCandidate?.wipe()
            parsed?.vaultId?.fill(0)
            parsed?.aad?.fill(0)
            parsed?.sealed?.fill(0)
            parsed?.kdf?.salt?.fill(0)
            record?.pinEnvelope?.fill(0)
            record?.deviceEnvelope?.fill(0)
            pin.fill('\u0000')
        }
    }

    /**
     * يفتح بغلاف الجهاز. أخطاء مصادقة الجهاز (مطلوبة/مُبطلة/مفقودة) تمر كما هي بأنواعها المميزة.
     * لا يمس عداد المحاولات.
     */
    fun unlockWithDevice(deviceCipher: EnvelopeCipher): VaultSession {
        val record = readRecord()
        val parsed = parseDevice(record)
        val vmk = VaultEnvelope.openVmk(parsed, deviceCipher)

        return VaultSession(vmk, parsed.vaultId)
    }

    /**
     * تغيير الرقم مع معرفة القديم: يفتح بالقديم (يُحسب كمحاولة)، ثم ملح جديد وغلاف جديد، يتحقق من فتحه
     * ومطابقة VMK، ثم يستبدل غلاف الرقم فقط بكتابة ذرية ويُبقي غلاف الجهاز. لا يُعاد تشفير أي محتوى.
     */
    fun changePin(oldPin: CharArray, newPin: CharArray, pinRotation: PinEnvelopeRotationCoordinator? = null) {
        try {
            requireValidPin(oldPin)
            requireValidPin(newPin)

            val record = readRecord()
            val parsed = parsePin(record)

            if (!pepper.exists()) {
                throw VaultException(VaultError.PEPPER_MISSING, "pepper key missing")
            }

            val vmk = guard.guarded { openWithPin(parsed, oldPin) }

            try {
                val newBlob = buildPinEnvelope(parsed.vaultId, vmk, newPin)

                verifyPinEnvelope(newBlob, newPin, vmk)
                if (pinRotation == null) {
                    write(record.withPinEnvelope(newBlob))
                } else {
                    val oldParams = parsed.kdf
                        ?: throw VaultException(VaultError.ENVELOPE_CORRUPT, "missing source PIN KDF params")
                    val newParams = VaultEnvelope.parse(newBlob).kdf
                        ?: throw VaultException(VaultError.ENVELOPE_CORRUPT, "missing target PIN KDF params")
                    val oldPinWrapKey = kdf.deriveWrapKey(oldPin, oldParams)
                    var newPinWrapKey: ByteArray? = null
                    var sourceEnvelope: ByteArray? = null
                    var targetEnvelope: ByteArray? = null
                    var vaultId: ByteArray? = null
                    try {
                        newPinWrapKey = kdf.deriveWrapKey(newPin, newParams)
                        sourceEnvelope = record.pinEnvelope.copyOf()
                        targetEnvelope = newBlob.copyOf()
                        vaultId = parsed.vaultId.copyOf()
                        pinRotation.rotate(
                            checkNotNull(sourceEnvelope),
                            checkNotNull(targetEnvelope),
                            checkNotNull(vaultId),
                            oldPinWrapKey,
                            checkNotNull(newPinWrapKey),
                            PinRotationMode.CHANGE
                        ) {
                            write(record.withPinEnvelope(newBlob))
                        }
                    } finally {
                        sourceEnvelope?.fill(0)
                        targetEnvelope?.fill(0)
                        vaultId?.fill(0)
                        oldPinWrapKey.fill(0)
                        newPinWrapKey?.fill(0)
                    }
                }
            } finally {
                vmk.fill(0)
            }
        } finally {
            oldPin.fill('\u0000')
            newPin.fill('\u0000')
        }
    }

    /**
     * إعادة تعيين الرقم عند نسيانه بمصادقة الجهاز: يفك VMK بغلاف الجهاز (فشل ⇒ لا تغيير إطلاقًا)،
     * يعيد إنشاء Pepper ومفتاح التوثيق إن فُقدا (استعادة صريحة فقط)، يبني غلاف رقم جديدًا ويتحقق منه
     * ثم يستبدل القديم ذريًا ويصفّر المحاولات. VMK لا يتغير ولا يُعاد تشفير شيء.
     */
    fun resetPin(deviceCipher: EnvelopeCipher, newPin: CharArray, pinRotation: PinEnvelopeRotationCoordinator? = null): VaultSession {
        try {
            requireValidPin(newPin)

            val record = readRecord()
            val deviceParsed = parseDevice(record)
            val vmk = VaultEnvelope.openVmk(deviceParsed, deviceCipher)

            try {
                if (!pepper.exists()) {
                    pepper.create()
                }

                guard.ensureKey()

                val newBlob = buildPinEnvelope(deviceParsed.vaultId, vmk, newPin)

                verifyPinEnvelope(newBlob, newPin, vmk)
                if (pinRotation == null) {
                    write(record.withPinEnvelope(newBlob))
                } else {
                    val newParams = VaultEnvelope.parse(newBlob).kdf
                        ?: throw VaultException(VaultError.ENVELOPE_CORRUPT, "missing target PIN KDF params")
                    val newPinWrapKey = kdf.deriveWrapKey(newPin, newParams)
                    val sourceEnvelope = record.pinEnvelope.copyOf()
                    val targetEnvelope = newBlob.copyOf()
                    val vaultId = deviceParsed.vaultId.copyOf()
                    try {
                        pinRotation.rotate(
                            sourceEnvelope,
                            targetEnvelope,
                            vaultId,
                            null,
                            newPinWrapKey,
                            PinRotationMode.RESET
                        ) {
                            write(record.withPinEnvelope(newBlob))
                        }
                    } finally {
                        sourceEnvelope.fill(0)
                        targetEnvelope.fill(0)
                        vaultId.fill(0)
                        newPinWrapKey.fill(0)
                    }
                }
                guard.recordSuccess()

                return VaultSession(vmk.copyOf(), deviceParsed.vaultId)
            } finally {
                vmk.fill(0)
            }
        } finally {
            newPin.fill('\u0000')
        }
    }

    // ---------------- داخلي ----------------

    /** نسخة من غلاف PIN الفعلي لاسترداد سجل تدوير بعد بدء العملية/التطبيق. */
    fun currentPinEnvelope(): ByteArray? = readRaw()?.let { raw ->
        decodeRecord(raw).pinEnvelope.copyOf()
    }

    private fun requireValidPin(pin: CharArray) {
        if (!PinKdf.isValidPin(pin)) {
            throw VaultException(VaultError.INVALID_PIN, "pin must be 6 digits")
        }
    }

    private fun randomBytes(size: Int): ByteArray {
        val bytes = ByteArray(size)
        random.nextBytes(bytes)

        return bytes
    }

    private fun readRaw(): ByteArray? {
        try {
            return store.read()
        } catch (e: IOException) {
            throw VaultException(VaultError.STORE_FAILURE, "cannot read vault record")
        }
    }

    private fun decodeRecord(raw: ByteArray): VaultRecord {
        val record = VaultRecord.decode(raw)
        val pin = VaultEnvelope.parse(record.pinEnvelope)
        val device = VaultEnvelope.parse(record.deviceEnvelope)

        if (pin.type != VaultEnvelope.TYPE_PIN ||
            device.type != VaultEnvelope.TYPE_DEVICE ||
            !pin.vaultId.contentEquals(device.vaultId)
        ) {
            throw VaultException(VaultError.ENVELOPE_CORRUPT, "inconsistent envelopes")
        }

        return record
    }

    /** يقرأ السجل ويتحقق شكليًا؛ NOT_INITIALIZED إن لم يوجد، ENVELOPE_CORRUPT إن كان تالفًا. */
    private fun readRecord(): VaultRecord {
        val raw = readRaw() ?: throw VaultException(VaultError.NOT_INITIALIZED, "no vault")

        return decodeRecord(raw)
    }

    private fun parsePin(record: VaultRecord): VaultEnvelope.Parsed = VaultEnvelope.parse(record.pinEnvelope)

    private fun parseDevice(record: VaultRecord): VaultEnvelope.Parsed = VaultEnvelope.parse(record.deviceEnvelope)

    private fun write(record: VaultRecord) {
        try {
            store.write(record.encode())
        } catch (e: IOException) {
            throw VaultException(VaultError.STORE_FAILURE, "cannot write vault record")
        }
    }

    private fun newKdfParams(): KdfParams = KdfParams(KdfParams.VERSION_1, iterations, randomBytes(KdfParams.SALT_BYTES))

    private fun buildPinEnvelope(vaultId: ByteArray, vmk: ByteArray, pin: CharArray): ByteArray {
        val params = newKdfParams()
        val key = kdf.deriveWrapKey(pin, params)

        try {
            return VaultEnvelope.build(VaultEnvelope.TYPE_PIN, vaultId, params, AesGcmEnvelopeCipher(key, random), vmk)
        } finally {
            key.fill(0)
        }
    }

    /** يفك VMK بالرقم؛ فشل المصادقة ⇒ WRONG_PIN (لا يمكن تمييزه عن تلف الغلاف، وكلاهما مرفوض). */
    private fun openWithPin(parsed: VaultEnvelope.Parsed, pin: CharArray): ByteArray {
        val params = parsed.kdf ?: throw VaultException(VaultError.ENVELOPE_CORRUPT, "missing kdf params")
        val key = kdf.deriveWrapKey(pin, params)

        try {
            return VaultEnvelope.openVmk(parsed, AesGcmEnvelopeCipher(key, random))
        } catch (e: VaultException) {
            if (e.error == VaultError.ENVELOPE_CORRUPT) {
                throw VaultException(VaultError.WRONG_PIN, "wrong pin")
            }

            throw e
        } finally {
            key.fill(0)
        }
    }

    private fun verifyPinEnvelope(blob: ByteArray, pin: CharArray, expectedVmk: ByteArray) {
        val parsed = VaultEnvelope.parse(blob)
        val opened = try {
            openWithPin(parsed, pin)
        } catch (e: VaultException) {
            throw VaultException(VaultError.CRYPTO_FAILURE, "new pin envelope failed verification")
        }

        try {
            if (!MessageDigest.isEqual(opened, expectedVmk)) {
                throw VaultException(VaultError.CRYPTO_FAILURE, "new pin envelope mismatch")
            }
        } finally {
            opened.fill(0)
        }
    }

    private fun verifyDeviceEnvelope(blob: ByteArray, cipher: EnvelopeCipher, expectedVmk: ByteArray) {
        val parsed = VaultEnvelope.parse(blob)
        val opened = VaultEnvelope.openVmk(parsed, cipher)

        try {
            if (!MessageDigest.isEqual(opened, expectedVmk)) {
                throw VaultException(VaultError.CRYPTO_FAILURE, "device envelope mismatch")
            }
        } finally {
            opened.fill(0)
        }
    }
}
