package com.arabicsmart.keyboard.clip

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.arabicsmart.keyboard.vault.VaultLockLease
import com.arabicsmart.keyboard.vault.VaultLockPreparation
import com.arabicsmart.keyboard.vault.VaultManager
import java.lang.ref.WeakReference
import java.util.LinkedHashMap
import java.util.HashMap
import java.util.HashSet

/**
 * مالك جلسات تحرير المسودات المحمية. يحتفظ باللقطات الأحدث في الذاكرة فقط ما دامت
 * الخزنة مفتوحة؛ لا يحتفظ بسياق Activity أو View.
 */
class ClipDraftCoordinator(
    private val manager: ClipManager,
    private val store: EncryptedClipDraftStore,
    private val vaultManager: VaultManager
) : VaultLockPreparation {

    interface EditorController {
        fun freezeForVaultLock(): EditSnapshot?
        fun resumeAfterVaultLockRejected()
        fun clearSensitiveEditorState()
    }

    private data class Record(
        val sessionId: String,
        val clipId: Long,
        var snapshot: EditSnapshot?,
        var generation: Long,
        var savedGeneration: Long,
        var frozen: Boolean,
        var controller: WeakReference<EditorController>?
    )

    private val lock = Any()
    private val records = LinkedHashMap<String, Record>()
    private val owners = HashMap<Long, String>()
    private val main = Handler(Looper.getMainLooper())
    private val autosave = Handler(Looper.getMainLooper())
    private val queued = HashSet<String>()
    private val writing = HashSet<String>()
    private val pending = HashMap<String, EditSnapshot>()
    private val lastSaveAt = HashMap<String, Long>()

    fun register(
        sessionId: String,
        clipId: Long,
        controller: EditorController
    ): Boolean = synchronized(lock) {
        val owner = owners[clipId]
        if (owner != null && owner != sessionId) return false
        val existing = records[sessionId]
        if (existing == null) {
            records[sessionId] = Record(sessionId, clipId, null, 0L, 0L, false, WeakReference(controller))
            owners[clipId] = sessionId
        } else {
            existing.controller = WeakReference(controller)
            existing.frozen = false
        }
        true
    }

    fun update(sessionId: String, snapshot: EditSnapshot) {
        val record = synchronized(lock) {
            val current = records[sessionId] ?: return
            if (current.frozen || current.clipId != snapshot.clipId) return
            current.snapshot = snapshot
            current.generation++
            current
        }
        schedule(sessionId, record.generation)
    }

    fun unregister(sessionId: String, retainForRotation: Boolean) {
        synchronized(lock) {
            val record = records[sessionId] ?: return
            if (retainForRotation) {
                record.controller = null
                return
            }
            records.remove(sessionId)
            if (owners[record.clipId] == sessionId) owners.remove(record.clipId)
            pending.remove(sessionId)
        }
        autosave.removeCallbacksAndMessages(sessionId)
    }

    private fun schedule(sessionId: String, generation: Long) {
        synchronized(lock) {
            if (!queued.add(sessionId)) return
        }
        autosave.postAtTime({
            synchronized(lock) { queued.remove(sessionId) }
            saveLatest(sessionId, generation, null)
        }, sessionId, SystemClock.uptimeMillis() + QUIET_MS)
    }

    private fun saveLatest(sessionId: String, requestedGeneration: Long, lease: VaultLockLease?) {
        val snapshot = synchronized(lock) {
            val r = records[sessionId] ?: return
            if (r.frozen && lease == null) return
            if (writing.contains(sessionId)) {
                r.snapshot?.let { pending[sessionId] = it }
                return
            }
            val latest = r.snapshot ?: return
            if (r.savedGeneration >= r.generation && lease == null) return
            writing.add(sessionId)
            latest
        }
        manager.executeDraftIo {
            var success = false
            try {
                val vault = vaultManager
                val activeLease = lease
                val session = if (activeLease == null) vault.currentSession() else null
                val wrapper = activeLease?.keyWrapper() ?: session?.keyWrapper()
                if (wrapper != null && (activeLease == null || activeLease.isValid())) {
                    val record = ClipDraftRecord.fromSnapshot(snapshot, requestedGeneration)
                    store.write(record, wrapper) { commit ->
                        if (activeLease != null) activeLease.commitVerifiedFile(commit)
                        else vault.commitDraftIfCurrent(session!!, commit)
                    }
                    success = true
                }
            } catch (_: Exception) {
                success = false
            }
            val next = synchronized(lock) {
                writing.remove(sessionId)
                val r = records[sessionId]
                if (success && r != null) {
                    r.savedGeneration = maxOf(r.savedGeneration, requestedGeneration)
                    lastSaveAt[sessionId] = SystemClock.elapsedRealtime()
                }
                val newer = r?.takeIf { it.generation > r.savedGeneration && !it.frozen }?.snapshot
                if (newer != null) pending[sessionId] = newer
                pending.remove(sessionId)
            }
            if (next != null) schedule(sessionId, synchronized(lock) { records[sessionId]?.generation ?: requestedGeneration })
        }
    }

    override fun prepareLock(lease: VaultLockLease, completed: (Boolean) -> Unit) {
        val snapshots = synchronized(lock) {
            records.values.forEach { record ->
                val live = record.controller?.get()
                val latest = live?.freezeForVaultLock() ?: record.snapshot
                if (latest != null) {
                    record.snapshot = latest
                    record.generation++
                }
                record.frozen = true
            }
            records.values.map { it.sessionId to (it.snapshot to it.generation) }
        }
        autosave.removeCallbacksAndMessages(null)
        manager.executeDraftIo {
            var ok = lease.isValid()
            for ((id, pair) in snapshots) {
                if (!ok) break
                val (snapshot, generation) = pair
                if (snapshot == null) continue
                try {
                    val record = ClipDraftRecord.fromSnapshot(snapshot, generation)
                    store.write(record, lease.keyWrapper()) { commit ->
                        lease.commitVerifiedFile(commit)
                    }
                    synchronized(lock) {
                        records[id]?.savedGeneration = generation
                    }
                } catch (_: Exception) {
                    ok = false
                }
            }
            if (ok) {
                ok = lease.isValid() && !store.hasPendingTemps()
            }
            main.post {
                if (!ok) {
                    synchronized(lock) { records.values.forEach { it.frozen = false } }
                    val controllers = synchronized(lock) { records.values.mapNotNull { it.controller?.get() } }
                    controllers.forEach { it.resumeAfterVaultLockRejected() }
                }
                completed(ok)
            }
        }
    }

    /** يُستدعى بعد نجاح فتح الخزنة؛ لا يلمس ملفات المصدر قبل اكتمال الترحيل. */
    fun onVaultUnlocked() {
        // سيُفتح المحرر فقط بعد جاهزية ترحيل المسودات؛ تبقى ملفات legacy دون تعديل هنا.
    }

    fun onVaultLocked() {
        val controllers = synchronized(lock) { records.values.mapNotNull { it.controller?.get() } }
        controllers.forEach { it.clearSensitiveEditorState() }
        synchronized(lock) {
            records.values.forEach { it.snapshot = null }
            records.clear()
            owners.clear()
            pending.clear()
            writing.clear()
            queued.clear()
            lastSaveAt.clear()
        }
    }

    companion object {
        private const val QUIET_MS = 1_000L
    }
}
