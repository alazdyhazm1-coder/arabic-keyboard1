package com.arabicsmart.keyboard.clip

/**
 * آلة حالة المشاركة (نقية، بلا Android): تحدد متى تكون شاشة التأكيد الحاجبة ظاهرة ومتى يُسمح بالتجهيز
 * والإطلاق والعودة. كل مرحلة لها رمز؛ أي نتيجة قادمة برمز قديم (بعد إلغاء أو إغلاق) تُرفض.
 *
 * IDLE: لا مشاركة، الواجهة الأصلية ظاهرة.
 * CONFIRMING: شاشة التأكيد ظاهرة (لم يُرسل شيء ولم يبدأ تجهيز).
 * PREPARING: بعد «متابعة»؛ الشاشة الحاجبة باقية أثناء التجهيز.
 * LAUNCHED: أُطلقت نافذة اختيار التطبيق؛ الشاشة الحاجبة باقية حتى العودة.
 */
class ShareFlow {

    enum class Phase { IDLE, CONFIRMING, PREPARING, LAUNCHED }

    var phase: Phase = Phase.IDLE
        private set

    private var seq = 0

    /** هل الشاشة الحاجبة يجب أن تبقى ظاهرة (لا تظهر الواجهة القديمة أبدًا ما دامت true)؟ */
    val coversKeyboard: Boolean
        get() = phase != Phase.IDLE

    /** يبدأ طلب مشاركة؛ false إن كانت هناك مشاركة قائمة (فلا تكرار). */
    fun begin(): Boolean {
        if (phase != Phase.IDLE) {
            return false
        }

        phase = Phase.CONFIRMING
        seq += 1
        return true
    }

    /** «إلغاء»: يعيد الواجهة السابقة دون إرسال شيء. false إن لم يكن في مرحلة التأكيد. */
    fun cancel(): Boolean {
        if (phase != Phase.CONFIRMING) {
            return false
        }

        phase = Phase.IDLE
        seq += 1
        return true
    }

    /** «متابعة»: يعيد رمز العملية، أو [NONE] إن كان القرار مكررًا أو متأخرًا. */
    fun proceed(): Int {
        if (phase != Phase.CONFIRMING) {
            return NONE
        }

        phase = Phase.PREPARING
        seq += 1
        return seq
    }

    /** هل نتيجة التجهيز ما زالت صالحة للإطلاق؟ */
    fun readyToLaunch(ticket: Int): Boolean = ticket == seq && phase == Phase.PREPARING

    /** يُستدعى قبل بدء نافذة اختيار التطبيق مباشرة؛ مرة واحدة فقط لكل عملية. */
    fun launched(ticket: Int): Boolean {
        if (!readyToLaunch(ticket)) {
            return false
        }

        phase = Phase.LAUNCHED
        return true
    }

    /** فشل التجهيز أو الإطلاق: تُزال الشاشة الحاجبة وتعود الواجهة السابقة. false إن كانت العملية قديمة. */
    fun failed(ticket: Int): Boolean {
        if (ticket != seq || (phase != Phase.PREPARING && phase != Phase.LAUNCHED)) {
            return false
        }

        phase = Phase.IDLE
        seq += 1
        return true
    }

    /** العودة من نافذة المشاركة: مرة واحدة فقط، وفقط بعد إطلاق فعلي. */
    fun returned(): Boolean {
        if (phase != Phase.LAUNCHED) {
            return false
        }

        phase = Phase.IDLE
        seq += 1
        return true
    }

    /** إغلاق كل شيء (جلسة إدخال جديدة أو تنظيف اللوحات): يُبطل أي نتيجة قادمة. */
    fun reset() {
        phase = Phase.IDLE
        seq += 1
    }

    companion object {
        const val NONE = -1
    }
}
