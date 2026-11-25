package com.arabicsmart.keyboard.clip

/**
 * منطق الحافظة فوق التخزين والملفات (منطق نقي قابل للاختبار بتنفيذات وهمية).
 * يجب استدعاؤه من خيط واحد (Executor الحافظة).
 * لا يُسجِّل شيئًا، ولا يحذف شيئًا تلقائيًا بسبب الحدود.
 */
class ClipRepository(
    private val storage: ClipStorage,
    private val bodies: ClipBodies,
    private val hasher: (String) -> String,
    private val clock: () -> Long
) {

    /**
     * تسلسل الحفظ الذري: ملف مؤقت ثم إعادة تسمية ذرية ثم سجل القاعدة.
     * لا يُعتمد سجل قبل وجود ملفه النهائي، وإن فشلت المعاملة يُحذف الملف النهائي.
     */
    fun save(text: String): SaveResult {
        val stats = ClipLimits.statsOf(text)

        ClipLimits.checkPerClip(stats)?.let {
            return SaveResult.Rejected(it)
        }

        val now = clock()
        val hash = hasher(text)
        val existing = storage.findByHash(hash)

        if (existing != null) {
            if (!existing.pinned) {
                storage.touch(existing.id, now)
            }

            return SaveResult.Duplicate(existing.id)
        }

        ClipLimits.checkCapacity(stats, storage.count(), storage.totalBytes(), true)?.let {
            return SaveResult.Rejected(it)
        }

        var temp: String? = null
        var finalName: String? = null

        try {
            val tempName = bodies.writeTemp(text)
            temp = tempName

            val target = bodies.newFinalName()
            finalName = target

            bodies.commitTemp(tempName, target)
            temp = null

            val row = NewRow(
                createdAt = now,
                updatedAt = now,
                lineCount = stats.lines,
                charCount = stats.codePoints,
                byteCount = stats.bytes,
                hash = hash,
                preview = UnicodeText.preview(text),
                bodyFile = target
            )

            val id = storage.inTransaction { storage.insert(row) }

            return SaveResult.Saved(id)
        } catch (e: Exception) {
            temp?.let { quietly { bodies.deleteTemp(it) } }
            finalName?.let { quietly { bodies.deleteBody(it) } }

            return SaveResult.Failed
        }
    }

    fun snapshot(): ClipSnapshot {
        val items = ClipOrdering.sorted(storage.all())

        return ClipSnapshot(
            items = items,
            pinnedCount = items.count { it.pinned },
            usedBytes = storage.totalBytes(),
            extraBytes = bodies.extraBytes()
        )
    }

    fun readText(id: Long): String? {
        val meta = storage.get(id) ?: return null
        return bodies.readText(meta.bodyFile)
    }

    fun meta(id: Long): ClipMeta? = storage.get(id)

    /** مصدر بايتات جسم المقطع للعارض (قراءة نطاقية/تدفقية)؛ null إن لم يوجد. يغلقه المستدعي. */
    fun openBody(id: Long): ClipByteSource? {
        val meta = storage.get(id) ?: return null
        return bodies.openSource(meta.bodyFile)
    }

    fun setPinned(id: Long, pinned: Boolean): Boolean {
        val all = storage.all()
        val meta = all.firstOrNull { it.id == id } ?: return false

        if (meta.pinned == pinned) {
            return true
        }

        storage.setPinned(id, pinned, if (pinned) ClipOrdering.nextPinPos(all) else 0)

        return true
    }

    fun movePinned(id: Long, up: Boolean): Boolean {
        val positions = ClipOrdering.movePinned(storage.all(), id, up) ?: return false
        storage.inTransaction { storage.setPinPositions(positions) }

        return true
    }

    fun delete(id: Long) {
        val meta = storage.get(id) ?: return

        storage.delete(id)
        quietly { bodies.deleteBody(meta.bodyFile) }
    }

    fun deleteMany(ids: Collection<Long>) {
        for (id in ids) {
            delete(id)
        }
    }

    /** حذف كل غير المثبتة؛ يعيد عددها. المثبتة لا تُمسّ. */
    fun deleteUnpinned(): Int {
        val victims = storage.all().filter { !it.pinned }.map { it.id }
        deleteMany(victims)

        return victims.size
    }

    fun clearAll() {
        storage.deleteAll()
        quietly { bodies.deleteAllFiles() }
    }

    /** مصالحة اليتامى (تُستدعى عند بدء الخدمة). لا تعمل إن تعذرت قراءة مجلد الملفات. */
    fun reconcile() {
        val files = bodies.listFiles() ?: return
        val rows = storage.all().associate { it.id to it.bodyFile }
        val plan = ClipReconciler.plan(rows, files, clock())

        for (id in plan.rowsToDelete) {
            storage.delete(id)
        }

        for (name in plan.bodyFilesToDelete) {
            quietly { bodies.deleteBody(name) }
        }

        for (name in plan.tempFilesToDelete) {
            quietly { bodies.deleteTemp(name) }
        }
    }

    private inline fun quietly(block: () -> Unit) {
        try {
            block()
        } catch (e: Exception) {
            // لا تسجيل ولا إعادة رمي: التنظيف اللاحق يعالج ما تبقى.
        }
    }
}
