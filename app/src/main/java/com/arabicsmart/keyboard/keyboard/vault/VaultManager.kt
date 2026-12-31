package com.arabicsmart.keyboard.vault

import android.content.Context
import android.os.Handler
import android.os.Looper
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** مفتاح الجهاز كما يراه المدير (واجهة كي تُختبر المنطقيات دون Keystore). */
interface DeviceKeyProvider {

    fun exists(): Boolean

    /** يرمي NO_SECURE_LOCK_SCREEN عند غياب قفل شاشة آمن؛ ولا يستبدل مفتاحًا موجودًا. */
    fun create()

    fun delete()

    fun cipher(): EnvelopeCipher
}

/** تنفيذ الإنتاج: يلفّ [KeystoreDeviceKey] دون تغيير اسم المفتاح المعتمد. */
class KeystoreDeviceKeyProvider(private val key: KeystoreDeviceKey = KeystoreDeviceKey()) : DeviceKeyProvider {

    override fun exists(): Boolean = key.exists()

    override fun create() = key.create()

    override fun delete() = key.delete()

    override fun cipher(): EnvelopeCipher = key.cipher()
}

/** علامة وصول مبهمة مرتبطة بجيل المدير وهوية الجلسة الحالية، ولا تحمل مرجع الجلسة. */
internal class VaultSessionAccessToken internal constructor(
    internal val epoch: Long,
    internal val sessionIdentity: Any?
)

internal class VaultAccessTokenRejectedException(message: String) : Exception(message)

/**
 * المالك الوحيد لـ[VaultCore] و[VaultSession] على مستوى عملية التطبيق (8.2-B2-1).
 *
 * - كل العمليات (ومنها PBKDF2 الثقيل) تُنفَّذ على منفّذ خلفي واحد؛ ونتائجها تعود عبر [poster]
 *   (الخيط الرئيسي في الإنتاج). لا عملية تُستدعى على خيط الواجهة.
 * - الجلسة في الذاكرة فقط: بعد موت العملية أو إعادة التشغيل تبدأ الخزنة مقفلة ولا يُقرأ VMK من القرص.
 * - لا إنشاء لخزنة جديدة إلا في [completeSetup] وعند غياب أي سجل؛ تلف السجل أو فقد مفتاح لا يتحول
 *   إلى إنشاء ولا إلى plaintext.
 * - لا يُكتب شيء في السجلات، ولا يُخزَّن الرقم السري ولا VMK في أي مكان غير الجلسة.
 * - لا يعرف شيئًا عن الحافظة: يستهلكه موجّه عمليات الحافظة عبر بوابة صغيرة ([exists] و[currentSession]) فقط،
 *   ولا يُعدّ نجاح الإعداد وحده دليلًا على تشفير أي مقطع (حالة كل مقطع من storageState والتحقق من جسمه).
 */
class VaultManager internal constructor(
    private val vaultDir: File,
    private val store: VaultStore,
    attemptStorage: AttemptStorage,
    private val pepper: HmacKey,
    private val attemptsKey: HmacKey,
    private val device: DeviceKeyProvider,
    private val isDeviceSecure: () -> Boolean,
    private val executor: Executor,
    private val poster: (Runnable) -> Unit,
    private val clock: WallClock = SystemWallClock,
    iterations: Int = PinKdf.DEFAULT_ITERATIONS,
    random: SecureRandom = SecureRandom()
) {

    private val guard = PinAttemptGuard(attemptStorage, attemptsKey, clock)
    private val core = VaultCore(store, pepper, guard, random, iterations)

    private val sessionLock = Any()
    private var session: VaultSession? = null
    private var sessionEpoch: Long = 0L
    /** يحجب الوصول فور حدث قفل الشاشة حتى يكتمل مسار القفل الطبيعي. */
    private var accessBlockedUntilLock: Boolean = false
    private var preserveAccessBlockOnLockFailure: Boolean = true
    private var operationState: VaultOperationState = VaultOperationState.IDLE
    // يبقى currentSession متاحًا أثناء resetPin لأن VMK لا يتغير؛ يمنع فقط بدء قفل طبيعي متداخل.
    private var resetPinInProgress: Boolean = false
    private var pinRotationInProgress: Boolean = false
    // حجز مستقل لإثبات PIN، وحجز متبادل لعمليات إعداد/فتح/تغيير بيانات اعتماد الخزنة.
    private var pinProofInProgress: Boolean = false
    private var pinOperationInProgress: Boolean = false
    @Volatile private var pinRotationCoordinator: PinEnvelopeRotationCoordinator? = null
    @Volatile private var lockPreparation: VaultLockPreparation? = null

    @Volatile
    private var deviceKeyInvalidated = false

    private val stateListeners = CopyOnWriteArrayList<() -> Unit>()
    private val lockListeners = CopyOnWriteArrayList<() -> Unit>()

    // ---------------- مراقبون ----------------

    /** يُستدعى على خيط [poster] بعد كل عملية. لا تستدعِ [refresh] داخله (حلقة لا نهائية). */
    fun addStateListener(listener: () -> Unit) {
        stateListeners.add(listener)
    }

    fun removeStateListener(listener: () -> Unit) {
        stateListeners.remove(listener)
    }

    /**
     * يُستدعى عند كل قفل (يدوي أو بسبب خطأ)، على الخيط الذي أغلق الجلسة، بعد مسحها. هنا تُسحب لاحقًا
     * الصلاحيات المؤقتة (مثل ClipAccessAuthority.revokeAll في B2-2)؛ لا يُربط شيء بها في B2-1.
     */
    fun addLockListener(listener: () -> Unit) {
        lockListeners.add(listener)
    }

    fun removeLockListener(listener: () -> Unit) {
        lockListeners.remove(listener)
    }

    // ---------------- الجلسة ----------------

    /** الجلسة المفتوحة الآن أو null. لا تُحفظ المرجعية خارج العملية الجارية؛ تُغلق بالقفل. */
    fun currentSession(): VaultSession? = synchronized(sessionLock) {
        if (operationState != VaultOperationState.IDLE || accessBlockedUntilLock) null else session?.takeIf { it.isOpen }
    }

    /** يبطل وصول IME فورًا ويُبقي الجلسة داخليًا كي يُحفظ المسودات قبل القفل. */
    fun blockAccessUntilLock(preserveOnFailure: Boolean = true): Boolean = synchronized(sessionLock) {
        val current = session?.takeIf { it.isOpen } ?: return@synchronized false
        if (!accessBlockedUntilLock) {
            accessBlockedUntilLock = true
            sessionEpoch++
            preserveAccessBlockOnLockFailure = preserveOnFailure
        } else if (preserveOnFailure) {
            // حاجز الشاشة يرقّي حاجزًا يدويًا، ولا يستطيع طلب يدوي لاحق تخفيضه.
            preserveAccessBlockOnLockFailure = true
        }
        current.isOpen
    }

    fun shouldPreserveAccessBlockOnLockFailure(): Boolean = synchronized(sessionLock) {
        accessBlockedUntilLock && preserveAccessBlockOnLockFailure && session?.isOpen == true
    }

    fun isAccessBlockedUntilLock(): Boolean = synchronized(sessionLock) {
        accessBlockedUntilLock && session?.isOpen == true
    }

    /** للقفل اليدوي فقط عند رفض التحضير؛ لا تستعمل عند فشل قفل الشاشة. */
    fun clearAccessBlockAfterRejectedManualLock(): Boolean = synchronized(sessionLock) {
        if (!accessBlockedUntilLock) return@synchronized true
        if (preserveAccessBlockOnLockFailure) return@synchronized false
        if ((operationState != VaultOperationState.IDLE &&
                operationState != VaultOperationState.PREPARING_LOCK) ||
            session?.isOpen != true
        ) return@synchronized false
        val preparationStillCompleting = operationState == VaultOperationState.PREPARING_LOCK
        accessBlockedUntilLock = false
        preserveAccessBlockOnLockFailure = false
        // أثناء callback الرفض يبقى epoch الخاص بالـlease ثابتًا حتى يعيد lock() الحالة إلى IDLE.
        if (!preparationStillCompleting) sessionEpoch++
        true
    }

    fun registerLockPreparation(preparation: VaultLockPreparation) {
        lockPreparation = preparation
    }

    /**
     * يربط تدوير أغلفة DEK ويبدأ استرداد أي journal قبل السماح بفتح الخزنة أو تنفيذ PIN جديد.
     * يبدأ الحاجز مغلقًا؛ وأي فشل في استرداد سجل التدوير يبقي الوصول إلى المقاطع المقفلة مرفوضًا.
     */
    fun registerPinRotationCoordinator(coordinator: PinEnvelopeRotationCoordinator) {
        pinRotationCoordinator = coordinator
        executor.execute {
            try {
                ensurePinRotationRecovered()
            } catch (_: Exception) {
                // يبقى الحاجز مغلقًا؛ تُعاد المحاولة قبل العملية التالية.
            }
        }
    }

    private fun ensurePinRotationRecovered() {
        val coordinator = pinRotationCoordinator ?: return
        val current = try {
            core.currentPinEnvelope()
        } catch (error: Exception) {
            emergencyClose()
            throw error
        }
        try {
            if (!coordinator.recover(current)) {
                emergencyClose()
                throw VaultException(VaultError.STORE_FAILURE, "clip DEK rotation recovery is unresolved")
            }
        } finally {
            current?.fill(0)
        }
    }

    /** إذا فشل التدوير بعد تبديل ملف الخزنة، فلا تُترك جلسة مفتوحة مع journal غير محسوم. */
    private fun recoverRotationAfterFailure(): Boolean {
        val coordinator = pinRotationCoordinator ?: return true
        val current = try {
            core.currentPinEnvelope()
        } catch (_: Exception) {
            return false
        }
        return try {
            coordinator.recover(current)
        } catch (_: Exception) {
            false
        } finally {
            current?.fill(0)
        }
    }

    internal fun commitDraftIfCurrent(expected: VaultSession, commit: () -> Unit): Boolean =
        synchronized(sessionLock) {
            if (operationState != VaultOperationState.IDLE || session !== expected || !expected.isOpen) {
                return@synchronized false
            }
            commit()
            true
        }

    fun isUnlocked(): Boolean = currentSession() != null

    /** يتحقق من PIN الحالي من دون إنشاء جلسة VMK ثانية أو استبدال الجلسة المفتوحة. */
    fun verifyPinForCurrentSession(pin: CharArray, callback: (VaultOutcome) -> Unit) {
        submit(callback) {
            try {
                val captured = synchronized(sessionLock) {
                    if (accessBlockedUntilLock || operationState != VaultOperationState.IDLE ||
                        pinRotationInProgress
                    ) throw VaultException(VaultError.LOCK_PREPARATION_FAILED, "vault access is blocked")
                    val active = session?.takeIf { it.isOpen }
                        ?: throw VaultException(VaultError.SESSION_CLOSED, "no active vault session")
                    active to sessionEpoch
                }
                var sameVault = false
                withVerifiedPinWrapKey(pin) { vaultId, _ ->
                    sameVault = MessageDigest.isEqual(vaultId, captured.first.vaultId)
                }
                val stillCurrent = synchronized(sessionLock) {
                    !accessBlockedUntilLock && operationState == VaultOperationState.IDLE &&
                        sessionEpoch == captured.second && session === captured.first && captured.first.isOpen
                }
                if (!stillCurrent) throw VaultException(VaultError.SESSION_CLOSED, "vault session changed during PIN proof")
                if (!sameVault) throw VaultException(VaultError.WRONG_PIN, "PIN belongs to another vault")
            } finally {
                pin.fill('\u0000')
            }
        }
    }

    /**
     * مسار متزامن داخلي لخدمة clip-io. لا ينشئ جلسة ولا يغير الجلسة الحالية؛
     * يثبت PIN بعد استرداد سجل التدوير ويمرر مادة التغليف المؤقتة إلى callback فقط.
     */
    internal fun <T> withVerifiedPinWrapKey(
        pin: CharArray,
        block: (vaultId: ByteArray, pinWrapKey: ByteArray) -> T
    ): T {
        var reserved = false
        try {
            synchronized(sessionLock) {
                if (accessBlockedUntilLock || operationState != VaultOperationState.IDLE ||
                    resetPinInProgress ||
                    pinRotationInProgress ||
                    pinProofInProgress ||
                    pinOperationInProgress
                ) {
                    throw VaultException(VaultError.LOCK_PREPARATION_FAILED, "vault operation already active")
                }
                pinProofInProgress = true
                reserved = true
            }

            ensurePinRotationRecovered()
            return core.withVerifiedPinWrapKey(pin, block)
        } finally {
            pin.fill('\u0000')
            if (reserved) {
                synchronized(sessionLock) { pinProofInProgress = false }
            }
        }
    }

    /** يحجز عمليات PIN التي قد تنشئ جلسة أو تبدّل غلافها كي لا تتداخل مع إثبات PIN. */
    private fun <T> withPinOperation(block: () -> T): T {
        synchronized(sessionLock) {
            if (accessBlockedUntilLock || operationState != VaultOperationState.IDLE ||
                resetPinInProgress ||
                pinRotationInProgress ||
                pinProofInProgress ||
                pinOperationInProgress
            ) {
                throw VaultException(VaultError.LOCK_PREPARATION_FAILED, "vault operation already active")
            }
            pinOperationInProgress = true
        }
        try {
            return block()
        } finally {
            synchronized(sessionLock) { pinOperationInProgress = false }
        }
    }

    /**
     * يلتقط جيل حالة الخزنة وهوية الجلسة الحالية تحت sessionLock.
     * إذا مرّر المستدعي جلسة، يجب أن تكون هي الجلسة الحالية بالفعل.
     */
    internal fun captureClipAccessToken(expectedSession: VaultSession? = null): VaultSessionAccessToken =
        synchronized(sessionLock) {
            if (accessBlockedUntilLock || operationState != VaultOperationState.IDLE || pinRotationInProgress) {
                throw VaultAccessTokenRejectedException("vault lock or PIN rotation is in progress")
            }
            val current = session?.takeIf { it.isOpen }
            if (expectedSession != null && current !== expectedSession) {
                throw VaultAccessTokenRejectedException("session is not current")
            }
            VaultSessionAccessToken(sessionEpoch, current?.accessIdentity)
        }

    /**
     * يميز حالة انتقال القفل عن إبطال جيل انتهى بالفعل:
     * null = PREPARING_LOCK، true = الرمز ما زال حاليًا، false = أصبح قديمًا.
     */
    internal fun matchesClipAccessToken(token: VaultSessionAccessToken): Boolean? =
        synchronized(sessionLock) {
            if (accessBlockedUntilLock) return@synchronized false
            if (operationState != VaultOperationState.IDLE || pinRotationInProgress) return@synchronized null
            val current = session?.takeIf { it.isOpen }
            sessionEpoch == token.epoch && current?.accessIdentity === token.sessionIdentity
        }

    /**
     * يتحقق من الجيل والهوية وينفذ الأثر تحت sessionLock نفسه.
     * عند اشتراط جلسة مفتوحة، يمتد الحد إلى VaultSession.withOpen ليتسلسل مع close().
     */
    internal fun <T> withClipAccessToken(
        token: VaultSessionAccessToken,
        requireOpenSession: Boolean,
        block: () -> T
    ): T = synchronized(sessionLock) {
        if (accessBlockedUntilLock || operationState != VaultOperationState.IDLE || pinRotationInProgress || sessionEpoch != token.epoch) {
            throw VaultAccessTokenRejectedException("vault access generation changed")
        }
        val current = session?.takeIf { it.isOpen }
        if (current?.accessIdentity !== token.sessionIdentity) {
            throw VaultAccessTokenRejectedException("vault session was replaced")
        }
        // إذا كانت التذكرة ملتقطة أثناء وجود جلسة، أمسك قفل الجلسة حتى للأثر
        // المعتمد على منحة فردية؛ فـVaultSession.close() متاح مباشرةً ولا يمر دائمًا بالمدير.
        if (current != null) {
            current.withOpen(block)
        } else if (requireOpenSession) {
            throw VaultAccessTokenRejectedException("no current vault session")
        } else {
            // المنحة الفردية الصادرة والخزنة مقفلة لا تعتمد على جلسة VMK.
            block()
        }
    }

    /**
     * هل بدأ مسار التشفير؟ true ما دام للخزنة سجل (سليمًا كان أم تالفًا أم غير قابل للقراءة) أو دخل مكان ملفها
     * شيء غير ملف. متزامن وخفيف: يستدعيه خيط الحافظة قبل كل كتابة؛ لا يقرأ مفاتيح ولا يغيّر شيئًا. أي خطأ قراءة
     * يُعدّ «بدأ» (رفض مغلق: لا رجوع إلى plaintext). لا يعتمد على مفتاح تفعيل PIN اليومي.
     */
    fun exists(): Boolean {
        if (VaultPaths.vaultFile(vaultDir).exists()) {
            return true
        }

        return try {
            store.read() != null
        } catch (e: Exception) {
            true
        }
    }

    /**
     * القفل الطبيعي ينتظر تحضير المسودات المشفرة. أثناء التحضير تُحجب الجلسة العامة،
     * ويظل استخدامها محصورًا في lease مؤقتة.
     */
    fun lock(callback: ((VaultOutcome) -> Unit)? = null) {
        val prep = lockPreparation
        val captured: VaultSession
        val epoch: Long
        synchronized(sessionLock) {
            if (operationState != VaultOperationState.IDLE || resetPinInProgress || pinRotationInProgress ||
                pinProofInProgress || pinOperationInProgress
            ) {
                postLockOutcome(callback, VaultError.LOCK_PREPARATION_FAILED)
                return
            }
            val current = session
            if (current == null || !current.isOpen) {
                postLockOutcome(callback, null)
                return
            }
            if (prep == null) {
                postLockOutcome(callback, VaultError.LOCK_PREPARATION_FAILED)
                return
            }
            operationState = VaultOperationState.PREPARING_LOCK
            captured = current
            epoch = sessionEpoch
        }
        val lease = object : VaultLockLease {
            override val epoch: Long = epoch
            override fun keyWrapper() = captured.keyWrapper()
            override fun isValid(): Boolean = synchronized(sessionLock) {
                operationState == VaultOperationState.PREPARING_LOCK &&
                    session === captured && sessionEpoch == epoch && captured.isOpen
            }
            override fun isBoundTo(expected: VaultSession): Boolean = synchronized(sessionLock) {
                operationState == VaultOperationState.PREPARING_LOCK &&
                    session === captured && captured === expected &&
                    sessionEpoch == epoch && captured.isOpen
            }
            override fun commitVerifiedFile(commit: () -> Unit): Boolean = synchronized(sessionLock) {
                if (operationState != VaultOperationState.PREPARING_LOCK ||
                    session !== captured || sessionEpoch != epoch || !captured.isOpen
                ) return@synchronized false
                commit()
                true
            }
        }
        val completionClaimed = AtomicBoolean(false)
        val finishPreparation: (Boolean) -> Unit = { prepared ->
            if (completionClaimed.compareAndSet(false, true)) {
                val closed = synchronized(sessionLock) {
                    if (operationState != VaultOperationState.PREPARING_LOCK ||
                        session !== captured || sessionEpoch != epoch
                    ) false
                    else if (prepared && lease.isValid()) {
                        session = null
                        accessBlockedUntilLock = false
                        preserveAccessBlockOnLockFailure = true
                        sessionEpoch++
                        operationState = VaultOperationState.IDLE
                        captured.close()
                        true
                    } else {
                        operationState = VaultOperationState.IDLE
                        false
                    }
                }
                if (closed) notifyLocked()
                postLockOutcome(callback, if (closed) null else VaultError.LOCK_PREPARATION_FAILED)
            }
        }
        try {
            checkNotNull(prep) { "lock preparation unavailable" }.prepareLock(lease, finishPreparation)
        } catch (_: Exception) {
            if (completionClaimed.compareAndSet(false, true)) {
                synchronized(sessionLock) {
                    if (session === captured && sessionEpoch == epoch) operationState = VaultOperationState.IDLE
                }
                postLockOutcome(callback, VaultError.LOCK_PREPARATION_FAILED)
            }
        }
    }

    private fun postLockOutcome(callback: ((VaultOutcome) -> Unit)?, error: VaultError?) {
        if (callback == null) return
        poster(Runnable {
            val state = try { computeState() } catch (_: Exception) {
                VaultState(VaultPhase.FAULT, VaultFault.ENVELOPE_CORRUPT)
            }
            try { callback(VaultOutcome(error, 0L, state)) } catch (_: Exception) { }
            notifyStateListeners()
        })
    }

    // ---------------- العمليات (غير متزامنة) ----------------

    /** يحسب الحالة الحالية فقط. */
    fun refresh(callback: (VaultOutcome) -> Unit) {
        submit(callback) { }
    }

    /**
     * الخطوة الأولى للإعداد: يشترط غياب أي سجل وقفل شاشة آمنًا، ثم يهيّئ مفتاح الجهاز. بعدها على الواجهة
     * طلب مصادقة الجهاز ثم استدعاء [completeSetup] خلال مدة الصلاحية (30 ثانية).
     * مفتاح جهاز يتيم (من إعداد انقطع، ولا سجل يشير إليه) يُستبدل؛ ولا يُمس أي مفتاح إن وُجد سجل.
     */
    fun beginSetup(callback: (VaultOutcome) -> Unit) {
        submit(callback) {
            withPinOperation {
                ensurePinRotationRecovered()
                val state = computeState()

                if (state.phase != VaultPhase.UNINITIALIZED) {
                    throw refusalFor(state, VaultError.ALREADY_INITIALIZED)
                }

                if (!isDeviceSecure()) {
                    throw VaultException(VaultError.NO_SECURE_LOCK_SCREEN, "secure lock screen required")
                }

                if (device.exists()) {
                    device.delete()
                }

                device.create()
            }
        }
    }

    /**
     * يلغي خطوة تجهيز الخزنة قبل كتابة السجل: يحذف مفتاح الجهاز اليتيم فقط عندما تكون الخزنة
     * ما زالت UNINITIALIZED. لا يحذف سجلًا أو غلافًا أو مفتاحًا لخزنة موجودة.
     */
    fun cancelSetup(callback: (VaultOutcome) -> Unit) {
        submit(callback) {
            withPinOperation {
                ensurePinRotationRecovered()
                val current = computeState()
                if (current.phase != VaultPhase.UNINITIALIZED ||
                    VaultPaths.vaultFile(vaultDir).exists() ||
                    store.read() != null
                ) {
                    throw refusalFor(current, VaultError.ALREADY_INITIALIZED)
                }
                if (device.exists()) device.delete()
            }
        }
    }

    /** ينشئ الخزنة (VMK + غلاف الرقم + غلاف الجهاز) ويفتح جلستها. يمسح [pin] في كل المسارات. */
    fun completeSetup(pin: CharArray, callback: (VaultOutcome) -> Unit) {
        submit(callback) {
            try {
                withPinOperation {
                    ensurePinRotationRecovered()
                    val state = computeState()

                    if (state.phase != VaultPhase.UNINITIALIZED) {
                        throw refusalFor(state, VaultError.ALREADY_INITIALIZED)
                    }

                    if (!device.exists()) {
                        throw VaultException(VaultError.KEY_MISSING, "device key not prepared")
                    }

                    val opened = core.setup(pin, device.cipher())

                    installSession(opened)
                    deviceKeyInvalidated = false
                }
            } finally {
                pin.fill('\u0000')
            }
        }
    }

    /** يفتح بالرقم. إن كانت الخزنة مفتوحة أصلًا فلا يعيد فتحها. يمسح [pin]. */
    fun unlock(pin: CharArray, callback: (VaultOutcome) -> Unit) {
        submit(callback) {
            try {
                withPinOperation {
                    ensurePinRotationRecovered()
                    val state = computeState()

                    when (state.phase) {
                        VaultPhase.UNINITIALIZED -> throw VaultException(VaultError.NOT_INITIALIZED, "no vault")
                        VaultPhase.FAULT -> throw refusalFor(state, VaultError.ENVELOPE_CORRUPT)
                        VaultPhase.UNLOCKED -> Unit
                        VaultPhase.LOCKED -> installSession(core.unlockWithPin(pin))
                    }
                }
            } finally {
                pin.fill('\u0000')
            }
        }
    }

    /** تغيير الرقم مع طلب القديم؛ VMK والبيانات لا تتغير. يمسح المصفوفتين. */
    fun changePin(oldPin: CharArray, newPin: CharArray, callback: (VaultOutcome) -> Unit) {
        submit(callback) {
            try {
                withPinOperation {
                    ensurePinRotationRecovered()
                    synchronized(sessionLock) {
                        if (operationState != VaultOperationState.IDLE || resetPinInProgress || pinRotationInProgress) {
                            throw VaultException(VaultError.LOCK_PREPARATION_FAILED, "vault operation already active")
                        }
                        pinRotationInProgress = true
                    }
                    try {
                        val state = computeState()
                        when (state.phase) {
                            VaultPhase.UNINITIALIZED -> throw VaultException(VaultError.NOT_INITIALIZED, "no vault")
                            VaultPhase.FAULT -> throw refusalFor(state, VaultError.ENVELOPE_CORRUPT)
                            VaultPhase.LOCKED, VaultPhase.UNLOCKED -> try {
                                core.changePin(oldPin, newPin, pinRotationCoordinator)
                            } catch (error: Exception) {
                                if (!recoverRotationAfterFailure()) emergencyClose()
                                throw error
                            }
                        }
                    } finally {
                        synchronized(sessionLock) { pinRotationInProgress = false }
                    }
                }
            } finally {
                oldPin.fill('\u0000')
                newPin.fill('\u0000')
            }
        }
    }

    /**
     * إعادة تعيين الرقم بغلاف الجهاز. على الواجهة أن تكون قد نجحت في مصادقة الجهاز قبل لحظات (30 ثانية)،
     * وإلا يعود AUTH_REQUIRED دون تغيير أي شيء. تُعيد إنشاء Pepper/مفتاح التوثيق المفقودين صراحةً (استعادة).
     * تفتح الجلسة عند النجاح. يمسح [newPin].
     */
    fun resetPin(newPin: CharArray, callback: (VaultOutcome) -> Unit) {
        submit(callback) {
            try {
                withPinOperation {
                    ensurePinRotationRecovered()
                    val state = computeState()

                    val allowed = when (state.phase) {
                        VaultPhase.LOCKED, VaultPhase.UNLOCKED -> true
                        VaultPhase.FAULT -> state.fault.recoverableByDeviceReset
                        VaultPhase.UNINITIALIZED -> throw VaultException(VaultError.NOT_INITIALIZED, "no vault")
                    }

                    if (!allowed) {
                        throw refusalFor(state, VaultError.ENVELOPE_CORRUPT)
                    }

                    val resetSession: VaultSession?
                    val resetEpoch: Long
                    synchronized(sessionLock) {
                        if (operationState != VaultOperationState.IDLE || resetPinInProgress || pinRotationInProgress) {
                            throw VaultException(VaultError.LOCK_PREPARATION_FAILED, "vault operation already active")
                        }
                        resetPinInProgress = true
                        pinRotationInProgress = true
                        resetSession = session
                        resetEpoch = sessionEpoch
                    }
                    try {
                        val opened = try {
                            core.resetPin(device.cipher(), newPin, pinRotationCoordinator)
                        } catch (error: Exception) {
                            if (!recoverRotationAfterFailure()) emergencyClose()
                            throw error
                        }
                        val stillCurrent = synchronized(sessionLock) {
                            sessionEpoch == resetEpoch && session === resetSession &&
                                operationState == VaultOperationState.IDLE
                        }
                        if (!stillCurrent) {
                            opened.close()
                            throw VaultException(VaultError.SESSION_CLOSED, "vault changed during device reset")
                        }
                        val sameActiveMaterial = try {
                            resetSession?.takeIf { it.isOpen }?.sameMaterialAs(opened) ?: true
                        } catch (error: Exception) {
                            // قد يُبطل emergencyClose الجلسة القديمة أثناء المقارنة.
                            // لا نترك الجلسة المؤقتة الحاملة لـVMK في الذاكرة عند فشل المقارنة.
                            opened.close()
                            throw error
                        }
                        if (!sameActiveMaterial) {
                            opened.close()
                            val closed = synchronized(sessionLock) {
                                if (sessionEpoch == resetEpoch && session === resetSession) {
                                    session = null
                                    sessionEpoch++
                                    resetSession?.close()
                                    true
                                } else false
                            }
                            if (closed) notifyLocked()
                            throw VaultException(VaultError.CRYPTO_FAILURE, "reset returned a different vault key")
                        }
                        installSession(opened, expectedEpoch = resetEpoch)
                        deviceKeyInvalidated = false
                    } finally {
                        synchronized(sessionLock) {
                            resetPinInProgress = false
                            pinRotationInProgress = false
                        }
                    }
                }
            } finally {
                newPin.fill('\u0000')
            }
        }
    }

    // ---------------- داخلي ----------------

    private fun submit(callback: ((VaultOutcome) -> Unit)?, block: () -> Unit) {
        executor.execute {
            val outcome = try {
                block()
                outcomeOf(null, 0L)
            } catch (e: VaultException) {
                if (e.error == VaultError.KEY_INVALIDATED) {
                    deviceKeyInvalidated = true
                }

                outcomeOf(e.error, e.retryAfterMillis)
            } catch (e: Exception) {
                // فشل غير متوقع: رفض مغلق بلا رسالة قد تحمل أسرارًا.
                outcomeOf(VaultError.CRYPTO_FAILURE, 0L)
            }

            poster(
                Runnable {
                    try { callback?.invoke(outcome) } catch (_: Exception) { }
                    notifyStateListeners()
                }
            )
        }
    }

    private fun outcomeOf(error: VaultError?, retryAfterMillis: Long): VaultOutcome {
        val state = try {
            computeState()
        } catch (e: Exception) {
            closeSession()
            VaultState(VaultPhase.FAULT, VaultFault.ENVELOPE_CORRUPT)
        }

        return VaultOutcome(error, retryAfterMillis, state)
    }

    /** يرفض عملية في مرحلة لا تسمح بها بخطأ يطابق سبب الحالة (لا يُحسب رقمًا خاطئًا). */
    private fun refusalFor(state: VaultState, whenAlreadyPresent: VaultError): VaultException {
        val error = when (state.fault) {
            VaultFault.STORAGE_UNUSABLE -> VaultError.STORE_FAILURE
            VaultFault.PEPPER_MISSING -> VaultError.PEPPER_MISSING
            VaultFault.ATTEMPTS_KEY_MISSING -> VaultError.KEY_MISSING
            VaultFault.ENVELOPE_CORRUPT -> whenAlreadyPresent
            else -> whenAlreadyPresent
        }

        return VaultException(error, "operation refused in phase ${state.phase.name}")
    }

    private fun computeState(): VaultState {
        val files = VaultPaths.inspect(vaultDir)

        if (files.vault == VaultPaths.FileCondition.NOT_A_FILE || files.vault == VaultPaths.FileCondition.UNREADABLE) {
            return fault(VaultFault.STORAGE_UNUSABLE)
        }

        return when (core.status(open = hasOpenSession(), deviceKeyExists = null)) {
            VaultStatus.UNINITIALIZED -> {
                closeSession()
                VaultState(VaultPhase.UNINITIALIZED)
            }

            VaultStatus.PEPPER_MISSING -> fault(VaultFault.PEPPER_MISSING)

            VaultStatus.LOCKED, VaultStatus.UNLOCKED -> {
                if (!attemptsKey.exists()) {
                    fault(VaultFault.ATTEMPTS_KEY_MISSING)
                } else {
                    val advisory = when {
                        !device.exists() -> VaultFault.DEVICE_KEY_MISSING
                        deviceKeyInvalidated -> VaultFault.DEVICE_KEY_INVALIDATED
                        else -> VaultFault.NONE
                    }

                    if (hasOpenSession()) {
                        VaultState(VaultPhase.UNLOCKED, advisory)
                    } else {
                        VaultState(VaultPhase.LOCKED, advisory, retryAfterMillis())
                    }
                }
            }

            else -> fault(VaultFault.ENVELOPE_CORRUPT)
        }
    }

    /** خطأ يمنع الفتح: تُغلق أي جلسة مفتوحة (رفض مغلق). */
    private fun fault(fault: VaultFault): VaultState {
        closeSession()

        return VaultState(VaultPhase.FAULT, fault)
    }

    private fun retryAfterMillis(): Long = try {
        maxOf(0L, guard.snapshot().lockedUntilMillis - clock.nowMillis())
    } catch (e: VaultException) {
        0L
    }

    private fun hasOpenSession(): Boolean = synchronized(sessionLock) { session?.isOpen == true }

    private fun installSession(opened: VaultSession, expectedEpoch: Long? = null) {
        synchronized(sessionLock) {
            if (accessBlockedUntilLock) {
                opened.close()
                throw VaultException(VaultError.SESSION_CLOSED, "vault access blocked until natural lock")
            }
            if (expectedEpoch != null && sessionEpoch != expectedEpoch) {
                opened.close()
                throw VaultException(VaultError.SESSION_CLOSED, "vault epoch changed during open")
            }
            if (operationState != VaultOperationState.IDLE) {
                opened.close()
                throw VaultException(VaultError.LOCK_PREPARATION_FAILED, "vault lock preparation active")
            }
            val old = session
            if (old != null && old !== opened && old.sameMaterialAs(opened)) {
                opened.close()
                return
            }
            if (old != null && old !== opened) old.close()
            session = opened
            sessionEpoch++
        }
    }

    /** إغلاق طارئ بلا انتظار لتحضير المحررات؛ يبطل كل lease وأي اعتماد مؤجل فورًا. */
    fun emergencyClose() {
        val hadSession = synchronized(sessionLock) {
            val old = session
            session = null
            accessBlockedUntilLock = false
            preserveAccessBlockOnLockFailure = true
            sessionEpoch++
            operationState = VaultOperationState.IDLE
            resetPinInProgress = false
            pinRotationInProgress = false
            old?.close()
            old != null
        }
        if (hadSession) notifyLocked()
    }

    private fun notifyStateListeners() {
        stateListeners.forEach { listener ->
            try { listener() } catch (_: Exception) { }
        }
    }

    private fun closeSession() {
        val hadSession = synchronized(sessionLock) {
            val old = session

            session = null
            if (old != null) {
                accessBlockedUntilLock = false
                preserveAccessBlockOnLockFailure = true
                sessionEpoch++
                operationState = VaultOperationState.IDLE
                old.close()
            }

            old != null
        }

        if (hadSession) {
            notifyLocked()
        }
    }

    private fun notifyLocked() {
        for (listener in lockListeners) {
            try {
                listener()
            } catch (e: Exception) {
                // مراقب فاشل لا يمنع بقية المراقبين ولا يترك الجلسة مفتوحة (أُغلقت قبل الإشعار).
            }
        }
    }

    companion object {

        @Volatile
        private var instance: VaultManager? = null

        /** نسخة واحدة لكل العملية. */
        fun get(context: Context): VaultManager {
            val existing = instance

            if (existing != null) {
                return existing
            }

            return synchronized(this) {
                instance ?: create(context.applicationContext).also { instance = it }
            }
        }

        private fun create(app: Context): VaultManager {
            val dir = VaultPaths.dir(app)
            val main = Handler(Looper.getMainLooper())
            val executor = Executors.newSingleThreadExecutor { runnable ->
                val thread = Thread(runnable, "vault-io")
                thread.isDaemon = true
                thread
            }

            return VaultManager(
                dir,
                FileVaultStore(VaultPaths.vaultFile(dir)),
                FileAttemptStorage(VaultPaths.attemptsFile(dir)),
                KeystoreHmacKey.pepper(),
                KeystoreHmacKey.attempts(),
                KeystoreDeviceKeyProvider(),
                { DeviceAuth.isDeviceSecure(app) },
                executor,
                { runnable -> main.post(runnable) }
            )
        }
    }
}
