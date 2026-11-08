package com.arabicsmart.keyboard.correction

import java.text.Normalizer

object ArabicNormalizer {
    private const val TATWEEL = 0x0640

    fun nfc(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFC)

    fun isDiacritic(codePoint: Int): Boolean =
        codePoint in 0x064B..0x065F || codePoint == 0x0670

    fun hasDiacritics(text: String): Boolean {
        val composed = nfc(text)
        var i = 0
        while (i < composed.length) {
            val cp = composed.codePointAt(i)
            if (isDiacritic(cp)) return true
            i += Character.charCount(cp)
        }
        return false
    }

    /**
     * مفتاح البحث في القاموس: يزيل التشكيل والتطويل فقط.
     * الهمزات والتاء المربوطة والألف المقصورة تبقى كما هي.
     * النص الأصلي لا يتغير أبدًا بهذه الدالة.
     */
    fun lookupKey(word: String): String {
        val composed = nfc(word)
        val builder = StringBuilder(composed.length)
        var i = 0
        while (i < composed.length) {
            val cp = composed.codePointAt(i)
            if (!isDiacritic(cp) && cp != TATWEEL) builder.appendCodePoint(cp)
            i += Character.charCount(cp)
        }
        return builder.toString()
    }
}
