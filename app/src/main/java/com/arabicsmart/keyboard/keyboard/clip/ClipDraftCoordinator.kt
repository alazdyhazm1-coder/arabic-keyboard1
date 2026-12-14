package com.arabicsmart.keyboard.clip

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.arabicsmart.keyboard.vault.VaultLockLease
import com.arabicsmart.keyboard.vault.VaultLockPreparation
import com.arabicsmart.keyboard.vault.VaultManager
import java.lang.ref.WeakReference

/**
 * المالك الوحيد للمسودات المحمية. لا يحتفظ بأي Activity أو View بمرجع قوي.
 * كل كتابة تُنفّذ على منفذ clip-io، وتُربط اللقطة ورقم الجيل في نقطة الالتقاط نفسها.
 */
class ClipDraftCoordinator(
    private val manager: ClipManager,
    private val store: EncryptedClipDraftStore,
    private val vaultManager: VaultManager
) : VaultLockPreparation {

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
    private val main = Handler(Looper.getMainLooper())
    private val autosave = Handler(Looper.getMainLooper())

    /** لا يسمح بجلسة تحرير ثانية تملك clipId نفسه. */
    fun register(
        sessionId: String,
        clipId: Long,
        controller: EditorController
    ): Boolean {
        if (sessionId.isBlank()) return false
        synchronized(lock) {
            val owner = owners[clipId]
            if (owner != null && owner != sessionId) return false
            val existing = records[sessionId]
            if (existing == null) {
                records[sessionId] = Record(
                    sessionId, clipId, null, 0L, 0L, false,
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

    /** لا يقبل لقطة لمعرف مختلف عن ملكية الجلسة الحالية. */
    fun update(sessionId: String, snapshot: EditSnapshot): Boolean {
        val generation: Long
        synchronized(lock) {
            val current = records[sessionId] ?: return false
            if (current.frozen || current.clipId != snapshot.clipId ||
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

    override fun prepareLock(lease: VaultLockLease, completed: (Boolean) -> Unit) {
        // التقاط المراجع تحت القفل الداخلي فقط؛ لا توجد استدعاءات واجهة داخل synchronized.
        val targets = synchronized(lock) {
            records.values.map { record ->
                Triple(record.sessionId, record.controller, record.snapshot)
            }
        }

        main.post {
            val frozenSnapshots = LinkedHashMap<String, EditSnapshot>()
            var freezeOk = true
            for ((sessionId, reference, previous) in targets) {
                val controller = reference?.get()
                val latest = if (controller != null) controller.freezeForVaultLock() else previous
                if (latest == null || latest.clipId != synchronized(lock) { records[sessionId]?.clipId }) {
                    freezeOk = false
                    break
                }
                frozenSnapshots[sessionId] = latest
            }

            if (!freezeOk) {
                targets.mapNotNull { it.second?.get() }
                    .forEach { it.resumeAfterVaultLockRejected() }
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
                targets.mapNotNull { it.second?.get() }
                    .forEach { it.resumeAfterVaultLockRejected() }
                completed(false)
                return@post
            }

            targets.forEach { autosave.removeCallbacksAndMessages(it.first) }
            manager.executeDraftIo {
                var ok = lease.isValid()
                for (candidate in toSave) {
                    if (!ok) break
                    try {
                        val encryptedRecord = ClipDraftRecord.fromSnapshot(
                            candidate.snapshot,
                            candidate.generation
                        )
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
                    } catch (_: Exception) {
                        ok = false
                    }
                }
                if (ok) ok = lease.isValid() && !store.hasPendingTemps()

                if (!ok) {
                    synchronized(lock) { records.values.forEach { it.frozen = false } }
                    main.post {
                        targets.mapNotNull { it.second?.get() }
                            .forEach { it.resumeAfterVaultLockRejected() }
                        completed(false)
                    }
                } else {
                    completed(true)
                }
            }
        }
    }

    /** بوابة الترحيل الفعلية تُستكمل في W2؛ لا تُعلن الجاهزية قبل نجاح الترحيل. */
    fun onVaultUnlocked() = Unit

    fun onVaultLocked() {
        val controllers = synchronized(lock) {
            val refs = records.values.mapNotNull { it.controller }
            records.values.forEach { it.snapshot = null; it.controller = null }
            records.clear()
            owners.clear()
            flushWaiters.clear()
            forceAfterWrite.clear()
            refs
        }
        val clear = {
            controllers.forEach { it.get()?.clearSensitiveEditorState() }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) clear() else main.post { clear() }
    }

    companion object {
        private const val QUIET_MS = 1_000L
        private const val MAX_SAVE_INTERVAL_MS = 5_000L
    }
}
