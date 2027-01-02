package com.arabicsmart.keyboard.clip

import com.arabicsmart.keyboard.vault.VaultError
import com.arabicsmart.keyboard.vault.VaultException
import java.security.MessageDigest
import java.security.SecureRandom
import java.io.IOException

/**
 * منفذ التوجيه الوحيد لعمليات الحافظة (8.2-B2-2). يملكه ClipManager على خيط الحافظة الواحد، ويقرر لكل عملية
 * المستودع الصحيح بحسب storageState وحالة تهيئة الخزنة:
 *
 *  - LEGACY_PLAINTEXT قبل تهيئة الخزنة: ClipRepository كما كان تمامًا.
 *  - LEGACY_PLAINTEXT بعد التهيئة: القراءة من المصدر القديم؛ لا كتابة نصية جديدة؛ تعديل جسم قديم = ترحيل ذلك
 *    المقطع وحده (SecureClipRepository.migrateOne) ثم تعديل مشفر؛ ينسق B2-3 الترحيل المتسلسل من ClipManager.
 *  - ACTIVE: كل قراءة/فتح/تحديث جسم عبر SecureClipRepository بجلسة صالحة حصريًا.
 *  - PENDING: مخفي عن العرض والعمليات العادية؛ تتولاه المصالحة وحدها (لا تحويل بالتخمين).
 *  - الخزنة مهيأة ولا جلسة: رفض مغلق (Denied/استثناء) دون رجوع إلى plaintext.
 *
 * العمليات التنظيمية (التثبيت وتسجيل آخر إجراء) لا تمس الأجسام؛ تمر بعد فحص حالة المقطع عبر منطق ClipRepository
 * نفسه فتحفظ دلالات الترتيب (pinPos وسطر الحداثة) بلا نسخة ثانية منه.
 * يُستدعى من خيط واحد فقط. لا يسجل شيئًا.
 */
internal class ClipOperationRouter(
    private val storage: ClipStorage,
    private val legacy: ClipRepository,
    private val secure: SecureClipRepository,
    private val legacyBodies: ClipBodies,
    private val gate: ClipVaultGate,
    private val recoveryKey: ClipDekRecoveryKeyProvider = AndroidClipDekRecoveryKeyProvider(),
    private val random: SecureRandom = SecureRandom()
) : ClipOperations, ClipAuthorizedOperations {

    override fun beginAuthorizedOperation(
        clipId: Long,
        operation: ClipAccessOperation
    ): ClipOperationStart {
        val session = if (gate.encryptionStarted()) {
            gate.session() ?: throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NO_SESSION)
        } else null
        return secure.beginAuthorizedOperation(clipId, operation, session)
    }

    override fun <T> withAuthorizedEffect(
        context: ClipOperationContext,
        clipId: Long,
        operation: ClipAccessOperation,
        block: () -> T
    ): T = secure.withAuthorizedEffect(context, clipId, operation, block)

    /** true ما لم يوجد أي صف بحالة أو تنسيق غير «قديم صريح»: يبقى السلوك السابق حرفيًا. */
    private fun legacyOnly(): Boolean =
        !gate.encryptionStarted() && !ClipReconcilerV3.hasV3Rows(storage.allIncludingHidden())

    // ---------------- العرض ----------------

    override fun snapshot(): ClipSnapshot {
        if (legacyOnly()) return legacy.snapshot()

        // Individually locked ACTIVE clips remain visible as protected metadata without
        // opening the vault. Unlocked ACTIVE clips and all LEGACY rows remain hidden then.
        val session = gate.session()
        val vaultInitialized = gate.encryptionStarted()
        val firstLegacy = if (vaultInitialized && session != null) {
            storage.allIncludingHidden().firstOrNull {
                it.storageState == StorageState.LEGACY_PLAINTEXT && !it.locked
            }
        } else null
        val readSnapshot = {
            val shown = ArrayList<ClipMeta>()
            if (vaultInitialized && session == null) {
                // Do not even request LEGACY projections without a current session.
                // Locked ACTIVE rows contribute metadata only; no preview/body is opened.
                for (meta in storage.all()) {
                    if (meta.storageState == StorageState.ACTIVE && meta.locked) {
                        shown.add(
                            meta.copy(
                                locked = true,
                                preview = "",
                                previewTail = "",
                                lineCount = 0,
                                charCount = 0,
                                byteCount = 0L
                            )
                        )
                    }
                }
            } else {
                for (view in secure.list(session)) {
                    val meta = view.meta
                    if (meta.storageState == StorageState.PENDING) continue
                    when (view.status) {
                        SecureClipView.Status.VISIBLE -> shown.add(withPlain(view.meta, view.content))
                        SecureClipView.Status.HIDDEN_LOCKED -> {
                            if (meta.storageState == StorageState.ACTIVE) {
                                shown.add(
                                    meta.copy(
                                        locked = true,
                                        preview = "",
                                        previewTail = "",
                                        lineCount = 0,
                                        charCount = 0,
                                        byteCount = 0L
                                    )
                                )
                            }
                        }
                        SecureClipView.Status.HIDDEN_NO_SESSION,
                        SecureClipView.Status.UNREADABLE -> Unit
                    }
                }
            }
            ClipSnapshot(
                items = ClipOrdering.display(shown),
                pinnedCount = shown.count { it.pinned },
                usedBytes = secure.usedBytesTotal(),
                extraBytes = legacyBodies.extraBytes(),
                recentId = ClipOrdering.recentId(shown)
            )
        }
        return if (firstLegacy != null && session != null) {
            secure.withAccess(firstLegacy, session, readSnapshot)
        } else readSnapshot()
    }

    /** ACTIVE: البيانات المفكوكة مكان الأعمدة الصريحة المفرَّغة؛ غير ذلك كما هو. */
    private fun withPlain(meta: ClipMeta, plain: ClipMetaPlain?): ClipMeta {
        if (meta.storageState != StorageState.ACTIVE || plain == null) {
            return meta
        }

        return meta.copy(
            preview = plain.preview,
            previewTail = plain.previewTail,
            lineCount = plain.lineCount,
            charCount = plain.charCount,
            byteCount = plain.byteCount
        )
    }

    override fun meta(id: Long): ClipMeta? {
        val meta = storage.get(id) ?: return null

        return when (meta.storageState) {
            StorageState.LEGACY_PLAINTEXT -> {
                if (!gate.encryptionStarted()) meta else {
                    val session = gate.session()
                        ?: throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NO_SESSION)
                    secure.withAccess(meta, session) { meta }
                }
            }

            StorageState.ACTIVE -> {
                val view = secure.view(id, gate.session()) ?: return null

                when (view.status) {
                    SecureClipView.Status.VISIBLE -> withPlain(view.meta, view.content)
                    SecureClipView.Status.HIDDEN_LOCKED ->
                        throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NO_GRANT)
                    SecureClipView.Status.HIDDEN_NO_SESSION ->
                        throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NO_SESSION)
                    SecureClipView.Status.UNREADABLE -> throw IOException("unreadable metadata")
                }
            }

            StorageState.PENDING ->
                throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NOT_READY)
            else -> null
        }
    }

    // ---------------- القراءة ----------------

    override fun readText(id: Long): String? {
        val meta = storage.get(id) ?: return null

        return when (meta.storageState) {
            StorageState.LEGACY_PLAINTEXT -> {
                if (!gate.encryptionStarted()) legacy.readText(id) else {
                    val session = gate.session()
                        ?: throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NO_SESSION)
                    secure.withAccess(meta, session) { legacy.readText(id) }
                }
            }
            StorageState.ACTIVE -> secure.readText(id, gate.session())
            StorageState.PENDING ->
                throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NOT_READY)
            else -> null
        }
    }

    override fun openBody(id: Long): ClipByteSource? {
        val meta = storage.get(id) ?: return null

        return when (meta.storageState) {
            StorageState.LEGACY_PLAINTEXT -> {
                if (!gate.encryptionStarted()) legacy.openBody(id) else {
                    val session = gate.session()
                        ?: throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NO_SESSION)
                    val source = secure.withAccess(meta, session) { legacy.openBody(id) } ?: return null
                    object : ClipByteSource {
                        override val length: Long
                            get() = secure.withAccess(meta, session) { source.length }
                        override fun read(position: Long, buffer: ByteArray, offset: Int, count: Int): Int =
                            secure.withAccess(meta, session) { source.read(position, buffer, offset, count) }
                        override fun close() = source.close()
                    }
                }
            }
            StorageState.ACTIVE -> secure.openBody(id, gate.session())
            StorageState.PENDING ->
                throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NOT_READY)
            else -> null
        }
    }

    // ---------------- الإنشاء ----------------

    override fun saveCaptured(text: String): SaveResult = saveNew(text, ClipAction.COPY)

    override fun saveFromEditor(text: String): SaveResult = saveNew(text, ClipAction.EDIT)

    private fun saveNew(text: String, action: Int): SaveResult {
        if (!gate.encryptionStarted()) {
            return if (action == ClipAction.COPY) legacy.saveCaptured(text) else legacy.saveFromEditor(text)
        }

        // بعد تهيئة الخزنة لا مسار نصي أبدًا: بلا جلسة ⇒ Denied.
        val result = when (val created = secure.createClip(text, gate.session())) {
            is SecureSaveResult.Saved -> SaveResult.Saved(created.id)
            is SecureSaveResult.Duplicate -> SaveResult.Duplicate(created.id)
            is SecureSaveResult.Rejected -> SaveResult.Rejected(created.violation)
            is SecureSaveResult.Denied -> SaveResult.Denied(created.reason)
            is SecureSaveResult.Failed -> SaveResult.Failed
        }

        when (result) {
            is SaveResult.Saved -> recordAction(result.id, action)
            is SaveResult.Duplicate -> recordAction(result.id, action)
            else -> Unit
        }

        return result
    }

    // ---------------- التعديل ----------------

    override fun updateText(id: Long, text: String): UpdateResult {
        val meta = storage.get(id) ?: return UpdateResult.NotFound

        return when (meta.storageState) {
            StorageState.LEGACY_PLAINTEXT ->
                if (gate.encryptionStarted()) updateLegacyAfterStart(meta, text) else legacy.updateText(id, text)

            StorageState.ACTIVE -> updateActive(id, text)

            else -> UpdateResult.Failed
        }
    }

    /** مقطع قديم بعد تهيئة الخزنة: لا تعديل نصي؛ يُرحَّل هذا المقطع وحده ثم يُعدَّل مشفرًا. */
    private fun updateLegacyAfterStart(meta: ClipMeta, text: String): UpdateResult {
        val stats = ClipLimits.statsOf(text)
        ClipLimits.checkPerClip(stats)?.let { return UpdateResult.Rejected(it) }
        val session = gate.session()
            ?: return UpdateResult.Denied(ClipAccessDeniedException.Reason.NO_SESSION)

        return try {
            secure.withAccess(meta, session) {
                val stored = legacy.readText(meta.id) ?: return@withAccess UpdateResult.Failed
                if (stored == text) return@withAccess UpdateResult.Updated(meta.id)
                when (val migrated = secure.migrateOne(meta.id, session)) {
                    is MigrateResult.Migrated -> Unit
                    is MigrateResult.Rejected -> return@withAccess UpdateResult.Rejected(migrated.violation)
                    is MigrateResult.Denied -> return@withAccess UpdateResult.Denied(migrated.reason)
                    is MigrateResult.NotMigratable -> return@withAccess UpdateResult.Failed
                    is MigrateResult.Failed -> return@withAccess UpdateResult.Failed
                }
                updateActive(meta.id, text)
            }
        } catch (error: ClipAccessDeniedException) {
            UpdateResult.Denied(error.reason)
        } catch (error: VaultException) {
            if (error.error == VaultError.SESSION_CLOSED) {
                UpdateResult.Denied(ClipAccessDeniedException.Reason.NO_SESSION)
            } else {
                UpdateResult.Failed
            }
        }
    }

    private fun updateActive(id: Long, text: String): UpdateResult =
        when (val updated = secure.updateText(id, text, gate.session())) {
            is SecureUpdateResult.Updated -> {
                if (updated.changed) {
                    recordAction(id, ClipAction.EDIT)
                }

                UpdateResult.Updated(id)
            }

            is SecureUpdateResult.MergedInto -> {
                recordAction(updated.existingId, ClipAction.EDIT)

                UpdateResult.MergedInto(updated.existingId)
            }

            is SecureUpdateResult.NotFound -> UpdateResult.NotFound
            is SecureUpdateResult.Rejected -> UpdateResult.Rejected(updated.violation)
            is SecureUpdateResult.Denied -> UpdateResult.Denied(updated.reason)
            is SecureUpdateResult.Failed -> UpdateResult.Failed
        }

    /** فتح دائم لمقطع ACTIVE مقفل: إعادة تشفيره من DEK إلى VMK بعد إثبات PIN. */
    override fun unlockClip(id: Long, pin: CharArray): Boolean {
        try {
            val session = gate.session()
                ?: throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NO_SESSION)
            if (!session.isOpen) {
                throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NO_SESSION)
            }
            val expectedVaultId = session.vaultId.copyOf()
            try {
                val context = secure.beginUnlockContext(id, session) ?: return false
                return gate.withVerifiedPinWrapKey(pin) { vaultId, pinWrapKey ->
                    if (!MessageDigest.isEqual(vaultId, expectedVaultId)) {
                        throw VaultException(VaultError.ENVELOPE_CORRUPT, "PIN proof belongs to a different vault")
                    }
                    secure.unlockClip(id, context, session, vaultId, pinWrapKey)
                }
            } finally {
                expectedVaultId.fill(0)
            }
        } finally {
            pin.fill('\u0000')
        }
    }

    /**
     * مسار القفل الإنتاجي: جلسة ثم تذكرة EDIT، وبعدها فقط إثبات PIN عبر G1. لا يُستعمل
     * مسار LEGACY/PENDING ولا تُمنح صلاحية DEK تلقائيًا بعد اعتماد القفل.
     */
    override fun lockClip(id: Long, pin: CharArray): Boolean {
        try {
            val session = gate.session()
                ?: throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NO_SESSION)
            if (!session.isOpen) {
                throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NO_SESSION)
            }

            val row = storage.getIncludingHidden(id) ?: return false
            if (row.storageState != StorageState.ACTIVE ||
                row.pendingKind != PendingKind.NONE ||
                row.formatVersion != BodyFormat.ENCRYPTED_V1 ||
                row.locked
            ) return false

            val context = when (val issued = secure.beginAuthorizedOperation(id, ClipAccessOperation.EDIT, session)) {
                is ClipOperationStart.Issued -> issued.context
                is ClipOperationStart.Denied -> throw ClipAccessDeniedException(issued.reason)
                ClipOperationStart.NotFound -> return false
            }

            return gate.withVerifiedPinWrapKey(pin) { vaultId, pinWrapKey ->
                if (!recoveryKey.exists()) {
                    val lockedRowsExist = storage.allIncludingHidden().any {
                        it.storageState == StorageState.ACTIVE && it.locked
                    }
                    if (lockedRowsExist) {
                        throw VaultException(VaultError.KEY_MISSING, "clip DEK recovery key is required by locked clips")
                    }
                    recoveryKey.create()
                }

                val dek = ByteArray(ClipDekEnvelope.DEK_BYTES)
                random.nextBytes(dek)
                var wrap: ByteArray? = null
                try {
                    wrap = recoveryKey.createEnvelope(dek, pinWrapKey, vaultId, id)
                    val opened = ClipDekEnvelope.openForPin(wrap, pinWrapKey, vaultId, id)
                    try {
                        if (!MessageDigest.isEqual(opened, dek)) {
                            throw VaultException(VaultError.ENVELOPE_CORRUPT, "new DEK envelope failed verification")
                        }
                    } finally {
                        opened.fill(0)
                    }
                    secure.lockActiveClip(id, session, context, LockMaterial(dek, wrap))
                } finally {
                    dek.fill(0)
                    wrap?.fill(0)
                }
            }
        } finally {
            pin.fill('\u0000')
        }
    }

    // ---------------- العمليات التنظيمية ----------------

    private fun organizable(id: Long, operation: () -> Boolean): Boolean {
        val meta = storage.get(id) ?: return false

        return when (meta.storageState) {
            StorageState.PENDING -> false
            // ACTIVE يمر عبر التفويض ويظل القفل متزامنًا مع معاملة الترتيب/الإجراء.
            StorageState.ACTIVE -> try {
                secure.withAccess(meta, gate.session(), operation)
            } catch (e: ClipAccessDeniedException) {
                false
            }
            StorageState.LEGACY_PLAINTEXT -> if (!gate.encryptionStarted()) operation() else try {
                val session = gate.session()
                    ?: throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NO_SESSION)
                secure.withAccess(meta, session, operation)
            } catch (_: ClipAccessDeniedException) {
                false
            }
            else -> false
        }
    }

    override fun recordAction(id: Long, action: Int): Boolean =
        organizable(id) { legacy.recordAction(id, action) }

    override fun setPinned(id: Long, pinned: Boolean): Boolean {
        val current = storage.get(id) ?: return false
        if (current.storageState == StorageState.ACTIVE && current.locked) {
            return try {
                secure.withLockedMetadataAccess(id, gate.session()) {
                    legacy.setPinnedLockedMetadata(id, pinned)
                }
            } catch (_: ClipAccessDeniedException) {
                false
            }
        }
        return organizable(id) { legacy.setPinned(id, pinned) }
    }

    // ---------------- الحذف ----------------

    override fun delete(id: Long) {
        if (legacyOnly()) {
            legacy.delete(id)

            return
        }

        val meta = storage.get(id) ?: return

        if (meta.storageState != StorageState.PENDING) {
            val session = if (gate.encryptionStarted()) {
                gate.session() ?: throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NO_SESSION)
            } else gate.session()
            secure.delete(id, session)
        }
    }

    override fun deleteManyReport(ids: Collection<Long>): DeleteReport {
        if (legacyOnly()) {
            return legacy.deleteManyReport(ids)
        }

        // PENDING تتولاه المصالحة وحدها: لا يدخل في أي حذف عادي أو جماعي.
        val eligible = ids.distinct().filter { storage.get(it)?.storageState != StorageState.PENDING }
        val session = if (gate.encryptionStarted()) {
            gate.session() ?: throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NO_SESSION)
        } else gate.session()
        return secure.deleteMany(eligible, session)
    }

    override fun deleteManyIds(ids: Collection<Long>): List<Long> = deleteManyReport(ids).deleted

    override fun deleteUnpinnedReport(): DeleteReport {
        if (legacyOnly()) {
            return legacy.deleteUnpinnedReport()
        }

        return deleteManyReport(storage.all().filter { !it.pinned }.map { it.id })
    }

    override fun deleteUnpinnedIds(): List<Long> = deleteUnpinnedReport().deleted

    override fun clearAll() {
        if (legacyOnly()) {
            legacy.clearAll()

            return
        }

        // تُقرأ الصفوف وتحذف داخل حد السلطة نفسه، ولا تُفقد صفوف أُنشئت بالتزامن.
        val session = if (gate.encryptionStarted()) {
            gate.session() ?: throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NO_SESSION)
        } else gate.session()
        secure.clearAll(session)
    }

    // ---------------- الصيانة ----------------

    override fun rowIds(): Set<Long> = legacy.rowIds()

    override fun reconcile() {
        // قبل تهيئة الخزنة لا توجد حالات V3: نحافظ على المصالحة القديمة حرفيًا.
        // بعد التهيئة نستخدم deep reconcile حتى لو كانت كل الصفوف ما تزال LEGACY.
        if (!gate.encryptionStarted() && legacyOnly()) {
            legacy.reconcile()
            return
        }

        if (secure.reconcile(gate.session()) == null) {
            throw IOException("secure clipboard reconciliation could not be completed")
        }
    }

    // ---------------- ترحيل B2-3 ----------------

    override fun migrationSessionOpen(): Boolean {
        if (!gate.encryptionStarted()) return false
        return gate.session()?.isOpen == true
    }

    override fun legacyMigrationCandidates(): List<Long> =
        storage.allIncludingHidden()
            .asSequence()
            .filter {
                it.storageState == StorageState.LEGACY_PLAINTEXT &&
                    it.formatVersion == BodyFormat.LEGACY_UTF8 &&
                    !it.locked
            }
            .map { it.id }
            .sorted()
            .toList()

    override fun migrateLegacyOne(id: Long): MigrateResult {
        if (!migrationSessionOpen()) {
            return MigrateResult.Denied(ClipAccessDeniedException.Reason.NO_SESSION)
        }
        // session() تؤخذ من VaultManager عند التنفيذ، ولا تُحفظ في المنسق أو بين المقاطع.
        return secure.migrateOne(id, gate.session())
    }

    override fun compactAfterMigration(): ClipMigrationCompactionReport? =
        secure.compactAfterMigration()

    override fun backfillPreviewTails(): Int {
        if (!gate.encryptionStarted()) return legacy.backfillPreviewTails()
        val session = gate.session() ?: return 0
        val candidate = storage.allIncludingHidden().firstOrNull {
            it.storageState == StorageState.LEGACY_PLAINTEXT && !it.locked && it.previewTail == null
        } ?: return 0
        return secure.withAccess(candidate, session) { legacy.backfillPreviewTails() }
    }
}
