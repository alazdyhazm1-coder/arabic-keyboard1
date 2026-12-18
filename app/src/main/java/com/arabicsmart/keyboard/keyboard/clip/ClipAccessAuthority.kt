package com.arabicsmart.keyboard.clip

import com.arabicsmart.keyboard.crypto.AesGcm
import com.arabicsmart.keyboard.crypto.CryptoException
import com.arabicsmart.keyboard.crypto.KeyWrapper
import com.arabicsmart.keyboard.vault.KeyPurpose
import com.arabicsmart.keyboard.vault.PurposeKeys
import com.arabicsmart.keyboard.vault.VaultException
import com.arabicsmart.keyboard.vault.VaultSession
import com.arabicsmart.keyboard.vault.purposeKey
import java.io.Closeable
import java.security.SecureRandom
import java.util.concurrent.CopyOnWriteArrayList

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

    fun isValid(): Boolean = validity()

    override fun close() {
        metaKey.fill(0)
        hashKey.fill(0)
        onClose()
    }
}

/**
 * تصريح عملية قصير العمر مربوط بمعرّف المقطع وحالة تخزينه وكائن جلسة الخزنة نفسه.
 * يجب تنفيذ أثر النشر داخل withAccess؛ فلا يكفي فحص الصلاحية عند بداية القراءة.
 */
class ClipAccessLease internal constructor(
    private val authority: ClipAccessAuthority,
    val clipId: Long,
    private val meta: ClipMeta,
    private val session: VaultSession?,
    val expiresAtMillis: Long?,
    val requiresSession: Boolean
) {
    fun <T> withAccess(block: () -> T): T = authority.withAccess(meta, session, block)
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
class ClipAccessAuthority(private val clock: () -> Long) {

    private fun sessionIsOpen(session: VaultSession): Boolean = session.isOpen

    private class Grant(val dek: ByteArray, val expiresAt: Long)

    private val grants = HashMap<Long, Grant>()
    private val revocationListeners = CopyOnWriteArrayList<(Long?) -> Unit>()

    fun addRevocationListener(listener: (Long?) -> Unit) {
        revocationListeners.add(listener)
    }

    fun removeRevocationListener(listener: (Long?) -> Unit) {
        revocationListeners.remove(listener)
    }

    private fun notifyRevoked(clipId: Long?) {
        for (listener in revocationListeners) {
            try {
                listener(clipId)
            } catch (_: Exception) {
                // فشل مراقب واحد لا يمنع إبطال بقية الواجهات.
            }
        }
    }

    @Synchronized
    fun createLease(meta: ClipMeta, session: VaultSession?): ClipAccessLease {
        requireAccess(meta, session)
        val expiry = if (meta.locked) grants[meta.id]?.expiresAt else null
        val requiresSession = !meta.locked && meta.storageState == StorageState.ACTIVE
        return ClipAccessLease(this, meta.id, meta, session, expiry, requiresSession)
    }

    /** يمنح تصريحًا لمقطع واحد (يُنسخ DEK ويُمسح عند السحب/الانتهاء). */
    @Synchronized
    fun grantLocked(clipId: Long, dek: ByteArray, ttlMillis: Long) {
        require(dek.size == AesGcm.KEY_BYTES) { "dek must be 32 bytes" }
        require(ttlMillis > 0L) { "ttl must be positive" }

        revoke(clipId)
        grants[clipId] = Grant(dek.copyOf(), clock() + ttlMillis)
    }

    fun revoke(clipId: Long) {
        val revoked = synchronized(this) {
            grants.remove(clipId)?.also { it.dek.fill(0) } != null
        }
        if (revoked) notifyRevoked(clipId)
    }

    /** يسحب كل التصاريح (القفل العام). */
    fun revokeAll() {
        val revoked = synchronized(this) {
            val hadGrants = grants.isNotEmpty()
            for (grant in grants.values) {
                grant.dek.fill(0)
            }
            grants.clear()
            hadGrants
        }
        if (revoked) notifyRevoked(null)
    }

    /** 0 = لا توجد منحة، 1 = انتهت، 2 = صالحة. يسحب المنتهية ويبلغ مراقبيها. */
    private fun grantStatus(clipId: Long): Int {
        val state = synchronized(this) {
            val grant = grants[clipId] ?: return@synchronized 0
            if (clock() >= grant.expiresAt) {
                grant.dek.fill(0)
                grants.remove(clipId)
                1
            } else {
                2
            }
        }
        if (state == 1) notifyRevoked(clipId)
        return state
    }

    /** هل لمعرّف المقطع تصريح وصول صالح الآن؟ (يسحب المنتهي). */
    fun hasGrant(clipId: Long): Boolean = grantStatus(clipId) == 2

    /**
     * يتحقق دون فتح مفاتيح: ACTIVE غير المقفل يتطلب جلسة خزنة مفتوحة، والمقطع المقفل فرديًا يتطلب
     * تصريحًا صالحًا لمعرّفه. LEGACY غير المقفل يبقى متاحًا وفق سياسة التوافق.
     */
    fun requireAccess(meta: ClipMeta, session: VaultSession? = null) {
        if (meta.storageState != StorageState.LEGACY_PLAINTEXT &&
            meta.storageState != StorageState.ACTIVE
        ) {
            throw ClipAccessDeniedException(
                ClipAccessDeniedException.Reason.NOT_READY,
                "clip storage state is not readable"
            )
        }

        if (meta.locked) {
            when (grantStatus(meta.id)) {
                2 -> Unit
                1 -> throw ClipAccessDeniedException(
                    ClipAccessDeniedException.Reason.GRANT_EXPIRED,
                    "locked clip grant expired"
                )
                else -> throw ClipAccessDeniedException(
                    ClipAccessDeniedException.Reason.NO_GRANT,
                    "locked clip requires access"
                )
            }
            return
        }

        // ACTIVE غير المقفل ما زال محتوى خزنة: لا تكفي حقيقة أنه غير مقفل فرديًا.
        // يجب أن تكون جلسة الخزنة العامة مفتوحة لكل عملية تمس جسمه أو تحذفه.
        if (meta.storageState == StorageState.ACTIVE &&
            (session == null || !sessionIsOpen(session))
        ) {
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
    fun isAllowed(meta: ClipMeta, session: VaultSession? = null): Boolean = when (meta.storageState) {
        StorageState.LEGACY_PLAINTEXT -> !meta.locked || hasGrant(meta.id)
        StorageState.ACTIVE -> if (meta.locked) hasGrant(meta.id) else session?.let(::sessionIsOpen) == true
        StorageState.PENDING -> false
        else -> false
    }

    /** بوابة فتح المفاتيح لمقطع ACTIVE قائم. */
    internal fun openKeys(meta: ClipMeta, session: VaultSession?): ClipKeys {
        if (meta.storageState != StorageState.ACTIVE) {
            throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NOT_ENCRYPTED, "clip is not encrypted")
        }

        return if (meta.locked) lockedKeys(meta.id) else vaultKeys(meta.id, session)
    }

    /** بوابة مفاتيح إنشاء مقطع جديد: غير مقفل (بجلسة) أو مقفل (بـDEK مُسلَّم من مسار مصادقة). */
    internal fun keysForNew(clipId: Long, session: VaultSession?, lockDek: ByteArray?): ClipKeys =
        if (lockDek != null) keysFromDek(clipId, lockDek.copyOf(), { true }) else vaultKeys(clipId, session)

    private fun vaultKeys(clipId: Long, session: VaultSession?): ClipKeys {
        if (session == null || !sessionIsOpen(session)) {
            throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NO_SESSION, "no current open vault session")
        }

        try {
            return ClipKeys(
                clipId,
                session.keyWrapper(),
                session.purposeKey(KeyPurpose.METADATA),
                session.purposeKey(KeyPurpose.CONTENT_HASH),
                { sessionIsOpen(session) },
                {}
            )
        } catch (e: VaultException) {
            throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NO_SESSION, "vault session closed")
        }
    }

    private fun lockedKeys(clipId: Long): ClipKeys {
        val dekCopy = synchronized(this) {
            val grant = grants[clipId]
                ?: throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NO_GRANT, "no access grant")

            if (clock() >= grant.expiresAt) {
                grant.dek.fill(0)
                grants.remove(clipId)

                throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.GRANT_EXPIRED, "grant expired")
            }

            grant.dek.copyOf()
        }

        return keysFromDek(clipId, dekCopy, { hasGrant(clipId) })
    }

    private fun keysFromDek(clipId: Long, dek: ByteArray, validity: () -> Boolean): ClipKeys {
        val wrapper = DekKeyWrapper(dek, validity)

        return ClipKeys(
            clipId,
            wrapper,
            PurposeKeys.derive(dek, KeyPurpose.METADATA),
            PurposeKeys.derive(dek, KeyPurpose.CONTENT_HASH),
            validity,
            { wrapper.wipe() }
        )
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
