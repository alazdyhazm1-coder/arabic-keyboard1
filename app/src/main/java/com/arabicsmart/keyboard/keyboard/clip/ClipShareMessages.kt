package com.arabicsmart.keyboard.clip

/** رسائل تأكيد وتجهيز وتسليم المشاركة، مستقلة عن رسائل العارض المحذوف. */
object ClipShareMessages {
    const val CLIP_MISSING = "تعذر فتح المقطع: لم يعد موجودًا."
    const val SHARE_FAILED = "تعذرت المشاركة: لم تُرسل أي بيانات."
    const val PREPARING_SHARE = "جارٍ تجهيز المشاركة…"
    const val SHARE_PROCEED = "متابعة"
    const val SHARE_CANCEL = "إلغاء"
    const val CHOOSER_TITLE = "مشاركة المقطع"

    const val SHARE_WARNING =
        "ستُرسل نسخة نصية قابلة للقراءة من هذا المقطع إلى التطبيق الذي تختاره. " +
            "سيغادر المحتوى مساحة هذا التطبيق، ولا تمتد حماية الخزنة إلى النسخة بعد تسليمها؛ " +
            "وقد يحتفظ التطبيق المستقبِل أو الجهة التي ترسل إليها بنسخة منها."
}
