package com.arabicsmart.keyboard.clip

import com.arabicsmart.keyboard.crypto.AesGcm
import com.arabicsmart.keyboard.crypto.CryptoException
import com.arabicsmart.keyboard.crypto.KeyWrapper
import com.arabicsmart.keyboard.vault.KeyPurpose
import com.arabicsmart.keyboard.vault.PurposeKeys
import com.arabicsmart.keyboard.vault.VaultException
import com.arabicsmart.keyboard.vault.VaultSession
import com.arabicsmart.keyboard.vault.VaultSessionAccessToken
import com.arabicsmart.keyboard.vault.purposeKey
import java.io.Closeable
import java.math.BigInteger
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicBoolean

/** رفض وصول مركزي. لا يحمل نصًا ولا مفتاحًا. */
class ClipAccessDeniedException(val reason: Reason, message: String? = null) : Exception(message ?: reason.name) {

    enum class Reason {
        /** المقطع ليس بصيغة مشفرة نشطة (لا يُفتح بمفاتيح الخزنة). */
        NOT_ENCRYPTED,

        /** لا جلسة خزنة مفتوحة لمقطع غير مقفل فرديًا. */
        NO_SESSION,

        /** مقطع مقفل فرديًا بلا تصريح وصول له. */
        NO_GRANT,

        /** انتهت مدة تصريح الوصول. */
        GRANT_EXPIRED,

        /** المقطع في حالة انتقال أو حالة تخزين غير قابلة للوصول. */
        NOT_READY
    }
}

/**
 * مفاتيح فتح مقطع واحد بعد نجاح التفويض المركزي. قصيرة العمر: يُغلقها من فتحها (تُمسح مفاتيح الغرض).
 * [isValid] تُفحص عند كل قراءة لاحقة: بعد سحب التصريح أو إغلاق الجلسة تُرفض العمليات.
 */
class ClipKeys internal constructor(
    val clipId: Long,
    internal val wrapper: KeyWrapper,
    internal val metaKey: ByteArray,
    internal val hashKey: ByteArray,
    private val validity: () -> Boolean,
    private val onClose: () -> Unit
) : Closeable {

    private val closed = AtomicBoolean(false)

    fun isValid(): Boolean = !closed.get() && validity()

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            metaKey.fill(0)
            hashKey.fill(0)
            onClose()
        }
    }
}

/** صلاحية عملية مفردة؛ مستقلة عن سجل الأحداث [ClipAction]. */
internal enum class ClipAccessOperation { READ_CONTENT, PUBLISH_TEXT, COPY, PASTE, SHARE, EDIT }

internal interface ClipVaultAccessGuard {
    fun capture(session: VaultSession?): VaultSessionAccessToken
    fun matches(token: VaultSessionAccessToken): Boolean?
    fun <T> withCurrent(token: VaultSessionAccessToken, requireOpenSession: Boolean, block: () -> T): T
}

/** لا تحمل التذكرة مفتاحًا أو نصًا أو مرجعًا إلى VaultSession. */
internal interface ClipAccessTicket {
    val authorityIdentity: Any
    val clipId: Long
    val operation: ClipAccessOperation
    val storageState: Int
    val locked: Boolean
    val vaultToken: VaultSessionAccessToken?
    val grantGeneration: Long?
    val grantExpiresAt: Long?
    val clipGeneration: BigInteger
}

/**
 * البوابة المركزية الوحيدة لصلاحيات المقاطع (D2-A). كل مسار يقرأ جسم مقطع مشفر أو بياناته الوصفية
 * أو يعدّل مقطعًا مقفلًا يمر من هنا، على مستوى المستودع لا الواجهة.
 *
 * - المقطع غير المقفل: يتطلب جلسة خزنة مفتوحة (مفاتيحه من VMK).
 * - المقطع المقفل فرديًا: يتطلب تصريح وصول مخصصًا لمعرّفه، يحمل DEK ذلك المقطع ومدة صلاحية.
 *   VMK وحده لا يكفي. تصريح المقطع A لا يمنح B، ولا يوجد متغير عام «مفتوح».
 * - التصريح يُمنح فقط من مسار المصادقة (الدفعة C) بعد التحقق من الرقم وفك DEK؛ ويُسحب بإغلاق عرض
 *   المقطع أو انتهاء مدته أو [revokeAll] (القفل العام).
 * مسارات الصيانة والخلفية والالتقاط لا تملك أي طريق جانبي: لا تستطيع فتح مفاتيح مقطع مقفل بلا تصريح.
 */
class ClipAccessAuthority internal constructor(
    private val clock: () -> Long,
    private val vaultGuard: ClipVaultAccessGuard?,
    private val storage: ClipStorage?,
    private val metadataLookup: ((Long) -> ClipMeta?)?,
    private val rotationGate: ClipDekRotationGate?
) {
    companion object {
        internal const val DEFAULT_GRANT_TTL_MILLIS = 300_000L
    }

    constructor(clock: () -> Long) : this(clock, null, null, null, null)
    internal constructor(clock: () -> Long, vaultGuard: ClipVaultAccessGuard?) :
        this(clock, vaultGuard, null, null, null)
    internal constructor(clock: () -> Long, vaultGuard: ClipVaultAccessGuard?, storage: ClipStorage) :
        this(clock, vaultGuard, storage, storage::get, null)
    /** توافق مع مسار الاختبارات/الاستدعاءات الداخلية الذي يمرر metadataLookup صراحةً. */
    internal constructor(
        clock: () -> Long,
        vaultGuard: ClipVaultAccessGuard?,
        storage: ClipStorage?,
        metadataLookup: ((Long) -> ClipMeta?)?
    ) : this(clock, vaultGuard, storage, metadataLookup, null)
    internal constructor(clock: () -> Long, vaultGuard: ClipVaultAccessGuard?, metadataLookup: (Long) -> ClipMeta?) :
        this(clock, vaultGuard, null, metadataLookup, null)

    /** Grant lifetime is bound to the VaultManager epoch at issuance. */
    private class Grant(
        val dek: ByteArray,
        val expiresAt: Long,
        val generation: Long,
        val vaultToken: VaultSessionAccessToken?
    )
    private class IssuedTicket(
        override val authorityIdentity: Any,
        override val clipId: Long,
        override val operation: ClipAccessOperation,
        override val storageState: Int,
        override val locked: Boolean,
        override val vaultToken: VaultSessionAccessToken?,
        override val grantGeneration: Long?,
        override val grantExpiresAt: Long?,
        override val clipGeneration: BigInteger
    ) : ClipAccessTicket

    private class UnlockTicket(
        override val authorityIdentity: Any,
        override val clipId: Long,
        override val vaultToken: VaultSessionAccessToken,
        override val clipGeneration: BigInteger
    ) : ClipUnlockTicket

    private val identity = Any()
    private var nextGrantGeneration = 0L
    private val grants = HashMap<Long, Grant>()
    /** كل المفاتيح الصادرة؛ يحتفظ activeKeys بمفاتيح VMK وDEK لإبطالها جميعًا عند القفل العام. */
    private val activeKeys = LinkedHashSet<ClipKeys>()
    /** مفاتيح ClipKeys المشتقة من كل إصدار منحة، كي لا يمس إبطال صف غير مقفل مفاتيح VMK. */
    private val grantKeys = HashMap<Long, LinkedHashSet<ClipKeys>>()
    // Never remove an ID's generation: deletion followed by ID reuse must not revive an old ticket.
    private val clipGenerations = HashMap<Long, BigInteger>()

    private fun generationOf(id: Long): BigInteger = clipGenerations[id] ?: BigInteger.ZERO

    private fun revokeLocked(clipId: Long) {
        val grant = grants.remove(clipId) ?: return
        grant.dek.fill(0)
        val issued = grantKeys.remove(grant.generation)?.toList() ?: emptyList()
        issued.forEach { it.close() }
    }

    /** يغلق المفاتيح قبل تحرير قفل السلطة؛ لا تبقى نسخ DEK الصادرة قابلة للاستعمال. */
    private fun trackedKeys(
        clipId: Long,
        wrapper: KeyWrapper,
        metaKey: ByteArray,
        hashKey: ByteArray,
        validity: () -> Boolean,
        onClose: () -> Unit = {},
        grantGeneration: Long? = null
    ): ClipKeys {
        lateinit var keys: ClipKeys
        keys = ClipKeys(clipId, wrapper, metaKey, hashKey, validity) {
            try {
                onClose()
            } finally {
                synchronized(this) {
                    activeKeys.remove(keys)
                    grantGeneration?.let { generation ->
                        grantKeys[generation]?.let { issued ->
                            issued.remove(keys)
                            if (issued.isEmpty()) grantKeys.remove(generation)
                        }
                    }
                }
            }
        }
        synchronized(this) {
            activeKeys.add(keys)
            grantGeneration?.let { generation ->
                grantKeys.getOrPut(generation) { LinkedHashSet() }.add(keys)
            }
        }
        return keys
    }

    /**
     * Single authority boundary for short metadata transactions. The storage transaction commits
     * first; only then are changed IDs advanced and grants revoked, all before this monitor is released.
     * A thrown/failed transaction never advances a generation.
     */
    internal fun <T> withStorageMutation(block: (markChanged: (Long) -> Unit) -> T): T {
        val db = storage ?: throw IllegalStateException("ClipAccessAuthority has no ClipStorage")
        return synchronized(this) {
            if (rotationGate?.isBlocked() == true) {
                throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NOT_READY, "clip DEK rotation is unresolved")
            }
            val changed = LinkedHashSet<Long>()
            val result = db.inTransaction { block { id -> changed.add(id) } }
            for (id in changed) {
                clipGenerations[id] = generationOf(id).add(BigInteger.ONE)
                revokeLocked(id)
            }
            result
        }
    }

    /** إصدار سياق فتح لمقطع مؤهل قبل إثبات PIN، تحت قفل السلطة نفسه. */
    internal fun issueUnlockContext(clipId: Long, session: VaultSession?): ClipUnlockContext? =
        synchronized(this) {
            if (rotationGate?.isBlocked() == true) {
                throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NOT_READY)
            }
            val meta = metadataLookup?.invoke(clipId) ?: return@synchronized null
            if (meta.storageState != StorageState.ACTIVE ||
                meta.pendingKind != PendingKind.NONE ||
                meta.formatVersion != BodyFormat.ENCRYPTED_V1 ||
                !meta.locked
            ) return@synchronized null

            val expected = session
                ?: throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NO_SESSION)
            if (!expected.isOpen) {
                throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NO_SESSION)
            }
            val token = try {
                (vaultGuard ?: throw ClipAccessDeniedException(
                    ClipAccessDeniedException.Reason.NO_SESSION
                )).capture(expected)
            } catch (error: ClipAccessDeniedException) {
                throw error
            } catch (error: VaultException) {
                throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NO_SESSION)
            }
            ClipUnlockContext(UnlockTicket(identity, meta.id, token, generationOf(meta.id)))
        }

    /** اعتماد المنحة باستخدام حصري لرمز الجلسة الملتقط قبل PIN. */
    internal fun grantLocked(context: ClipUnlockContext, clipId: Long, dek: ByteArray) {
        require(dek.size == AesGcm.KEY_BYTES) { "dek must be 32 bytes" }
        context.consume { opaque ->
            val ticket = opaque as? UnlockTicket
                ?: throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NOT_READY)
            synchronized(this) {
                if (ticket.authorityIdentity !== identity || ticket.clipId != clipId ||
                    ticket.clipGeneration != generationOf(clipId)
                ) throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NOT_READY)

                if (rotationGate?.isBlocked() == true) {
                    throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NOT_READY)
                }
                val meta = metadataLookup?.invoke(clipId)
                    ?: throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NOT_READY)
                if (meta.storageState != StorageState.ACTIVE ||
                    meta.pendingKind != PendingKind.NONE ||
                    meta.formatVersion != BodyFormat.ENCRYPTED_V1 ||
                    !meta.locked
                ) throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NOT_READY)

                (vaultGuard ?: throw ClipAccessDeniedException(
                    ClipAccessDeniedException.Reason.NO_SESSION
                )).withCurrent(ticket.vaultToken, requireOpenSession = true) {
                    if (ticket.clipGeneration != generationOf(clipId) ||
                        rotationGate?.isBlocked() == true
                    ) throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NOT_READY)

                    val current = metadataLookup?.invoke(clipId)
                        ?: throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NOT_READY)
                    if (current.storageState != StorageState.ACTIVE ||
                        current.pendingKind != PendingKind.NONE ||
                        current.formatVersion != BodyFormat.ENCRYPTED_V1 ||
                        !current.locked
                    ) throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NOT_READY)

                    val expiresAt = Math.addExact(clock(), DEFAULT_GRANT_TTL_MILLIS)
                    val generation = Math.addExact(nextGrantGeneration, 1L)
                    // إغلاق مفاتيح الجيل السابق يسبق تثبيت نسخة DEK الجديدة.
                    revokeLocked(clipId)
                    nextGrantGeneration = generation
                    grants[clipId] = Grant(dek.copyOf(), expiresAt, generation, ticket.vaultToken)
                }
            }
        }
    }

    @Synchronized
    fun revoke(clipId: Long) {
        revokeLocked(clipId)
    }

    /** يسحب كل التصاريح (القفل العام). */
    @Synchronized
    fun revokeAll() {
        for (grant in grants.values) grant.dek.fill(0)
        grants.clear()
        val issued = activeKeys.toList()
        for (keys in issued) keys.close()
        activeKeys.clear()
        grantKeys.clear()
    }

    private fun sameVaultGeneration(
        left: VaultSessionAccessToken?,
        right: VaultSessionAccessToken?
    ): Boolean = left != null && right != null &&
        left.epoch == right.epoch && left.sessionIdentity === right.sessionIdentity

    /** يعيد المنحة الحالية فقط؛ وعند now >= expiresAt يمسحها ويرفضها. */
    private fun currentGrant(clipId: Long): Grant? {
        val grant = grants[clipId] ?: return null
        if (clock() >= grant.expiresAt) {
            revokeLocked(clipId)
            return null
        }
        val token = grant.vaultToken
        if (token != null) {
            when (vaultGuard?.matches(token)) {
                true -> Unit
                false -> {
                    revokeLocked(clipId)
                    return null
                }
                null -> return null // PREPARING_LOCK: منع مؤقت دون إتلاف المنحة إذا فشل التحضير.
            }
        }
        return grant
    }

    @Synchronized
    fun hasGrant(clipId: Long): Boolean =
        rotationGate?.isBlocked() != true && currentGrant(clipId) != null

    /**
     * يعيد موعد الانتهاء المطلق للمنحة الحية لهذا المعرّف فقط.
     * يستخدم currentGrant ساعة السلطة نفسها، فلا يصدر تصريحًا ولا يمدد المهلة.
     */
    @Synchronized
    internal fun temporaryGrantExpiresAt(clipId: Long): Long? {
        if (rotationGate?.isBlocked() == true) return null
        val meta = metadataLookup?.invoke(clipId) ?: return null
        if (meta.storageState != StorageState.ACTIVE ||
            meta.pendingKind != PendingKind.NONE ||
            meta.formatVersion != BodyFormat.ENCRYPTED_V1 ||
            !meta.locked
        ) return null
        return currentGrant(clipId)?.expiresAt
    }

    /** إصدار تذكرة بعد التفويض الأولي وربطها بجيل الخزنة أو إصدار المنحة. */
    /** Issue from the current row read while holding the same monitor used by mutations/effects. */
    @Synchronized
    internal fun issueTicket(
        clipId: Long,
        operation: ClipAccessOperation,
        session: VaultSession? = null
    ): ClipAccessTicket? {
        val meta = metadataLookup?.invoke(clipId) ?: return null
        requireAccess(meta, session)
        val grant = if (meta.locked) {
            currentGrant(meta.id)
                ?: throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NO_GRANT)
        } else null

        val token = if (meta.storageState == StorageState.ACTIVE || meta.locked) {
            try {
                val current = (vaultGuard ?: throw ClipAccessDeniedException(
                    ClipAccessDeniedException.Reason.NO_SESSION,
                    "vault access guard is unavailable"
                )).capture(session)
                if (meta.locked && !sameVaultGeneration(grant?.vaultToken, current)) {
                    throw ClipAccessDeniedException(
                        ClipAccessDeniedException.Reason.NO_GRANT,
                        "grant belongs to a previous vault generation"
                    )
                }
                current
            } catch (error: ClipAccessDeniedException) {
                throw error
            } catch (error: VaultException) {
                throw ClipAccessDeniedException(
                    ClipAccessDeniedException.Reason.NO_SESSION,
                    "vault session is no longer current"
                )
            }
        } else null

        return IssuedTicket(
            identity, meta.id, operation, meta.storageState, meta.locked,
            token, grant?.generation, grant?.expiresAt, generationOf(meta.id)
        )
    }

    /**
     * حد ذري للتحقق والأثر القصير. ترتيب الأقفال: authority -> VaultManager.sessionLock -> VaultSession.
     * يستدعي VaultManager مستمعي القفل بعد تحرير sessionLock؛ لذلك لا يوجد مسار manager -> authority متداخل.
     * يجب ألا ينتظر block عملية IO أو callback أو خيطًا آخر.
     */
    /**
     * Atomic validation against the in-memory per-ID generation. No SQLite/IO is performed here,
     * so short publication/clipboard effects may safely run on the caller thread.
     */
    internal fun <T> withAuthorizedEffect(
        ticket: ClipAccessTicket,
        clipId: Long,
        operation: ClipAccessOperation,
        block: () -> T
    ): T = synchronized(this) {
        val issued = ticket as? IssuedTicket
            ?: throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NOT_READY)
        if (issued.locked && rotationGate?.isBlocked() == true) {
            throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NOT_READY, "clip DEK rotation is unresolved")
        }
        if (issued.authorityIdentity !== identity ||
            issued.clipId != clipId ||
            issued.operation != operation ||
            issued.clipGeneration != generationOf(clipId)
        ) throw ClipAccessDeniedException(
            ClipAccessDeniedException.Reason.NOT_READY,
            "access ticket was revoked by a clip state/content change"
        )

        if (issued.locked) {
            val grant = currentGrant(clipId)
                ?: throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NO_GRANT)
            if (grant.generation != issued.grantGeneration ||
                grant.expiresAt != issued.grantExpiresAt ||
                !sameVaultGeneration(issued.vaultToken, grant.vaultToken)
            ) throw ClipAccessDeniedException(
                ClipAccessDeniedException.Reason.NO_GRANT,
                "access grant was revoked or replaced"
            )
            val token = issued.vaultToken
                ?: throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NO_SESSION)
            (vaultGuard ?: throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NO_SESSION))
                .withCurrent(token, requireOpenSession = false) {
                    val current = currentGrant(clipId)
                        ?: throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.GRANT_EXPIRED)
                    if (current.generation != issued.grantGeneration ||
                        current.expiresAt != issued.grantExpiresAt ||
                        !sameVaultGeneration(issued.vaultToken, current.vaultToken)
                    ) throw ClipAccessDeniedException(
                        ClipAccessDeniedException.Reason.NO_GRANT,
                        "access grant was revoked or replaced"
                    )
                    block()
                }
        } else if (issued.storageState == StorageState.ACTIVE) {
            val token = issued.vaultToken
                ?: throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NO_SESSION)
            (vaultGuard ?: throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NO_SESSION))
                .withCurrent(token, requireOpenSession = true, block = block)
        } else if (issued.storageState == StorageState.LEGACY_PLAINTEXT) {
            block()
        } else {
            throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NOT_READY)
        }
    }
    /**
     * يتحقق دون فتح مفاتيح: ACTIVE غير المقفل يتطلب جلسة خزنة مفتوحة، والمقطع المقفل فرديًا يتطلب
     * تصريحًا صالحًا لمعرّفه. LEGACY غير المقفل يبقى متاحًا وفق سياسة التوافق.
     */
    fun requireAccess(meta: ClipMeta, session: VaultSession? = null) {
        if (meta.locked && rotationGate?.isBlocked() == true) {
            throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NOT_READY, "clip DEK rotation is unresolved")
        }
        if (meta.storageState != StorageState.LEGACY_PLAINTEXT &&
            meta.storageState != StorageState.ACTIVE
        ) {
            throw ClipAccessDeniedException(
                ClipAccessDeniedException.Reason.NOT_READY,
                "clip storage state is not readable"
            )
        }

        if (meta.locked) {
            if (!hasGrant(meta.id)) {
                throw ClipAccessDeniedException(
                    ClipAccessDeniedException.Reason.NO_GRANT,
                    "locked clip requires access"
                )
            }

            return
        }

        // ACTIVE غير المقفل ما زال محتوى خزنة: لا تكفي حقيقة أنه غير مقفل فرديًا.
        // يجب أن تكون جلسة الخزنة العامة مفتوحة لكل عملية تمس جسمه أو تحذفه.
        if (meta.storageState == StorageState.ACTIVE && (session == null || !session.isOpen)) {
            throw ClipAccessDeniedException(
                ClipAccessDeniedException.Reason.NO_SESSION,
                "active clip requires an open vault session"
            )
        }
    }

    /**
     * يثبت التفويض طوال عملية اعتماد حساسة (مثل حذف سجل أو تبديل جسم مشفر).
     * جلسة VMK لا تُغلق في منتصف المعاملة، والتصريح الفردي لا يُسحب حتى تنتهي العملية.
     */
    fun <T> withAccess(meta: ClipMeta, session: VaultSession?, block: () -> T): T =
        withAccess(listOf(meta), session, block)

    fun <T> withAccess(metas: Collection<ClipMeta>, session: VaultSession?, block: () -> T): T =
        synchronized(this) {
            metas.forEach { requireAccess(it, session) }

            if (metas.any { !it.locked && it.storageState == StorageState.ACTIVE }) {
                try {
                    val current = session
                        ?: throw ClipAccessDeniedException(
                            ClipAccessDeniedException.Reason.NO_SESSION,
                            "active clip requires an open vault session"
                        )
                    current.withOpen(block)
                } catch (e: VaultException) {
                    throw ClipAccessDeniedException(
                        ClipAccessDeniedException.Reason.NO_SESSION,
                        "vault session closed"
                    )
                }
            } else {
                block()
            }
        }

    /** تحقق لا يرمي: هل يُسمح بالعملية على [meta] الآن؟ */
    fun isAllowed(meta: ClipMeta, session: VaultSession? = null): Boolean {
        if (meta.locked && rotationGate?.isBlocked() == true) return false
        return when (meta.storageState) {
            StorageState.LEGACY_PLAINTEXT -> !meta.locked || hasGrant(meta.id)
            StorageState.ACTIVE -> if (meta.locked) hasGrant(meta.id) else session?.isOpen == true
            StorageState.PENDING -> false
            else -> false
        }
    }

    /** بوابة فتح المفاتيح لمقطع ACTIVE قائم. */
    internal fun openKeys(meta: ClipMeta, session: VaultSession?): ClipKeys {
        if (meta.locked && rotationGate?.isBlocked() == true) {
            throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NOT_READY, "clip DEK rotation is unresolved")
        }
        if (meta.storageState != StorageState.ACTIVE) {
            throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NOT_ENCRYPTED, "clip is not encrypted")
        }

        return if (meta.locked) lockedKeys(meta.id) else vaultKeys(meta.id, session)
    }

    /** بوابة مفاتيح إنشاء مقطع جديد: غير مقفل (بجلسة) أو مقفل (بـDEK مُسلَّم من مسار مصادقة). */
    internal fun keysForNew(clipId: Long, session: VaultSession?, lockDek: ByteArray?): ClipKeys {
        if (lockDek == null) return vaultKeys(clipId, session)
        return synchronized(this) {
            if (rotationGate?.isBlocked() == true) {
                throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NOT_READY, "clip DEK rotation is unresolved")
            }
            keysFromDek(clipId, lockDek.copyOf(), { true })
        }
    }

    private fun vaultKeys(clipId: Long, session: VaultSession?): ClipKeys {
        if (session == null || !session.isOpen) {
            throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NO_SESSION, "no open vault session")
        }

        try {
            return trackedKeys(
                clipId,
                session.keyWrapper(),
                session.purposeKey(KeyPurpose.METADATA),
                session.purposeKey(KeyPurpose.CONTENT_HASH),
                { session.isOpen }
            )
        } catch (e: VaultException) {
            throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NO_SESSION, "vault session closed")
        }
    }

    private fun lockedKeys(clipId: Long): ClipKeys = synchronized(this) {
        if (rotationGate?.isBlocked() == true) {
            throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NOT_READY, "clip DEK rotation is unresolved")
        }
        val grant = currentGrant(clipId)
            ?: throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.GRANT_EXPIRED, "grant missing or expired")
        keysFromDek(clipId, grant.dek.copyOf(), { hasGrant(clipId) }, grant.generation)
    }

    private fun keysFromDek(
        clipId: Long,
        dek: ByteArray,
        validity: () -> Boolean,
        grantGeneration: Long? = null
    ): ClipKeys {
        val wrapper = DekKeyWrapper(dek, validity)
        return try {
            val metaKey = PurposeKeys.derive(dek, KeyPurpose.METADATA)
            val hashKey = try {
                PurposeKeys.derive(dek, KeyPurpose.CONTENT_HASH)
            } catch (error: Exception) {
                metaKey.fill(0)
                throw error
            }
            trackedKeys(
                clipId,
                wrapper,
                metaKey,
                hashKey,
                validity,
                { wrapper.wipe() },
                grantGeneration
            )
        } catch (error: Exception) {
            wrapper.wipe()
            dek.fill(0)
            throw error
        }
    }
}

/** مغلِّف مفاتيح ملفات بمفتاح DEK المقطع (لا VMK). يرفض الاستعمال إن لم يعد التصريح صالحًا. */
private class DekKeyWrapper(
    private var dek: ByteArray?,
    private val validity: () -> Boolean,
    private val random: SecureRandom = SecureRandom()
) : KeyWrapper {

    @Synchronized
    fun wipe() {
        dek?.fill(0)
        dek = null
    }

    @Synchronized
    private fun key(): ByteArray {
        val k = dek

        if (k == null || !validity()) {
            throw CryptoException("access revoked")
        }

        return k
    }

    override fun wrap(fileKey: ByteArray, aad: ByteArray): ByteArray {
        require(fileKey.size == AesGcm.KEY_BYTES) { "file key must be 32 bytes" }

        val nonce = ByteArray(AesGcm.NONCE_BYTES)
        random.nextBytes(nonce)

        return nonce + AesGcm.seal(key(), nonce, aad, fileKey, 0, fileKey.size)
    }

    override fun unwrap(wrapped: ByteArray, aad: ByteArray): ByteArray {
        if (wrapped.size != KeyWrapper.WRAPPED_BYTES) {
            throw CryptoException("invalid wrapped key")
        }

        val nonce = wrapped.copyOfRange(0, AesGcm.NONCE_BYTES)

        return AesGcm.open(key(), nonce, aad, wrapped, AesGcm.NONCE_BYTES, wrapped.size - AesGcm.NONCE_BYTES)
    }
}
