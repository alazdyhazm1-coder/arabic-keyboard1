package com.arabicsmart.keyboard.clip

/**
 * نصوص SQL لمخطط قاعدة الحافظة (ثوابت نقية بلا اعتماد على Android كي يمكن فحصها على SQLite فعلية).
 *
 * الإصدار 1 = مخطط R11. الإصدار 2 (المرحلة 8.1) يضيف ثلاثة أعمدة بقيم افتراضية، فتبقى كل
 * بيانات R11 كما هي. الإصدار 3 (المرحلة 8.2-B1) يضيف أعمدة حالة التخزين والتنسيق المشفر والبيانات
 * الوصفية المشفرة والقفل الفردي والعمليات المعلقة، كلها بقيم افتراضية تعني «قديم صريح» فتبقى كل بيانات
 * الإصدار 2 كما هي. لا تُحذف القاعدة ولا أي عمود ولا يُعاد إنشاؤها عند الترقية.
 */
object ClipSchema {
    const val VERSION_1 = 1
    const val VERSION_2 = 2
    const val VERSION_3 = 3
    const val CURRENT_VERSION = VERSION_3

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

    /** مخطط الإصدار 2 الحرفي (يُستخدم في اختبارات الترقية لإنشاء قاعدة 8.1). */
    val CREATE_TABLE_V2: String =
        CREATE_TABLE_V1.dropLast(1) +
            ", last_action INTEGER NOT NULL DEFAULT 0" +
            ", last_action_at INTEGER NOT NULL DEFAULT 0" +
            ", preview_tail TEXT NULL)"

    /**
     * أعمدة الإصدار 3. قيم الحالات ثابتة ولا يتغير معناها مستقبلًا (انظر [StorageState] و[PendingKind]
     * و[BodyFormat]). كل الأعمدة الجديدة افتراضيها «قديم صريح» (0/NULL).
     *  - storage_state: 0 LEGACY_PLAINTEXT، 1 PENDING، 2 ACTIVE.
     *  - pending_kind: 0 لا شيء، 1 إنشاء مقطع جديد، 2 ترحيل مقطع قديم.
     *  - format_version: 0 نص UTF-8 صريح، 1 صيغة A1 المشفرة.
     *  - file_id: معرّف الملف المشفر (16 بايتًا) المحجوز مسبقًا.
     *  - meta_blob: البيانات الوصفية الحساسة مشفرة (AES-256-GCM).
     *  - locked: 1 = مقطع مقفل فرديًا (مفتاحه DEK لا VMK).
     *  - dek_wrap: غلاف DEK للمقطع المقفل.
     *  - pending_src / pending_dest: مصدر الترحيل القديم والوجهة المشفرة المقصودة (لاستعادة الانقطاع).
     */
    val UPGRADE_2_TO_3: List<String> = listOf(
        "ALTER TABLE clips ADD COLUMN storage_state INTEGER NOT NULL DEFAULT 0",
        "ALTER TABLE clips ADD COLUMN pending_kind INTEGER NOT NULL DEFAULT 0",
        "ALTER TABLE clips ADD COLUMN format_version INTEGER NOT NULL DEFAULT 0",
        "ALTER TABLE clips ADD COLUMN file_id BLOB NULL",
        "ALTER TABLE clips ADD COLUMN meta_blob BLOB NULL",
        "ALTER TABLE clips ADD COLUMN locked INTEGER NOT NULL DEFAULT 0",
        "ALTER TABLE clips ADD COLUMN dek_wrap BLOB NULL",
        "ALTER TABLE clips ADD COLUMN pending_src TEXT NULL",
        "ALTER TABLE clips ADD COLUMN pending_dest TEXT NULL",
        "CREATE INDEX idx_clips_state ON clips(storage_state)"
    )

    /** إنشاء قاعدة جديدة مباشرة بمخطط الإصدار 3 (النتيجة مكافئة لـV2 + الترقية). */
    val CREATE_TABLE_CURRENT: String =
        CREATE_TABLE_V2.dropLast(1) +
            ", storage_state INTEGER NOT NULL DEFAULT 0" +
            ", pending_kind INTEGER NOT NULL DEFAULT 0" +
            ", format_version INTEGER NOT NULL DEFAULT 0" +
            ", file_id BLOB NULL" +
            ", meta_blob BLOB NULL" +
            ", locked INTEGER NOT NULL DEFAULT 0" +
            ", dek_wrap BLOB NULL" +
            ", pending_src TEXT NULL" +
            ", pending_dest TEXT NULL)"

    const val CREATE_STATE_INDEX = "CREATE INDEX idx_clips_state ON clips(storage_state)"
}
