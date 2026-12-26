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
    private val clock: () -> Long,
    /**
     * التفويض المركزي للمقاطع المقفلة فرديًا (8.2-B1). بدونه (null) يُعامَل كل مقطع مقفل كمحجوب: لا قراءة
     * ولا تعديل ولا حذف ولا تثبيت ولا تسجيل إجراء عليه.
     */
    private val authority: ClipAccessAuthority? = null,
    /** ملفات الأجسام المشفرة، لحذفها مع سجلاتها وللمصالحة؛ null = لا مقاطع مشفرة معروفة. */
    private val enc: EncryptedBodies? = null
) {

    private fun <T> withStorageMutation(block: ((Long) -> Unit) -> T): T {
        val currentAuthority = authority
        return if (currentAuthority != null) {
            currentAuthority.withStorageMutation(block)
        } else {
            storage.inTransaction { block {} }
        }
    }

    /** هل تُسمح العملية التنظيمية على [meta]؟ المقفل يتطلب تصريحًا صالحًا لمعرّفه من [authority]. */
    private fun allowed(meta: ClipMeta): Boolean = !meta.locked

    /** ACTIVE لا يقرأه هذا المستودع ولا يعدله؛ يتولى ذلك SecureClipRepository. */
    private fun isEncrypted(meta: ClipMeta): Boolean = meta.storageState == StorageState.ACTIVE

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
            // 8.1 §8: لا يُحدَّث updated_at (معناه تحديث المحتوى). الحداثة من last_action_at يسجلها
            // المستدعي بعد النجاح (saveCaptured / saveFromEditor).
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

            val preview = UnicodeText.preview(text)

            val row = NewRow(
                createdAt = now,
                updatedAt = now,
                lineCount = stats.lines,
                charCount = stats.codePoints,
                byteCount = stats.bytes,
                hash = hash,
                preview = preview,
                bodyFile = target,
                previewTail = ClipPreview.tailForStore(text, stats.codePoints, preview)
            )

            val id = withStorageMutation { changed ->
                val inserted = storage.insert(row)
                changed(inserted)
                inserted
            }

            return SaveResult.Saved(id)
        } catch (e: Exception) {
            temp?.let { quietly { bodies.deleteTemp(it) } }
            finalName?.let { quietly { bodies.deleteBody(it) } }

            return SaveResult.Failed
        }
    }

    /**
     * تعديل نص مقطع قائم (شاشة التعديل). الحالات:
     *  - نص مطابق لنص المقطع نفسه: لا شيء يُكتب ولا يُحذف (Updated).
     *  - نص مطابق لمقطع آخر (يُتحقق من المحتوى الفعلي لا التجزئة وحدها): يُحذف المقطع الجاري
     *    تعديله ويُرفع الآخر إلى مقدمة قائمته بحسب تثبيته، دون إنشاء مقطع ولا تغيير هويته أو
     *    تثبيته أو بياناته (MergedInto). كل ذلك في معاملة واحدة.
     *  - غير ذلك: تحديث المقطع نفسه بالمعرّف نفسه، بالحدود القائمة (مع احتساب حجم النص
     *    المستبدَل)، وبتسلسل ذري: ملف جديد، ثم معاملة السجل (النص والإحصاءات والمعاينة والتجزئة
     *    واسم الملف فقط؛ المعرّف وتاريخا الإنشاء والتحديث والتثبيت وموضعه كما هي فيبقى
     *    ترتيبه)، ثم حذف الجسم القديم. إن فشل شيء قبل المعاملة يبقى النص القديم سليمًا.
     * لا يُقصّ النص ولا يُغيَّر.
     */
    fun updateText(id: Long, text: String): UpdateResult {
        val meta = storage.get(id) ?: return UpdateResult.NotFound

        if (isEncrypted(meta) ||
            meta.storageState != StorageState.LEGACY_PLAINTEXT ||
            !allowed(meta)
        ) {
            return UpdateResult.Failed
        }

        val stats = ClipLimits.statsOf(text)

        ClipLimits.checkPerClip(stats)?.let {
            return UpdateResult.Rejected(it)
        }

        val hash = try {
            hasher(text)
        } catch (e: Exception) {
            return UpdateResult.Failed
        }

        var selfSame = false
        var duplicate: ClipMeta? = null

        try {
            for (candidate in ClipOrdering.sorted(storage.findAllByHash(hash))) {
                // لا يقرأ المستودع القديم إلا أجسام LEGACY المسموح بها؛ لا نلمس مصدر ترحيل PENDING.
                if (candidate.storageState != StorageState.LEGACY_PLAINTEXT || !allowed(candidate)) {
                    continue
                }

                // التجزئة وحدها لا تكفي: يُقارن المحتوى الفعلي.
                val body = try {
                    bodies.readText(candidate.bodyFile)
                } catch (e: Exception) {
                    null
                }

                if (body != text) {
                    continue
                }

                if (candidate.id == id) {
                    selfSame = true
                } else if (duplicate == null) {
                    duplicate = candidate
                }
            }
        } catch (e: Exception) {
            return UpdateResult.Failed
        }

        if (selfSame) {
            // النص المحفوظ هو نفسه: لا كتابة ولا تسجيل إجراء ولا تغيير updated_at (قرار 8.1).
            return UpdateResult.Updated(id)
        }

        duplicate?.let {
            return mergeInto(id, meta, it)
        }

        ClipLimits.checkCapacity(
            stats,
            storage.count(),
            storage.totalBytes(),
            false,
            meta.byteCount
        )?.let {
            return UpdateResult.Rejected(it)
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

            val preview = UnicodeText.preview(text)

            val update = ContentUpdate(
                lineCount = stats.lines,
                charCount = stats.codePoints,
                byteCount = stats.bytes,
                hash = hash,
                preview = preview,
                bodyFile = target,
                previewTail = ClipPreview.tailForStore(text, stats.codePoints, preview)
            )

            val updated = withStorageMutation { changed ->
                val current = storage.get(id)
                if (current == null ||
                    current.storageState != StorageState.LEGACY_PLAINTEXT ||
                    current.bodyFile != meta.bodyFile ||
                    current.locked != meta.locked ||
                    !allowed(current)
                ) {
                    false
                } else {
                    storage.updateContent(id, update).also { didUpdate ->
                        if (didUpdate) changed(id)
                    }
                }
            }

            if (!updated) {
                quietly { bodies.deleteBody(target) }
                return UpdateResult.NotFound
            }

            quietly { bodies.deleteBody(meta.bodyFile) }

            // تعديل فعلي في المحتوى: يُسجَّل EDIT هنا فقط (8.1 §8). مسار «النص نفسه» أعلاه يعود
            // قبل الوصول إلى هذه النقطة فلا يكتب شيئًا ولا يسجل إجراءً.
            recordAction(id, ClipAction.EDIT)

            return UpdateResult.Updated(id)
        } catch (e: Exception) {
            temp?.let { quietly { bodies.deleteTemp(it) } }
            finalName?.let { quietly { bodies.deleteBody(it) } }

            return UpdateResult.Failed
        }
    }

    /**
     * دمج المقطع المعدَّل في المقطع المطابق: حذف المعدَّل ورفع المطابق إلى المقدمة في معاملة
     * واحدة. المطابق المثبّت يبقى مثبتًا ويصير أول المثبتة (دون تغيير تاريخه)، وغير المثبّت يصير
     * أول غير المثبتة بتاريخ تحديث جديد. أي فشل يتراجع كله فيبقى كل شيء كما كان.
     */
    private fun mergeInto(editedId: Long, edited: ClipMeta, target: ClipMeta): UpdateResult {
        var deletedMeta: ClipMeta? = null
        val merged = try {
            withStorageMutation { changed ->
                val currentEdited = storage.get(editedId)
                val currentTarget = storage.get(target.id)
                if (currentEdited == null || currentTarget == null ||
                    currentEdited.storageState != StorageState.LEGACY_PLAINTEXT ||
                    currentEdited.bodyFile != edited.bodyFile ||
                    currentTarget.bodyFile != target.bodyFile ||
                    currentTarget.storageState != target.storageState ||
                    currentTarget.locked != target.locked ||
                    currentEdited.locked != edited.locked ||
                    !allowed(currentEdited) || !allowed(currentTarget)
                ) {
                    false
                } else {
                    val all = storage.all()
                    val rest = all.filter { it.id != editedId }
                    storage.delete(editedId)
                    if (storage.get(editedId) != null) {
                        throw IllegalStateException("edited clip deletion did not take effect")
                    }
                    changed(editedId)
                    deletedMeta = currentEdited
                    if (currentTarget.pinned) {
                        ClipOrdering.pinnedToFront(rest, currentTarget.id)?.let {
                            storage.setPinPositions(it)
                        }
                    } else {
                        storage.touch(currentTarget.id, ClipOrdering.frontUpdatedAt(rest, currentTarget.id, clock()))
                    }
                    true
                }
            }
        } catch (e: Exception) {
            return UpdateResult.Failed
        }
        if (!merged) return UpdateResult.Failed

        deletedMeta?.let { quietly { deleteFilesOf(it) } }

        // EDIT على المقطع الناجي بعد نجاح الدمج فقط (8.1 §8).
        recordAction(target.id, ClipAction.EDIT)

        return UpdateResult.MergedInto(target.id)
    }

    fun snapshot(): ClipSnapshot {
        val all = storage.all()
        val items = ClipOrdering.display(all)

        return ClipSnapshot(
            items = items,
            pinnedCount = items.count { it.pinned },
            usedBytes = storage.totalBytes(),
            extraBytes = bodies.extraBytes(),
            recentId = ClipOrdering.recentId(all)
        )
    }

    /**
     * يسجل آخر إجراء ناجح على المقطع (نسخ/لصق/تعديل/مشاركة) بختم رتيب، في معاملة واحدة.
     * يُستدعى بعد نجاح العملية الفعلية فقط. لا يغيّر updated_at ولا التثبيت. يعيد false إن لم يوجد
     * المقطع أو كان النوع غير صالح أو فشلت العملية.
     */
    fun recordAction(id: Long, action: Int): Boolean {
        if (!ClipAction.isValid(action)) {
            return false
        }

        return try {
            storage.inTransaction {
                val existing = storage.get(id)

                if (existing == null || !allowed(existing)) {
                    false
                } else {
                    val stamp = ClipOrdering.nextActionStamp(storage.maxActionAt(), clock())
                    storage.recordAction(id, action, stamp)
                }
            }
        } catch (e: Exception) {
            false
        }
    }

    /**
     * حفظ نص التُقط من حافظة النظام: Saved وDuplicate يسجلان «نسخ» على المقطع الناتج أو الموجود
     * بعد النجاح. Rejected وFailed لا يسجلان.
     */
    fun saveCaptured(text: String): SaveResult {
        val result = save(text)

        when (result) {
            is SaveResult.Saved -> recordAction(result.id, ClipAction.COPY)
            is SaveResult.Duplicate -> recordAction(result.id, ClipAction.COPY)
            else -> Unit
        }

        return result
    }

    /**
     * حفظ نص من محرر المقطع الجديد (NEW_CLIP). Saved وDuplicate يسجلان «تعديل» على المقطع الناتج أو
     * الموجود؛ لا نسخة مكررة. Rejected وFailed لا يسجلان.
     */
    fun saveFromEditor(text: String): SaveResult {
        val result = save(text)

        when (result) {
            is SaveResult.Saved -> recordAction(result.id, ClipAction.EDIT)
            is SaveResult.Duplicate -> recordAction(result.id, ClipAction.EDIT)
            else -> Unit
        }

        return result
    }

    /**
     * ملء preview_tail للمقاطع القديمة (7.2): حتى [limit] صفًا في المرور الواحد، بمعاملة قصيرة
     * مستقلة لكل صف تعيد فحص الحالة قبل قراءة ملف LEGACY واعتماد الذيل. القراءة نطاقية ولا تحمل
     * الجسم كاملًا. ملف مفقود أو تالف يُعلَّم بـ"" فلا تتكرر المحاولة (تعالج reconcile الملفات اليتيمة).
     * يعيد عدد الصفوف المعالجة؛ 0 يعني الانتهاء.
     */
    fun backfillPreviewTails(limit: Int = BACKFILL_BATCH): Int {
        // صيانة LEGACY فقط: لا نقرأ مصدر PENDING/MIGRATE أو ACTIVE، ولا نستخدم المنحة الفردية
        // كتصريح ضمني لمهمة خلفية. يُحدَّث الصف لاحقًا بشرط الحالة نفسها في SQLite.
        val pending = storage.all()
            .filter {
                it.storageState == StorageState.LEGACY_PLAINTEXT &&
                    !it.locked &&
                    it.previewTail == null
            }
            .take(limit)

        if (pending.isEmpty()) {
            return 0
        }

        var processed = 0
        for (candidate in pending) {
            // أعد قراءة الحالة داخل معاملة واحدة مع قراءة الملف واعتماد الذيل؛ فلا تُقرأ نسخة
            // LEGACY إذا انتقل الصف إلى PENDING/ACTIVE بعد استعلام المرشحين.
            val committed = storage.inTransaction {
                val current = storage.get(candidate.id) ?: return@inTransaction false
                if (current.storageState != StorageState.LEGACY_PLAINTEXT ||
                    current.locked ||
                    current.previewTail != null ||
                    current.bodyFile != candidate.bodyFile
                ) {
                    false
                } else {
                    val tail = tailFor(current)
                    storage.setPreviewTails(listOf(current.id to tail))
                    true
                }
            }
            if (committed) processed++
        }

        return processed
    }

    private fun tailFor(meta: ClipMeta): String {
        if (ClipPreview.previewCoversAll(meta.charCount, meta.preview)) {
            return ""
        }

        return try {
            val source = bodies.openSource(meta.bodyFile) ?: return ""
            source.use { ClipPreview.tailFromSource(it) }
        } catch (e: Exception) {
            ""
        }
    }

    fun readText(id: Long): String? {
        val meta = storage.get(id) ?: return null

        if (meta.storageState == StorageState.PENDING) {
            throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NOT_READY)
        }
        if (meta.storageState != StorageState.LEGACY_PLAINTEXT || !allowed(meta)) {
            return null
        }

        return bodies.readText(meta.bodyFile)
    }

    fun meta(id: Long): ClipMeta? = storage.get(id)

    /** مصدر بايتات جسم المقطع للعارض (قراءة نطاقية/تدفقية)؛ null إن لم يوجد. يغلقه المستدعي. */
    fun openBody(id: Long): ClipByteSource? {
        val meta = storage.get(id) ?: return null

        if (meta.storageState == StorageState.PENDING) {
            throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NOT_READY)
        }
        if (meta.storageState != StorageState.LEGACY_PLAINTEXT || !allowed(meta)) {
            return null
        }

        return bodies.openSource(meta.bodyFile)
    }

    /**
     * تثبيت/إلغاء تثبيت في معاملة واحدة مع علامة «آخر إجراء تثبيت» (قرار 8.1-ب):
     * - تثبيت: يصير المقطع سطر الحداثة بعلامة PIN.
     * - إلغاء تثبيت مقطع هو في سطر الحداثة: يبقى فيه بعلامة UNPIN_RECENT (دبوس مشطوب).
     * - إلغاء تثبيت مقطع أقدم: أول موضع بعد المثبتات بعلامة UNPIN_OLD، ولا يدخل سطر الحداثة.
     * العلامة تنتقل من حاملها السابق (يُزال منها الإجراء): حامل PIN يفقد ختمه فيعود ترتيبه لسياسة pin_pos،
     * وحامل إلغاء التثبيت يحتفظ بختمه فينزل درجة تحت المقطع الجديد. لا يتغير المحتوى ولا المعرّف ولا created_at.
     */
    fun setPinned(id: Long, pinned: Boolean): Boolean =
        try {
            storage.inTransaction { applyPinChange(id, pinned) }
        } catch (e: Exception) {
            false
        }

    /** تثبيت metadata-only لمقطع ACTIVE مقفل، تحت تذكرة جلسة عامة لا تفتح DEK أو الجسم. */
    fun setPinnedLockedMetadata(id: Long, pinned: Boolean, session: com.arabicsmart.keyboard.vault.VaultSession?): Boolean {
        val currentAuthority = authority ?: return false
        return try {
            currentAuthority.withLockedMetadataAccess(id, session) {
                withStorageMutation { changed ->
                    val before = storage.get(id) ?: return@withStorageMutation false
                    if (before.storageState != StorageState.ACTIVE || !before.locked) {
                        return@withStorageMutation false
                    }
                    val result = applyPinChange(id, pinned, allowLocked = true)
                    if (result && before.pinned != pinned) changed(id)
                    result
                }
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun applyPinChange(id: Long, pinned: Boolean, allowLocked: Boolean = false): Boolean {
        val all = storage.all()
        val meta = all.firstOrNull { it.id == id } ?: return false

        if (!allowed(meta) && !(allowLocked && meta.storageState == StorageState.ACTIVE && meta.locked)) {
            return false
        }

        if (meta.pinned == pinned) {
            return true
        }

        val wasRecent = ClipOrdering.recentId(all) == id
        val action = when {
            pinned -> ClipAction.PIN
            wasRecent -> ClipAction.UNPIN_RECENT
            else -> ClipAction.UNPIN_OLD
        }

        storage.setPinned(id, pinned, if (pinned) ClipOrdering.nextPinPos(all) else 0)

        for (other in all) {
            if (other.id == id || !ClipAction.isPinFamily(other.lastAction)) {
                continue
            }

            val keepStamp = if (other.lastAction == ClipAction.PIN) 0L else other.lastActionAt
            storage.recordAction(other.id, ClipAction.NONE, keepStamp)
        }

        storage.recordAction(id, action, ClipOrdering.nextActionStamp(storage.maxActionAt(), clock()))

        return true
    }

    fun delete(id: Long) {
        val deleted = try {
            withStorageMutation { changed ->
                val current = storage.get(id) ?: return@withStorageMutation null
                // PENDING ومصدر/وجهة الترحيل لا تُحذف عبر عمليات الإدارة العادية.
                if (current.storageState == StorageState.PENDING || !allowed(current)) {
                    null
                } else {
                    storage.delete(id)
                    if (storage.get(id) != null) throw IllegalStateException("clip deletion did not take effect")
                    changed(id)
                    current
                }
            }
        } catch (e: Exception) {
            null
        } ?: return
        quietly { deleteFilesOf(deleted) }
    }

    /** تنظيف ملف الجسم وفق مالكه: المشفر عبر enc، والقديم عبر bodies؛ PENDING للمصالحة فقط. */
    private fun deleteFilesOf(meta: ClipMeta) {
        when (meta.storageState) {
            StorageState.ACTIVE -> enc?.delete(meta.bodyFile)
            StorageState.LEGACY_PLAINTEXT -> bodies.deleteBody(meta.bodyFile)
            StorageState.PENDING -> Unit
        }
    }

    fun deleteMany(ids: Collection<Long>) {
        deleteManyIds(ids)
    }

    /**
     * يحذف المقاطع في معاملة SQLite واحدة (كلها أو لا شيء)، وبعد نجاحها فقط تُحذف ملفات الأجسام.
     * فشل المعاملة يرمي ولا يحذف أي صف ولا أي ملف. فشل حذف ملف بعد نجاحها لا يعيد الصفوف؛
     * تتولى reconcile() الملفات اليتيمة. يعيد المعرّفات المحذوفة فعلًا (لتنظيف مسوداتها).
     */
    fun deleteManyIds(ids: Collection<Long>): List<Long> = deleteManyReport(ids).deleted

    /**
     * كما [deleteManyIds] لكن المقاطع المقفلة فرديًا بلا تصريح لا تُحذف (حتى لو كانت غير مثبتة) ويُعاد
     * عددها في [DeleteReport.skippedLocked]؛ لا يتجاوز الحذف الجماعي التفويض المركزي.
     */
    fun deleteManyReport(ids: Collection<Long>): DeleteReport {
        val deleted = ArrayList<ClipMeta>()
        var skipped = 0
        withStorageMutation { changed ->
            val currentRows = ids.distinct().mapNotNull { storage.get(it) }
            val allowedRows = currentRows.filter { current ->
                current.storageState != StorageState.PENDING && allowed(current)
            }
            skipped = currentRows.count { current ->
                current.storageState != StorageState.PENDING && current.locked && !allowed(current)
            }

            // عملية التخزين الجماعية مصممة لتكون all-or-nothing داخل هذه المعاملة.
            if (allowedRows.isNotEmpty()) {
                storage.deleteMany(allowedRows.map { it.id })
                for (row in allowedRows) {
                    if (storage.get(row.id) != null) {
                        throw IllegalStateException("clip deletion did not take effect")
                    }
                    changed(row.id)
                    deleted.add(row)
                }
            }
        }

        for (meta in deleted) quietly { deleteFilesOf(meta) }
        return DeleteReport(deleted.map { it.id }, skipped)
    }

    /** حذف كل غير المثبتة؛ يعيد عددها. المثبتة لا تُمسّ. */
    fun deleteUnpinned(): Int = deleteUnpinnedIds().size

    /** كما [deleteUnpinned] لكن يعيد المعرّفات المحذوفة. المثبتات ومسوداتها لا تدخل القائمة أبدًا. */
    fun deleteUnpinnedIds(): List<Long> = deleteUnpinnedReport().deleted

    /** كما [deleteUnpinnedIds] مع عدد المقاطع المقفلة التي لم تُحذف. */
    fun deleteUnpinnedReport(): DeleteReport =
        deleteManyReport(storage.all().filter { !it.pinned }.map { it.id })

    /** معرّفات صفوف الحافظة الحالية (لتخطيط تنظيف المسودات اليتيمة). */
    fun rowIds(): Set<Long> = storage.all().map { it.id }.toSet()

    fun clearAll() {
        val deleted = ArrayList<ClipMeta>()
        withStorageMutation { changed ->
            // اللقطة تُقرأ بعد دخول حد السلطة، فتشمل كل الصفوف الموجودة لحظة المسح.
            for (snapshot in storage.all()) {
                val current = storage.get(snapshot.id) ?: continue
                if (current.storageState == StorageState.PENDING || !allowed(current)) continue
                storage.delete(current.id)
                if (storage.get(current.id) != null) {
                    throw IllegalStateException("clearAll row deletion did not take effect")
                }
                changed(current.id)
                deleted.add(current)
            }
        }
        // حذف ملفات الأجسام بعد إتمام المعاملة وتحديث الأجيال.
        for (meta in deleted) quietly { deleteFilesOf(meta) }
    }

    /** مصالحة اليتامى (تُستدعى عند بدء الخدمة). لا تعمل إن تعذرت قراءة مجلد الملفات. */
    fun reconcile() {
        val files = bodies.listFiles() ?: return
        val all = storage.allIncludingHidden()

        if (ClipReconcilerV3.hasV3Rows(all)) {
            reconcileV3(files, all)

            return
        }

        val legacyRows = storage.all()
        val rows = legacyRows.associate { it.id to it.bodyFile }
        val expectedRows = legacyRows.associateBy { it.id }
        val plan = ClipReconciler.plan(rows, files, clock())

        withStorageMutation { changed ->
            for (id in plan.rowsToDelete) {
                val current = storage.get(id) ?: continue
                if (current.storageState == StorageState.LEGACY_PLAINTEXT &&
                    current == expectedRows[id]
                ) {
                    storage.delete(id)
                    if (storage.get(id) != null) throw IllegalStateException("reconcile row deletion did not take effect")
                    changed(id)
                }
            }
        }

        for (name in plan.bodyFilesToDelete) {
            val stillReferenced = storage.allIncludingHidden().any {
                it.bodyFile == name || it.pendingSource == name || it.pendingDest == name
            }
            if (!stillReferenced) quietly { bodies.deleteBody(name) }
        }

        for (name in plan.tempFilesToDelete) {
            quietly { bodies.deleteTemp(name) }
        }
    }

    /**
     * مصالحة بوجود صفوف 8.2 (مشفرة/معلقة): لا تُنفَّذ إلا بقائمة الملفات المشفرة، وإلا لا يُحذف شيء إطلاقًا
     * (حالة غير مفهومة لا تتحول إلى حذف). الجزء الذي يحتاج مفاتيح يتولاه [SecureClipRepository.reconcile].
     */
    private fun reconcileV3(files: List<ClipReconciler.FileInfo>, all: List<ClipMeta>) {
        val e = enc ?: return
        val encFiles = e.list() ?: return

        val plan = ClipReconcilerV3.plan(all, files, encFiles, { name, temp -> e.peekHeader(name, temp) }, clock())

        val currentAuthority = authority
            ?: throw IllegalStateException("V3 reconciliation requires the clip generation authority")
        ClipReconcileExecutor.executeKeyless(
            plan, storage, storage as? SecureRowStorage, bodies, e,
            currentAuthority, all.associateBy { it.id }
        )
    }

    private inline fun quietly(block: () -> Unit) {
        try {
            block()
        } catch (e: Exception) {
            // لا تسجيل ولا إعادة رمي: التنظيف اللاحق يعالج ما تبقى.
        }
    }

    companion object {
        /** صفوف كل معاملة في الملء الخلفي لـpreview_tail. */
        const val BACKFILL_BATCH = 20
    }
}
