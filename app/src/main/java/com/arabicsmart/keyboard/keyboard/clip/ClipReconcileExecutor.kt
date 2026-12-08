package com.arabicsmart.keyboard.clip

/** تنفيذ الجزء الآمن (بلا مفاتيح) من خطة [ClipReconcilerV3]. كل خطوة مستقلة وفشلها لا يوقف البقية. */
internal object ClipReconcileExecutor {

    fun executeKeyless(
        plan: ClipReconcilerV3.Plan,
        storage: ClipStorage,
        rows: SecureRowStorage?,
        legacyBodies: ClipBodies,
        enc: EncryptedBodies?
    ) {
        for (id in plan.legacyRowsToDelete) {
            quietly { storage.delete(id) }
        }

        for (name in plan.legacyFilesToDelete) {
            quietly { legacyBodies.deleteBody(name) }
        }

        for (name in plan.legacyTempsToDelete) {
            quietly { legacyBodies.deleteTemp(name) }
        }

        if (rows != null) {
            for (id in plan.abortMigrations) {
                quietly { storage.inTransaction { rows.abortMigration(id) } }
            }

            for (id in plan.deletePendingCreates) {
                quietly { storage.inTransaction { rows.deletePendingCreate(id) } }
            }
        }

        if (enc != null) {
            for (name in plan.encFilesToDelete) {
                quietly { enc.delete(name) }
            }

            for (name in plan.encTempsToDelete) {
                quietly { enc.deleteTemp(name) }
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
