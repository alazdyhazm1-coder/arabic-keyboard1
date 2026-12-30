package com.arabicsmart.keyboard.clip

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.arabicsmart.keyboard.vault.VaultLockLease
import com.arabicsmart.keyboard.vault.VaultLockPreparation
import com.arabicsmart.keyboard.vault.VaultManager
import com.arabicsmart.keyboard.vault.VaultSession
import java.lang.ref.WeakReference
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

/**
 * المالك الوحيد للمسودات المحمية. لا يحتفظ بأي Activity أو View بمرجع قوي.
 * كل كتابة تُنفّذ على منفذ clip-io، وتُربط اللقطة ورقم الجيل في نقطة الالتقاط نفسها.
 */
class ClipDraftCoordinator(
    private val manager: ClipManager,
    private val store: EncryptedClipDraftStore,
    private val vaultManager: VaultManager
) : VaultLockPreparation, ClipDraftMaintenanceGate {

    interface EditorController {
        /** تُستدعى على Main Thread قبل بدء القفل الطبيعي. */
        fun freezeForVaultLock(): EditSnapshot?
        fun resumeAfterVaultLockRejected()
        /** تُستدعى على Main Thread بعد إبطال جلسة الخزنة. */
        fun clearSensitiveEditorState()
    }

    private data class Record(
        val sessionId: String,
        val clipId: Long,
        var snapshot: EditSnapshot?,
        var generation: Long,
        var savedGeneration: Long,
        var frozen: Boolean,
        var controller: WeakReference<EditorController>?,
        var dirtySinceMs: Long
    )

    private data class SaveCandidate(
        val sessionId: String,
        val clipId: Long,
        val snapshot: EditSnapshot,
        val generation: Long
    )

    private val lock = Any()
    private val records = LinkedHashMap<String, Record>()
    private val owners = HashMap<Long, String>()
    private val writing = HashSet<String>()
    private val flushWaiters = HashMap<String, MutableList<(Boolean) -> Unit>>()
    private val forceAfterWrite = HashSet<String>()
    // يمنع إضافة/تعديل ملكيات المحررات بين التقاط targets واعتماد جميع المسودات للقفل.
    private var lockPreparationActive = false
    private val main = Handler(Looper.getMainLooper())
    private val autosave = Handler(Looper.getMainLooper())

    private enum class MigrationState { UNCHECKED, WAITING_FOR_UNLOCK, RUNNING, READY, FAILED, NOT_REQUIRED }
    @Volatile private var migrationState = MigrationState.UNCHECKED
    @Volatile private var readySession: VaultSession? = null
    private val migrationWaiters = ArrayList<(Boolean) -> Unit>()

    /** لا يسمح بجلسة تحرير ثانية تملك clipId نفسه. */
    fun register(
        sessionId: String,
        clipId: Long,
        controller: EditorController,
        initialGeneration: Long = 0L
    ): Boolean {
        if (sessionId.isBlank()) return false
        synchronized(lock) {
            if (lockPreparationActive) return false
            val owner = owners[clipId]
            if (owner != null && owner != sessionId) return false
            val existing = records[sessionId]
            if (existing == null) {
                records[sessionId] = Record(
                    sessionId, clipId, null, initialGeneration, initialGeneration, false,
                    WeakReference(controller), 0L
                )
                owners[clipId] = sessionId
            } else {
                if (existing.clipId != clipId || owners[clipId] != sessionId) return false
                existing.controller = WeakReference(controller)
                existing.frozen = false
            }
        }
        return true
    }

    /**
     * استعادة المسودة المشفرة بعد المصادقة. لا يُقرأ أي ملف نصي legacy هنا؛
     * وتُرفض النتيجة إذا تغيّرت جلسة الخزنة أثناء القراءة.
     */
    sealed class RestoreResult {
        data class Found(val snapshot: EditSnapshot, val generation: Long) : RestoreResult()
        object Missing : RestoreResult()
        object Failed : RestoreResult()
    }

    fun restoreEncryptedDraft(clipId: Long, completed: (RestoreResult) -> Unit) {
        val session = vaultManager.currentSession()
        if (session == null) {
            main.post { completed(RestoreResult.Failed) }
            return
        }
        manager.executeDraftIo {
            val result = try {
                val record = store.read(clipId, session.keyWrapper())
                if (vaultManager.currentSession() !== session) RestoreResult.Failed
                else if (record == null) RestoreResult.Missing
                else if (record.clipId != clipId) RestoreResult.Failed
                else RestoreResult.Found(record.toSnapshot(), record.generation)
            } catch (_: Exception) {
                RestoreResult.Failed
            }
            main.post {
                // حارس ثانٍ على Main: قد تتغير الجلسة بعد اكتمال القراءة وقبل تنفيذ callback.
                // لا نمرر لقطة مفكوكة من جلسة لم تعد هي الجلسة المصادق عليها.
                completed(
                    if (vaultManager.currentSession() === session) result
                    else RestoreResult.Failed
                )
            }
        }
    }

    /**
     * تجاهل صريح للمسودة: تُسحب الملكية وتُلغى الجدولة أولًا، ثم يُحذف الملف المشفر
     * على clip-io بعد أي كتابة سابقة في الطابور.
     */
    fun discard(sessionId: String, completed: (Boolean) -> Unit) {
        val clipId = synchronized(lock) {
            if (lockPreparationActive) return@synchronized null
            val record = records.remove(sessionId)
            if (record == null) return@synchronized null
            record.snapshot = null
            record.controller = null
            if (owners[record.clipId] == sessionId) owners.remove(record.clipId)
            flushWaiters.remove(sessionId)
            forceAfterWrite.remove(sessionId)
            record.clipId
        }
        autosave.removeCallbacksAndMessages(sessionId)
        if (clipId == null) {
            main.post { completed(false) }
            return
        }
        val session = vaultManager.currentSession()
        if (session == null) {
            main.post { completed(false) }
            return
        }
        manager.executeDraftIo {
            val ok = try {
                if (vaultManager.currentSession() !== session) false
                else store.delete(clipId) && !store.hasDraft(clipId)
            } catch (_: Exception) { false }
            main.post { completed(ok) }
        }
    }

    /** لا يقبل لقطة لمعرف مختلف عن ملكية الجلسة الحالية. */
    fun update(sessionId: String, snapshot: EditSnapshot): Boolean {
        val generation: Long
        synchronized(lock) {
            val current = records[sessionId] ?: return false
            if (lockPreparationActive || current.frozen || current.clipId != snapshot.clipId ||
                owners[current.clipId] != sessionId
            ) return false
            current.snapshot = snapshot
            current.generation += 1L
            if (current.dirtySinceMs == 0L) current.dirtySinceMs = SystemClock.elapsedRealtime()
            generation = current.generation
        }
        schedule(sessionId, generation)
        return true
    }

    /**
     * عند تدوير الشاشة تبقى الملكية واللقطة والجيل، ويتغير المرجع الضعيف فقط.
     * عند نهاية الشاشة يُنفذ Flush غير حاجب، ثم تُزال الملكية عند نجاحه.
     */
    fun unregister(sessionId: String, retainForRotation: Boolean) {
        if (retainForRotation) {
            synchronized(lock) {
                records[sessionId]?.let { it.controller = null }
            }
            return
        }
        val deferred = synchronized(lock) {
            if (!lockPreparationActive) false
            else {
                records[sessionId]?.controller = null
                true
            }
        }
        if (deferred) return
        flush(sessionId) { success ->
            synchronized(lock) {
                val record = records[sessionId] ?: return@synchronized
                record.controller = null
                if (success && record.savedGeneration >= record.generation) {
                    records.remove(sessionId)
                    if (owners[record.clipId] == sessionId) owners.remove(record.clipId)
                    flushWaiters.remove(sessionId)
                    forceAfterWrite.remove(sessionId)
                }
            }
        }
    }

    /** Flush غير حاجب؛ يُستدعى من onStop أو قبل إنهاء جلسة التحرير. */
    fun flush(sessionId: String, completed: ((Boolean) -> Unit)? = null) {
        val blocked = synchronized(lock) { lockPreparationActive }
        if (blocked) {
            completed?.let { callback -> main.post { callback(false) } }
            return
        }
        autosave.removeCallbacksAndMessages(sessionId)
        saveLatest(sessionId, lease = null, force = false, completed = completed)
    }

    private fun schedule(sessionId: String, generation: Long) {
        autosave.removeCallbacksAndMessages(sessionId)
        val delay = synchronized(lock) {
            val record = records[sessionId] ?: return
            if (record.frozen || record.savedGeneration >= generation) return
            val now = SystemClock.elapsedRealtime()
            val deadline = record.dirtySinceMs + MAX_SAVE_INTERVAL_MS
            minOf(QUIET_MS, (deadline - now).coerceAtLeast(0L))
        }
        autosave.postAtTime(
            { saveLatest(sessionId, lease = null, force = false, completed = null) },
            sessionId,
            SystemClock.uptimeMillis() + delay
        )
    }

    private fun saveLatest(
        sessionId: String,
        lease: VaultLockLease?,
        force: Boolean,
        completed: ((Boolean) -> Unit)?
    ) {
        var immediateResult: Boolean? = null
        val candidate = synchronized(lock) {
            val record = records[sessionId]
            if (record == null) {
                immediateResult = false
                null
            } else if (lockPreparationActive && lease == null) {
                immediateResult = false
                null
            } else if (record.snapshot == null) {
                immediateResult = false
                null
            } else if (record.frozen && lease == null) {
                immediateResult = false
                null
            } else if (record.savedGeneration >= record.generation && !force) {
                immediateResult = true
                null
            } else if (writing.contains(sessionId)) {
                if (completed != null) {
                    flushWaiters.getOrPut(sessionId) { ArrayList() }.add(completed)
                }
                forceAfterWrite.add(sessionId)
                null
            } else {
                if (completed != null) {
                    flushWaiters.getOrPut(sessionId) { ArrayList() }.add(completed)
                }
                writing.add(sessionId)
                SaveCandidate(
                    record.sessionId,
                    record.clipId,
                    record.snapshot!!,
                    record.generation
                )
            }
        }

        if (immediateResult != null) {
            completed?.let { callback -> main.post { callback(immediateResult == true) } }
            return
        }
        if (candidate == null) return

        manager.executeDraftIo {
            var success = false
            try {
                val activeLease = lease
                val session = if (activeLease == null) vaultManager.currentSession() else null
                val wrapper = activeLease?.keyWrapper() ?: session?.keyWrapper()
                if (wrapper == null || (activeLease != null && !activeLease.isValid())) {
                    throw IllegalStateException("draft session unavailable")
                }
                val encryptedRecord = ClipDraftRecord.fromSnapshot(
                    candidate.snapshot,
                    candidate.generation
                )
                store.write(encryptedRecord, wrapper) { commit ->
                    if (activeLease != null) activeLease.commitVerifiedFile(commit)
                    else vaultManager.commitDraftIfCurrent(session!!, commit)
                }
                success = true
            } catch (_: Exception) {
                success = false
            }

            var nextGeneration: Long? = null
            var immediateNext = false
            var callbacks: List<(Boolean) -> Unit> = emptyList()
            synchronized(lock) {
                writing.remove(sessionId)
                val record = records[sessionId]
                if (success && record != null && record.clipId == candidate.clipId) {
                    // لا يُسجّل إلا الجيل الذي كُتبت لقطته فعليًا.
                    record.savedGeneration = maxOf(record.savedGeneration, candidate.generation)
                    if (record.savedGeneration >= record.generation) {
                        record.dirtySinceMs = 0L
                    } else if (record.dirtySinceMs == 0L) {
                        record.dirtySinceMs = SystemClock.elapsedRealtime()
                    }
                }

                val needsAnotherWrite = success && record != null &&
                    record.generation > record.savedGeneration && !record.frozen
                if (needsAnotherWrite) {
                    nextGeneration = record!!.generation
                    immediateNext = forceAfterWrite.remove(sessionId)
                } else {
                    forceAfterWrite.remove(sessionId)
                    callbacks = flushWaiters.remove(sessionId).orEmpty()
                }

                if (!success) {
                    callbacks = flushWaiters.remove(sessionId).orEmpty()
                    forceAfterWrite.remove(sessionId)
                }
            }

            callbacks.forEach { callback ->
                main.post { callback(success) }
            }
            nextGeneration?.let { generation ->
                if (immediateNext) {
                    autosave.post { saveLatest(sessionId, null, true, null) }
                } else {
                    schedule(sessionId, generation)
                }
            } ?: run {
                // يبقى الجيل غير المحفوظ قابلاً لإعادة المحاولة بعد فشل كتابة التخزين.
                if (!success) {
                    val retryGeneration = synchronized(lock) {
                        records[sessionId]?.takeIf { !it.frozen }?.generation
                    }
                    if (retryGeneration != null) schedule(sessionId, retryGeneration)
                }
            }
        }
    }

    private fun rejectLockPreparation(
        targets: List<Triple<String, WeakReference<EditorController>?, EditSnapshot?>>
    ) {
        // إعادة فتح المحررات وحدها لا تكفي: قد تكون جدولة autosave قد أزيلت قبل فشل
        // التحقق/الكتابة، لذلك أعد جدولة كل جيل ما زال غير محفوظ بعد فك التجميد.
        val preserveForScreenLock = vaultManager.shouldPreserveAccessBlockOnLockFailure()
        val retry = synchronized(lock) {
            lockPreparationActive = false
            records.values.mapNotNull { record ->
                if (!preserveForScreenLock) record.frozen = false
                if (!preserveForScreenLock && record.snapshot != null &&
                    record.generation > record.savedGeneration
                ) {
                    record.sessionId to record.generation
                } else {
                    null
                }
            }
        }
        // بعد حدث قفل الشاشة يبقى حاجز الوصول قائمًا؛ لا نعيد إظهار محرر قديم.
        if (!preserveForScreenLock) {
            // ارفع حاجز القفل اليدوي قبل إعادة تفعيل المحررات؛ يظل حاجز قفل الشاشة دائمًا.
            vaultManager.clearAccessBlockAfterRejectedManualLock()
            resumeAfterRejectedLock(targets)
            retry.forEach { (sessionId, generation) -> schedule(sessionId, generation) }
        }
    }

    private fun resumeAfterRejectedLock(
        targets: List<Triple<String, WeakReference<EditorController>?, EditSnapshot?>>
    ) {
        targets.forEach { target ->
            try {
                target.second?.get()?.resumeAfterVaultLockRejected()
            } catch (_: Exception) {
                // تعطل محرر واحد لا يمنع استئناف بقية المحررات أو إكمال رفض القفل.
            }
        }
    }

    private fun isMigrationReadyForLock(lease: VaultLockLease): Boolean {
        val authenticatedSession = synchronized(lock) {
            if (migrationState == MigrationState.READY) readySession else null
        } ?: return false
        return lease.isBoundTo(authenticatedSession)
    }

    override fun prepareLock(lease: VaultLockLease, completed: (Boolean) -> Unit) {
        // currentSession عامةً محجوبة أثناء PREPARING_LOCK؛ استخدم هوية الجلسة التي أكمل عليها الترحيل
        // وتحقق من مطابقتها للـlease الحالي بدل فتح بوابة الجاهزية لجلسة قديمة.
        if (!lease.isValid() || !isMigrationReadyForLock(lease)) {
            completed(false)
            return
        }
        // احجز دورة التحضير ذريًا قبل التقاط المراجع؛ يمنع register/update من إضافة هدف خارج المجموعة.
        val targets = synchronized(lock) {
            if (lockPreparationActive) null
            else {
                lockPreparationActive = true
                records.values.map { record ->
                    Triple(record.sessionId, record.controller, record.snapshot)
                }
            }
        }
        if (targets == null) {
            completed(false)
            return
        }

        main.post {
            val frozenSnapshots = LinkedHashMap<String, EditSnapshot>()
            var freezeOk = true
            for ((sessionId, reference, previous) in targets) {
                val controller = reference?.get()
                val latest = try {
                    if (controller != null) controller.freezeForVaultLock() else previous
                } catch (_: Exception) {
                    null
                }
                if (latest == null || latest.clipId != synchronized(lock) { records[sessionId]?.clipId }) {
                    freezeOk = false
                    break
                }
                frozenSnapshots[sessionId] = latest
            }

            if (!freezeOk) {
                rejectLockPreparation(targets)
                completed(false)
                return@post
            }

            val toSave = synchronized(lock) {
                if (frozenSnapshots.keys.size != records.size ||
                    frozenSnapshots.keys.any { records[it] == null }
                ) {
                    null
                } else {
                    records.values.map { record ->
                        val latest = frozenSnapshots[record.sessionId]!!
                        if (record.snapshot != latest) {
                            record.snapshot = latest
                            record.generation += 1L
                            if (record.dirtySinceMs == 0L) {
                                record.dirtySinceMs = SystemClock.elapsedRealtime()
                            }
                        }
                        record.frozen = true
                        SaveCandidate(record.sessionId, record.clipId, latest, record.generation)
                    }
                }
            }

            if (toSave == null) {
                rejectLockPreparation(targets)
                completed(false)
                return@post
            }

            targets.forEach { autosave.removeCallbacksAndMessages(it.first) }
            try {
                manager.executeDraftIo {
                    val capturedTargetsStillCurrent = synchronized(lock) {
                        lockPreparationActive && records.size == toSave.size &&
                            toSave.all { candidate ->
                                val record = records[candidate.sessionId]
                                record != null && record.clipId == candidate.clipId &&
                                    record.frozen && record.generation == candidate.generation &&
                                    record.snapshot == candidate.snapshot
                            }
                    }
                    var ok = lease.isValid() && capturedTargetsStillCurrent
                    try {
                        for (candidate in toSave) {
                            if (!ok) break
                            val encryptedRecord = ClipDraftRecord.fromSnapshot(
                                candidate.snapshot,
                                candidate.generation
                            )
                            // write() يفك الملف المؤقت والنهائي حتى EOF، ويتحقق من كل GCM block
                            // ومن تطابق السجل قبل العودة؛ أما اعتماد الاستبدال فيمر عبر lease حصريًا.
                            store.write(encryptedRecord, lease.keyWrapper()) { commit ->
                                lease.commitVerifiedFile(commit)
                            }
                            synchronized(lock) {
                                records[candidate.sessionId]?.let { record ->
                                    record.savedGeneration = maxOf(
                                        record.savedGeneration,
                                        candidate.generation
                                    )
                                }
                            }
                        }
                        if (ok) {
                            val noOutstandingSaves = synchronized(lock) {
                                writing.isEmpty() && flushWaiters.isEmpty() &&
                                    forceAfterWrite.isEmpty()
                            }
                            val noLegacySources = manager.draftStore().listLegacySources().isEmpty()
                            ok = lease.isValid() && noOutstandingSaves &&
                                noLegacySources && !store.hasPendingTemps()
                        }
                    } catch (_: Exception) {
                        ok = false
                    }

                    if (!ok) {
                        main.post {
                            rejectLockPreparation(targets)
                            completed(false)
                        }
                    } else {
                        completed(true)
                    }
                }
            } catch (_: Exception) {
                rejectLockPreparation(targets)
                completed(false)
            }
        }
    }

    /**
     * true فقط عند عدم تهيئة الخزنة أو بعد إعادة قراءة كل النسخ المشفرة وحذف كل مصدر legacy.
     * تستخدمها ClipManager عبر عقد مستقل؛ لا يملك ClipManager مرجعًا إلى VaultManager.
     */
    override fun canCleanOrphanDrafts(): Boolean {
        val configured = try { vaultManager.exists() } catch (_: Exception) { true }
        if (!configured) {
            migrationState = MigrationState.NOT_REQUIRED
            readySession = null
            return true
        }
        val activeSession = vaultManager.currentSession() ?: return false
        return migrationState == MigrationState.READY && readySession === activeSession
    }

    fun isMigrationReady(): Boolean = canCleanOrphanDrafts()

    /** ينتظر بوابة الترحيل على Main Thread؛ لا يُتاح المحرر المحمي قبل نجاحها. */
    fun awaitMigrationReady(completed: (Boolean) -> Unit) {
        // حتى لو اكتمل الترحيل في عملية سابقة، لا تُعرض المسودة إلا بعد مصادقة هذه الجلسة.
        if (vaultManager.currentSession() == null) {
            main.post { completed(false) }
            return
        }

        val activeSession = vaultManager.currentSession() ?: run {
            main.post { completed(false) }
            return
        }
        var alreadyReady = false
        var shouldStart = false
        synchronized(lock) {
            if ((migrationState == MigrationState.READY && readySession === activeSession) ||
                migrationState == MigrationState.NOT_REQUIRED
            ) {
                alreadyReady = true
            } else {
                // إعادة الفحص تحت القفل تمنع ضياع callback إذا اكتمل الترحيل بين الفحص والتسجيل.
                migrationWaiters.add(completed)
                shouldStart = migrationState != MigrationState.RUNNING
            }
        }

        if (alreadyReady) {
            main.post {
                completed(vaultManager.currentSession() != null && isMigrationReady())
            }
        } else if (shouldStart) {
            onVaultUnlocked()
        }
    }

    /**
     * يُستدعى بعد أول مصادقة ناجحة. المصالحة والترحيل يعملان على clip-io فقط،
     * وتظل الجاهزية مغلقة حتى التحقق من كل ملف وحذف مصدره القديم بنجاح.
     */
    fun onVaultUnlocked() {
        val configured = try { vaultManager.exists() } catch (_: Exception) { true }
        if (!configured) {
            completeMigration(MigrationState.NOT_REQUIRED, true)
            return
        }

        val session = vaultManager.currentSession()
        if (session == null) {
            synchronized(lock) {
                if (migrationState != MigrationState.READY) migrationState = MigrationState.WAITING_FOR_UNLOCK
            }
            return
        }

        synchronized(lock) {
            if (migrationState == MigrationState.RUNNING) return
            if (migrationState == MigrationState.READY && readySession === session) return
            migrationState = MigrationState.RUNNING
        }

        manager.executeDraftIo {
            var success = false
            try {
                if (vaultManager.currentSession() !== session) throw IOException("vault session changed before migration")
                val wrapper = session.keyWrapper()
                val commitGate: ((() -> Unit) -> Boolean) = { commit ->
                    vaultManager.commitDraftIfCurrent(session, commit)
                }

                val tempReport = store.reconcileAbandonedTemps(wrapper, commitGate)
                if (tempReport.stillActive != 0 || store.hasPendingTemps()) {
                    throw IOException("encrypted draft temporary files remain active")
                }

                val legacy = manager.draftStore()
                val grouped = legacy.listLegacySources().groupBy { it.clipId }.toSortedMap()
                for ((clipId, sources) in grouped) {
                    if (vaultManager.currentSession() !== session) throw IOException("vault session changed during migration")
                    migrateLegacyGroup(legacy, clipId, sources, wrapper, commitGate)
                }

                if (legacy.listLegacySources().isNotEmpty()) {
                    throw IOException("legacy draft sources remain after migration")
                }
                if (store.hasPendingTemps()) throw IOException("encrypted draft temp files remain after migration")
                if (vaultManager.currentSession() !== session) throw IOException("vault session changed after migration")
                success = true
            } catch (_: Exception) {
                success = false
            }

            val sameAuthenticatedSession = vaultManager.currentSession() === session
            if (success && sameAuthenticatedSession) readySession = session else readySession = null
            val completedSuccessfully = success && sameAuthenticatedSession
            completeMigration(
                if (completedSuccessfully) MigrationState.READY else MigrationState.FAILED,
                completedSuccessfully
            )
            if (completedSuccessfully) manager.onDraftMigrationStateChanged()
        }
    }

    private fun migrateLegacyGroup(
        legacy: ClipDraftStore,
        clipId: Long,
        sources: List<ClipDraftStore.LegacySource>,
        wrapper: com.arabicsmart.keyboard.crypto.KeyWrapper,
        commitGate: ((() -> Unit) -> Boolean)
    ) {
        val decoded = sources.associateWith { source ->
            legacy.readFile(source.file, clipId)
        }
        val binSource = sources.firstOrNull { it.isPublished }
        val tmpSource = sources.firstOrNull { !it.isPublished }
        val validBin = binSource?.let { decoded[it] as? ClipDraftStore.ReadResult.Valid }
        val validTmp = tmpSource?.let { decoded[it] as? ClipDraftStore.ReadResult.Valid }

        // bin الصالح هو المنشور الأساسي دائمًا؛ وإلا يكون tmp الصالح هو المرشح الوحيد للاستعادة.
        val primarySource = when {
            validBin != null -> binSource
            validTmp != null -> tmpSource
            else -> null
        }

        for (source in sources) {
            val result = decoded[source] ?: throw IOException("legacy draft source disappeared")
            if (source == primarySource) {
                val valid = result as? ClipDraftStore.ReadResult.Valid
                    ?: throw IOException("selected primary legacy draft is invalid")
                val record = ClipDraftRecord.fromSnapshot(valid.draft, MIGRATED_GENERATION)
                ensureMainEncryptedRecord(record, wrapper, commitGate)
            } else {
                preserveLegacyRecovery(source, result, clipId, wrapper, commitGate)
            }

            // لا يحذف المصدر إلا بعد قراءة النسخة المشفرة والتحقق من مطابقتها بالكامل.
            if (!legacy.deleteSource(source.file, clipId)) {
                throw IOException("legacy draft source deletion failed: ${source.file.name}")
            }
        }
    }

    private fun ensureMainEncryptedRecord(
        record: ClipDraftRecord,
        wrapper: com.arabicsmart.keyboard.crypto.KeyWrapper,
        commitGate: ((() -> Unit) -> Boolean)
    ) {
        val existing = store.read(record.clipId, wrapper)
        if (existing == null) {
            store.write(record, wrapper, commitGate)
        } else if (existing != record) {
            throw IOException("conflicting encrypted and legacy draft")
        }
        if (store.read(record.clipId, wrapper) != record) {
            throw IOException("main encrypted draft read-back mismatch")
        }
    }

    private fun preserveLegacyRecovery(
        source: ClipDraftStore.LegacySource,
        result: ClipDraftStore.ReadResult,
        sourceClipId: Long,
        wrapper: com.arabicsmart.keyboard.crypto.KeyWrapper,
        commitGate: ((() -> Unit) -> Boolean)
    ) {
        val recoveryId = recoveryId(source.file)
        when (result) {
            is ClipDraftStore.ReadResult.Valid -> {
                val record = ClipDraftRecord.fromSnapshot(result.draft, MIGRATED_GENERATION)
                val existing = store.readRecoveryRecord(recoveryId, sourceClipId, wrapper)
                if (existing == null) {
                    store.writeRecoveryRecord(recoveryId, record, wrapper, commitGate)
                } else if (existing != record) {
                    throw IOException("conflicting encrypted recovery draft")
                }
                if (store.readRecoveryRecord(recoveryId, sourceClipId, wrapper) != record) {
                    throw IOException("recovery draft read-back mismatch")
                }
            }
            ClipDraftStore.ReadResult.Invalid -> {
                store.writeRawRecoveryCopy(recoveryId, sourceClipId, source.file, wrapper, commitGate)
                val recovered = store.openRawRecovery(recoveryId, sourceClipId, wrapper)
                source.file.inputStream().use { expected ->
                    recovered.use { actual ->
                        if (!encryptedDraftStreamsEqual(expected, actual)) {
                            throw IOException("raw recovery read-back mismatch")
                        }
                    }
                }
            }
            ClipDraftStore.ReadResult.Missing -> throw IOException("legacy draft source missing during migration")
        }
    }

    /** هوية استعادة ثابتة للمصدر نفسه؛ تستخدم نطاق ids سالبًا غير NEW_CLIP_KEY. */
    private fun recoveryId(source: File): Long {
        val identity = "${source.name}:${source.length()}".toByteArray(StandardCharsets.UTF_8)
        val digest = MessageDigest.getInstance("SHA-256").digest(identity)
        val unsigned = ByteBuffer.wrap(digest, 0, java.lang.Long.BYTES).long and Long.MAX_VALUE
        return Long.MIN_VALUE + 1L + unsigned.coerceAtMost(Long.MAX_VALUE - 1L)
    }

    private fun completeMigration(state: MigrationState, success: Boolean) {
        val callbacks = synchronized(lock) {
            migrationState = state
            if (state != MigrationState.READY) readySession = null
            migrationWaiters.toList().also { migrationWaiters.clear() }
        }
        main.post { callbacks.forEach { callback -> try { callback(success) } catch (_: Exception) { } } }
    }

    fun onVaultLocked() {
        val controllers = synchronized(lock) {
            val refs = records.values.mapNotNull { it.controller }
            records.values.forEach { it.snapshot = null; it.controller = null }
            val sessions = records.keys.toList()
            sessions.forEach { autosave.removeCallbacksAndMessages(it) }
            records.clear()
            owners.clear()
            lockPreparationActive = false
            flushWaiters.clear()
            forceAfterWrite.clear()
            refs
        }
        val clear = {
            controllers.forEach { reference ->
                try { reference.get()?.clearSensitiveEditorState() } catch (_: Exception) { }
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) clear() else main.post { clear() }
    }

    companion object {
        private const val QUIET_MS = 1_000L
        private const val MAX_SAVE_INTERVAL_MS = 5_000L
        private const val MIGRATED_GENERATION = 1L
    }
}
