package com.arabicsmart.keyboard.clip

import java.util.Locale

/** نصوص الحافظة الظاهرة للمستخدم (نقية فتُختبر). */
object ClipMessages {

    const val PASSWORD_BLOCKED = "الحافظة معطّلة في حقول كلمات المرور."
    const val CLIP_MISSING = "تعذر قراءة نص المقطع."
    const val EDIT_OPEN_FAILED = "تعذر فتح شاشة التعديل."
    const val NO_INPUT_CONNECTION = "تعذّر الإرسال: اتصال الإدخال غير متاح أو غير صالح."
    const val EMPTY_LIST = "لا توجد مقاطع محفوظة بعد."
    const val EMPTY_LIST_DISABLED = "لا توجد مقاطع. فعّل حفظ المقاطع من إعدادات التطبيق."
    const val SAVE_FAILED = "تعذر حفظ المقطع."
    const val PASTE_CANCELLED_FIELD_CHANGED = "لم يُلصق شيء: تغيّر الحقل قبل بدء اللصق."

    const val DISCLOSURE =
        "عند التفعيل تحفظ اللوحة على هذا الجهاز نصوص ما تنسخه (حتى 300 مقطع). " +
            "لا يُرسل شيء إلى أي خادم. علامة «حساس» التي تضعها بعض التطبيقات لا تغطي " +
            "كل النصوص الحساسة، فقد تُحفظ رموز تحقق أو أرقام حسابات نسختها. " +
            "لا تفعّل الالتقاط وأنت تنسخ أسرارًا. يمكنك الإيقاف المؤقت أو مسح كل شيء في أي وقت."

    fun mib(bytes: Long): String =
        String.format(Locale.US, "%.1f MiB", bytes / 1048576.0)

    fun sizeText(bytes: Long): String = when {
        bytes < 1024L -> "$bytes B"
        bytes < 1048576L -> String.format(Locale.US, "%.1f KiB", bytes / 1024.0)
        else -> mib(bytes)
    }

    fun countLine(count: Int, pinned: Int): String =
        "المقاطع: $count من ${ClipLimits.MAX_CLIPS} · مثبتة: $pinned"

    fun quotaLine(usedBytes: Long): String =
        "المساحة المحفوظة (ضمن الحصة): " + mib(usedBytes) + " من 100 MiB"

    fun extraLine(extraBytes: Long): String =
        "مساحة إضافية خارج الحصة (مسودات ومؤقتة): " + mib(extraBytes)

    /** الخزنة مهيأة ولا جلسة مفتوحة: لا كتابة ولا قراءة تحتاج المفاتيح، ولا بديل نصي. */
    const val VAULT_LOCKED = "الخزنة مقفلة: افتحها من «حماية الحافظة» في الإعدادات ثم أعد المحاولة."

    const val CLIP_LOCKED = "المقطع مقفل ويحتاج تصريح وصول."

    const val ACCESS_DENIED = "تعذر الوصول إلى المقطع."

    fun accessDenied(reason: ClipAccessDeniedException.Reason): String = when (reason) {
        ClipAccessDeniedException.Reason.NO_SESSION -> VAULT_LOCKED
        ClipAccessDeniedException.Reason.NO_GRANT, ClipAccessDeniedException.Reason.GRANT_EXPIRED -> CLIP_LOCKED
        ClipAccessDeniedException.Reason.NOT_ENCRYPTED,
        ClipAccessDeniedException.Reason.NOT_READY -> ACCESS_DENIED
    }

    fun rejected(violation: ClipLimits.Violation): String = when (violation) {
        ClipLimits.Violation.TOO_MANY_CLIPS ->
            "الحافظة ممتلئة (300 من 300). لا تُحفظ مقاطع جديدة حتى تحذف بعضها."

        ClipLimits.Violation.TOO_MANY_LINES ->
            "المقطع أطول من 10,000 سطر، فلم يُحفظ."

        ClipLimits.Violation.TOO_LONG ->
            "المقطع أكبر من مليون نقطة Unicode، فلم يُحفظ."

        ClipLimits.Violation.STORAGE_FULL ->
            "تجاوز سقف التخزين 100 MiB، فلم يُحفظ المقطع."
    }

    /** رفض اللصق قبل إرسال أي كتلة لأن مجموعة حروف واحدة أكبر من الحد الآمن. */
    fun clusterTooLarge(start: Int, length: Int): String =
        "لا يمكن لصق هذا المقطع: توجد مجموعة حروف متصلة واحدة ($length وحدة) " +
            "أكبر من الحد الآمن (${TextChunks.MAX_CHUNK} وحدة) عند الموضع $start. لم يُرسل شيء."

    /**
     * رسالة نتيجة الالتقاط، أو null إن لا رسالة. بلوغ الحد يُذكر مرة واحدة لكل جلسة،
     * وفشل الحفظ (ومنه نتيجة null من ClipManager.run) يُذكر دائمًا.
     */
    fun captureStatus(result: SaveResult?, shown: MutableSet<ClipLimits.Violation>): String? =
        when (result) {
            is SaveResult.Rejected ->
                if (shown.add(result.violation)) rejected(result.violation) else null

            is SaveResult.Denied -> accessDenied(result.reason)

            is SaveResult.Failed, null -> SAVE_FAILED

            else -> null
        }

    /**
     * تقرير اللصق. لا يصف العملية بالاكتمال إلا إذا أُرسلت كل الكتل،
     * و«أُرسلت» تعني قبول النظام للإدراج لا تأكد التطبيق المضيف من بقاء النص.
     */
    fun pasteReport(session: PasteSession): String = when (session.state) {
        PasteSession.State.COMPLETED ->
            "أُرسلت كل الكتل (${session.sent} من ${session.total}) إلى التطبيق."

        PasteSession.State.STOPPED_FIELD_CHANGED ->
            "توقف اللصق لتغيّر الحقل: أُرسلت ${session.sent} كتلة من ${session.total}."

        PasteSession.State.STOPPED_REJECTED ->
            "توقف اللصق لأن التطبيق رفض كتلة: أُرسلت ${session.sent} كتلة من ${session.total}."

        PasteSession.State.STOPPED_ERROR ->
            if (session.uncertainChunk) {
                "توقف اللصق بسبب خطأ: أُرسلت ${session.sent} كتلة من ${session.total} " +
                    "بتأكيد النظام، والكتلة التالية غير مؤكدة (قد تكون أُدرجت أو لم تُدرج)؛ " +
                    "راجع النص قبل المتابعة."
            } else {
                "توقف اللصق بسبب خطأ قبل إرسال الكتلة التالية: " +
                    "أُرسلت ${session.sent} كتلة من ${session.total}."
            }

        PasteSession.State.STOPPED_BY_USER ->
            "أوقفتَ اللصق: أُرسلت ${session.sent} كتلة من ${session.total}."

        PasteSession.State.RUNNING ->
            "جارٍ اللصق: أُرسلت ${session.sent} كتلة من ${session.total}."
    }
}
