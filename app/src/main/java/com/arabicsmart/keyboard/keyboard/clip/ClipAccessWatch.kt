package com.arabicsmart.keyboard.clip

import android.os.Handler
import android.os.Looper

/**
 * يراقب تصريحًا واحدًا للواجهة: يزيل المحتوى عند السحب، أو القفل العام، أو انتهاء مدة المنحة.
 * هذا المراقب للعرض فقط؛ الحماية الفعلية للنشر تبقى داخل ClipAccessLease.withAccess.
 */
class ClipAccessWatch(
    private val manager: ClipManager,
    private val lease: ClipAccessLease,
    private val onRevoked: () -> Unit
) : AutoCloseable {

    companion object {
        private const val SESSION_CHECK_INTERVAL_MS = 500L
    }

    private val main = Handler(Looper.getMainLooper())
    private var active = true

    private val revokedListener: (Long?) -> Unit = { id ->
        if (id == null || id == lease.clipId) {
            main.post { expire() }
        }
    }

    private val expiryRunnable = object : Runnable {
        override fun run() {
            if (!active) return

            try {
                lease.withAccess { }
            } catch (_: ClipAccessDeniedException) {
                expire()
                return
            }

            val expiresAt = lease.expiresAtMillis
            val remaining = expiresAt?.minus(System.currentTimeMillis())
            val delay = when {
                remaining == null && lease.requiresSession -> SESSION_CHECK_INTERVAL_MS
                remaining == null -> return
                remaining <= 0L -> 1L
                lease.requiresSession -> minOf(remaining, SESSION_CHECK_INTERVAL_MS)
                else -> remaining
            }
            // ACTIVE يبقى مقيّدًا بهوية الجلسة؛ نتحقق دوريًا أثناء PREPARING_LOCK أيضًا.
            main.postDelayed(this, delay)
        }
    }

    init {
        manager.addAccessRevokedListener(revokedListener)
        if (lease.requiresSession || lease.expiresAtMillis != null) {
            main.post(expiryRunnable)
        }
    }

    private fun expire() {
        if (!active) return
        close()
        onRevoked()
    }

    override fun close() {
        if (!active) return
        active = false
        main.removeCallbacks(expiryRunnable)
        manager.removeAccessRevokedListener(revokedListener)
    }
}
