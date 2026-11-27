package com.arabicsmart.keyboard.clip

/** حالة شاشة التعديل القابلة للاستعادة (ذاكرة فقط). النص الجاري تعديله هو ما في EditText. */
class EditSnapshot(
    val clipId: Long,
    val original: String,
    val current: String,
    val selStart: Int,
    val selEnd: Int,
    val firstTapDone: Boolean
)

/** رسائل شاشة التعديل وبطاقة العنصر (نقية). */
object ClipEditMessages {
    const val EMPTY_NOT_SAVED = "لا يمكن حفظ نص فارغ أو مسافات فقط."
    const val NOT_FOUND_ON_OPEN = "العنصر غير موجود أو تعذر فتحه."
    const val NOT_FOUND_ON_SAVE =
        "العنصر لم يعد موجودًا، فلم يُحفظ التعديل. نصك ما زال في الحقل."
    const val SAVE_FAILED = "تعذر الحفظ. نصك ما زال في الحقل، حاول مرة أخرى."
    const val DISCARD_TITLE = "تجاهل التعديلات؟"
    const val DISCARD = "تجاهل"
    const val KEEP_EDITING = "متابعة التعديل"
    const val SAVE = "حفظ"
    const val BACK = "→  رجوع"
    const val CARD_LOADING = "جارٍ التحميل…"
    const val CARD_DELETE_CONFIRM = "اضغط الحذف مرة أخرى للتأكيد."
    const val DRAFT_RESTORED = "استُعيدت مسودة تعديلك غير المحفوظة."
    const val DRAFT_STALE = "تجاهلتُ مسودة قديمة لأن العنصر تغيّر منذ كتابتها."
    const val MERGED =
        "النص مطابق لعنصر موجود، فدُمج معه ورُفع إلى مقدمة قائمته."
    const val SWITCH_TITLE = "تعديلات غير محفوظة"
    const val SWITCH_MESSAGE =
        "ستُحفظ تعديلاتك الحالية كمسودة تُستعاد عند فتح هذا العنصر مجددًا، ثم ننتقل إلى العنصر الذي اخترته."
    const val SWITCH_SAVE_DRAFT = "حفظ مسودة والانتقال"
    const val SWITCH_BLOCKED_SAVING = "جارٍ حفظ التعديل الحالي، حاول الانتقال بعد انتهائه."
    const val DRAFT_SAVE_FAILED = "تعذر حفظ المسودة، فبقيت في العنصر الحالي."
}

object ClipEditLogic {

    /** معرّف «لا عنصر»: قيمة Intent الافتراضية عند غياب المعرّف. */
    const val NO_ID = -1L

    enum class Validation { OK, BLANK }

    /** فارغ أو مسافات فقط ⇒ لا يُحفظ. لا يُعدَّل النص ولا يُقصّ (لا trim). */
    fun validate(text: String): Validation =
        if (text.isBlank()) Validation.BLANK else Validation.OK

    /** مقارنة نصية فعلية بلا trim: إضافة مسافة أو حذفها تُعدّ تغييرًا. */
    fun hasChanges(original: String, current: String): Boolean = original != current

    enum class BackAction { CLOSE, ASK_DISCARD }

    /** قرار الرجوع الموحد (زر الشريط وزر النظام والإيماءة). */
    fun onBack(original: String, current: String): BackAction =
        if (hasChanges(original, current)) BackAction.ASK_DISCARD else BackAction.CLOSE

    /**
     * مصدر بدء الشاشة: الحالة المحتفظ بها عبر تغيير الإعدادات، ثم حالة الحفظ، وإلا تحميل من
     * التخزين. إن وُجدت حالة لا يُعاد التحميل فوق النص الجاري تعديله أبدًا.
     */
    fun startSnapshot(retained: EditSnapshot?, fromBundle: EditSnapshot?): EditSnapshot? =
        retained ?: fromBundle

    enum class StartChoice { STORED, DRAFT, STALE_DRAFT }

    /**
     * اختيار بدء الشاشة عند وجود مسودة: لا تُستعاد إلا إن كان أصلها مطابقًا تمامًا للنص
     * المخزّن الآن؛ وإلا فالمسودة قديمة (تغيّر العنصر) وتُهمل بأمان. لا تُكتب المسودة فوق
     * المخزّن أبدًا (هي مجرد نص جارٍ في الحقل).
     */
    fun chooseStart(stored: String, draft: EditSnapshot?): StartChoice = when {
        draft == null -> StartChoice.STORED
        draft.original != stored -> StartChoice.STALE_DRAFT
        else -> StartChoice.DRAFT
    }

    /**
     * قرارات طلب فتح عنصر بينما الشاشة مفتوحة (Intent جديد يصل إلى نسخة قائمة):
     * IGNORE: معرّف غير صالح، تبقى الشاشة كما هي.
     * STAY_SAME: الطلب للعنصر الجاري نفسه، لا تغيير.
     * BLOCKED_SAVING: حفظ جارٍ، لا انتقال (لا تختلط نتيجته بعنصر آخر).
     * SWITCH_NOW: لا تعديلات غير محفوظة (أو لم يكتمل التحميل بعد)، فينتقل مباشرة بلا حوار.
     * ASK_CONFIRM: توجد تعديلات غير محفوظة، فلا ينتقل إلا بعد تأكيد المستخدم.
     */
    enum class SwitchDecision { IGNORE, STAY_SAME, BLOCKED_SAVING, SWITCH_NOW, ASK_CONFIRM }

    fun onOpenRequest(
        currentId: Long,
        requestedId: Long,
        loaded: Boolean,
        saving: Boolean,
        original: String,
        current: String
    ): SwitchDecision = when {
        requestedId == NO_ID -> SwitchDecision.IGNORE
        requestedId == currentId -> SwitchDecision.STAY_SAME
        saving -> SwitchDecision.BLOCKED_SAVING
        !loaded -> SwitchDecision.SWITCH_NOW
        hasChanges(original, current) -> SwitchDecision.ASK_CONFIRM
        else -> SwitchDecision.SWITCH_NOW
    }

    /** يقيّد موضع المؤشر/التحديد المحفوظ بطول النص الحالي. */
    fun clampSelection(start: Int, end: Int, length: Int): Pair<Int, Int> {
        val s = start.coerceIn(0, length)
        val e = end.coerceIn(0, length)

        return Pair(s, e)
    }
}

/**
 * ترميز حالة التعديل إلى أزواج بسيطة (تُكتب في Bundle). النصوص الكبيرة لا تدخل Bundle (حد
 * حجم المعاملة)، فتعتمد الاستعادة حينها على الحالة المحتفظ بها في الذاكرة عبر تدوير الشاشة فقط.
 */
object EditStateCodec {

    const val MAX_BUNDLE_CHARS = 200_000

    const val KEY_ID = "clip_edit_id"
    const val KEY_ORIGINAL = "clip_edit_original"
    const val KEY_CURRENT = "clip_edit_current"
    const val KEY_SEL_START = "clip_edit_sel_start"
    const val KEY_SEL_END = "clip_edit_sel_end"
    const val KEY_FIRST_TAP = "clip_edit_first_tap"

    fun fitsBundle(snapshot: EditSnapshot): Boolean =
        snapshot.original.length.toLong() + snapshot.current.length.toLong() <= MAX_BUNDLE_CHARS

    /** null إن كانت الحالة أكبر من أن تُحفظ في Bundle. */
    fun encode(snapshot: EditSnapshot): Map<String, Any>? {
        if (!fitsBundle(snapshot)) {
            return null
        }

        return mapOf(
            KEY_ID to snapshot.clipId,
            KEY_ORIGINAL to snapshot.original,
            KEY_CURRENT to snapshot.current,
            KEY_SEL_START to snapshot.selStart,
            KEY_SEL_END to snapshot.selEnd,
            KEY_FIRST_TAP to snapshot.firstTapDone
        )
    }

    /** null إن لم تكن حالة صالحة لهذا المقطع. */
    fun decode(get: (String) -> Any?, expectedId: Long): EditSnapshot? {
        val id = get(KEY_ID) as? Long ?: return null

        if (id != expectedId) {
            return null
        }

        val original = get(KEY_ORIGINAL) as? String ?: return null
        val current = get(KEY_CURRENT) as? String ?: return null
        val start = get(KEY_SEL_START) as? Int ?: return null
        val end = get(KEY_SEL_END) as? Int ?: return null
        val firstTap = get(KEY_FIRST_TAP) as? Boolean ?: false

        return EditSnapshot(id, original, current, start, end, firstTap)
    }
}
