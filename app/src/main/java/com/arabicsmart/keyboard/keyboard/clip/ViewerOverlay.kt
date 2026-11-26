package com.arabicsmart.keyboard.clip

/**
 * حالة واجهة الحافظة فوق لوحة المفاتيح، ومنطق الانتقال بينها (نقي، فيُختبر):
 *  - NORMAL: لوحة المفاتيح العادية.
 *  - LIST: قائمة الحافظة تستبدل منطقة المفاتيح (كما في 7.1).
 *  - VIEWER: العارض الكبير فوق لوحة المفاتيح، وتبقى لوحة المفاتيح ظاهرة أسفله.
 * لا علاقة لهذه الحالات بوضع ملء الشاشة الخاص بـInputMethodService (انظر ViewerOverlay).
 */
enum class ClipUiMode { NORMAL, LIST, VIEWER }

object ClipUiTransitions {

    /** زر «الحافظة» في الشريط: يفتح القائمة من الوضع العادي، ويغلق أي واجهة مفتوحة. */
    fun onClipboardButton(mode: ClipUiMode): ClipUiMode =
        if (mode == ClipUiMode.NORMAL) ClipUiMode.LIST else ClipUiMode.NORMAL

    /** «عرض» أو «متابعة العرض» من القائمة؛ لا يُفتح العارض من الوضع العادي مباشرة. */
    fun onOpenViewer(mode: ClipUiMode): ClipUiMode =
        if (mode == ClipUiMode.NORMAL) ClipUiMode.NORMAL else ClipUiMode.VIEWER

    /** «رجوع»: من العارض إلى القائمة، ومن القائمة إلى الوضع العادي. */
    fun onBack(mode: ClipUiMode): ClipUiMode = when (mode) {
        ClipUiMode.VIEWER -> ClipUiMode.LIST
        ClipUiMode.LIST -> ClipUiMode.NORMAL
        ClipUiMode.NORMAL -> ClipUiMode.NORMAL
    }

    /** بدء إدخال جديد أو تدمير الواجهة: تُغلق كل الواجهات ولا يبقى عارض قديم. */
    fun onInputRestart(@Suppress("UNUSED_PARAMETER") mode: ClipUiMode): ClipUiMode = ClipUiMode.NORMAL

    fun overlayVisible(mode: ClipUiMode): Boolean = mode == ClipUiMode.VIEWER

    /** تُخفى منطقة المفاتيح فقط عندما تستبدلها قائمة الحافظة؛ مع العارض تبقى ظاهرة. */
    fun keysHidden(mode: ClipUiMode): Boolean = mode == ClipUiMode.LIST
}

/**
 * هندسة العارض الكبير. يُبنى داخل نافذة الإدخال نفسها كأول عنصر في واجهة لوحة المفاتيح، فتكبر نافذة
 * الإدخال إلى أعلى بينما تبقى المفاتيح في الأسفل. لا يُستخدم وضع ملء الشاشة الرسمي
 * (onEvaluateFullscreenMode/ExtractEditText) لأنه يقرأ نص الحقل المضيف ويربط واجهة الاستخراج به.
 * ولا يُغيَّر حجم التطبيق المضيف: تُزاد insets المحتوى بمقدار ارتفاع العارض فتبقى حدود محتوى
 * التطبيق كما هي مع لوحة المفاتيح العادية.
 */
object ViewerOverlay {

    /** ارتفاع العارض = الشاشة − شريط الحالة − لوحة المفاتيح − هامش، بحد أدنى [minPx]. */
    fun overlayHeight(
        screenPx: Int,
        topInsetPx: Int,
        keyboardPx: Int,
        marginPx: Int,
        minPx: Int
    ): Int = maxOf(screenPx - topInsetPx - keyboardPx - marginPx, minPx)

    class ContentInsets(val contentTop: Int, val visibleTop: Int)

    /**
     * insets نافذة الإدخال مع العارض: كلتا القيمتين تزدادان بمقدار تمدد النافذة إلى أعلى
     * ([aboveKeyboardPx] = ارتفاع العارض)، فلا يتقلص التطبيق المضيف ولا يتحرك. بلا عارض
     * ([aboveKeyboardPx] = 0) تبقى القيم كما هي.
     */
    fun insets(baseContentTop: Int, baseVisibleTop: Int, aboveKeyboardPx: Int): ContentInsets =
        ContentInsets(baseContentTop + aboveKeyboardPx, baseVisibleTop + aboveKeyboardPx)
}
