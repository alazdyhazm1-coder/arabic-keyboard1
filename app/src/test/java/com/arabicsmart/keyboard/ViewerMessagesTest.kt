package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.clip.ViewerMessages
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ViewerMessagesTest {

    @Test
    fun shareWarningStatesLeavingTheAppAndRetention() {
        val w = ViewerMessages.SHARE_WARNING

        assertTrue(w.contains("تطبيق تختاره"))
        assertTrue(w.contains("يغادر"))
        assertTrue(w.contains("يحتفظ"))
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
    fun lineLimitMessageMentionsTenThousand() {
        assertTrue(ViewerMessages.TOO_MANY_LINES.contains("10,000"))
    }
}
