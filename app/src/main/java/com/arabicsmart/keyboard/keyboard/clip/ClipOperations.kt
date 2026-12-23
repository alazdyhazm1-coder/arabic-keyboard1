package com.arabicsmart.keyboard.clip

import com.arabicsmart.keyboard.vault.VaultSession

/**
 * واجهة عمليات الحافظة الوحيدة المتاحة لمن هو خارج حزمة المستودعات (8.2-B2-2). تُنفَّذ على خيط الحافظة
 * الواحد فقط (ClipManager.run). لا أحد خارج [ClipOperationRouter] يستدعي ClipRepository ولا SecureClipRepository.
 *
 * عقد الرفض: القراءة والفتح والبيانات الوصفية لمقطع ACTIVE بلا جلسة (أو بلا تصريح) ترمي
 * [ClipAccessDeniedException]، لا تعيد null؛ فلا يُظنّ المقطع مفقودًا ولا تُحذف مسوداته بسبب «غيابه».
 * نتائج الحفظ والتعديل تحمل Denied صريحة. لا رجوع إلى plaintext في أي حال.
 */
interface ClipOperations : ClipMigrationOperations {

    /** لقطة العرض: LEGACY من أعمدته، وACTIVE من بياناتها الوصفية المشفرة بجلسة صالحة، وتُخفى بلا جلسة. */
    fun snapshot(): ClipSnapshot

    /** بيانات وصفية للعرض/الفتح؛ ترمي [ClipAccessDeniedException] لمقطع ACTIVE بلا جلسة؛ null إن لم يوجد/مخفي. */
    fun meta(id: Long): ClipMeta?

    fun readText(id: Long): String?

    /** مصدر بايتات الجسم (يغلقه المستدعي)؛ ACTIVE عبر المستودع المشفر حصريًا. */
    fun openBody(id: Long): ClipByteSource?

    fun saveCaptured(text: String): SaveResult

    fun saveFromEditor(text: String): SaveResult

    fun updateText(id: Long, text: String): UpdateResult

    /** قفل دائم لمقطع ACTIVE قائم بعد إثبات PIN؛ true عند اعتماد تبديل الصف. */
    fun lockClip(id: Long, pin: CharArray): Boolean =
        throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NOT_READY)

    fun unlockClip(id: Long, pin: CharArray): Boolean =
        throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NOT_READY)

    fun recordAction(id: Long, action: Int): Boolean

    fun setPinned(id: Long, pinned: Boolean): Boolean

    fun delete(id: Long)

    fun deleteManyIds(ids: Collection<Long>): List<Long>

    fun deleteManyReport(ids: Collection<Long>): DeleteReport

    fun deleteUnpinnedIds(): List<Long>

    fun deleteUnpinnedReport(): DeleteReport

    fun clearAll()

    /** معرّفات الصفوف الحالية (لتخطيط تنظيف المسودات اليتيمة). */
    fun rowIds(): Set<Long>

    /** مصالحة بدء التشغيل: مع جلسة صالحة إن وُجدت، وبدونها يبقى ما يحتاج مفتاحًا مؤجلًا دون حذف. */
    fun reconcile()

    fun backfillPreviewTails(): Int
}

/**
 * ما يحتاجه الموجّه من الخزنة: هل بدأ مسار التشفير (سجل الخزنة موجود)، وما الجلسة المفتوحة الآن. لا يُستعمل
 * مفتاح تفعيل PIN اليومي لتحديد وضع التخزين.
 */
interface ClipVaultGate {

    /** true ما دامت الخزنة قد هُيّئت، حتى لو لم تكن هناك جلسة أو طُلب إيقاف PIN اليومي لاحقًا. */
    fun encryptionStarted(): Boolean

    /** الجلسة المفتوحة فقط، وإلا null. */
    fun session(): VaultSession?

    /** إثبات PIN مؤقت عبر VaultManager؛ لا تنشئ Session ولا تعيد VMK. */
    fun <T> withVerifiedPinWrapKey(
        pin: CharArray,
        block: (vaultId: ByteArray, pinWrapKey: ByteArray) -> T
    ): T = throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NOT_READY)
}

/** يربط دورة حياة الخزنة بالحافظة: سحب التصاريح فور القفل وتحديث العرض عند تغير الحالة. */
internal class ClipVaultLifecycleBinding(
    private val registerLock: ((() -> Unit) -> Unit),
    private val registerState: ((() -> Unit) -> Unit),
    private val authority: ClipAccessAuthority,
    private val onVaultLocked: () -> Unit,
    private val onStateChanged: () -> Unit
) {

    fun attach() {
        registerLock {
            // سحب المفاتيح المؤقتة أولًا، ثم إبطال واجهات العرض والعمليات المعلقة.
            authority.revokeAll()
            onVaultLocked()
            // تحديث الحالة سيصل عبر registerState بعد اكتمال عملية VaultManager؛ لا نطلق طلب
            // مصالحة ثانياً من callback القفل نفسه.
        }
        registerState(onStateChanged)
    }
}
