package com.arabicsmart.keyboard.clip

/**
 * مصالحة المخطط 3 (منطق نقي بلا مفاتيح). تعرف الملفات والسجلات القديمة والمشفرة وكل حالات الانقطاع،
 * وتخطط فقط لعمليات آمنة لا تتطلب مفتاحًا. أي حالة غير مفهومة تُسجَّل في [Plan.findings] ولا يُحذف
 * بسببها شيء (قاعدة غير قابلة للتفاوض).
 *
 * القواعد:
 *  - LEGACY: يبقى. صف قديم ملفه القديم مفقود يُحذف كما كان قبل 8.2 (لا ملف يُنتظر).
 *  - ACTIVE: لا يُحذف سجله ولا ملفه المشفر أبدًا؛ المفقود/التالف يُبلَّغ فقط.
 *  - PENDING/إنشاء: بلا ملف وبلا مؤقت وبعد مهلة ⇒ يُحذف السجل المعلق فقط؛ وبوجود ملف أو مؤقت ⇒
 *    يحتاج تحققًا بمفتاح ([Plan.needsKey]) ولا يُحذف.
 *  - PENDING/ترحيل: المصدر القديم يبقى دائمًا؛ بلا وجهة ولا مؤقت وبعد مهلة ⇒ إجهاض آمن إلى LEGACY
 *    فقط إذا كان المصدر الأصلي موجودًا؛ إذا غاب المصدر يُسجَّل فساد وتبقى PENDING دون تخمين؛
 *    وبوجود الوجهة أو المؤقت ⇒ يحتاج مفتاحًا.
 *  - الملفات اليتيمة: ملف مشفر بترويسة صالحة لا يشير إليه أي سجل (ولا وجهة معلقة) وبعد مهلة ⇒ يُحذف؛
 *    ملف غير معروف/ترويسته غير صالحة لا يُحذف ويُبلَّغ. المؤقتات التي لا يملكها سجل معلق وبعد مهلة تُحذف.
 */
object ClipReconcilerV3 {

    class Finding(val kind: Kind, val id: Long?, val name: String?) {
        enum class Kind { ACTIVE_MISSING_FILE, ACTIVE_CORRUPT, PENDING_CORRUPT, UNKNOWN_ENCRYPTED_FILE }
    }

    class Plan(
        val legacyRowsToDelete: List<Long>,
        val legacyFilesToDelete: List<String>,
        val legacyTempsToDelete: List<String>,
        val abortMigrations: List<Long>,
        val deletePendingCreates: List<Long>,
        val encFilesToDelete: List<String>,
        val encTempsToDelete: List<String>,
        val needsKey: List<Long>,
        val findings: List<Finding>
    )

    /** هل يحتوي الجدول أي حالة غير «قديم صريح»؟ (وإلا يكفي مخطط ما قبل 8.2 بلا تغيير). */
    fun hasV3Rows(rows: List<ClipMeta>): Boolean =
        rows.any { it.storageState != StorageState.LEGACY_PLAINTEXT || it.formatVersion != BodyFormat.LEGACY_UTF8 }

    fun plan(
        rows: List<ClipMeta>,
        legacyFiles: List<ClipReconciler.FileInfo>,
        encFiles: List<EncryptedFileInfo>,
        header: (name: String, temp: Boolean) -> EncryptedHeaderInfo?,
        now: Long,
        graceMs: Long = 60_000L
    ): Plan {
        val legacyBodies = legacyFiles.filter { !it.temp }.map { it.name }.toSet()

        val legacyReferenced = HashSet<String>()
        val encReferenced = HashSet<String>()

        for (row in rows) {
            if (row.formatVersion == BodyFormat.LEGACY_UTF8) {
                legacyReferenced.add(row.bodyFile)
            } else {
                encReferenced.add(row.bodyFile)
            }

            row.pendingSource?.let { legacyReferenced.add(it) }
            row.pendingDest?.let { encReferenced.add(it) }
        }

        val encFinals = encFiles.filter { !it.temp }.map { it.name }.toSet()
        val encTemps = encFiles.filter { it.temp }.map { it.name }.toSet()

        val legacyRowsToDelete = ArrayList<Long>()
        val abortMigrations = ArrayList<Long>()
        val deletePendingCreates = ArrayList<Long>()
        val needsKey = ArrayList<Long>()
        val findings = ArrayList<Finding>()

        for (row in rows.sortedBy { it.id }) {
            when (row.storageState) {
                StorageState.LEGACY_PLAINTEXT -> {
                    if (row.bodyFile !in legacyBodies) {
                        legacyRowsToDelete.add(row.id)
                    }
                }

                StorageState.ACTIVE -> {
                    if (row.bodyFile !in encFinals) {
                        findings.add(Finding(Finding.Kind.ACTIVE_MISSING_FILE, row.id, row.bodyFile))
                    } else {
                        val info = header(row.bodyFile, false)

                        if (info == null ||
                            info.clipId != row.id ||
                            info.fileIdHex != row.fileIdHex ||
                            !info.sizeConsistent
                        ) {
                            findings.add(Finding(Finding.Kind.ACTIVE_CORRUPT, row.id, row.bodyFile))
                        }
                    }
                }

                StorageState.PENDING -> {
                    val dest = row.pendingDest ?: row.bodyFile
                    val destPresent = dest in encFinals
                    val tempPresent = dest in encTemps
                    val old = now - row.createdAt >= graceMs

                    if (row.pendingKind == PendingKind.CREATE) {
                        if (!destPresent && !tempPresent) {
                            if (old) {
                                deletePendingCreates.add(row.id)
                            }
                        } else {
                            needsKey.add(row.id)
                        }
                    } else if (row.pendingKind == PendingKind.MIGRATE) {
                        val sourceName = row.pendingSource ?: row.bodyFile
                        val sourcePresent = sourceName in legacyBodies
                        if (!destPresent && !tempPresent) {
                            if (old && sourcePresent) {
                                // لا نرجع إلى LEGACY إلا إذا كان الملف الأصلي ما زال موجودًا.
                                abortMigrations.add(row.id)
                            } else if (!sourcePresent) {
                                // غياب المصدر يمنع التخمين أو إسقاط سجل قد يحمل آخر نسخة.
                                findings.add(Finding(Finding.Kind.PENDING_CORRUPT, row.id, sourceName))
                            }
                        } else {
                            needsKey.add(row.id)
                        }
                    } else {
                        findings.add(Finding(Finding.Kind.PENDING_CORRUPT, row.id, dest))
                    }
                }

                else -> findings.add(Finding(Finding.Kind.ACTIVE_CORRUPT, row.id, row.bodyFile))
            }
        }

        val legacyFilesToDelete = legacyFiles
            .filter { !it.temp && it.name !in legacyReferenced && now - it.lastModified >= graceMs }
            .map { it.name }

        val legacyTempsToDelete = legacyFiles
            .filter { it.temp && now - it.lastModified >= graceMs }
            .map { it.name }

        val encFilesToDelete = ArrayList<String>()
        val encTempsToDelete = ArrayList<String>()

        for (file in encFiles) {
            if (now - file.lastModified < graceMs) {
                continue
            }

            if (file.temp) {
                if (file.name !in encReferenced) {
                    encTempsToDelete.add(file.name)
                }
            } else if (file.name !in encReferenced) {
                if (header(file.name, false) != null) {
                    encFilesToDelete.add(file.name)
                } else {
                    findings.add(Finding(Finding.Kind.UNKNOWN_ENCRYPTED_FILE, null, file.name))
                }
            }
        }

        return Plan(
            legacyRowsToDelete,
            legacyFilesToDelete,
            legacyTempsToDelete,
            abortMigrations,
            deletePendingCreates,
            encFilesToDelete,
            encTempsToDelete,
            needsKey,
            findings
        )
    }
}
