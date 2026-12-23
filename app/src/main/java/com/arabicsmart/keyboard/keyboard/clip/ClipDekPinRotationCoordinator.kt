package com.arabicsmart.keyboard.clip

import com.arabicsmart.keyboard.vault.PinEnvelopeRotationCoordinator
import com.arabicsmart.keyboard.vault.PinRotationMode
import com.arabicsmart.keyboard.vault.VaultEnvelope
import com.arabicsmart.keyboard.vault.VaultError
import com.arabicsmart.keyboard.vault.VaultException
import java.security.MessageDigest

/** السجل الدائم الوحيد لعملية تدوير PIN لأغلفة DEK. لا يحمل أي مفتاح أو DEK. */
data class ClipDekRotationRecord(
    val state: String,
    val sourcePinSha256: String,
    val targetPinSha256: String,
    val expectedCount: Int
)

/** عنصر مرحلي: غلاف DEK الجديد مشفر، وبصمة القديم فقط. */
data class ClipDekRotationItem(
    val clipId: Long,
    val sourceWrapSha256: String,
    val newDekWrap: ByteArray
)

/** عمليات SQLite اللازمة للتدوير؛ كل كتابة مرحلية منفصلة، والاعتماد النهائي معاملة واحدة. */
interface ClipDekRotationStorage {
    fun lockedActiveRowsForRotation(): List<ClipMeta>
    fun readSecureForRotation(clipId: Long): SecureRow?
    fun readDekRotationRecord(): ClipDekRotationRecord?
    fun readDekRotationItems(): List<ClipDekRotationItem>
    fun beginDekRotation(record: ClipDekRotationRecord)
    fun insertDekRotationItem(item: ClipDekRotationItem)
    fun markDekRotationReady()
    fun abortDekRotation()
    fun commitDekRotationAtomically()
}

/**
 * منسق تغيير/إعادة تعيين PIN لأغلفة DEK. لا يعيد DEK إلى المستدعي ولا يكتب مفاتيح PIN في SQLite.
 * يعالج الاسترداد وفق بصمة غلاف PIN الفعلي، لا وفق علم ذاكرة أو افتراض عن آخر خطوة مكتملة.
 */
class ClipDekPinRotationCoordinator(
    private val storageProvider: () -> ClipDekRotationStorage,
    private val gate: ClipDekRotationGate,
    private val recoveryRewrap: (ByteArray, ByteArray, ByteArray, Long) -> ByteArray
) : PinEnvelopeRotationCoordinator {

    private val monitor = Any()
    private val storage: ClipDekRotationStorage by lazy(LazyThreadSafetyMode.SYNCHRONIZED, storageProvider)

    override fun recover(currentPinEnvelope: ByteArray?): Boolean = synchronized(monitor) {
        gate.blockAndRevoke()
        val recovered = try {
            recoverLocked(currentPinEnvelope, releaseWhenNoRecord = true)
        } catch (_: Exception) {
            false
        }
        if (!recovered) gate.blockAndRevoke()
        recovered
    }

    override fun rotate(
        sourcePinEnvelope: ByteArray,
        targetPinEnvelope: ByteArray,
        vaultId: ByteArray,
        oldPinWrapKey: ByteArray?,
        newPinWrapKey: ByteArray,
        mode: PinRotationMode,
        commitVaultEnvelope: () -> Unit
    ) = synchronized(monitor) {
        gate.blockAndRevoke()
        require(sourcePinEnvelope.isNotEmpty() && targetPinEnvelope.isNotEmpty()) {
            "PIN envelopes are required"
        }
        require(vaultId.size == ClipDekEnvelope.VAULT_ID_BYTES) { "invalid vault identity" }
        require(newPinWrapKey.size == ClipDekEnvelope.DEK_BYTES) { "invalid new PIN wrap key" }
        when (mode) {
            PinRotationMode.CHANGE -> require(oldPinWrapKey?.size == ClipDekEnvelope.DEK_BYTES) {
                "old PIN wrap key is required for PIN change"
            }
            PinRotationMode.RESET -> require(oldPinWrapKey == null) {
                "old PIN wrap key must not be supplied for PIN reset"
            }
        }

        if (!recoverLocked(sourcePinEnvelope, releaseWhenNoRecord = false)) {
            throw VaultException(VaultError.STORE_FAILURE, "unresolved clip DEK rotation blocks PIN changes")
        }

        val sourceParsed = VaultEnvelope.parse(sourcePinEnvelope)
        val targetParsed = VaultEnvelope.parse(targetPinEnvelope)
        if (sourceParsed.type != VaultEnvelope.TYPE_PIN ||
            targetParsed.type != VaultEnvelope.TYPE_PIN ||
            !MessageDigest.isEqual(sourceParsed.vaultId, vaultId) ||
            !MessageDigest.isEqual(targetParsed.vaultId, vaultId)
        ) {
            throw VaultException(VaultError.ENVELOPE_CORRUPT, "PIN envelope identity mismatch")
        }

        var vaultWriteAttempted = false
        var vaultCommitted = false
        try {
            val candidates = storage.lockedActiveRowsForRotation().sortedBy { it.id }
            if (candidates.isEmpty()) {
                commitVaultEnvelope()
                vaultCommitted = true
                gate.releaseAfterRecovery()
                return@synchronized
            }

            val record = ClipDekRotationRecord(
                state = PREPARING,
                sourcePinSha256 = sha256Hex(sourcePinEnvelope),
                targetPinSha256 = sha256Hex(targetPinEnvelope),
                expectedCount = candidates.size
            )
            storage.beginDekRotation(record)

            val stagedIds = LinkedHashSet<Long>()
            for (row in candidates) {
                if (row.storageState != StorageState.ACTIVE || !row.locked || row.id <= 0L) {
                    throw VaultException(VaultError.ENVELOPE_CORRUPT, "invalid locked clip row")
                }
                val secure = storage.readSecureForRotation(row.id)
                    ?: throw VaultException(VaultError.KEY_MISSING, "locked clip DEK wrap is missing")
                val oldWrap = secure.dekWrap
                    ?: throw VaultException(VaultError.KEY_MISSING, "locked clip DEK wrap is missing")
                val parsed = ClipDekEnvelope.parse(oldWrap)
                if (parsed.clipId != row.id || !MessageDigest.isEqual(parsed.vaultId, vaultId)) {
                    throw VaultException(VaultError.ENVELOPE_CORRUPT, "locked clip DEK identity mismatch")
                }

                val newWrap = when (mode) {
                    PinRotationMode.CHANGE -> ClipDekEnvelope.rewrapPin(
                        oldWrap,
                        checkNotNull(oldPinWrapKey),
                        newPinWrapKey,
                        vaultId,
                        row.id
                    )
                    PinRotationMode.RESET -> recoveryRewrap(oldWrap, newPinWrapKey, vaultId, row.id)
                }

                try {
                    val newParsed = ClipDekEnvelope.parse(newWrap)
                    try {
                        if (newParsed.clipId != row.id || !MessageDigest.isEqual(newParsed.vaultId, vaultId)) {
                            throw VaultException(VaultError.ENVELOPE_CORRUPT, "new locked clip DEK identity mismatch")
                        }
                    } finally {
                        newParsed.pinWrap.fill(0)
                        newParsed.recoveryWrap.fill(0)
                    }
                    // تحقق من إمكان فتح الغلاف الجديد بالمفتاح المستهدف ثم امسح DEK فورًا.
                    val verifiedDek = ClipDekEnvelope.openForPin(newWrap, newPinWrapKey, vaultId, row.id)
                    verifiedDek.fill(0)
                    val item = ClipDekRotationItem(
                        clipId = row.id,
                        sourceWrapSha256 = sha256Hex(oldWrap),
                        newDekWrap = newWrap.copyOf()
                    )
                    try {
                        storage.insertDekRotationItem(item)
                    } finally {
                        item.newDekWrap.fill(0)
                    }
                    stagedIds.add(row.id)
                } finally {
                    newWrap.fill(0)
                    oldWrap.fill(0)
                    parsed.pinWrap.fill(0)
                    parsed.recoveryWrap.fill(0)
                }
            }

            val expectedIds = candidates.map { it.id }.toSet()
            if (stagedIds.size != candidates.size || stagedIds != expectedIds) {
                throw VaultException(VaultError.STORE_FAILURE, "staged clip set does not match locked clips")
            }
            storage.markDekRotationReady()
            val staged = storage.readDekRotationItems()
            try {
                validateReadyItems(record.copy(state = READY), staged, vaultId, candidates)
            } finally {
                staged.forEach { it.newDekWrap.fill(0) }
            }

            vaultWriteAttempted = true
            commitVaultEnvelope()
            vaultCommitted = true
            storage.commitDekRotationAtomically()
            gate.releaseAfterRecovery()
        } catch (error: Exception) {
            // إذا رمى VaultStore.write بعد تبديل الملف وقبل عودة الدالة فلا نخمن البصمة.
            // نبقي READY والحاجز قائمين؛ يقرأ VaultManager الملف الحالي ويسترد على أساسه.
            val recovered = if (vaultWriteAttempted && !vaultCommitted) {
                false
            } else {
                val fingerprint = if (vaultCommitted) targetPinEnvelope else sourcePinEnvelope
                try {
                    recoverLocked(fingerprint, releaseWhenNoRecord = true)
                } catch (_: Exception) {
                    false
                }
            }
            if (!recovered) gate.blockAndRevoke()
            throw error
        }
    }

    private fun recoverLocked(
        currentPinEnvelope: ByteArray?,
        releaseWhenNoRecord: Boolean
    ): Boolean {
        val record = storage.readDekRotationRecord()
        if (record == null) {
            if (releaseWhenNoRecord) gate.releaseAfterRecovery()
            return true
        }

        val currentHash = currentPinEnvelope?.let(::sha256Hex) ?: return false
        return when (currentHash) {
            record.sourcePinSha256 -> {
                storage.abortDekRotation()
                if (releaseWhenNoRecord) gate.releaseAfterRecovery()
                true
            }
            record.targetPinSha256 -> {
                if (record.state != READY) return false
                val parsed = VaultEnvelope.parse(currentPinEnvelope)
                if (parsed.type != VaultEnvelope.TYPE_PIN) return false
                val items = storage.readDekRotationItems()
                try {
                    validateReadyItems(record, items, parsed.vaultId, storage.lockedActiveRowsForRotation())
                    storage.commitDekRotationAtomically()
                    if (releaseWhenNoRecord) gate.releaseAfterRecovery()
                    true
                } finally {
                    items.forEach { it.newDekWrap.fill(0) }
                }
            }
            else -> false
        }
    }

    private fun validateReadyItems(
        record: ClipDekRotationRecord,
        items: List<ClipDekRotationItem>,
        vaultId: ByteArray,
        candidates: List<ClipMeta>
    ) {
        val candidateIds = candidates.filter { it.storageState == StorageState.ACTIVE && it.locked }
            .map { it.id }.toSet()
        val itemIds = items.map { it.clipId }.toSet()
        if (record.state != READY || record.expectedCount != candidateIds.size ||
            items.size != record.expectedCount || itemIds.size != items.size || itemIds != candidateIds
        ) {
            throw VaultException(VaultError.STORE_FAILURE, "incomplete DEK rotation journal")
        }
        for (item in items) {
            val parsed = ClipDekEnvelope.parse(item.newDekWrap)
            try {
                if (parsed.clipId != item.clipId || !MessageDigest.isEqual(parsed.vaultId, vaultId)) {
                    throw VaultException(VaultError.ENVELOPE_CORRUPT, "staged DEK identity mismatch")
                }
            } finally {
                parsed.pinWrap.fill(0)
                parsed.recoveryWrap.fill(0)
            }
        }
    }

    companion object {
        const val PREPARING = "PREPARING"
        const val READY = "READY"

        internal fun sha256Hex(bytes: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            return buildString(digest.size * 2) {
                for (value in digest) append((value.toInt() and 0xff).toString(16).padStart(2, '0'))
            }
        }
    }
}
