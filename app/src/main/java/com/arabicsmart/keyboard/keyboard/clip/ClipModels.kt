package com.arabicsmart.keyboard.clip

/** بيانات وصفية لمقطع محفوظ؛ نص المقطع نفسه في ملف مستقل ولا يُحمَّل مع القائمة. */
data class ClipMeta(
    val id: Long,
    val createdAt: Long,
    val updatedAt: Long,
    val pinned: Boolean,
    val pinPos: Int,
    val lineCount: Int,
    val charCount: Int,
    val byteCount: Long,
    val preview: String,
    val bodyFile: String,
    /** آخر إجراء ناجح (ClipAction)؛ 0 = لا شيء. أُضيف في المخطط 2. */
    val lastAction: Int = ClipAction.NONE,
    /** ختم آخر إجراء؛ يحدد الحداثة والترتيب. 0 = لم يُسجَّل إجراء منذ 8.1. */
    val lastActionAt: Long = 0L,
    /** ذيل النص للمعاينة فقط؛ null = لم يكتمل الملء الخلفي، "" = لا ذيل مطلوب. */
    val previewTail: String? = null,
    /** حالة التخزين ([StorageState])؛ الافتراضي قديم صريح. أُضيفت في المخطط 3. */
    val storageState: Int = StorageState.LEGACY_PLAINTEXT,
    /** نوع العملية المعلقة ([PendingKind]) عند PENDING. */
    val pendingKind: Int = PendingKind.NONE,
    /** تنسيق الجسم ([BodyFormat]). */
    val formatVersion: Int = BodyFormat.LEGACY_UTF8,
    /** معرّف الملف المشفر (16 بايتًا) بصيغة hex، أو null. */
    val fileIdHex: String? = null,
    /** مقطع مقفل فرديًا (محتواه ومعاينته لا يُفكّان بـVMK وحده). */
    val locked: Boolean = false,
    /** مصدر الترحيل القديم لعملية ترحيل معلقة. */
    val pendingSource: String? = null,
    /** الوجهة المشفرة المقصودة لعملية معلقة. */
    val pendingDest: String? = null,
    /**
     * موعد انتهاء منحة الوصول الفردية وفق SystemClock.elapsedRealtime.
     * إسقاط مؤقت للواجهة فقط؛ لا يدخل في مخطط SQLite ولا البيانات الوصفية المحفوظة.
     */
    val temporaryAccessExpiresAtElapsedRealtime: Long? = null
) {
    /** منحة حية للمقطع نفسه؛ تقارن بساعة السلطة ولا تُجدد عبر القراءة. */
    fun hasTemporaryAccessAt(nowElapsedRealtime: Long): Boolean =
        locked && temporaryAccessExpiresAtElapsedRealtime?.let { nowElapsedRealtime < it } == true

    /** حالة الحماية الفعلية لهذا السجل في لحظة العرض. */
    fun isAccessProtectedAt(nowElapsedRealtime: Long): Boolean =
        locked && !hasTemporaryAccessAt(nowElapsedRealtime)
}

/** أنواع آخر إجراء (قيم مخزّنة في العمود last_action؛ لا تُغيَّر أرقامها). */
object ClipAction {
    const val NONE = 0
    const val COPY = 1
    const val PASTE = 2
    const val EDIT = 3
    const val SHARE = 4

    /**
     * علامة «التثبيت» (قرار 8.1-ب): تُنقل إلى المقطع الذي وقع عليه آخر تثبيت أو إلغاء تثبيت، وتُزال من
     * السابق؛ فلا توجد إلا علامة واحدة من هذه العائلة في الحافظة.
     */
    const val PIN = 5

    /** إلغاء تثبيت مقطع هو في سطر الحداثة: يبقى في السطر ويحمل دبوسًا مشطوبًا. */
    const val UNPIN_RECENT = 6

    /** إلغاء تثبيت مقطع أقدم: أول موضع بعد المثبتات ودبوس مشطوب، ولا يدخل سطر الحداثة. */
    const val UNPIN_OLD = 7

    /** الأنواع التي يسجلها النسخ/اللصق/التعديل/المشاركة عبر ClipRepository.recordAction. */
    fun isValid(action: Int): Boolean = action in COPY..SHARE

    fun isPinFamily(action: Int): Boolean = action == PIN || action == UNPIN_RECENT || action == UNPIN_OLD

    /** هل يصلح هذا النوع لأن يكون صاحب سطر الحداثة؟ (إلغاء تثبيت مقطع أقدم لا يصلح.) */
    fun isRecencyEligible(action: Int): Boolean =
        action == COPY || action == PASTE || action == EDIT || action == SHARE ||
            action == PIN || action == UNPIN_RECENT
}

/** صف جديد يُدرج في القاعدة بعد وجود ملف نصه النهائي. */
data class NewRow(
    val createdAt: Long,
    val updatedAt: Long,
    val lineCount: Int,
    val charCount: Int,
    val byteCount: Long,
    val hash: String,
    val preview: String,
    val bodyFile: String,
    val previewTail: String? = null
)

/**
 * تحديث محتوى مقطع قائم (تعديل النص): كل الأعمدة المرتبطة بالنص فقط. لا تتضمن المعرّف ولا
 * تاريخ الإنشاء ولا تاريخ التحديث (مفتاح الترتيب) ولا التثبيت ولا موضع التثبيت.
 */
data class ContentUpdate(
    val lineCount: Int,
    val charCount: Int,
    val byteCount: Long,
    val hash: String,
    val preview: String,
    val bodyFile: String,
    val previewTail: String? = null
)

sealed class UpdateResult {
    data class Updated(val id: Long) : UpdateResult()

    /**
     * النص الجديد يطابق مقطعًا آخر موجودًا: حُذف المقطع الجاري تعديله ورُفع الموجود
     * ([existingId]) إلى مقدمة قائمته مع بقاء هويته وتثبيته وبياناته.
     */
    data class MergedInto(val existingId: Long) : UpdateResult()
    object NotFound : UpdateResult()
    data class Rejected(val violation: ClipLimits.Violation) : UpdateResult()

    /** رُفض الوصول (خزنة مقفلة/لا جلسة/لا تصريح): لم يُكتب شيء ولم يُحذف مصدر سليم (8.2-B2-2). */
    data class Denied(val reason: ClipAccessDeniedException.Reason) : UpdateResult()
    object Failed : UpdateResult()
}

sealed class SaveResult {
    data class Saved(val id: Long) : SaveResult()
    data class Duplicate(val id: Long) : SaveResult()
    data class Rejected(val violation: ClipLimits.Violation) : SaveResult()

    /** رُفض الوصول (الخزنة مهيأة ولا جلسة صالحة): لا كتابة نصية بديلة (8.2-B2-2). */
    data class Denied(val reason: ClipAccessDeniedException.Reason) : SaveResult()
    object Failed : SaveResult()
}

/** لقطة لما تعرضه لوحة الحافظة: المقاطع مرتبة والمساحتان (ضمن الحصة وخارجها) منفصلتان. */
data class ClipSnapshot(
    val items: List<ClipMeta>,
    val pinnedCount: Int,
    val usedBytes: Long,
    val extraBytes: Long,
    /** معرّف مقطع سطر الحداثة (items[0] إن وُجد)، أو null. */
    val recentId: Long? = null
)
