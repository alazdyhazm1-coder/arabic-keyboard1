package com.arabicsmart.keyboard.vault

/**
 * بروتوكول تحضير القفل الطبيعي. لا يُستدعى عند الإغلاق الطارئ؛ الإغلاق الطارئ يبطل
 * جميع leases مباشرةً ولا ينتظر أي كتابة.
 */
interface VaultLockPreparation {
    fun prepareLock(lease: VaultLockLease, completed: (Boolean) -> Unit)
}

/**
 * صلاحية مؤقتة لاستخدام جلسة الخزنة أثناء تحضير القفل فقط.
 * لا تُرجع الجلسة إلى currentSession ولا تسمح بالاعتماد بعد إبطال الجيل.
 */
interface VaultLockLease {
    val epoch: Long
    fun keyWrapper(): com.arabicsmart.keyboard.crypto.KeyWrapper
    fun commitVerifiedFile(commit: () -> Unit): Boolean
    fun isValid(): Boolean
    /** true only when this lease still represents the exact authenticated session that completed migration. */
    fun isBoundTo(session: VaultSession): Boolean
}

/** حالات تشغيلية داخلية مستقلة عن VaultPhase الظاهرة للمستخدم. */
enum class VaultOperationState {
    IDLE,
    PREPARING_LOCK
}
