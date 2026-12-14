package com.arabicsmart.keyboard.clip

/**
 * بوابة مستقلة تسمح لـClipManager بتقرير توقيت تنظيف ملفات المسودات القديمة
 * دون أي اعتماد مباشر على VaultManager.
 */
interface ClipDraftMaintenanceGate {
    /** true فقط إذا لم تُهيأ الخزنة أو اكتمل ترحيل جميع مصادر المسودات القديمة. */
    fun canCleanOrphanDrafts(): Boolean
}
