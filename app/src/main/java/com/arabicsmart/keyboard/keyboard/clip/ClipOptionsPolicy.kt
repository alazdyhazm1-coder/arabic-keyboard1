package com.arabicsmart.keyboard.clip

/** سياسة عرض وتنفيذ أوامر نافذة الخيارات؛ لا تمنح أي صلاحية للمستودع أو طبقة التوجيه. */
object ClipOptionsPolicy {

    enum class Action { DELETE, SHARE, EDIT, PIN, SEND, LOCK_UNLOCK }

    /** الترتيب المنطقي من اليمين إلى اليسار في واجهة RTL. */
    val ORDERED_ACTIONS: List<Action> = listOf(
        Action.DELETE,
        Action.SHARE,
        Action.EDIT,
        Action.PIN,
        Action.SEND,
        Action.LOCK_UNLOCK
    )

    fun supportsIndividualLock(meta: ClipMeta): Boolean =
        meta.storageState == StorageState.ACTIVE &&
            meta.pendingKind == PendingKind.NONE &&
            meta.formatVersion == BodyFormat.ENCRYPTED_V1

    fun isAllowed(meta: ClipMeta, action: Action): Boolean = when (action) {
        Action.DELETE, Action.SHARE, Action.EDIT, Action.SEND -> !meta.locked
        Action.PIN -> !meta.locked || supportsIndividualLock(meta)
        Action.LOCK_UNLOCK -> supportsIndividualLock(meta)
    }
}
