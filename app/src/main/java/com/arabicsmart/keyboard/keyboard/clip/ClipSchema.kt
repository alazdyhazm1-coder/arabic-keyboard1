package com.arabicsmart.keyboard.clip

/**
 * نصوص SQL لمخطط قاعدة الحافظة (ثوابت نقية بلا اعتماد على Android كي يمكن فحصها على SQLite فعلية).
 *
 * الإصدار 1 = مخطط R11. الإصدار 2 (المرحلة 8.1) يضيف ثلاثة أعمدة بقيم افتراضية، فتبقى كل
 * بيانات R11 كما هي. لا تُحذف القاعدة ولا يُعاد إنشاؤها عند الترقية.
 */
object ClipSchema {
    const val VERSION_1 = 1
    const val VERSION_2 = 2
    const val CURRENT_VERSION = VERSION_2

    /** مخطط R11 الحرفي (الإصدار 1). يُستخدم في اختبارات الترقية لإنشاء قاعدة قديمة. */
    const val CREATE_TABLE_V1 =
        "CREATE TABLE clips (" +
            "id INTEGER PRIMARY KEY AUTOINCREMENT, " +
            "created_at INTEGER NOT NULL, " +
            "updated_at INTEGER NOT NULL, " +
            "pinned INTEGER NOT NULL DEFAULT 0, " +
            "pin_pos INTEGER NOT NULL DEFAULT 0, " +
            "line_count INTEGER NOT NULL, " +
            "char_count INTEGER NOT NULL, " +
            "byte_count INTEGER NOT NULL, " +
            "content_hash TEXT NOT NULL, " +
            "preview TEXT NOT NULL, " +
            "body_file TEXT NOT NULL)"

    const val CREATE_ORDER_INDEX =
        "CREATE INDEX idx_clips_order ON clips(pinned DESC, pin_pos, updated_at DESC)"

    const val CREATE_HASH_INDEX =
        "CREATE INDEX idx_clips_hash ON clips(content_hash)"

    /** أوامر الترقية من 1 إلى 2؛ تُنفذ كلها مع تحديث user_version داخل معاملة واحدة. */
    val UPGRADE_1_TO_2: List<String> = listOf(
        "ALTER TABLE clips ADD COLUMN last_action INTEGER NOT NULL DEFAULT 0",
        "ALTER TABLE clips ADD COLUMN last_action_at INTEGER NOT NULL DEFAULT 0",
        "ALTER TABLE clips ADD COLUMN preview_tail TEXT NULL"
    )

    /** إنشاء قاعدة جديدة مباشرة بمخطط الإصدار 2 (النتيجة مكافئة لـV1 + الترقية). */
    val CREATE_TABLE_CURRENT: String =
        CREATE_TABLE_V1.dropLast(1) +
            ", last_action INTEGER NOT NULL DEFAULT 0" +
            ", last_action_at INTEGER NOT NULL DEFAULT 0" +
            ", preview_tail TEXT NULL)"
}
