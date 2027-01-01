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

/** رفض وصول مركزي؛ لا يحمل نصًا أو مفتاحًا. */
class ClipAccessDeniedException(val reason: Reason, message: String? = null) : Exception(message ?: reason.name) {
    enum class Reason {
        NOT_ENCRYPTED,
        NO_SESSION,
        NO_GRANT,
        NOT_READY
    }
}

/** مفاتيح مشتقة لعملية واحدة؛ تُمسح عند إغلاقها أو سحب الجلسة العامة. */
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

internal enum class ClipAccessOperation { READ_CONTENT, PUBLISH_TEXT, COPY, PASTE, SHARE, EDIT }

internal interface ClipVaultAccessGuard {
    fun capture(session: VaultSession?): VaultSessionAccessToken
    fun matches(token: VaultSessionAccessToken): Boolean?
    fun <T> withCurrent(token: VaultSessionAccessToken, requireOpenSession: Boolean, block: () -> T): T
}

internal interface ClipAccessTicket {
    val authorityIdentity: Any
    val clipId: Long
    val operation: ClipAccessOperation
    val storageState: Int
    val locked: Boolean
    val vaultToken: VaultSessionAccessToken?
    val clipGeneration: BigInteger
}

class ClipAccessAuthority internal constructor(
    private val clock: () -> Long,
    private val vaultGuard: ClipVaultAccessGuard?,
    private val storage: ClipStorage?,
    private val metadataLookup: ((Long) -> ClipMeta?)?,
    private val rotationGate: ClipDekRotationGate?
) {
    constructor(clock: () -> Long) : this(clock, null, null, null, null)
    internal constructor(clock: () -> Long, vaultGuard: ClipVaultAccessGuard?) :
        this(clock, vaultGuard, null, null, null)
    internal constructor(clock: () -> Long, vaultGuard: ClipVaultAccessGuard?, storage: ClipStorage) :
        this(clock, vaultGuard, storage, storage::get, null)
    internal constructor(
        clock: () -> Long,
        vaultGuard: ClipVaultAccessGuard?,
        storage: ClipStorage?,
        metadataLookup: ((Long) -> ClipMeta?)?
    ) : this(clock, vaultGuard, storage, metadataLookup, null)
    internal constructor(clock: () -> Long, vaultGuard: ClipVaultAccessGuard?, metadataLookup: (Long) -> ClipMeta?) :
        this(clock, vaultGuard, null, metadataLookup, null)

    private class IssuedTicket(
        override val authorityIdentity: Any,
        override val clipId: Long,
        override val operation: ClipAccessOperation,
        override val storageState: Int,
        override val locked: Boolean,
        override val vaultToken: VaultSessionAccessToken?,
        override val clipGeneration: BigInteger
    ) : ClipAccessTicket

    private class UnlockTicket(
        override val authorityIdentity: Any,
        override val clipId: Long,
        override val vaultToken: VaultSessionAccessToken,
        override val clipGeneration: BigInteger
    ) : ClipUnlockTicket

    private val identity = Any()
    private val activeKeys = LinkedHashSet<ClipKeys>()
    // Never remove an ID's generation: deletion followed by ID reuse must not revive an old ticket.
    private val clipGenerations = HashMap<Long, BigInteger>()
    private fun generationOf(id: Long): BigInteger = clipGenerations[id] ?: BigInteger.ZERO

    private fun trackedKeys(
        clipId: Long,
        wrapper: KeyWrapper,
        metaKey: ByteArray,
        hashKey: ByteArray,
        validity: () -> Boolean,
        onClose: () -> Unit = {}
    ): ClipKeys {
        lateinit var keys: ClipKeys
        keys = ClipKeys(clipId, wrapper, metaKey, hashKey, validity) {
            try {
                onClose()
            } finally {
                synchronized(this) { activeKeys.remove(keys) }
            }
        }
        synchronized(this) { activeKeys.add(keys) }
        return keys
    }

    /** معاملة تغيير صفوف واحدة؛ لا تتقدم الأجيال إلا بعد نجاح الالتزام. */
    internal fun <T> withStorageMutation(block: (markChanged: (Long) -> Unit) -> T): T =
        withStorageMutationInternal(revokeChangedKeys = false, block)

    /** قفل/فتح فردي: إبطال المفاتيح المفتوحة داخل الحد المتزامن نفسه بعد اعتماد المعاملة. */
    internal fun <T> withStorageMutationAndRevoke(block: (markChanged: (Long) -> Unit) -> T): T =
        withStorageMutationInternal(revokeChangedKeys = true, block)

    private fun <T> withStorageMutationInternal(
        revokeChangedKeys: Boolean,
        block: (markChanged: (Long) -> Unit) -> T
    ): T {
        val db = storage ?: throw IllegalStateException("ClipAccessAuthority has no ClipStorage")
        return synchronized(this) {
            if (rotationGate?.isBlocked() == true) {
                throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NOT_READY, "clip DEK rotation is unresolved")
            }
            val changed = LinkedHashSet<Long>()
            val result = db.inTransaction { block { id -> changed.add(id) } }
            for (id in changed) {
                clipGenerations[id] = generationOf(id).add(BigInteger.ONE)
                if (revokeChangedKeys) revokeLocked(id)
            }
            result
        }
    }

    private fun revokeLocked(clipId: Long) {
        activeKeys.filter { it.clipId == clipId }.toList().forEach { it.close() }
    }

    @Synchronized
    fun revoke(clipId: Long) = revokeLocked(clipId)

    /** إبطال كل مفاتيح العمليات عند قفل الخزنة العامة. */
    @Synchronized
    fun revokeAll() {
        activeKeys.toList().forEach { it.close() }
        activeKeys.clear()
    }

    /** إصدار تذكرة فتح بعد التحقق من أن الصف ACTIVE ومقفل، وقبل اختبار PIN. */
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
            val token = captureCurrent(expected)
            ClipUnlockContext(UnlockTicket(identity, meta.id, token, generationOf(meta.id)))
        }

    /**
     * حد اعتماد PIN النهائي: يستهلك السياق مرة واحدة، ويعيد التحقق من هوية الجلسة والصف والجيل
     * عند لحظة تبديل SQLite. يُستخدم حول المعاملة القصيرة فقط، لا حول فك الجسم/إعادة تشفيره.
     */
    internal fun <T> withUnlockEffect(
        context: ClipUnlockContext,
        clipId: Long,
        session: VaultSession,
        block: () -> T
    ): T = context.consume { opaque ->
        val ticket = opaque as? UnlockTicket
            ?: throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NOT_READY)
        synchronized(this) {
            if (ticket.authorityIdentity !== identity ||
                ticket.clipId != clipId ||
                ticket.clipGeneration != generationOf(clipId) ||
                rotationGate?.isBlocked() == true
            ) throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NOT_READY)
            val current = metadataLookup?.invoke(clipId)
                ?: throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NOT_READY)
            requireLockedActive(current)
            val guard = vaultGuard ?: throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NO_SESSION)
            guard.withCurrent(ticket.vaultToken, requireOpenSession = true) {
                if (ticket.clipGeneration != generationOf(clipId) || !session.isOpen) {
                    throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NOT_READY)
                }
                val latest = metadataLookup?.invoke(clipId)
                    ?: throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NOT_READY)
                requireLockedActive(latest)
                block()
            }
        }
    }

    private fun requireLockedActive(meta: ClipMeta) {
        if (meta.storageState != StorageState.ACTIVE ||
            meta.pendingKind != PendingKind.NONE ||
            meta.formatVersion != BodyFormat.ENCRYPTED_V1 ||
            !meta.locked
        ) throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NOT_READY)
    }

    /** يتحقق من أن الجلسة نفسها ما زالت الجلسة الحالية قبل فك إسقاط المعاينة. */
    internal fun <T> withCurrentSession(session: VaultSession, block: () -> T): T =
        synchronized(this) {
            val token = captureCurrent(session)
            (vaultGuard ?: throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NO_SESSION))
                .withCurrent(token, requireOpenSession = true, block = block)
        }

    /** مسار metadata-only محصور بصف ACTIVE مقفل؛ لا يفتح DEK ولا الجسم. */
    internal fun <T> withLockedMetadataAccess(
        clipId: Long,
        session: VaultSession?,
        block: () -> T
    ): T = synchronized(this) {
        if (rotationGate?.isBlocked() == true) {
            throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NOT_READY)
        }
        val expected = session ?: throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NO_SESSION)
        val token = captureCurrent(expected)
        val guard = vaultGuard ?: throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NO_SESSION)
        guard.withCurrent(token, requireOpenSession = true) {
            val current = metadataLookup?.invoke(clipId)
                ?: throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NOT_READY)
            requireLockedActive(current)
            block()
        }
    }

    private fun captureCurrent(session: VaultSession): VaultSessionAccessToken = try {
        if (!session.isOpen) throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NO_SESSION)
        (vaultGuard ?: throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NO_SESSION)).capture(session)
    } catch (error: ClipAccessDeniedException) {
        throw error
    } catch (error: VaultException) {
        throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NO_SESSION, "vault session is no longer current")
    }

    /** Issue a ticket only for an ordinary, unlocked row. */
    @Synchronized
    internal fun issueTicket(
        clipId: Long,
        operation: ClipAccessOperation,
        session: VaultSession? = null
    ): ClipAccessTicket? {
        val meta = metadataLookup?.invoke(clipId) ?: return null
        requireAccess(meta, session)
        val token = if (meta.storageState == StorageState.ACTIVE ||
            (meta.storageState == StorageState.LEGACY_PLAINTEXT && session != null)
        ) {
            captureCurrent(session ?: throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NO_SESSION))
        } else null
        return IssuedTicket(identity, meta.id, operation, meta.storageState, meta.locked, token, generationOf(meta.id))
    }

    /** التحقق الذري من تذكرة العملية قبل نشر أثر قصير. */
    internal fun <T> withAuthorizedEffect(
        ticket: ClipAccessTicket,
        clipId: Long,
        operation: ClipAccessOperation,
        block: () -> T
    ): T = synchronized(this) {
        val issued = ticket as? IssuedTicket
            ?: throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NOT_READY)
        if (issued.authorityIdentity !== identity ||
            issued.clipId != clipId ||
            issued.operation != operation ||
            issued.locked ||
            issued.clipGeneration != generationOf(clipId)
        ) throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NOT_READY, "access ticket was revoked")
        when (issued.storageState) {
            StorageState.ACTIVE -> {
                val token = issued.vaultToken
                    ?: throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NO_SESSION)
                (vaultGuard ?: throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NO_SESSION))
                    .withCurrent(token, requireOpenSession = true, block = block)
            }
            StorageState.LEGACY_PLAINTEXT -> {
                val token = issued.vaultToken
                if (token == null) {
                    block() // Unbound legacy tickets are retained only for the pre-vault path.
                } else {
                    (vaultGuard ?: throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NO_SESSION))
                        .withCurrent(token, requireOpenSession = true, block = block)
                }
            }
            else -> throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NOT_READY)
        }
    }

    /** يتحقق دون فتح مفاتيح؛ لا يسمح أبدًا بعملية جسم عادية على مقطع locked. */
    fun requireAccess(meta: ClipMeta, session: VaultSession? = null) {
        when (meta.storageState) {
            StorageState.ACTIVE -> {
                captureCurrent(session ?: throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NO_SESSION))
                if (meta.locked) {
                    throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NO_GRANT, "locked clip requires PIN unlock")
                }
            }
            StorageState.LEGACY_PLAINTEXT -> {
                if (meta.locked) {
                    throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NO_GRANT, "locked legacy clip is unavailable")
                }
                if (session != null) captureCurrent(session)
            }
            else -> throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NOT_READY)
        }
    }

    /** يبقي الجلسة الحالية سارية حتى انتهاء المعاملة القصيرة. */
    fun <T> withAccess(meta: ClipMeta, session: VaultSession?, block: () -> T): T =
        withAccess(listOf(meta), session, block)

    fun <T> withAccess(metas: Collection<ClipMeta>, session: VaultSession?, block: () -> T): T =
        synchronized(this) {
            metas.forEach { requireAccess(it, session) }
            if (metas.any { it.storageState == StorageState.ACTIVE } ||
                (session != null && metas.any { it.storageState == StorageState.LEGACY_PLAINTEXT })
            ) {
                val current = session ?: throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NO_SESSION)
                val token = captureCurrent(current)
                (vaultGuard ?: throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NO_SESSION))
                    .withCurrent(token, requireOpenSession = true, block = block)
            } else block()
        }

    /** تحقق لا يرمي؛ المقاطع المقفلة ممنوعة دائمًا من عمليات الجسم العامة. */
    fun isAllowed(meta: ClipMeta, session: VaultSession? = null): Boolean = try {
        requireAccess(meta, session)
        true
    } catch (_: ClipAccessDeniedException) {
        false
    }

    internal fun openKeys(meta: ClipMeta, session: VaultSession?): ClipKeys {
        if (meta.storageState != StorageState.ACTIVE) {
            throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NOT_ENCRYPTED)
        }
        if (meta.locked) {
            throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NO_GRANT, "locked clip body is unavailable")
        }
        return vaultKeys(meta.id, session)
    }

    /** مفتاح DEK لا يُستخدم إلا لإنشاء مقطع مقفل أو تجهيز انتقال القفل نفسه. */
    internal fun keysForNew(clipId: Long, session: VaultSession?, lockDek: ByteArray?): ClipKeys {
        if (lockDek == null) return vaultKeys(clipId, session)
        if (rotationGate?.isBlocked() == true) {
            throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NOT_READY)
        }
        return keysFromDek(clipId, lockDek.copyOf(), { true })
    }

    private fun vaultKeys(clipId: Long, session: VaultSession?): ClipKeys {
        val current = session ?: throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NO_SESSION)
        val token = captureCurrent(current)
        val sessionIsValid = { current.isOpen && vaultGuard?.matches(token) == true }
        val rawWrapper = try {
            current.keyWrapper()
        } catch (error: VaultException) {
            throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NO_SESSION, "vault session closed")
        }
        var ownerKeys: ClipKeys? = null
        val wrapper = RevocableSessionKeyWrapper(
            this,
            rawWrapper,
            { sessionIsValid() && ownerKeys?.isValid() == true }
        ) { operation ->
            (vaultGuard ?: throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NO_SESSION))
                .withCurrent(token, requireOpenSession = true, block = operation)
        }
        var metaKey: ByteArray? = null
        var hashKey: ByteArray? = null
        try {
            metaKey = current.purposeKey(KeyPurpose.METADATA)
            hashKey = current.purposeKey(KeyPurpose.CONTENT_HASH)
            val keys = trackedKeys(
                clipId,
                wrapper,
                metaKey!!,
                hashKey!!,
                sessionIsValid,
                { wrapper.close() }
            )
            ownerKeys = keys
            metaKey = null
            hashKey = null
            return keys
        } catch (error: VaultException) {
            metaKey?.fill(0)
            hashKey?.fill(0)
            wrapper.close()
            throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NO_SESSION, "vault session closed")
        } catch (error: Exception) {
            metaKey?.fill(0)
            hashKey?.fill(0)
            wrapper.close()
            throw error
        }
    }

    private fun keysFromDek(
        clipId: Long,
        dek: ByteArray,
        validity: () -> Boolean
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
            trackedKeys(clipId, wrapper, metaKey, hashKey, validity, { wrapper.wipe() })
        } catch (error: Exception) {
            wrapper.wipe()
            dek.fill(0)
            throw error
        }
    }
}

/**
 * غلاف قابل للسحب لمفتاح VMK الخاص بالمقطع. لا يملك مادة VMK ولا يغلق الغلاف الأصلي؛
 * لكنه يجعل كل wrap/unwrap والإغلاق متسلسلة تحت قفل ClipAccessAuthority نفسه.
 */
private class RevocableSessionKeyWrapper(
    private val authorityLock: Any,
    private val delegate: KeyWrapper,
    private val sessionIsValid: () -> Boolean,
    private val withOpenSession: (() -> ByteArray) -> ByteArray
) : KeyWrapper, Closeable {
    private var revoked = false

    private fun checkUsable() {
        if (revoked || !sessionIsValid()) throw CryptoException("access revoked")
    }

    override fun wrap(fileKey: ByteArray, aad: ByteArray): ByteArray =
        synchronized(authorityLock) {
            checkUsable()
            withOpenSession { delegate.wrap(fileKey, aad) }
        }

    override fun unwrap(wrapped: ByteArray, aad: ByteArray): ByteArray =
        synchronized(authorityLock) {
            checkUsable()
            withOpenSession { delegate.unwrap(wrapped, aad) }
        }

    override fun close() {
        synchronized(authorityLock) {
            revoked = true
        }
    }
}

/** مغلِّف AES-GCM بمفتاح DEK يحتفظ به داخل ClipKeys ويُمسح عند إغلاقه. */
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
        val current = dek
        if (current == null || !validity()) throw CryptoException("access revoked")
        return current
    }
    override fun wrap(fileKey: ByteArray, aad: ByteArray): ByteArray {
        require(fileKey.size == AesGcm.KEY_BYTES)
        val nonce = ByteArray(AesGcm.NONCE_BYTES)
        random.nextBytes(nonce)
        return nonce + AesGcm.seal(key(), nonce, aad, fileKey, 0, fileKey.size)
    }
    override fun unwrap(wrapped: ByteArray, aad: ByteArray): ByteArray {
        if (wrapped.size != KeyWrapper.WRAPPED_BYTES) throw CryptoException("invalid wrapped key")
        val nonce = wrapped.copyOfRange(0, AesGcm.NONCE_BYTES)
        return AesGcm.open(key(), nonce, aad, wrapped, AesGcm.NONCE_BYTES, wrapped.size - AesGcm.NONCE_BYTES)
    }
}
