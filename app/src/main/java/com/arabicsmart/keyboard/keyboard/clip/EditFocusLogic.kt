package com.arabicsmart.keyboard.clip

/**
 * منطق نقي (بلا Android) لاستعادة تركيز حقل التحرير ولوحة المفاتيح بعد تدوير الشاشة.
 *
 * السبب الجذري الذي يعالجه (انظر تقرير الإصلاح): عند إعادة إنشاء الشاشة تُستعاد المواضع (النص
 * والمؤشر والتحديد) لكن لا يُستعاد «التركيز»؛ فالحقل بلا معرّف View فلا يحفظ النظام تركيزه، والجذر
 * هو من يأخذ التركيز الأولي عمدًا. والحقل غير المركّز لا يرسم المؤشر ولا التظليل ولا المقابض، ولا
 * يُبقي لوحة المفاتيح مفتوحة. هنا نحدد متى وماذا نستعيد، دون فرض أي ظهور للوحة لم يكن قبل التدوير.
 */
class FocusState(val hadFocus: Boolean, val imeShown: Boolean)

object EditFocusLogic {

    enum class Step { NONE, FOCUS_ONLY, FOCUS_AND_SHOW }

    /**
     * - لا تركيز قبل التدوير ⇒ لا شيء (يشمل فتح الشاشة أول مرة واستعادة المسودة: لا تركيز ولا لوحة).
     * - تركيز بلا لوحة ⇒ تركيز فقط (لوحة مخفية تبقى مخفية).
     * - تركيز مع لوحة ظاهرة ⇒ تركيز ثم إظهار اللوحة.
     * لوحة ظاهرة بلا تركيز لا تُظهر شيئًا (اللوحة تخدم حقلًا مركّزًا).
     */
    fun plan(hadFocus: Boolean, imeShown: Boolean): Step = when {
        !hadFocus -> Step.NONE
        imeShown -> Step.FOCUS_AND_SHOW
        else -> Step.FOCUS_ONLY
    }

    /** الشروط التي يجب أن تتحقق قبل طلب التركيز (وإلا أُجِّل الطلب ولم يُفقد). */
    fun ready(
        loaded: Boolean,
        enabled: Boolean,
        attached: Boolean,
        windowFocused: Boolean,
        hasLayout: Boolean
    ): Boolean = loaded && enabled && attached && windowFocused && hasLayout

    /** Android 10 (API 29): لا isVisible(ime)؛ اللوحة ظاهرة إن زاد الإطار السفلي على الثابت. */
    fun legacyImeVisible(systemBottom: Int, stableBottom: Int): Boolean = systemBottom > stableBottom
}

/** طلب استعادة معلّق: ما سيُطلب ونطاق التحديد المقصود (أو موضع المؤشر إن تساوى الطرفان). */
class FocusRestoreRequest(
    val step: EditFocusLogic.Step,
    val selStart: Int,
    val selEnd: Int
)

/**
 * يحمل طلب الاستعادة حتى تصير الواجهة جاهزة (نافذة مركّزة، تخطيط موجود، حقل مفعّل). لا يُفقد الطلب
 * إن لم تتحقق الجاهزية بعد؛ ويُستهلك مرة واحدة فقط فلا يتكرر التركيز ولا إظهار اللوحة.
 */
class FocusRestoreGate {

    private var request: FocusRestoreRequest? = null

    val isPending: Boolean get() = request != null

    fun arm(hadFocus: Boolean, imeShown: Boolean, selStart: Int, selEnd: Int) {
        val step = EditFocusLogic.plan(hadFocus, imeShown)

        request = if (step == EditFocusLogic.Step.NONE) {
            null
        } else {
            FocusRestoreRequest(step, selStart, selEnd)
        }
    }

    /** يعيد الطلب ويستهلكه إن كانت الواجهة جاهزة، وإلا null ويبقى الطلب معلّقًا. */
    fun takeIfReady(ready: Boolean): FocusRestoreRequest? {
        if (!ready) {
            return null
        }

        val taken = request
        request = null

        return taken
    }

    /**
     * الحالة التي تُحفظ إن أُعيد التدوير قبل أن يُنفَّذ الطلب المعلّق: نيّة المستخدم السابقة لا
     * الحالة الراهنة (الحقل لم يُركَّز بعد، فلا يُفقد قصده بتدوير ثانٍ سريع).
     */
    fun effective(actualHadFocus: Boolean, actualImeShown: Boolean): FocusState {
        val pending = request ?: return FocusState(actualHadFocus, actualImeShown)

        return FocusState(
            hadFocus = true,
            imeShown = pending.step == EditFocusLogic.Step.FOCUS_AND_SHOW
        )
    }
}

/**
 * يتتبع ظهور لوحة المفاتيح من إطارات النافذة. يُجمَّد عند فقد تركيز النافذة أو إيقاف الشاشة، لأن
 * النظام يخفي اللوحة عند التدوير كنتيجة لفقد التركيز، فلا يجوز أن تُحسب تلك الإخفاءات «اختيار
 * المستخدم». يُرفع التجميد عند عودة تركيز النافذة.
 */
class ImeVisibilityTracker {

    var visible: Boolean = false
        private set

    private var frozen = false

    fun onInsets(imeVisible: Boolean) {
        if (!frozen) {
            visible = imeVisible
        }
    }

    fun freeze() {
        frozen = true
    }

    fun unfreeze() {
        frozen = false
    }
}
