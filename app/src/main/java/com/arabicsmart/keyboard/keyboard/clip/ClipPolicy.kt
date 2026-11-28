package com.arabicsmart.keyboard.clip

/** سياسة الالتقاط: متى يُتجاهل ما في حافظة النظام (منطق نقي). */
object ClipPolicy {

    enum class Skip {
        DISABLED,
        PAUSED,
        PASSWORD_FIELD,
        SENSITIVE,
        OWN_CLIP,
        NOT_TEXT,
        EMPTY
    }

    /**
     * هل يُسجَّل طابع المقطع كمعالَج؟ فقط عند نتيجة نهائية معروفة (حُفظ أو تكرر أو رُفض بحد).
     * فشل الحفظ أو غياب النتيجة (null) لا يُسجَّل، فيمكن إعادة المحاولة للمقطع نفسه.
     */
    /**
     * هل غيّرت نتيجة الحفظ ما تعرضه القائمة؟ Saved: عنصر جديد. Duplicate: قد يتغير ترتيب العنصر غير
     * المثبت. Rejected وFailed وغياب النتيجة: لا تغيير، فلا إشعار.
     */
    fun changesList(result: SaveResult?): Boolean = when (result) {
        is SaveResult.Saved, is SaveResult.Duplicate -> true
        else -> false
    }

    fun recordsTimestamp(result: SaveResult?): Boolean = when (result) {
        is SaveResult.Saved, is SaveResult.Duplicate, is SaveResult.Rejected -> true
        else -> false
    }

    /** يعيد سبب التجاهل، أو null إن كان المقطع يُقبل للحفظ (قبل فحص الحدود). */
    fun decide(
        enabled: Boolean,
        paused: Boolean,
        passwordField: Boolean,
        sensitive: Boolean,
        own: Boolean,
        text: CharSequence?
    ): Skip? {
        if (!enabled) return Skip.DISABLED
        if (paused) return Skip.PAUSED
        if (passwordField) return Skip.PASSWORD_FIELD
        if (sensitive) return Skip.SENSITIVE
        if (own) return Skip.OWN_CLIP
        if (text == null) return Skip.NOT_TEXT
        if (text.isBlank()) return Skip.EMPTY

        return null
    }
}
