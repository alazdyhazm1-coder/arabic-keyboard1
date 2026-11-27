package com.arabicsmart.keyboard.clip

/** واجهة تخزين البيانات الوصفية (SQLite في الإنتاج، وتنفيذ في الذاكرة في الاختبارات). */
interface ClipStorage {
    fun count(): Int
    fun totalBytes(): Long
    fun all(): List<ClipMeta>
    fun get(id: Long): ClipMeta?
    fun findByHash(hash: String): ClipMeta?

    /** كل المقاطع بهذه التجزئة (التجزئة وحدها لا تثبت التطابق؛ يُتحقق من المحتوى الفعلي). */
    fun findAllByHash(hash: String): List<ClipMeta>
    fun insert(row: NewRow): Long
    fun touch(id: Long, now: Long)
    fun setPinned(id: Long, pinned: Boolean, pinPos: Int)
    fun setPinPositions(positions: List<Pair<Long, Int>>)
    fun delete(id: Long)

    /**
     * يستبدل محتوى مقطع قائم دون المساس بالمعرّف ولا تاريخ الإنشاء ولا تاريخ التحديث ولا
     * التثبيت ولا موضعه. يعيد false إن لم يوجد المقطع.
     */
    fun updateContent(id: Long, update: ContentUpdate): Boolean

    fun deleteAll()
    fun <T> inTransaction(block: () -> T): T
}

/** واجهة ملفات نصوص المقاطع (ملف UTF-8 لكل مقطع). */
interface ClipBodies {
    fun newFinalName(): String

    /** يكتب النص إلى ملف مؤقت ويضمن وصوله للقرص، ويعيد اسم الملف المؤقت. */
    fun writeTemp(text: String): String

    /** إعادة تسمية ذرية من المؤقت إلى الاسم النهائي. */
    fun commitTemp(tempName: String, finalName: String)

    fun deleteBody(name: String)
    fun deleteTemp(name: String)
    fun readText(name: String): String?

    /** null عند تعذر قراءة المجلد (فلا تُنفَّذ مصالحة على بيانات ناقصة). */
    fun listFiles(): List<ClipReconciler.FileInfo>?

    /** حجم المسودات والملفات المؤقتة (خارج الحصة). */
    fun extraBytes(): Long

    fun deleteAllFiles()

    /**
     * مصدر بايتات بقراءة نطاقية لجسم المقطع (7.2)، أو null إن لم يوجد. يغلقه المستدعي.
     * الافتراضي null كي لا تتأثر التنفيذات الوهمية في الاختبارات؛ [readText] لمسار اللصق كما هو.
     */
    fun openSource(name: String): ClipByteSource? = null
}
