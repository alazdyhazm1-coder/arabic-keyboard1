package com.arabicsmart.keyboard.clip

import com.arabicsmart.keyboard.crypto.CryptoException
import com.arabicsmart.keyboard.crypto.KeyWrapper
import com.arabicsmart.keyboard.vault.VaultSession
import java.io.IOException
import java.security.SecureRandom

/** نقاط تسلسل الكتابة/الترحيل (لاختبارات الانقطاع). في الإنتاج الخطّاف فارغ. */
fun interface StepHook {
    fun at(point: String)

    companion object {
        val NONE = StepHook { }
    }
}

object SecurePoints {
    const val AFTER_RESERVE = "after_reserve"
    const val AFTER_TEMP_WRITE = "after_temp_write"
    const val AFTER_COMMIT = "after_commit"
    const val AFTER_VERIFY = "after_verify"
    const val AFTER_META = "after_meta"
    const val AFTER_ACTIVATE = "after_activate"

    const val MIG_AFTER_BEGIN = "mig_after_begin"
    const val MIG_AFTER_TEMP_WRITE = "mig_after_temp_write"
    const val MIG_AFTER_COMMIT = "mig_after_commit"
    const val MIG_AFTER_VERIFY = "mig_after_verify"
    const val MIG_AFTER_ACTIVATE = "mig_after_activate"
    const val MIG_AFTER_SOURCE_DELETE = "mig_after_source_delete"

    const val UPD_AFTER_TEMP_WRITE = "upd_after_temp_write"
    const val UPD_AFTER_COMMIT = "upd_after_commit"
    const val UPD_AFTER_VERIFY = "upd_after_verify"
    const val UPD_AFTER_SWAP = "upd_after_swap"

    const val LOCK_AFTER_TEMP_WRITE = "lock_after_temp_write"
    const val LOCK_AFTER_COMMIT = "lock_after_commit"
    const val LOCK_AFTER_VERIFY = "lock_after_verify"
    const val LOCK_AFTER_META = "lock_after_meta"
    const val LOCK_AFTER_SWAP = "lock_after_swap"
    const val UNLOCK_AFTER_TEMP_WRITE = "unlock_after_temp_write"
    const val UNLOCK_AFTER_COMMIT = "unlock_after_commit"
    const val UNLOCK_AFTER_VERIFY = "unlock_after_verify"
    const val UNLOCK_AFTER_SWAP = "unlock_after_swap"
    val LOCK_POINTS = listOf(
        LOCK_AFTER_TEMP_WRITE, LOCK_AFTER_COMMIT, LOCK_AFTER_VERIFY, LOCK_AFTER_META, LOCK_AFTER_SWAP
    )
    val UNLOCK_POINTS = listOf(
        UNLOCK_AFTER_TEMP_WRITE, UNLOCK_AFTER_COMMIT, UNLOCK_AFTER_VERIFY, UNLOCK_AFTER_SWAP
    )

    val UPDATE_POINTS = listOf(UPD_AFTER_TEMP_WRITE, UPD_AFTER_COMMIT, UPD_AFTER_VERIFY, UPD_AFTER_SWAP)

    val CREATE_POINTS = listOf(AFTER_RESERVE, AFTER_TEMP_WRITE, AFTER_COMMIT, AFTER_VERIFY, AFTER_META, AFTER_ACTIVATE)

    val MIGRATE_POINTS = listOf(
        MIG_AFTER_BEGIN,
        MIG_AFTER_TEMP_WRITE,
        MIG_AFTER_COMMIT,
        MIG_AFTER_VERIFY,
        MIG_AFTER_ACTIVATE,
        MIG_AFTER_SOURCE_DELETE
    )
}

/** مواد قفل مقطع جديد: DEK وغلافه (يُجهَّزان من مسار المصادقة، الدفعة C). */
class LockMaterial(val dek: ByteArray, val dekWrap: ByteArray)

sealed class SecureSaveResult {
    data class Saved(val id: Long) : SecureSaveResult()
    data class Duplicate(val id: Long) : SecureSaveResult()
    data class Rejected(val violation: ClipLimits.Violation) : SecureSaveResult()
    data class Denied(val reason: ClipAccessDeniedException.Reason) : SecureSaveResult()
    object Failed : SecureSaveResult()
}

sealed class MigrateResult {
    object Migrated : MigrateResult()
    object NotMigratable : MigrateResult()
    object Failed : MigrateResult()
    data class Rejected(val violation: ClipLimits.Violation) : MigrateResult()
    data class Denied(val reason: ClipAccessDeniedException.Reason) : MigrateResult()
}

/** نتيجة تعديل نص مقطع ACTIVE (8.2-B2-2). [Updated.changed] false = النص مطابق للمحفوظ فلم يُكتب شيء. */
sealed class SecureUpdateResult {
    data class Updated(val id: Long, val changed: Boolean) : SecureUpdateResult()
    data class MergedInto(val existingId: Long) : SecureUpdateResult()
    object NotFound : SecureUpdateResult()
    data class Rejected(val violation: ClipLimits.Violation) : SecureUpdateResult()
    data class Denied(val reason: ClipAccessDeniedException.Reason) : SecureUpdateResult()
    object Failed : SecureUpdateResult()
}

class DeleteReport(val deleted: List<Long>, val skippedLocked: Int)

/** عرض مقطع في القائمة؛ [content] null عند الحجب (مقفل/لا جلسة/غير مقروء). */
class SecureClipView(val meta: ClipMeta, val content: ClipMetaPlain?, val status: Status) {
    enum class Status { VISIBLE, HIDDEN_LOCKED, HIDDEN_NO_SESSION, UNREADABLE }
}

class SecureReconcileReport(
    val plan: ClipReconcilerV3.Plan,
    val activated: List<Long>,
    val aborted: List<Long>,
    val deferred: List<Long>,
    val corrupt: List<Long>
)

/**
 * مستودع التخزين المشفر (8.2-B1): ينشئ مقاطع مشفرة بتسلسل D3، يقرأها بالصيغة المسجلة لا بالتخمين،
 * يحجب البيانات الوصفية، ويمرر كل وصول عبر [ClipAccessAuthority]. لا يغيّر سلوك [ClipRepository]
 * القائم للمقاطع القديمة. يُستدعى من خيط واحد.
 *
 * ما لا يفعله في B1 (دفعات لاحقة): ترحيل جماعي، تعديل نص مقطع مشفر، قفل مقطع قائم، مسودات، مشاركة.
 */
class SecureClipRepository(
    private val storage: ClipStorage,
    private val rows: SecureRowStorage,
    private val legacyBodies: ClipBodies,
    private val enc: EncryptedBodies,
    private val authority: ClipAccessAuthority,
    private val legacyHasher: (String) -> String,
    private val clock: () -> Long,
    private val random: SecureRandom = SecureRandom(),
    private val hook: StepHook = StepHook.NONE,
    private val migrationMaintenance: ClipMigrationMaintenance? = storage as? ClipMigrationMaintenance
) {

    private fun <T> withStorageMutation(block: ((Long) -> Unit) -> T): T =
        authority.withStorageMutation(block)

    private fun <T> withStorageMutationAndRevoke(block: ((Long) -> Unit) -> T): T =
        authority.withStorageMutationAndRevoke(block)

    /** إصدار السياق الأصلي قبل بدء أي قراءة للمحتوى المحمي. */
    internal fun beginAuthorizedOperation(
        clipId: Long,
        operation: ClipAccessOperation,
        session: VaultSession?
    ): ClipOperationStart {
        return try {
            val ticket = authority.issueTicket(clipId, operation, session)
                ?: return ClipOperationStart.NotFound
            ClipOperationStart.Issued(ClipOperationContext(ticket))
        } catch (error: ClipAccessDeniedException) {
            ClipOperationStart.Denied(error.reason)
        }
    }

    /** تنفيذ الأثر القصير بالتذكرة الأصلية؛ لا تُعاد إصدارها عند callback. */
    internal fun <T> withAuthorizedEffect(
        context: ClipOperationContext,
        clipId: Long,
        operation: ClipAccessOperation,
        block: () -> T
    ): T = context.withAuthorizedEffect(authority, clipId, operation, block)

    internal fun beginUnlockContext(clipId: Long, session: VaultSession?): ClipUnlockContext? =
        authority.issueUnlockContext(clipId, session)

    /** حراسة metadata-only للمقطع ACTIVE المقفل؛ لا تمنح قراءة الجسم أو مفاتيح DEK. */
    internal fun <T> withLockedMetadataAccess(
        clipId: Long,
        session: VaultSession?,
        block: () -> T
    ): T = authority.withLockedMetadataAccess(clipId, session, block)

    /**
     * فتح دائم: يفك DEK بعد إثبات PIN، ثم يعيد تشفير الجسم والبيانات الوصفية تحت VMK
     * ويعتمد تبديل الصف (body/fileId/meta/preview/locked/dek_wrap/UNLOCK) ذريًا.
     * لا تُنشأ منحة DEK ولا يتغير الأصل عند أي فشل قبل الالتزام.
     */
    internal fun unlockClip(
        clipId: Long,
        context: ClipUnlockContext,
        session: VaultSession,
        vaultId: ByteArray,
        pinWrapKey: ByteArray
    ): Boolean {
        val actualVaultId = session.vaultId.copyOf()
        try {
            if (!session.isOpen || !java.security.MessageDigest.isEqual(actualVaultId, vaultId)) return false
        } finally {
            actualVaultId.fill(0)
        }
        val initial = storage.getIncludingHidden(clipId) ?: return false
        if (initial.storageState != StorageState.ACTIVE ||
            initial.pendingKind != PendingKind.NONE ||
            initial.formatVersion != BodyFormat.ENCRYPTED_V1 ||
            !initial.locked
        ) return false

        val oldRow = rows.readSecure(clipId) ?: return false

        // readSecure returns caller-owned buffers. Copy every value before keeping a
        // pre-transition snapshot so later mutations/zeroization cannot change the
        // bytes against which the commit boundary is validated.
        val oldFileId = oldRow.fileId?.copyOf()
        val oldMetaBlob = oldRow.metaBlob?.copyOf()
        val oldWrap = oldRow.dekWrap?.copyOf()
        val oldPreviewBlob = oldRow.previewBlob?.copyOf()
        oldRow.fileId?.fill(0)
        oldRow.metaBlob?.fill(0)
        oldRow.dekWrap?.fill(0)
        oldRow.previewBlob?.fill(0)

        if (oldFileId == null || oldMetaBlob == null || oldWrap == null) {
            oldFileId?.fill(0)
            oldMetaBlob?.fill(0)
            oldWrap?.fill(0)
            oldPreviewBlob?.fill(0)
            return false
        }
        if (oldFileId.size != 16 || initial.fileIdHex != fileIdHex(oldFileId)) {
            oldFileId.fill(0)
            oldMetaBlob.fill(0)
            oldWrap.fill(0)
            oldPreviewBlob?.fill(0)
            return false
        }

        var dek: ByteArray? = null
        var plainBytes: ByteArray? = null
        var newBlob: ByteArray? = null
        var newPreviewBlob: ByteArray? = null
        var newFileId: ByteArray? = null
        val newBodyFile = enc.newFileName()
        var swapped = false

        try {
            dek = ClipDekEnvelope.openForPin(oldWrap, pinWrapKey, vaultId, clipId)
            val dekKeys = authority.keysForNew(clipId, null, dek)
            dekKeys.use { oldKeys ->
                val oldPlain = ClipMetaCodec.open(oldMetaBlob, oldKeys.metaKey, clipId, oldFileId)
                val oldHeader = enc.peekHeader(initial.bodyFile) ?: return false
                if (oldHeader.clipId != clipId ||
                    oldHeader.fileIdHex != fileIdHex(oldFileId) ||
                    !oldHeader.sizeConsistent
                ) return false

                val original = enc.open(initial.bodyFile, clipId, oldKeys.wrapper).use { source ->
                    if (source.length < 0L ||
                        source.length > ClipLimits.MAX_CODE_POINTS.toLong() * 4L ||
                        source.length > Int.MAX_VALUE.toLong()
                    ) return false
                    ClipStreams.readRange(source, 0L, source.length) { false } ?: return false
                }
                plainBytes = original
                val text = Utf8.decodeStrict(original, 0, original.size)
                val roundTripBytes = text.toByteArray(Charsets.UTF_8)
                val roundTripValid = try {
                    roundTripBytes.contentEquals(original)
                } finally {
                    roundTripBytes.fill(0)
                }
                if (!roundTripValid) return false
                val stats = ClipLimits.statsOf(text)
                val oldHash = SecureContentHasher.hash(oldKeys.hashKey, text)
                val expected = metaOf(text, stats, oldHash)
                if (oldHash != oldPlain.contentHash ||
                    stats.lines != oldPlain.lineCount ||
                    stats.codePoints != oldPlain.charCount ||
                    stats.bytes != oldPlain.byteCount ||
                    expected.preview != oldPlain.preview ||
                    expected.previewTail != oldPlain.previewTail
                ) return false

                val freshId = randomBytes(16)
                if (freshId.contentEquals(oldFileId)) freshId[0] = (freshId[0].toInt() xor 1).toByte()
                newFileId = freshId
                val vmkKeys = authority.keysForNew(clipId, session, null)
                vmkKeys.use { fresh ->
                    enc.writeTemp(newBodyFile, clipId, freshId, original, fresh.wrapper)
                    hook.at(SecurePoints.UNLOCK_AFTER_TEMP_WRITE)
                    enc.commit(newBodyFile)
                    hook.at(SecurePoints.UNLOCK_AFTER_COMMIT)
                    verifyFile(newBodyFile, clipId, fresh.wrapper, original)
                    hook.at(SecurePoints.UNLOCK_AFTER_VERIFY)

                    val newHash = SecureContentHasher.hash(fresh.hashKey, text)
                    val unlockedPlain = metaOf(text, stats, newHash)
                    val sealedMeta = ClipMetaCodec.seal(unlockedPlain, fresh.metaKey, clipId, freshId, random)
                    newBlob = sealedMeta
                    val reopened = ClipMetaCodec.open(sealedMeta, fresh.metaKey, clipId, freshId)
                    if (reopened.preview != unlockedPlain.preview ||
                        reopened.previewTail != unlockedPlain.previewTail ||
                        reopened.lineCount != unlockedPlain.lineCount ||
                        reopened.charCount != unlockedPlain.charCount ||
                        reopened.byteCount != unlockedPlain.byteCount ||
                        reopened.contentHash != unlockedPlain.contentHash
                    ) throw CryptoException("unlocked metadata verification failed")

                    val projection = ClipPreviewProjection(
                        unlockedPlain.preview,
                        unlockedPlain.previewTail ?: "",
                        unlockedPlain.charCount
                    )
                    val sealedPreview = ClipPreviewProjectionCodec.seal(projection, session, clipId, freshId, random)
                    newPreviewBlob = sealedPreview
                    val openedPreview = ClipPreviewProjectionCodec.open(sealedPreview, session, clipId, freshId)
                    if (openedPreview != projection) throw CryptoException("unlocked preview verification failed")

                    val committed = authority.withUnlockEffect(context, clipId, session) {
                        withStorageMutationAndRevoke { changed ->
                            val current = storage.getIncludingHidden(clipId)
                            val secureNow = rows.readSecure(clipId)
                            try {
                                if (current == null || current != initial ||
                                    current.storageState != StorageState.ACTIVE ||
                                    current.pendingKind != PendingKind.NONE ||
                                    !current.locked ||
                                    current.bodyFile != initial.bodyFile ||
                                    secureNow == null ||
                                    secureNow.fileId?.contentEquals(oldFileId) != true ||
                                    secureNow.metaBlob?.contentEquals(oldMetaBlob) != true ||
                                    secureNow.dekWrap?.contentEquals(oldWrap) != true ||
                                    !sameNullableBytes(secureNow.previewBlob, oldPreviewBlob)
                                ) {
                                    false
                                } else {
                                    val actionAt = ClipOrdering.nextActionStamp(storage.maxActionAt(), clock())
                                    rows.replaceActiveContentAndUnlock(
                                        clipId, initial.bodyFile, oldFileId, newBodyFile,
                                        freshId, sealedMeta, sealedPreview, actionAt
                                    ).also { if (it) changed(clipId) }
                                }
                            } finally {
                                secureNow?.fileId?.fill(0)
                                secureNow?.metaBlob?.fill(0)
                                secureNow?.dekWrap?.fill(0)
                                secureNow?.previewBlob?.fill(0)
                            }
                        }
                    }
                    if (!committed) throw IllegalStateException("locked row changed before unlock commit")
                    swapped = true
                    hook.at(SecurePoints.UNLOCK_AFTER_SWAP)
                }
            }
        } catch (_: ClipAccessDeniedException) {
            if (!swapped) {
                ClipReconcileExecutor.quietly { enc.deleteTemp(newBodyFile) }
                ClipReconcileExecutor.quietly { enc.delete(newBodyFile) }
                return false
            }
        } catch (_: Exception) {
            if (!swapped) {
                ClipReconcileExecutor.quietly { enc.deleteTemp(newBodyFile) }
                ClipReconcileExecutor.quietly { enc.delete(newBodyFile) }
                return false
            }
        } finally {
            dek?.fill(0)
            plainBytes?.fill(0)
            oldFileId.fill(0)
            oldMetaBlob.fill(0)
            oldWrap.fill(0)
            oldPreviewBlob?.fill(0)
            newBlob?.fill(0)
            newPreviewBlob?.fill(0)
            newFileId?.fill(0)
        }

        if (!swapped) return false
        ClipReconcileExecutor.quietly { enc.delete(initial.bodyFile) }
        return true
    }

    private fun sameNullableBytes(left: ByteArray?, right: ByteArray?): Boolean =
        if (left == null || right == null) left == null && right == null else left.contentEquals(right)


    private fun fileIdHex(fileId: ByteArray): String = buildString(fileId.size * 2) {
        for (byte in fileId) append((byte.toInt() and 0xff).toString(16).padStart(2, '0'))
    }

    private fun matchesPending(
        row: ClipMeta?,
        kind: Int,
        dest: String,
        fileId: ByteArray,
        source: String? = null,
        locked: Boolean
    ): Boolean = row != null &&
        row.storageState == StorageState.PENDING &&
        row.pendingKind == kind &&
        row.pendingDest == dest &&
        row.pendingSource == source &&
        row.fileIdHex == fileIdHex(fileId) &&
        row.locked == locked

    // ---------------- الإنشاء (D3) ----------------

    /**
     * التسلسل الإلزامي: (1) حجز المعرّف بسجل PENDING/إنشاء في معاملة قصيرة، (2) معرّف ملف عشوائي،
     * (3) كتابة الملف المشفر خارج المعاملات بـfsync، (4) نقل ذري، (5) تحقق كامل من الكتل ومطابقة
     * النص، (6) تشفير البيانات الوصفية، (7) ACTIVE في معاملة قصيرة. لا يظهر السجل قبل ACTIVE.
     * عند فشل عادي يُنظَّف المؤقت والملف والسجل المعلق؛ عند انقطاع حقيقي تتولى المصالحة.
     */
    fun createClip(text: String, session: VaultSession?, lock: LockMaterial? = null): SecureSaveResult {
        val stats = ClipLimits.statsOf(text)

        ClipLimits.checkPerClip(stats)?.let {
            return SecureSaveResult.Rejected(it)
        }

        val keys = try {
            authority.keysForNew(0L, session, lock?.dek)
        } catch (e: ClipAccessDeniedException) {
            return SecureSaveResult.Denied(e.reason)
        }

        keys.use { k ->
            val hash = SecureContentHasher.hash(k.hashKey, text)

            if (lock == null) {
                findDuplicate(text, hash, k)?.let {
                    return SecureSaveResult.Duplicate(it.id)
                }
            }

            ClipLimits.checkCapacity(stats, storage.count(), usedBytes(), true)?.let {
                return SecureSaveResult.Rejected(it)
            }

            return writeNew(text, stats, hash, k, lock, session)
        }
    }

    private fun writeNew(
        text: String,
        stats: ClipLimits.TextStats,
        hash: String,
        k: ClipKeys,
        lock: LockMaterial?,
        session: VaultSession?
    ): SecureSaveResult {
        val now = clock()
        val fileId = randomBytes(16)
        val dest = enc.newFileName()
        var id = -1L
        var activated = false
        var bodyBytes: ByteArray? = null
        var sealedMetaBlob: ByteArray? = null
        var sealedPreviewBlob: ByteArray? = null

        try {
            id = withStorageMutation { changed ->
                rows.reserveCreate(now, fileId, dest, lock != null).also { changed(it) }
            }
            hook.at(SecurePoints.AFTER_RESERVE)

            val bytes = text.toByteArray(Charsets.UTF_8)
            bodyBytes = bytes

            enc.writeTemp(dest, id, fileId, bytes, k.wrapper)
            hook.at(SecurePoints.AFTER_TEMP_WRITE)

            enc.commit(dest)
            hook.at(SecurePoints.AFTER_COMMIT)

            verifyFile(dest, id, k.wrapper, bytes)
            hook.at(SecurePoints.AFTER_VERIFY)

            if (!k.isValid()) {
                throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NO_SESSION)
            }

            val plainMeta = metaOf(text, stats, hash)
            val blob = ClipMetaCodec.seal(plainMeta, k.metaKey, id, fileId, random)
            sealedMetaBlob = blob
            val previewSession = session ?: throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NO_SESSION)
            val previewBlob = authority.withCurrentSession(previewSession) {
                ClipPreviewProjectionCodec.seal(
                    ClipPreviewProjection(plainMeta.preview, plainMeta.previewTail ?: "", plainMeta.charCount),
                    previewSession, id, fileId, random
                )
            }
            sealedPreviewBlob = previewBlob
            hook.at(SecurePoints.AFTER_META)

            val ok = withStorageMutation { changed ->
                val pending = storage.getIncludingHidden(id)
                if (!matchesPending(
                        pending, PendingKind.CREATE, dest, fileId,
                        locked = lock != null
                    )
                ) {
                    false
                } else {
                    val activate = {
                        rows.activateCreateWithPreview(id, blob, lock?.dekWrap, previewBlob).also { didActivate ->
                            if (didActivate) changed(id)
                        }
                    }
                    authority.withCurrentSession(previewSession, activate)
                }
            }

            if (!ok) {
                throw IllegalStateException("activation rejected")
            }

            activated = true
            hook.at(SecurePoints.AFTER_ACTIVATE)

            return SecureSaveResult.Saved(id)
        } catch (e: Exception) {
            if (!activated) {
                ClipReconcileExecutor.quietly { enc.deleteTemp(dest) }
                ClipReconcileExecutor.quietly { enc.delete(dest) }

                if (id >= 0L) {
                    val reserved = id
                    ClipReconcileExecutor.quietly {
                        withStorageMutation { changed ->
                            val pending = storage.getIncludingHidden(reserved)
                            if (matchesPending(
                                    pending, PendingKind.CREATE, dest, fileId,
                                    locked = lock != null
                                ) && rows.deletePendingCreate(reserved)
                            ) changed(reserved)
                        }
                    }
                }

                return if (!k.isValid()) {
                    SecureSaveResult.Denied(
                        if (lock != null) ClipAccessDeniedException.Reason.NO_GRANT
                        else ClipAccessDeniedException.Reason.NO_SESSION
                    )
                } else {
                    SecureSaveResult.Failed
                }
            }

            return SecureSaveResult.Saved(id)
        } finally {
            bodyBytes?.fill(0)
            sealedMetaBlob?.fill(0)
            sealedPreviewBlob?.fill(0)
            fileId.fill(0)
        }
    }

    private fun metaOf(text: String, stats: ClipLimits.TextStats, hash: String): ClipMetaPlain {
        val preview = UnicodeText.preview(text)

        return ClipMetaPlain(
            preview,
            ClipPreview.tailForStore(text, stats.codePoints, preview),
            stats.lines,
            stats.codePoints,
            stats.bytes,
            hash
        )
    }

    private fun verifyFile(dest: String, id: Long, wrapper: KeyWrapper, expected: ByteArray) {
        enc.open(dest, id, wrapper).use { source ->
            if (source.length != expected.size.toLong()) {
                throw CryptoException("length mismatch")
            }

            if (expected.isNotEmpty()) {
                val back = ClipStreams.readRange(source, 0L, source.length) { false }
                    ?: throw CryptoException("unreadable")

                if (!back.contentEquals(expected)) {
                    throw CryptoException("content mismatch")
                }
            }
        }
    }

    private fun usedBytes(): Long {
        var total = storage.totalBytes()

        for (meta in storage.all()) {
            if (meta.storageState == StorageState.ACTIVE) {
                total += enc.peekHeader(meta.bodyFile)?.plainLength ?: 0L
            }
        }

        return total
    }

    /**
     * اكتشاف التكرار في المقاطع المسموح بالوصول إليها فقط؛ لا يلمس المقفلة ولا يفكها. التجزئة وحدها لا تثبت
     * التطابق (8.2-B2-2): كل مرشح يُتحقق من نصه الفعلي (القديم من ملفه الصريح، والمشفر بفك جسمه بالمفاتيح)،
     * وما لا يمكن التحقق منه يُتجاهل ولا يُعدّ تكرارًا. [excludeId] يستثني المقطع الجاري تعديله.
     */
    private fun findDuplicate(text: String, hash: String, keys: ClipKeys, excludeId: Long = -1L): ClipMeta? {
        val matches = ArrayList<ClipMeta>()

        for (candidate in storage.findAllByHash(legacyHasher(text))) {
            if (candidate.id == excludeId || candidate.locked || candidate.storageState != StorageState.LEGACY_PLAINTEXT) {
                continue
            }

            val body = try {
                legacyBodies.readText(candidate.bodyFile)
            } catch (e: Exception) {
                null
            }

            if (body == text) {
                matches.add(candidate)
            }
        }

        for (meta in storage.all()) {
            if (meta.id == excludeId || meta.storageState != StorageState.ACTIVE || meta.locked) {
                continue
            }

            val secure = rows.readSecure(meta.id) ?: continue
            val blob = secure.metaBlob ?: continue
            val fileId = secure.fileId ?: continue

            val plain = try {
                ClipMetaCodec.open(blob, keys.metaKey, meta.id, fileId)
            } catch (e: CryptoException) {
                continue
            }

            if (plain.contentHash != hash) {
                continue
            }

            if (readPlainBody(meta, keys) == text) {
                matches.add(meta)
            }
        }

        return ClipOrdering.sorted(matches).firstOrNull()
    }

    /** نص جسم مقطع ACTIVE بمفاتيح [keys]، أو null عند أي فشل (لا بيانات جزئية). */
    private fun readPlainBody(meta: ClipMeta, keys: ClipKeys): String? = try {
        enc.open(meta.bodyFile, meta.id, keys.wrapper).use { source ->
            val bytes = ClipStreams.readRange(source, 0L, source.length) { false }

            if (bytes == null) {
                null
            } else {
                try {
                    String(bytes, Charsets.UTF_8)
                } finally {
                    bytes.fill(0)
                }
            }
        }
    } catch (e: Exception) {
        null
    }

    /** مجموع حجم المقاطع (القديمة بالأعمدة، والمشفرة بطول نصها في ترويسة الملف) دون مفاتيح. */
    fun usedBytesTotal(): Long = usedBytes()

    /** عرض مقطع واحد (بيانات وصفية مفكوكة بجلسة صالحة، أو سبب الحجب). null إن لم يوجد. */
    fun view(id: Long, session: VaultSession?): SecureClipView? = storage.get(id)?.let { viewOf(it, session) }

    // ---------------- القراءة والعرض ----------------

    fun list(session: VaultSession?): List<SecureClipView> = storage.all().map { viewOf(it, session) }

    private fun viewOf(meta: ClipMeta, session: VaultSession?): SecureClipView {
        if (meta.storageState != StorageState.ACTIVE) {
            val legacy = ClipMetaPlain(meta.preview, meta.previewTail, meta.lineCount, meta.charCount, meta.byteCount, "")
            return SecureClipView(meta, if (meta.locked) null else legacy, if (meta.locked) hiddenStatus(meta) else VISIBLE)
        }

        val current = session ?: return SecureClipView(meta, null, hiddenStatus(meta))
        return try {
            authority.withCurrentSession(current) {
                val secure = rows.readSecure(meta.id)
                    ?: return@withCurrentSession SecureClipView(meta, null, SecureClipView.Status.UNREADABLE)
                val fileId = secure.fileId ?: run {
                    secure.metaBlob?.fill(0)
                    secure.dekWrap?.fill(0)
                    secure.previewBlob?.fill(0)
                    return@withCurrentSession SecureClipView(meta, null, SecureClipView.Status.UNREADABLE)
                }
                val previewBlob = secure.previewBlob
                try {
                    val projection = if (previewBlob != null) {
                        ClipPreviewProjectionCodec.open(previewBlob, current, meta.id, fileId)
                    } else if (meta.locked) {
                        // ترقية v4 لا تفتح DEK؛ المقاطع المقفلة القديمة تبقى بلا معاينة حتى PIN.
                        return@withCurrentSession SecureClipView(meta, null, SecureClipView.Status.HIDDEN_LOCKED)
                    } else {
                        val metadataBlob = secure.metaBlob
                            ?: return@withCurrentSession SecureClipView(meta, null, SecureClipView.Status.UNREADABLE)
                        val keys = authority.openKeys(meta, current)
                        val plain = keys.use { ClipMetaCodec.open(metadataBlob, it.metaKey, meta.id, fileId) }
                        val created = ClipPreviewProjection(plain.preview, plain.previewTail ?: "", plain.charCount)
                        val sealed = ClipPreviewProjectionCodec.seal(created, current, meta.id, fileId, random)
                        try {
                            val stored = withStorageMutation {
                                rows.updatePreviewBlob(meta.id, fileId, sealed)
                            }
                            if (!stored) {
                                val latest = rows.readSecure(meta.id)
                                try {
                                    if (latest?.fileId?.contentEquals(fileId) != true) {
                                        throw CryptoException("clip changed while preview projection was backfilled")
                                    }
                                    val latestBlob = latest.previewBlob
                                        ?: throw CryptoException("preview projection was not persisted")
                                    ClipPreviewProjectionCodec.open(latestBlob, current, meta.id, fileId)
                                } finally {
                                    latest?.fileId?.fill(0)
                                    latest?.metaBlob?.fill(0)
                                    latest?.dekWrap?.fill(0)
                                    latest?.previewBlob?.fill(0)
                                }
                            } else {
                                created
                            }
                        } finally {
                            sealed.fill(0)
                        }
                    }

                    if (meta.locked) {
                        val previewOnly = ClipMetaPlain(
                            projection.preview, projection.previewTail, 0,
                            projection.charCount, 0L, ""
                        )
                        SecureClipView(meta, previewOnly, VISIBLE)
                    } else {
                        val metadataBlob = secure.metaBlob
                            ?: return@withCurrentSession SecureClipView(meta, null, SecureClipView.Status.UNREADABLE)
                        val keys = authority.openKeys(meta, current)
                        val plain = keys.use { ClipMetaCodec.open(metadataBlob, it.metaKey, meta.id, fileId) }
                        if (projection.preview != plain.preview ||
                            projection.previewTail != (plain.previewTail ?: "") ||
                            projection.charCount != plain.charCount
                        ) {
                            SecureClipView(meta, null, SecureClipView.Status.UNREADABLE)
                        } else {
                            SecureClipView(meta, plain, VISIBLE)
                        }
                    }
                } catch (_: CryptoException) {
                    SecureClipView(meta, null, SecureClipView.Status.UNREADABLE)
                } finally {
                    fileId.fill(0)
                    secure.metaBlob?.fill(0)
                    secure.dekWrap?.fill(0)
                    secure.previewBlob?.fill(0)
                }
            }
        } catch (_: ClipAccessDeniedException) {
            SecureClipView(meta, null, hiddenStatus(meta))
        }
    }

    private fun hiddenStatus(meta: ClipMeta) =
        if (meta.locked) SecureClipView.Status.HIDDEN_LOCKED else SecureClipView.Status.HIDDEN_NO_SESSION

    /**
     * نص مقطع. يرمي [ClipAccessDeniedException] دون تصريح/جلسة، و[IOException] عند فشل مصادقة الكتل
     * أو فقد الملف (لا بيانات جزئية). الصيغة تُختار من حالة التخزين المسجلة.
     */
    fun readText(id: Long, session: VaultSession?): String? {
        val source = openBody(id, session) ?: return null

        source.use {
            val length = it.length
            val bytes = ClipStreams.readRange(it, 0L, length) { false } ?: throw IOException("unreadable")

            return try {
                String(bytes, Charsets.UTF_8)
            } finally {
                bytes.fill(0)
            }
        }
    }

    fun openBody(id: Long, session: VaultSession?): ClipByteSource? {
        val meta = storage.get(id) ?: return null

        authority.requireAccess(meta, session)

        if (meta.storageState == StorageState.LEGACY_PLAINTEXT) {
            return legacyBodies.openSource(meta.bodyFile)
        }
        if (meta.storageState != StorageState.ACTIVE) {
            throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NOT_READY)
        }

        val keys = authority.openKeys(meta, session)

        try {
            return AccessScopedSource(enc.open(meta.bodyFile, meta.id, keys.wrapper), keys)
        } catch (e: Exception) {
            keys.close()
            throw e
        }
    }

    // ---------------- الحذف ----------------

    /** يحذف المسموح به فقط؛ المقفل بلا تصريح لا يُمس ويُعاد عدده. */
    fun deleteMany(ids: Collection<Long>, session: VaultSession? = null): DeleteReport {
        val deleted = ArrayList<ClipMeta>()
        var skipped = 0
        withStorageMutationAndRevoke { changed ->
            val current = ids.distinct().mapNotNull { storage.get(it) }
            val allowed = current.filter { authority.isAllowed(it, session) }
            skipped = current.size - allowed.size
            if (allowed.isNotEmpty()) {
                authority.withAccess(allowed, session) {
                    for (snapshot in allowed) {
                        val row = storage.get(snapshot.id) ?: continue
                        if (row.storageState != snapshot.storageState ||
                            row.bodyFile != snapshot.bodyFile ||
                            row.locked != snapshot.locked ||
                            !authority.isAllowed(row, session)
                        ) continue
                        storage.delete(row.id)
                        if (storage.get(row.id) != null) {
                            throw IllegalStateException("clip deletion did not take effect")
                        }
                        changed(row.id)
                        deleted.add(row)
                    }
                }
            }
        }

        // حذف الملفات بعد اعتماد حذف الصفوف ورفع أجيالها، وخارج قفل السلطة.
        for (meta in deleted) ClipReconcileExecutor.quietly { deleteFilesOf(meta) }
        return DeleteReport(deleted.map { it.id }, skipped)
    }

    /** حذف فردي؛ يرمي [ClipAccessDeniedException] لمقطع مقفل بلا تصريح. */
    fun delete(id: Long, session: VaultSession? = null) {
        val meta = storage.get(id) ?: return

        authority.requireAccess(meta, session)
        deleteMany(listOf(id), session)
    }

    fun deleteUnpinned(session: VaultSession? = null): DeleteReport =
        deleteMany(storage.all().filter { !it.pinned }.map { it.id }, session)

    /** مسح كل الصفوف المرئية من لقطة تُقرأ داخل حد السلطة؛ تبقى السجلات المعلقة للمصالحة. */
    fun clearAll(session: VaultSession? = null): DeleteReport {
        val deleted = ArrayList<ClipMeta>()
        var skipped = 0
        withStorageMutationAndRevoke { changed ->
            for (snapshot in storage.all()) {
                val row = storage.get(snapshot.id) ?: continue
                if (row.storageState == StorageState.PENDING) continue
                if (!authority.isAllowed(row, session)) {
                    if (row.locked) skipped++
                    continue
                }
                authority.withAccess(row, session) {
                    storage.delete(row.id)
                    if (storage.get(row.id) != null) {
                        throw IllegalStateException("clearAll row deletion did not take effect")
                    }
                    changed(row.id)
                    deleted.add(row)
                }
            }
        }

        // ملفات الأجسام خارج قفل السلطة وبعد نجاح المعاملة فقط.
        for (meta in deleted) ClipReconcileExecutor.quietly { deleteFilesOf(meta) }
        return DeleteReport(deleted.map { it.id }, skipped)
    }

    /** بوابة مشتركة للعمليات التنظيمية التي تنفذها واجهة ClipRepository القديمة على الصفوف. */
    fun <T> withAccess(meta: ClipMeta, session: VaultSession?, block: () -> T): T =
        authority.withAccess(meta, session, block)

    private fun deleteFilesOf(meta: ClipMeta) {
        if (meta.storageState == StorageState.ACTIVE) {
            enc.delete(meta.bodyFile)
        } else {
            legacyBodies.deleteBody(meta.bodyFile)
            meta.pendingDest?.let {
                enc.delete(it)
                enc.deleteTemp(it)
            }
        }
    }

    // ---------------- تعديل مقطع ACTIVE (8.2-B2-2) ----------------

    /**
     * تعديل نص مقطع ACTIVE بتسلسل ذري: ملف مشفر جديد (معرّف ملف جديد) ← كتابة ونقل ← تحقق كامل ← معاملة واحدة
     * تستبدل الملف والبيانات الوصفية المشفرة فقط (المعرّف وcreated_at وupdated_at والتثبيت وpin_pos وآخر إجراء
     * كما هي) ← حذف الجسم القديم بعد الاعتماد فقط. أي فشل قبل المعاملة يترك الجسم القديم سليمًا والجديد يُنظَّف.
     * النص المطابق لنص المقطع نفسه لا يكتب شيئًا. النص المطابق لمقطع آخر (بتحقق من المحتوى لا التجزئة) يدمج
     * المقطع الجاري تعديله في الموجود كما في [ClipRepository.updateText]. لا اقتطاع ولا حذف تلقائي بسبب الحدود.
     * تسجيل آخر إجراء من مسؤولية المستدعي بعد النجاح.
     */
    fun updateText(id: Long, text: String, session: VaultSession?): SecureUpdateResult {
        val meta = storage.get(id) ?: return SecureUpdateResult.NotFound

        if (meta.storageState != StorageState.ACTIVE) {
            return SecureUpdateResult.Failed
        }

        val stats = ClipLimits.statsOf(text)

        ClipLimits.checkPerClip(stats)?.let {
            return SecureUpdateResult.Rejected(it)
        }

        val keys = try {
            authority.openKeys(meta, session)
        } catch (e: ClipAccessDeniedException) {
            return SecureUpdateResult.Denied(e.reason)
        }

        keys.use { k ->
            return replaceActive(meta, text, stats, k, session)
        }
    }

    private fun replaceActive(
        meta: ClipMeta,
        text: String,
        stats: ClipLimits.TextStats,
        k: ClipKeys,
        session: VaultSession?
    ): SecureUpdateResult {
        val id = meta.id
        val row = rows.readSecure(id) ?: return SecureUpdateResult.Failed
        val oldFileId = row.fileId ?: return SecureUpdateResult.Failed
        val oldBlob = row.metaBlob ?: return SecureUpdateResult.Failed

        val current = try {
            ClipMetaCodec.open(oldBlob, k.metaKey, id, oldFileId)
        } catch (e: CryptoException) {
            return SecureUpdateResult.Failed
        }

        val hash = SecureContentHasher.hash(k.hashKey, text)

        if (current.contentHash == hash) {
            val stored = readPlainBody(meta, k) ?: return SecureUpdateResult.Failed

            if (stored == text) {
                // النص المحفوظ هو نفسه: لا كتابة ولا حذف ولا تسجيل إجراء.
                return SecureUpdateResult.Updated(id, false)
            }
        }

        findDuplicate(text, hash, k, id)?.let {
            return mergeInto(id, meta, it, session)
        }

        val replacing = enc.peekHeader(meta.bodyFile)?.plainLength ?: current.byteCount

        ClipLimits.checkCapacity(stats, storage.count(), usedBytes(), false, replacing)?.let {
            return SecureUpdateResult.Rejected(it)
        }

        val bytes = text.toByteArray(Charsets.UTF_8)
        val fileId = randomBytes(16)
        val dest = enc.newFileName()
        var swapped = false
        var updatedBlob: ByteArray? = null
        var updatedPreviewBlob: ByteArray? = null

        try {
            enc.writeTemp(dest, id, fileId, bytes, k.wrapper)
            hook.at(SecurePoints.UPD_AFTER_TEMP_WRITE)

            enc.commit(dest)
            hook.at(SecurePoints.UPD_AFTER_COMMIT)

            verifyFile(dest, id, k.wrapper, bytes)
            hook.at(SecurePoints.UPD_AFTER_VERIFY)

            if (!k.isValid()) {
                throw ClipAccessDeniedException(
                    if (meta.locked) ClipAccessDeniedException.Reason.NO_GRANT
                    else ClipAccessDeniedException.Reason.NO_SESSION
                )
            }

            val updatedPlain = metaOf(text, stats, hash)
            val blob = ClipMetaCodec.seal(updatedPlain, k.metaKey, id, fileId, random)
            updatedBlob = blob
            val previewSession = session ?: throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NO_SESSION)
            val previewBlob = ClipPreviewProjectionCodec.seal(
                ClipPreviewProjection(updatedPlain.preview, updatedPlain.previewTail ?: "", updatedPlain.charCount),
                previewSession, id, fileId, random
            )
            updatedPreviewBlob = previewBlob
            val ok = withStorageMutation { changed ->
                val currentRow = storage.get(id)
                if (currentRow == null ||
                    currentRow.storageState != StorageState.ACTIVE ||
                    currentRow.bodyFile != meta.bodyFile ||
                    currentRow.locked != meta.locked
                ) {
                    false
                } else {
                    authority.withAccess(currentRow, session) {
                        rows.replaceActiveContentWithPreview(
                            id, currentRow.bodyFile, dest, fileId, blob, previewBlob
                        ).also { replaced ->
                            if (replaced) changed(id)
                        }
                    }
                }
            }

            if (!ok) {
                previewBlob.fill(0)
                blob.fill(0)
                throw IllegalStateException("replacement rejected")
            }
            previewBlob.fill(0)
            blob.fill(0)

            swapped = true
            hook.at(SecurePoints.UPD_AFTER_SWAP)
        } catch (e: Exception) {
            if (!swapped) {
                ClipReconcileExecutor.quietly { enc.deleteTemp(dest) }
                ClipReconcileExecutor.quietly { enc.delete(dest) }

                return if (!k.isValid()) {
                    SecureUpdateResult.Denied(
                        if (meta.locked) ClipAccessDeniedException.Reason.NO_GRANT
                        else ClipAccessDeniedException.Reason.NO_SESSION
                    )
                } else {
                    SecureUpdateResult.Failed
                }
            }
        } finally {
            bytes.fill(0)
            fileId.fill(0)
            updatedBlob?.fill(0)
            updatedPreviewBlob?.fill(0)
        }

        // الجسم القديم لا يُحذف إلا بعد اعتماد الجديد؛ فشل حذفه تعالجه المصالحة (ملف يتيم).
        ClipReconcileExecutor.quietly { enc.delete(meta.bodyFile) }
        return SecureUpdateResult.Updated(id, true)
    }

    /**
     * دمج المقطع المعدَّل في المقطع المطابق: حذف المعدَّل ورفع المطابق إلى المقدمة في معاملة واحدة (المثبّت يبقى
     * مثبتًا ويصير أول المثبتة، وغير المثبّت يصير أول غير المثبتة). أي فشل يتراجع كله.
     */
    /**
     * يقفل مقطع ACTIVE قائمًا بإعادة تشفيره تحت DEK مستقل. لا يبدأ مسار ترحيل ولا يغيّر
     * LEGACY/PENDING. يصدر السياق قبل PIN ويُعاد فحصه داخل معاملة اعتماد الصف.
     */
    internal fun lockActiveClip(
        id: Long,
        session: VaultSession,
        context: ClipOperationContext,
        material: LockMaterial
    ): Boolean {
        val initial = storage.getIncludingHidden(id) ?: return false
        if (initial.storageState != StorageState.ACTIVE ||
            initial.pendingKind != PendingKind.NONE ||
            initial.formatVersion != BodyFormat.ENCRYPTED_V1 ||
            initial.locked
        ) return false

        val oldRow = rows.readSecure(id) ?: return false
        val oldFileId = oldRow.fileId
        val oldBlob = oldRow.metaBlob
        if (oldFileId == null || oldBlob == null) {
            oldFileId?.fill(0)
            oldBlob?.fill(0)
            oldRow.dekWrap?.fill(0)
            return false
        }
        if (oldFileId.size != 16 || oldRow.dekWrap != null ||
            initial.fileIdHex != fileIdHex(oldFileId) ||
            material.dek.size != ClipDekEnvelope.DEK_BYTES
        ) {
            oldFileId.fill(0)
            oldBlob.fill(0)
            oldRow.dekWrap?.fill(0)
            oldRow.previewBlob?.fill(0)
            return false
        }

        // تحقق من بنية الغلاف وهويته قبل أي كتابة. يتحقق Router أيضًا من PIN-wrap نفسه
        // بمفتاح الإثبات، فلا يصل إلى المستودع إلا غلاف أنشأه مسار المصادقة لهذه الهوية.
        val parsed = try {
            ClipDekEnvelope.parse(material.dekWrap)
        } catch (_: Exception) {
            oldFileId.fill(0)
            oldBlob.fill(0)
            oldRow.dekWrap?.fill(0)
            return false
        }
        val envelopeMatches = try {
            parsed.clipId == id &&
                java.security.MessageDigest.isEqual(parsed.vaultId, session.vaultId)
        } finally {
            parsed.vaultId.fill(0)
            parsed.pinWrap.fill(0)
            parsed.recoveryWrap.fill(0)
        }
        if (!envelopeMatches) {
            oldFileId.fill(0)
            oldBlob.fill(0)
            oldRow.dekWrap?.fill(0)
            oldRow.previewBlob?.fill(0)
            return false
        }

        var plainBytes: ByteArray? = null
        var newBlob: ByteArray? = null
        var newPreviewBlob: ByteArray? = null
        var newFileId: ByteArray? = null
        val newBodyFile = enc.newFileName()
        var swapped = false

        try {
            val oldKeys = authority.openKeys(initial, session)
            oldKeys.use { old ->
                val oldPlain = try {
                    ClipMetaCodec.open(oldBlob, old.metaKey, id, oldFileId)
                } catch (_: Exception) {
                    return false
                }

                val oldHeader = enc.peekHeader(initial.bodyFile) ?: return false
                if (oldHeader.clipId != id ||
                    oldHeader.fileIdHex != fileIdHex(oldFileId) ||
                    !oldHeader.sizeConsistent
                ) return false

                val originalBytes = try {
                    enc.open(initial.bodyFile, id, old.wrapper).use { source ->
                        if (source.length < 0L ||
                            source.length > ClipLimits.MAX_CODE_POINTS.toLong() * 4L ||
                            source.length > Int.MAX_VALUE.toLong()
                        ) return false
                        ClipStreams.readRange(source, 0L, source.length) { false } ?: return false
                    }
                } catch (_: Exception) {
                    return false
                }
                plainBytes = originalBytes

                val text = try {
                    Utf8.decodeStrict(originalBytes, 0, originalBytes.size)
                } catch (_: Exception) {
                    return false
                }
                val roundTripBytes = text.toByteArray(Charsets.UTF_8)
                val roundTripValid = try {
                    roundTripBytes.contentEquals(originalBytes)
                } finally {
                    roundTripBytes.fill(0)
                }
                if (!roundTripValid) return false

                val stats = ClipLimits.statsOf(text)
                val oldHash = SecureContentHasher.hash(old.hashKey, text)
                val expectedPlain = metaOf(text, stats, oldHash)
                if (oldHash != oldPlain.contentHash ||
                    stats.lines != oldPlain.lineCount ||
                    stats.codePoints != oldPlain.charCount ||
                    stats.bytes != oldPlain.byteCount ||
                    (initial.lineCount != 0 && stats.lines != initial.lineCount) ||
                    (initial.charCount != 0 && stats.codePoints != initial.charCount) ||
                    expectedPlain.preview != oldPlain.preview ||
                    expectedPlain.previewTail != oldPlain.previewTail
                ) return false

                if (!old.isValid() || !session.isOpen) return false

                val freshFileId = randomBytes(16)
                if (freshFileId.contentEquals(oldFileId)) {
                    freshFileId[0] = (freshFileId[0].toInt() xor 0x01).toByte()
                }
                newFileId = freshFileId

                val freshKeys = authority.keysForNew(id, session, material.dek)
                freshKeys.use { fresh ->
                    val newHash = SecureContentHasher.hash(fresh.hashKey, text)
                    val newPlain = metaOf(text, stats, newHash)
                    val previewProjection = ClipPreviewProjection(
                        newPlain.preview, newPlain.previewTail ?: "", newPlain.charCount
                    )
                    val sealedPreview = ClipPreviewProjectionCodec.seal(previewProjection, session, id, freshFileId, random)
                    newPreviewBlob = sealedPreview
                    if (ClipPreviewProjectionCodec.open(sealedPreview, session, id, freshFileId) != previewProjection) {
                        throw CryptoException("locked preview verification failed")
                    }

                    enc.writeTemp(newBodyFile, id, freshFileId, originalBytes, fresh.wrapper)
                    hook.at(SecurePoints.LOCK_AFTER_TEMP_WRITE)

                    enc.commit(newBodyFile)
                    hook.at(SecurePoints.LOCK_AFTER_COMMIT)

                    val newHeader = enc.peekHeader(newBodyFile)
                        ?: throw CryptoException("new encrypted body header is missing")
                    if (newHeader.clipId != id ||
                        newHeader.fileIdHex != fileIdHex(freshFileId) ||
                        newHeader.plainLength != originalBytes.size.toLong() ||
                        !newHeader.sizeConsistent
                    ) throw CryptoException("new encrypted body header does not match the locked row")

                    verifyFile(newBodyFile, id, fresh.wrapper, originalBytes)
                    hook.at(SecurePoints.LOCK_AFTER_VERIFY)

                    val sealedMeta = ClipMetaCodec.seal(newPlain, fresh.metaKey, id, freshFileId, random)
                    newBlob = sealedMeta
                    val reopened = ClipMetaCodec.open(sealedMeta, fresh.metaKey, id, freshFileId)
                    if (reopened.preview != newPlain.preview ||
                        reopened.previewTail != newPlain.previewTail ||
                        reopened.lineCount != newPlain.lineCount ||
                        reopened.charCount != newPlain.charCount ||
                        reopened.byteCount != newPlain.byteCount ||
                        reopened.contentHash != newPlain.contentHash
                    ) throw IllegalStateException("new encrypted metadata verification failed")
                    hook.at(SecurePoints.LOCK_AFTER_META)

                    if (!old.isValid() || !fresh.isValid() || !session.isOpen) {
                        throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NO_SESSION)
                    }

                    val committed = withStorageMutationAndRevoke { changed ->
                        val current = storage.getIncludingHidden(id)
                        val secureNow = rows.readSecure(id)
                        try {
                            if (current == null || current != initial ||
                                current.storageState != StorageState.ACTIVE ||
                                current.pendingKind != PendingKind.NONE ||
                                current.formatVersion != BodyFormat.ENCRYPTED_V1 ||
                                current.locked ||
                                current.bodyFile != initial.bodyFile ||
                                secureNow == null ||
                                secureNow.fileId?.contentEquals(oldFileId) != true ||
                                secureNow.metaBlob?.contentEquals(oldBlob) != true ||
                                secureNow.dekWrap != null
                            ) {
                                false
                            } else {
                                context.withAuthorizedEffect(authority, id, ClipAccessOperation.EDIT) {
                                    val actionAt = ClipOrdering.nextActionStamp(storage.maxActionAt(), clock())
                                    rows.replaceActiveContentAndLockWithPreview(
                                        id,
                                        initial.bodyFile,
                                        oldFileId,
                                        newBodyFile,
                                        freshFileId,
                                        sealedMeta,
                                        material.dekWrap,
                                        sealedPreview,
                                        actionAt
                                    ).also { replaced ->
                                        if (replaced) changed(id)
                                    }
                                }
                            }
                        } finally {
                            secureNow?.fileId?.fill(0)
                            secureNow?.metaBlob?.fill(0)
                            secureNow?.dekWrap?.fill(0)
                            secureNow?.previewBlob?.fill(0)
                        }
                    }
                    if (!committed) throw IllegalStateException("active row changed before lock commit")
                    swapped = true
                    hook.at(SecurePoints.LOCK_AFTER_SWAP)
                }
            }
        } catch (_: ClipAccessDeniedException) {
            if (!swapped) {
                ClipReconcileExecutor.quietly { enc.deleteTemp(newBodyFile) }
                ClipReconcileExecutor.quietly { enc.delete(newBodyFile) }
                return false
            }
        } catch (_: Exception) {
            if (!swapped) {
                ClipReconcileExecutor.quietly { enc.deleteTemp(newBodyFile) }
                ClipReconcileExecutor.quietly { enc.delete(newBodyFile) }
                return false
            }
        } finally {
            plainBytes?.fill(0)
            oldFileId.fill(0)
            oldBlob.fill(0)
            oldRow.dekWrap?.fill(0)
            oldRow.previewBlob?.fill(0)
            newBlob?.fill(0)
            newPreviewBlob?.fill(0)
            newFileId?.fill(0)
        }

        if (!swapped) return false
        // بعد اعتماد الصف فقط. فشل حذف القديم يتركه يتيمًا للمصالحة ولا يعيد القفل.
        ClipReconcileExecutor.quietly { enc.delete(initial.bodyFile) }
        return true
    }

    private fun mergeInto(
        editedId: Long,
        edited: ClipMeta,
        target: ClipMeta,
        session: VaultSession?
    ): SecureUpdateResult {
        var deletedMeta: ClipMeta? = null
        try {
            withStorageMutation { changed ->
                val currentEdited = storage.get(editedId)
                val currentTarget = storage.get(target.id)
                if (currentEdited == null || currentTarget == null ||
                    currentEdited.storageState != edited.storageState ||
                    currentEdited.bodyFile != edited.bodyFile ||
                    currentEdited.locked != edited.locked ||
                    currentTarget.bodyFile != target.bodyFile ||
                    currentTarget.storageState != target.storageState ||
                    currentTarget.locked != target.locked
                ) throw IllegalStateException("clip changed during merge")

                authority.withAccess(listOf(currentEdited, currentTarget), session) {
                    val all = storage.all()
                    val rest = all.filter { it.id != editedId }
                    storage.delete(editedId)
                    if (storage.get(editedId) != null) {
                        throw IllegalStateException("edited clip deletion did not take effect")
                    }
                    changed(editedId)
                    deletedMeta = currentEdited
                    if (currentTarget.pinned) {
                        ClipOrdering.pinnedToFront(rest, currentTarget.id)?.let {
                            storage.setPinPositions(it)
                        }
                    } else {
                        storage.touch(currentTarget.id, ClipOrdering.frontUpdatedAt(rest, currentTarget.id, clock()))
                    }
                }
            }
        } catch (e: ClipAccessDeniedException) {
            return SecureUpdateResult.Denied(e.reason)
        } catch (e: Exception) {
            return SecureUpdateResult.Failed
        }

        deletedMeta?.let { ClipReconcileExecutor.quietly { deleteFilesOf(it) } }
        return SecureUpdateResult.MergedInto(target.id)
    }

    // ---------------- ترحيل مقطع واحد (أساس B2) ----------------

    /**
     * ترحيل مقطع قديم واحد: PENDING/ترحيل ← كتابة وتحقق كامل ← ACTIVE ← حذف المصدر القديم بعد الاعتماد فقط.
     * أي فشل قبل الاعتماد يُرجع المقطع إلى LEGACY ويترك المصدر القديم سليمًا؛ يدير B2-3 التتابع خارجيًا.
     */
    fun migrateOne(id: Long, session: VaultSession?): MigrateResult {
        // إعادة فحص الصف عند التنفيذ لا عند تكوين قائمة المرشحين؛ لا نرحّل حالة معلّقة أو مقفلة.
        val meta = storage.get(id) ?: return MigrateResult.NotMigratable
        if (meta.storageState != StorageState.LEGACY_PLAINTEXT || meta.locked) {
            return MigrateResult.NotMigratable
        }

        val keys = try {
            authority.keysForNew(id, session, null)
        } catch (e: ClipAccessDeniedException) {
            return MigrateResult.Denied(e.reason)
        }

        keys.use { k ->
            // يجب تمكين secure_delete وقراءة journal_mode من اتصال SQLite نفسه قبل تعديل صف LEGACY.
            val databaseState = try {
                migrationMaintenance?.prepareForLegacyMigration()
            } catch (e: Exception) {
                null
            } ?: return MigrateResult.Failed
            if (!databaseState.safeForMigration) {
                return MigrateResult.Failed
            }

            // اقرأ مقطعًا واحدًا فقط، عبر المصدر النطاقي، وارفض UTF-8 التالف بدل تحويله بصمت
            // إلى محارف بديلة؛ تُعاد كتابة البايتات الأصلية نفسها داخل A1 بعد فكها الصارم.
            val source = try {
                legacyBodies.openSource(meta.bodyFile)
            } catch (e: Exception) {
                null
            } ?: return MigrateResult.Failed
            // UTF-8 صالح لا يحتاج أكثر من أربعة بايتات لكل نقطة Unicode؛ هذا الحد يمنع
            // تخصيص مصفوفة ضخمة لمصدر تالف قبل أن نتمكن من رفضه وفق حد المليون نقطة.
            if (source.length > ClipLimits.MAX_CODE_POINTS.toLong() * 4L || source.length > Int.MAX_VALUE.toLong()) {
                ClipReconcileExecutor.quietly { source.close() }
                return MigrateResult.Rejected(ClipLimits.Violation.TOO_LONG)
            }

            val bytes = try {
                source.use { input ->
                    ClipStreams.readRange(input, 0L, input.length) { false }
                        ?: throw IOException("legacy source read cancelled")
                }
            } catch (e: Exception) {
                return MigrateResult.Failed
            }

            try {
                val text = try {
                    Utf8.decodeStrict(bytes, 0, bytes.size)
                } catch (e: Exception) {
                    return MigrateResult.Failed
                }

                // حماية إضافية من أي تبديل غير متكافئ أثناء فك/إعادة ترميز UTF-8، ومن عدم اتساق
                // byte_count الذي يدخل في حساب السعة الإجمالية قبل استبدال هذا الصف.
                if (!text.toByteArray(Charsets.UTF_8).contentEquals(bytes) ||
                    bytes.size.toLong() != meta.byteCount || !legacySourceMatchesHash(id, text)
                ) {
                    // لا نعتمد مقطعًا قديمًا إذا كان جسمه لا يطابق بصمة HMAC المسجلة له.
                    return MigrateResult.Failed
                }

                val stats = ClipLimits.statsOf(text)
                ClipLimits.checkPerClip(stats)?.let { return MigrateResult.Rejected(it) }

                // الترحيل لا يزيد عدد المقاطع ولا يقتطع المحتوى. نتحقق من السعة المنطقية بعد استبدال
                // حجم الصف القديم بالحجم الفعلي المقروء، ونبقي المصدر كما هو عند تجاوز الحد.
                ClipLimits.checkCapacity(
                    stats = stats,
                    clipCount = storage.count(),
                    usedBytes = usedBytes(),
                    isNew = false,
                    replacingBytes = meta.byteCount
                )?.let { return MigrateResult.Rejected(it) }

                if (!k.isValid()) {
                    return MigrateResult.Denied(ClipAccessDeniedException.Reason.NO_SESSION)
                }

                val fileId = randomBytes(16)
                val dest = enc.newFileName()
                val sourceName = meta.bodyFile

                val begun = try {
                    withStorageMutation { changed ->
                        val current = storage.get(id)
                        if (current == null ||
                            current.storageState != StorageState.LEGACY_PLAINTEXT ||
                            current.bodyFile != sourceName ||
                            current.locked
                        ) {
                            false
                        } else {
                            rows.beginMigration(id, fileId, sourceName, dest).also { begun ->
                                if (begun) changed(id)
                            }
                        }
                    }
                } catch (e: Exception) {
                    false
                }
                if (!begun) {
                    return MigrateResult.NotMigratable
                }

                var activated = false
                try {
                    hook.at(SecurePoints.MIG_AFTER_BEGIN)

                    enc.writeTemp(dest, id, fileId, bytes, k.wrapper)
                    hook.at(SecurePoints.MIG_AFTER_TEMP_WRITE)

                    enc.commit(dest)
                    hook.at(SecurePoints.MIG_AFTER_COMMIT)

                    verifyFile(dest, id, k.wrapper, bytes)
                    hook.at(SecurePoints.MIG_AFTER_VERIFY)

                    if (!k.isValid()) {
                        throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NO_SESSION)
                    }

                    val hash = SecureContentHasher.hash(k.hashKey, text)
                    val migratedPlain = metaOf(text, stats, hash)
                    val blob = ClipMetaCodec.seal(migratedPlain, k.metaKey, id, fileId, random)
                    val previewBlob = ClipPreviewProjectionCodec.seal(
                        ClipPreviewProjection(migratedPlain.preview, migratedPlain.previewTail ?: "", migratedPlain.charCount),
                        session ?: throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NO_SESSION),
                        id, fileId, random
                    )
                    val current = session
                        ?: throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NO_SESSION)
                    val ok = try {
                        authority.withCurrentSession(current) {
                        withStorageMutation { changed ->
                        if (!matchesPending(
                                storage.getIncludingHidden(id), PendingKind.MIGRATE,
                                dest, fileId, sourceName, locked = false
                            )
                        ) {
                            false
                        } else {
                            rows.activateMigrationWithPreview(id, blob, previewBlob).also { activated ->
                                if (activated) changed(id)
                            }
                        }
                        }
                    }
                    } catch (error: Exception) {
                        previewBlob.fill(0)
                        blob.fill(0)
                        throw error
                    }

                    if (!ok) {
                        previewBlob.fill(0)
                        blob.fill(0)
                        throw IllegalStateException("activation rejected")
                    }
                    previewBlob.fill(0)
                    blob.fill(0)

                    activated = true
                    hook.at(SecurePoints.MIG_AFTER_ACTIVATE)
                } catch (e: Exception) {
                    if (!activated) {
                        // لا حذف للمصدر القديم؛ إنه المرجع الوحيد الموثوق حتى اعتماد ACTIVE.
                        ClipReconcileExecutor.quietly {
                            withStorageMutation { changed ->
                                if (matchesPending(
                                        storage.getIncludingHidden(id), PendingKind.MIGRATE,
                                        dest, fileId, sourceName, locked = false
                                    ) && rows.abortMigration(id)
                                ) changed(id)
                            }
                        }
                        ClipReconcileExecutor.quietly { enc.deleteTemp(dest) }
                        ClipReconcileExecutor.quietly { enc.delete(dest) }

                        return if (!k.isValid()) {
                            MigrateResult.Denied(ClipAccessDeniedException.Reason.NO_SESSION)
                        } else {
                            MigrateResult.Failed
                        }
                    }
                    // فشل بعد اعتماد ACTIVE: لا نتراجع عن الصف المعتمد، ونواصل حذف المصدر القديم.
                }

                // المصدر القديم لا يُحذف إلا بعد اعتماد النسخة المشفرة.
                ClipReconcileExecutor.quietly { legacyBodies.deleteBody(sourceName) }
                hook.at(SecurePoints.MIG_AFTER_SOURCE_DELETE)

                return MigrateResult.Migrated
            } finally {
                // إزالة النسخة المؤقتة من بايتات النص بعد معالجة مقطع واحد.
                bytes.fill(0)
            }
        }
    }

    /** ضغط القاعدة بعد اكتمال دفعة الترحيل، وليس أثناء ترحيل أي مقطع. */
    fun compactAfterMigration(): ClipMigrationCompactionReport? =
        migrationMaintenance?.compactAfterMigration()

    // ---------------- المصالحة العميقة ----------------

    /**
     * مصالحة كاملة: الجزء الآمن بلا مفاتيح، ثم إتمام/إجهاض العمليات المعلقة بتحقق فعلي بالمفاتيح.
     * بلا جلسة (أو لمقطع مقفل بلا تصريح) تبقى العمليات المعلقة كما هي ولا يُحذف شيء بسببها.
     * null عند تعذر قراءة أحد المجلدين.
     */
    fun reconcile(session: VaultSession?): SecureReconcileReport? {
        val legacyFiles = legacyBodies.listFiles() ?: return null
        val encFiles = enc.list() ?: return null

        // المصالحة قد تُجهض PENDING/MIGRATE أو تعتمد ACTIVE وتفرّغ أعمدة plaintext؛ لذلك
        // لا تنفذ أي كتابة قبل تفعيل secure_delete والتحقق منه على اتصال SQLite الحالي.
        val databaseState = try {
            migrationMaintenance?.prepareForLegacyMigration()
        } catch (e: Exception) {
            null
        } ?: return null
        if (!databaseState.safeForMigration) return null

        val reconciliationRows = storage.allIncludingHidden()
        val initialPlan = ClipReconcilerV3.plan(
            reconciliationRows,
            legacyFiles,
            encFiles,
            { name, temp -> enc.peekHeader(name, temp) },
            clock()
        )

        // لا يُجهَض PENDING/MIGRATE لمجرد وجود ملف مصدر؛ نتحقق من بصمة المصدر المسجلة أولًا.
        // المقطع المقفل فرديًا يبقى PENDING ولا يُمس عبر مسار المصالحة عديم المفاتيح.
        val verifiedAborts = ArrayList<Long>()
        val deferredBeforeKeys = ArrayList<Long>()
        val findings = ArrayList<ClipReconcilerV3.Finding>(initialPlan.findings)
        for (id in initialPlan.abortMigrations) {
            val pending = storage.getIncludingHidden(id) ?: continue
            if (pending.locked) {
                deferredBeforeKeys.add(id)
                continue
            }

            val sourceBytes = readLegacyBodyBytes(pending.pendingSource ?: pending.bodyFile)
            val sourceText = sourceBytes?.let {
                try { Utf8.decodeStrict(it, 0, it.size) } catch (e: Exception) { null }
            }
            val sourceVerified = sourceText != null && legacySourceMatchesHash(id, sourceText)
            sourceBytes?.fill(0)

            if (sourceVerified) {
                verifiedAborts.add(id)
            } else {
                findings.add(ClipReconcilerV3.Finding(
                    ClipReconcilerV3.Finding.Kind.PENDING_CORRUPT,
                    id,
                    pending.pendingSource ?: pending.bodyFile
                ))
            }
        }

        val plan = ClipReconcilerV3.Plan(
            legacyRowsToDelete = initialPlan.legacyRowsToDelete,
            legacyFilesToDelete = initialPlan.legacyFilesToDelete,
            legacyTempsToDelete = initialPlan.legacyTempsToDelete,
            abortMigrations = verifiedAborts,
            deletePendingCreates = initialPlan.deletePendingCreates,
            encFilesToDelete = initialPlan.encFilesToDelete,
            encTempsToDelete = initialPlan.encTempsToDelete,
            needsKey = initialPlan.needsKey,
            findings = findings
        )

        ClipReconcileExecutor.executeKeyless(plan, storage, rows, legacyBodies, enc, authority, reconciliationRows.associateBy { it.id })

        val activated = ArrayList<Long>()
        val aborted = ArrayList<Long>(plan.abortMigrations)
        val deferred = ArrayList<Long>(deferredBeforeKeys)
        // أدرج الأعطال البنيوية ومصادر الترحيل غير الموثوقة التي اكتشفتها الخطة.
        val corrupt = ArrayList<Long>()
        for (finding in plan.findings) {
            finding.id?.let { if (it !in corrupt) corrupt.add(it) }
        }

        for (id in plan.needsKey) {
            val meta = storage.getIncludingHidden(id) ?: continue

            if (meta.locked) {
                deferred.add(id)
                continue
            }

            val keys = try {
                authority.keysForNew(id, session, null)
            } catch (e: ClipAccessDeniedException) {
                deferred.add(id)
                continue
            }

            keys.use { k ->
                when (completePending(meta, k, session)) {
                    Outcome.ACTIVATED -> activated.add(id)
                    Outcome.ABORTED -> aborted.add(id)
                    Outcome.CORRUPT -> if (id !in corrupt) corrupt.add(id)
                    Outcome.DEFERRED -> deferred.add(id)
                }
            }
        }

        return SecureReconcileReport(plan, activated, aborted, deferred, corrupt)
    }

    private enum class Outcome { ACTIVATED, ABORTED, CORRUPT, DEFERRED }

    private fun completePending(meta: ClipMeta, k: ClipKeys, session: VaultSession?): Outcome {
        val id = meta.id
        val dest = meta.pendingDest ?: meta.bodyFile
        val fileId = rows.readSecure(id)?.fileId ?: return Outcome.CORRUPT

        if (meta.pendingKind == PendingKind.CREATE) {
            val destText = decodeDestination(id, dest, meta.fileIdHex, k)
            if (destText == null) {
                return Outcome.CORRUPT
            }

            if (activate(id, destText, fileId, k, migrate = false, session = session, expected = meta)) {
                return Outcome.ACTIVATED
            }
            return if (k.isValid()) Outcome.CORRUPT else Outcome.DEFERRED
        }

        val sourceName = meta.pendingSource ?: meta.bodyFile
        val sourceBytes = readLegacyBodyBytes(sourceName)
        val destBytes = decodeDestinationBytes(id, dest, meta.fileIdHex, k)

        try {
            // أولًا نثبت أن المصدر يطابق HMAC القديم المسجل، ثم نطلب تطابق البايتات كاملةً
            // بين المصدر والوجهة؛ التجزئة وحدها لا تسمح باعتماد الوجهة.
            val sourceText = sourceBytes?.let {
                try { Utf8.decodeStrict(it, 0, it.size) } catch (e: Exception) { null }
            }
            val sourceVerified = sourceText != null && legacySourceMatchesHash(id, sourceText)

            if (sourceVerified && sourceBytes != null && destBytes != null && sourceBytes.contentEquals(destBytes)) {
                val destText = try {
                    Utf8.decodeStrict(destBytes, 0, destBytes.size)
                } catch (e: Exception) {
                    null
                }

                if (destText != null) {
                    val ok = activate(id, destText, fileId, k, migrate = true, session = session, expected = meta)

                    if (ok) {
                        ClipReconcileExecutor.quietly { legacyBodies.deleteBody(sourceName) }
                    }

                    return if (ok) Outcome.ACTIVATED else if (k.isValid()) Outcome.CORRUPT else Outcome.DEFERRED
                }
            }

            if (sourceVerified) {
                // المصدر القديم موثوق وفق بصمته؛ الوجهة مفقودة أو مختلفة، فالرجوع إلى LEGACY آمن.
                ClipReconcileExecutor.quietly {
                    withStorageMutation { changed ->
                        if (matchesPending(
                                storage.getIncludingHidden(id), PendingKind.MIGRATE,
                                dest, fileId, sourceName, locked = false
                            ) && rows.abortMigration(id)
                        ) changed(id)
                    }
                }
                ClipReconcileExecutor.quietly { enc.deleteTemp(dest) }
                ClipReconcileExecutor.quietly { enc.delete(dest) }

                return Outcome.ABORTED
            }

            // لا يمكن إثبات سلامة المصدر؛ لا نعتمد وجهة مختلفة ولا نحذف أي نسخة قابلة للاسترداد.
            return Outcome.CORRUPT
        } finally {
            sourceBytes?.fill(0)
            destBytes?.fill(0)
        }
    }

    /** يتحقق من HMAC القديم المسجل دون استخدام VMK أو أي تصريح DEK. */
    private fun legacySourceMatchesHash(id: Long, text: String): Boolean = try {
        storage.findAllByHash(legacyHasher(text)).any { it.id == id }
    } catch (e: Exception) {
        false
    }

    /** قراءة المصدر القديم كاملًا لمقطع واحد، مع رفض أي جسم يتجاوز حد نقاط Unicode الممكنة. */
    private fun readLegacyBodyBytes(name: String): ByteArray? {
        return try {
            val source = legacyBodies.openSource(name) ?: return null
            source.use {
                if (it.length < 0L || it.length > ClipLimits.MAX_CODE_POINTS.toLong() * 4L || it.length > Int.MAX_VALUE.toLong()) {
                    return null
                }
                ClipStreams.readRange(it, 0L, it.length) { false }
            }
        } catch (e: Exception) {
            null
        }
    }

    /** يفك الوجهة (أو المؤقت بعد نقله ذريًا) إلى بايتاتها الأصلية للتحقق الكامل. */
    private fun decodeDestinationBytes(id: Long, dest: String, fileIdHex: String?, k: ClipKeys): ByteArray? {
        return try {
            if (!enc.exists(dest)) {
                if (!enc.tempExists(dest)) return null

                val tempHeader = enc.peekHeader(dest, true)
                if (tempHeader == null || tempHeader.clipId != id || tempHeader.fileIdHex != fileIdHex ||
                    !tempHeader.sizeConsistent || tempHeader.plainLength > ClipLimits.MAX_CODE_POINTS.toLong() * 4L
                ) return null

                val bytes = enc.openTemp(dest, id, k.wrapper).use { source ->
                    if (source.length < 0L || source.length > ClipLimits.MAX_CODE_POINTS.toLong() * 4L || source.length > Int.MAX_VALUE.toLong()) {
                        return null
                    }
                    ClipStreams.readRange(source, 0L, source.length) { false } ?: return null
                }
                enc.commit(dest)
                bytes
            } else {
                val header = enc.peekHeader(dest)
                if (header == null || header.clipId != id || header.fileIdHex != fileIdHex ||
                    !header.sizeConsistent || header.plainLength > ClipLimits.MAX_CODE_POINTS.toLong() * 4L
                ) return null

                enc.open(dest, id, k.wrapper).use { source ->
                    if (source.length < 0L || source.length > ClipLimits.MAX_CODE_POINTS.toLong() * 4L || source.length > Int.MAX_VALUE.toLong()) {
                        return null
                    }
                    ClipStreams.readRange(source, 0L, source.length) { false }
                }
            }
        } catch (e: Exception) {
            null
        }
    }

    /** تحويل بيانات الوجهة الصارمة إلى نص لعمليات PENDING/CREATE. */
    private fun decodeDestination(id: Long, dest: String, fileIdHex: String?, k: ClipKeys): String? {
        val bytes = decodeDestinationBytes(id, dest, fileIdHex, k) ?: return null
        return try {
            Utf8.decodeStrict(bytes, 0, bytes.size)
        } catch (e: Exception) {
            null
        } finally {
            bytes.fill(0)
        }
    }

    private fun activate(
        id: Long,
        text: String,
        fileId: ByteArray,
        k: ClipKeys,
        migrate: Boolean,
        session: VaultSession?,
        expected: ClipMeta
    ): Boolean {
        return try {
            if (!k.isValid()) {
                return false
            }

            val stats = ClipLimits.statsOf(text)
            val plainMeta = metaOf(text, stats, SecureContentHasher.hash(k.hashKey, text))
            val blob = ClipMetaCodec.seal(plainMeta, k.metaKey, id, fileId, random)
            val current = session ?: return false
            val previewBlob = ClipPreviewProjectionCodec.seal(
                ClipPreviewProjection(plainMeta.preview, plainMeta.previewTail ?: "", plainMeta.charCount),
                current, id, fileId, random
            )
            try {
                authority.withCurrentSession(current) {
                    withStorageMutation { changed ->
                        val kind = if (migrate) PendingKind.MIGRATE else PendingKind.CREATE
                        val pending = storage.getIncludingHidden(id)
                        if (pending == null ||
                            pending.storageState != StorageState.PENDING ||
                            pending.pendingKind != kind ||
                            pending.bodyFile != expected.bodyFile ||
                            pending.pendingDest != expected.pendingDest ||
                            pending.pendingSource != expected.pendingSource ||
                            pending.fileIdHex != expected.fileIdHex ||
                            pending.locked != expected.locked ||
                            pending.fileIdHex != fileIdHex(fileId)
                        ) {
                            false
                        } else {
                            val didActivate = if (migrate) {
                                rows.activateMigrationWithPreview(id, blob, previewBlob)
                            } else {
                                rows.activateCreateWithPreview(id, blob, null, previewBlob)
                            }
                            if (didActivate) changed(id)
                            didActivate
                        }
                    }
                }
            } finally {
                blob.fill(0)
                previewBlob.fill(0)
            }
        } catch (e: Exception) {
            false
        }
    }

    private fun randomBytes(size: Int): ByteArray {
        val bytes = ByteArray(size)
        random.nextBytes(bytes)

        return bytes
    }

    private companion object {
        val VISIBLE = SecureClipView.Status.VISIBLE
    }
}

/** مصدر يفحص صلاحية الوصول عند كل قراءة: بعد سحب التصريح أو إغلاق الجلسة تُرفض القراءة. */
private class AccessScopedSource(
    private val inner: ClipByteSource,
    private val keys: ClipKeys
) : ClipByteSource {

    override val length: Long get() = inner.length

    override fun read(position: Long, buffer: ByteArray, offset: Int, count: Int): Int {
        if (!keys.isValid()) {
            throw CryptoException("access revoked")
        }

        return inner.read(position, buffer, offset, count)
    }

    override fun close() {
        try {
            inner.close()
        } finally {
            keys.close()
        }
    }
}
