package com.arabicsmart.keyboard.clip

/** تنفيذ الجزء الآمن (بلا مفاتيح) من خطة [ClipReconcilerV3]. كل خطوة مستقلة وفشلها لا يوقف البقية. */
internal object ClipReconcileExecutor {

    fun executeKeyless(
        plan: ClipReconcilerV3.Plan,
        storage: ClipStorage,
        rows: SecureRowStorage?,
        legacyBodies: ClipBodies,
        enc: EncryptedBodies?,
        authority: ClipAccessAuthority? = null,
        expectedRows: Map<Long, ClipMeta>? = null
    ) {
        for (id in plan.legacyRowsToDelete) {
            quietly {
                val delete = {
                    val current = storage.get(id)
                    val expected = expectedRows?.get(id)
                    if (current != null &&
                        current.storageState == StorageState.LEGACY_PLAINTEXT &&
                        (expected == null || (
                            expected.storageState == current.storageState &&
                            expected.bodyFile == current.bodyFile &&
                            expected.locked == current.locked
                        ))
                    ) {
                        storage.delete(id)
                        if (storage.get(id) != null) throw IllegalStateException("legacy reconcile deletion did not take effect")
                        current
                    } else null
                }
                if (authority != null) authority.withStorageMutation { changed ->
                    delete()?.also { changed(id) }
                } else storage.inTransaction { delete() }
            }
        }

        for (name in plan.legacyFilesToDelete) {
            val referenced = storage.allIncludingHidden().any {
                it.bodyFile == name || it.pendingSource == name || it.pendingDest == name
            }
            if (!referenced) quietly { legacyBodies.deleteBody(name) }
        }

        for (name in plan.legacyTempsToDelete) {
            val referenced = storage.allIncludingHidden().any {
                it.bodyFile == name || it.pendingSource == name || it.pendingDest == name
            }
            if (!referenced) quietly { legacyBodies.deleteTemp(name) }
        }

        if (rows != null) {
            for (id in plan.abortMigrations) {
                quietly {
                    val transition = {
                        val current = storage.getIncludingHidden(id)
                        val expected = expectedRows?.get(id)
                        if (current != null &&
                            current.storageState == StorageState.PENDING &&
                            current.pendingKind == PendingKind.MIGRATE &&
                            (expected == null || (
                                expected.storageState == current.storageState &&
                                expected.pendingKind == current.pendingKind &&
                                expected.bodyFile == current.bodyFile &&
                                expected.locked == current.locked &&
                                expected.pendingSource == current.pendingSource &&
                                expected.pendingDest == current.pendingDest &&
                                expected.fileIdHex == current.fileIdHex
                            )) &&
                            rows.abortMigration(id)
                        ) id else null
                    }
                    if (authority != null) authority.withStorageMutation { changed ->
                        transition()?.also { changed(it) }
                    } else storage.inTransaction { transition() }
                }
            }

            for (id in plan.deletePendingCreates) {
                quietly {
                    val transition = {
                        val current = storage.getIncludingHidden(id)
                        val expected = expectedRows?.get(id)
                        if (current != null &&
                            current.storageState == StorageState.PENDING &&
                            current.pendingKind == PendingKind.CREATE &&
                            (expected == null || (
                                expected.storageState == current.storageState &&
                                expected.pendingKind == current.pendingKind &&
                                expected.bodyFile == current.bodyFile &&
                                expected.locked == current.locked &&
                                expected.pendingDest == current.pendingDest &&
                                expected.fileIdHex == current.fileIdHex
                            )) &&
                            rows.deletePendingCreate(id)
                        ) id else null
                    }
                    if (authority != null) authority.withStorageMutation { changed ->
                        transition()?.also { changed(it) }
                    } else storage.inTransaction { transition() }
                }
            }
        }

        if (enc != null) {
            for (name in plan.encFilesToDelete) {
                val referenced = storage.allIncludingHidden().any {
                    it.bodyFile == name || it.pendingDest == name
                }
                if (!referenced) quietly { enc.delete(name) }
            }

            for (name in plan.encTempsToDelete) {
                val referenced = storage.allIncludingHidden().any {
                    it.bodyFile == name || it.pendingSource == name || it.pendingDest == name
                }
                if (!referenced) quietly { enc.deleteTemp(name) }
            }
        }
    }

    /** ينفّذ [block] ويعيد نتيجته أو null عند أي استثناء. */
    inline fun <T> run(block: () -> T): T? = try {
        block()
    } catch (e: Exception) {
        null
    }

    inline fun quietly(block: () -> Unit) {
        try {
            block()
        } catch (e: Exception) {
            // لا تسجيل ولا إعادة رمي: المصالحة التالية تعالج ما تبقى.
        }
    }
}
