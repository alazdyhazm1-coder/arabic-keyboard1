package com.arabicsmart.keyboard.clip

/** حقول ثنائية خاصة بالصف المشفر (لا تُحمَّل مع [ClipMeta] كي لا تدخل مقارنات data class). */
class SecureRow(val fileId: ByteArray?, val metaBlob: ByteArray?, val dekWrap: ByteArray?, val previewBlob: ByteArray? = null)

/**
 * عمليات مخطط الإصدار 3 فوق [ClipStorage]. كل عملية قصيرة (تُستدعى داخل معاملة قصيرة من المستدعي،
 * ولا تُترك معاملة مفتوحة أثناء كتابة الملفات أو التشفير). الانتقالات محمية بشرط الحالة في الاستعلام
 * (تعيد false إن لم تكن الحالة الحالية هي المتوقعة)، فلا ينتقل صف إلى حالة من حالة خاطئة.
 */
interface SecureRowStorage {

    /** كل الصفوف بما فيها PENDING/إنشاء المخفية (للمصالحة). */
    fun allIncludingHidden(): List<ClipMeta>

    fun getIncludingHidden(id: Long): ClipMeta?

    /** يحجز معرّف مقطع جديد بسجل PENDING/إنشاء مخفي بقيم محايدة في الأعمدة الصريحة. */
    fun reserveCreate(now: Long, fileId: ByteArray, destName: String, locked: Boolean): Long

    /** PENDING/إنشاء ← ACTIVE: يكتب البيانات الوصفية المشفرة (وغلاف DEK للمقفل). */
    fun activateCreate(id: Long, metaBlob: ByteArray, dekWrap: ByteArray?): Boolean

    /** اعتماد الإنشاء مع إسقاط المعاينة المشفر في المعاملة نفسها. */
    fun activateCreateWithPreview(id: Long, metaBlob: ByteArray, dekWrap: ByteArray?, previewBlob: ByteArray): Boolean =
        activateCreate(id, metaBlob, dekWrap)

    /** LEGACY ← PENDING/ترحيل: يسجّل المصدر القديم والوجهة المقصودة ومعرّف الملف. المصدر يبقى معروضًا. */
    fun beginMigration(id: Long, fileId: ByteArray, srcName: String, destName: String): Boolean

    /** PENDING/ترحيل ← ACTIVE: body_file = الوجهة، التنسيق مشفر، الأعمدة الصريحة تُفرَّغ. */
    fun activateMigration(id: Long, metaBlob: ByteArray): Boolean

    /** اعتماد الترحيل مع إسقاط المعاينة المشفر في المعاملة نفسها. */
    fun activateMigrationWithPreview(id: Long, metaBlob: ByteArray, previewBlob: ByteArray): Boolean =
        activateMigration(id, metaBlob)

    /** PENDING/ترحيل ← LEGACY (إجهاض آمن): الأعمدة الصريحة وbody_file القديم لم تُمس. */
    fun abortMigration(id: Long): Boolean

    /** يحذف صف PENDING/إنشاء فقط؛ لا يحذف أي حالة أخرى أبدًا. */
    fun deletePendingCreate(id: Long): Boolean

    fun readSecure(id: Long): SecureRow?

    /**
     * تعديل مقطع ACTIVE (8.2-B2-2): يستبدل ملفه ومعرّف ملفه وبياناته الوصفية المشفرة في عملية واحدة، بشرط أن
     * يكون الصف ACTIVE وأن يكون ملفه الحالي هو [expectedBodyFile] (فلا تُستبدل نسخة تغيّرت). لا يمس المعرّف ولا
     * created_at ولا updated_at ولا التثبيت ولا pin_pos ولا آخر إجراء ولا القفل. الافتراضي false (رفض مغلق)
     * كي لا تُعتبر تنفيذات قديمة داعمة له بالخطأ.
     */
    fun replaceActiveContent(
        id: Long,
        expectedBodyFile: String,
        newBodyFile: String,
        newFileId: ByteArray,
        metaBlob: ByteArray
    ): Boolean = false

    fun replaceActiveContentWithPreview(
        id: Long, expectedBodyFile: String, newBodyFile: String, newFileId: ByteArray,
        metaBlob: ByteArray, previewBlob: ByteArray
    ): Boolean = replaceActiveContent(id, expectedBodyFile, newBodyFile, newFileId, metaBlob)

    /** انتقال ACTIVE غير المقفل إلى ACTIVE مقفل بتبديل مشروط واحد. */
    fun replaceActiveContentAndLock(
        id: Long,
        expectedBodyFile: String,
        expectedFileId: ByteArray,
        newBodyFile: String,
        newFileId: ByteArray,
        metaBlob: ByteArray,
        dekWrap: ByteArray
    ): Boolean = false

    fun replaceActiveContentAndLockWithPreview(
        id: Long, expectedBodyFile: String, expectedFileId: ByteArray, newBodyFile: String,
        newFileId: ByteArray, metaBlob: ByteArray, dekWrap: ByteArray, previewBlob: ByteArray,
        actionAt: Long
    ): Boolean = replaceActiveContentAndLock(
        id, expectedBodyFile, expectedFileId, newBodyFile, newFileId, metaBlob, dekWrap
    )

    /** ACTIVE مقفل ← ACTIVE مفتوح: تبديل الجسم والبيانات وإسقاط المعاينة ومسح الغلاف ذريًا. */
    fun replaceActiveContentAndUnlock(
        id: Long, expectedBodyFile: String, expectedFileId: ByteArray, newBodyFile: String,
        newFileId: ByteArray, metaBlob: ByteArray, previewBlob: ByteArray, actionAt: Long
    ): Boolean = false

    /** ترقية إسقاط معاينة لصف v4 مفتوح دون الوصول إلى DEK. */
    fun updatePreviewBlob(id: Long, expectedFileId: ByteArray, previewBlob: ByteArray): Boolean = false
}
