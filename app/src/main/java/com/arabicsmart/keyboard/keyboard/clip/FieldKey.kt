package com.arabicsmart.keyboard.clip

/**
 * مفتاح قرائن حقل الإدخال من EditorInfo (بيانات وصفية فقط، لا محتوى حقل ولا نص مقطع).
 *
 * لا يُثبت هذا المفتاح أن الحقل هو نفسه: قد تستخدم التطبيقات fieldId ثابتًا أو صفرًا لحقول
 * متعددة، ولا يعيد currentInputConnection الكائن نفسه بعد العودة (يُنشأ اتصال جديد عند كل
 * ربط إدخال)، فلا يصلح دليلًا على الهوية. لذلك تُعامل المطابقة قرينة فقط وتُقابَل بسلوك آمن:
 * اقتراح استعادة يؤكده المستخدم، لا استعادة تلقائية.
 */
object FieldKey {

    private const val SEPARATOR = "\u001F"

    fun of(
        packageName: String?,
        fieldId: Int,
        fieldName: String?,
        inputType: Int,
        imeOptions: Int,
        actionId: Int
    ): String = listOf(
        packageName ?: "",
        fieldId.toString(),
        fieldName ?: "",
        inputType.toString(),
        imeOptions.toString(),
        actionId.toString()
    ).joinToString(SEPARATOR)
}
