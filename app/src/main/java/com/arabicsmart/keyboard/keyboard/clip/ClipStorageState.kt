package com.arabicsmart.keyboard.clip

/**
 * قيم حالات التخزين المخزَّنة في SQLite (المخطط 3). لا يتغير معنى أي قيمة مستقبلًا ولا تُعاد
 * استعمال قيمة محذوفة.
 */
object StorageState {
    /** بيانات قديمة صالحة بالنظام السابق: جسم UTF-8 صريح، وبيانات وصفية صريحة في أعمدة الصف. */
    const val LEGACY_PLAINTEXT = 0

    /** عملية إنشاء أو ترحيل بدأت ولم تكتمل (انظر [PendingKind]). */
    const val PENDING = 1

    /** ملف مشفر صالح أُنشئ وتُحقق منه واعتُمد؛ البيانات الوصفية مشفرة في meta_blob. */
    const val ACTIVE = 2
}

/** نوع العملية المعلقة؛ يحدد معاملة المصالحة للسجل (إنشاء جديد ≠ ترحيل قديم). */
object PendingKind {
    const val NONE = 0

    /** مقطع جديد: لا مصدر قديم؛ يُخفى السجل حتى يصير ACTIVE. */
    const val CREATE = 1

    /** ترحيل مقطع قديم: المصدر الصريح باقٍ ومعروض حتى يُعتمد المشفر. */
    const val MIGRATE = 2
}

/** تنسيق الجسم المسجَّل؛ القارئ يختار الصيغة من هذه القيمة لا بالتخمين. */
object BodyFormat {
    const val LEGACY_UTF8 = 0

    /** صيغة A1: كتل 16 KiB، AES-256-GCM، مفتاح بيانات لكل ملف. */
    const val ENCRYPTED_V1 = 1
}
