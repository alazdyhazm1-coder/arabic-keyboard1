package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.clip.ViewerMessages
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ViewerMessagesTest {

    @Test
    fun shareWarningExplainsReadableCopyLeavingVaultProtectionAndRetention() {
        val w = ViewerMessages.SHARE_WARNING

        assertTrue(w.contains("نسخة نصية قابلة للقراءة"))
        assertTrue(w.contains("التطبيق الذي تختاره"))
        assertTrue(w.contains("سيغادر المحتوى مساحة هذا التطبيق"))
        assertTrue(w.contains("لا تمتد حماية الخزنة إلى النسخة بعد تسليمها"))
        assertTrue(w.contains("قد يحتفظ التطبيق المستقبِل أو الجهة التي ترسل إليها"))
    }

    @Test
    fun copyLimitMessagesNameTheLimitAndFileShareAlternative() {
        assertTrue(ViewerMessages.copyAllTooLong().contains("50,000"))
        assertTrue(ViewerMessages.copyAllTooLong().contains("مشاركة"))
        assertTrue(ViewerMessages.copyBatchTooLong().contains("50,000"))
        assertTrue(ViewerMessages.copySelectionTooLong().contains("50,000"))
    }

    @Test
    fun excludedClusterMessagesMentionTheMark() {
        assertTrue(ViewerMessages.EXCLUDED_NOTICE.contains("[\u2026]"))
        assertTrue(ViewerMessages.COPY_EXCLUDED.contains("[\u2026]"))
    }

    @Test
    fun rangeLineFormats() {
        assertEquals("الأسطر 1–40 من 120", ViewerMessages.rangeLine(1, 40, 120, false, false))
        assertEquals("السطر 5 من 9", ViewerMessages.rangeLine(5, 5, 9, false, false))
        assertTrue(ViewerMessages.rangeLine(5, 5, 9, true, false).contains("جزء من سطر طويل"))
        assertTrue(ViewerMessages.rangeLine(5, 6, 9, false, true).contains("جزء من سطر طويل"))
    }

    @Test
    fun metadataNoticeForLinesOnly() {
        val n = ViewerMessages.metadataNotice(10, 12, 500L, 500L)!!

        assertTrue(n.contains("عدد الأسطر الفعلي (10)"))
        assertTrue(n.contains("(12)"))
        assertTrue(!n.contains("حجم الملف"))
    }

    @Test
    fun metadataNoticeForSizeOnly() {
        val n = ViewerMessages.metadataNotice(10, 10, 600L, 500L)!!

        assertTrue(n.contains("حجم الملف الفعلي (600 بايت)"))
        assertTrue(n.contains("(500 بايت)"))
        assertTrue(!n.contains("عدد الأسطر"))
    }

    @Test
    fun metadataNoticeForBoth() {
        val n = ViewerMessages.metadataNotice(10, 12, 600L, 500L)!!

        assertTrue(n.contains("عدد الأسطر"))
        assertTrue(n.contains("حجم الملف"))
    }

    @Test
    fun metadataNoticeIsNullWhenConsistent() {
        assertEquals(null, ViewerMessages.metadataNotice(10, 10, 500L, 500L))
    }

    @Test
    fun lineLimitMessageMentionsTenThousand() {
        assertTrue(ViewerMessages.TOO_MANY_LINES.contains("10,000"))
    }
}
