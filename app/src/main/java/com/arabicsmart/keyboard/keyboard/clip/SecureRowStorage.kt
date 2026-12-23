package com.arabicsmart.keyboard.clip

/** حقول ثنائية خاصة بالصف المشفر (لا تُحمَّل مع [ClipMeta] كي لا تدخل مقارنات data class). */
class SecureRow(val fileId: ByteArray?, val metaBlob: ByteArray?, val dekWrap: ByteArray?)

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

    /** LEGACY ← PENDING/ترحيل: يسجّل المصدر القديم والوجهة المقصودة ومعرّف الملف. المصدر يبقى معروضًا. */
    fun beginMigration(id: Long, fileId: ByteArray, srcName: String, destName: String): Boolean

    /** PENDING/ترحيل ← ACTIVE: body_file = الوجهة، التنسيق مشفر، الأعمدة الصريحة تُفرَّغ. */
    fun activateMigration(id: Long, metaBlob: ByteArray): Boolean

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
}
