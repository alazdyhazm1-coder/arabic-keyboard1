package com.arabicsmart.keyboard.clip

/** نصوص عارض النصوص الطويلة (نقية فتُختبر). */
object ViewerMessages {

    const val INDEXING = "جارٍ فهرسة المقطع…"
    const val LOADING = "جارٍ القراءة…"
    const val CLIP_MISSING = "تعذر فتح المقطع: لم يعد موجودًا."
    const val READ_FAILED = "تعذر قراءة نص المقطع."
    const val EMPTY_CLIP = "المقطع فارغ."
    const val SELECT_FIRST = "حدّد جزءًا من النص أولًا."
    const val COPY_FAILED = "تعذر النسخ إلى الحافظة."
    const val SHARE_FAILED = "تعذرت المشاركة: لم تُرسل أي بيانات."
    const val PREPARING_SHARE = "جارٍ تجهيز المشاركة…"
    const val SHARE_PROCEED = "متابعة"
    const val SHARE_CANCEL = "إلغاء"
    const val CHOOSER_TITLE = "مشاركة المقطع"
    const val RESTORE_MISMATCH = "تغيّر المقطع منذ آخر عرض، ففُتح من البداية."

    const val TOO_MANY_LINES =
        "عدد أسطر المقطع يتجاوز الحد المدعوم في هذه المرحلة (10,000 سطر)، فلا يُعرض."

    const val SHARE_WARNING =
        "سيُرسل نص هذا المقطع إلى تطبيق تختاره أنت. سيغادر المحتوى مساحة هذا التطبيق، " +
            "وقد يحتفظ التطبيق المستقبِل أو الجهة التي ترسل إليها بنسخة منه."

    const val EXCLUDED_NOTICE =
        "هذه الدفعة مجموعة محارف متصلة واحدة أكبر من 64 KiB، فلا تُعرض ولا تُشطر؛ " +
            "تظهر العلامة […] بدلها. النص الأصلي لم يتغيّر. لا يُنسخ الجزء المعروض، " +
            "و«نسخ الكل» يقرأ النص الأصلي كاملًا ضمن الحد."

    const val COPY_EXCLUDED =
        "لا يمكن نسخ هذه الدفعة: العلامة […] ليست النص الأصلي، لأن مجموعة محارف " +
            "كبيرة استُثنيت من العرض."

    private const val LIMIT_TEXT = "50,000 نقطة Unicode"

    fun copyAllTooLong(): String =
        "لا يمكن نسخ النص كاملًا: يتجاوز $LIMIT_TEXT (حد النسخ المباشر). " +
            "استخدم «مشاركة» لإرساله كملف."

    fun copyBatchTooLong(): String =
        "لا يمكن نسخ هذه الدفعة: تتجاوز $LIMIT_TEXT. انسخ جزءًا أصغر بالتحديد."

    fun copySelectionTooLong(): String =
        "لا يمكن نسخ التحديد: بعد توسيعه إلى حدود المحارف يتجاوز $LIMIT_TEXT. حدّد جزءًا أصغر."

    fun copied(what: String, codePoints: Int): String = "نُسخ $what ($codePoints نقطة Unicode)."

    /** تنبيه يصف الاختلاف الفعلي مع البيانات الوصفية (أسطر و/أو حجم)، أو null إن تطابقت. */
    fun metadataNotice(
        actualLines: Int,
        metaLines: Int,
        actualBytes: Long,
        metaBytes: Long
    ): String? {
        val linesDiffer = actualLines != metaLines
        val sizeDiffer = actualBytes != metaBytes

        val lines = "عدد الأسطر الفعلي ($actualLines) يختلف عن المسجّل ($metaLines)"
        val size = "حجم الملف الفعلي ($actualBytes بايت) يختلف عن المسجّل ($metaBytes بايت)"

        return when {
            linesDiffer && sizeDiffer -> "تنبيه: $lines، و$size؛ يُعرض الملف كما هو."
            linesDiffer -> "تنبيه: $lines؛ يُعرض الملف كما هو."
            sizeDiffer -> "تنبيه: $size؛ يُعرض الملف كما هو."
            else -> null
        }
    }

    const val RESUME_PROMPT =
        "كنت تعرض مقطعًا قبل المشاركة. لا يمكن التأكد أن هذا هو الحقل نفسه، لذلك لم يُفتح " +
            "العارض تلقائيًا. اضغط «متابعة العرض» إن أردت العودة إليه."

    fun invalidLine(lineCount: Int): String = "رقم سطر غير صالح (من 1 إلى $lineCount)."

    fun rangeLine(first: Int, last: Int, total: Int, startsMid: Boolean, endsMid: Boolean): String {
        val base = if (first == last) {
            "السطر $first من $total"
        } else {
            "الأسطر $first–$last من $total"
        }

        return if (startsMid || endsMid) "$base (جزء من سطر طويل)" else base
    }
}
