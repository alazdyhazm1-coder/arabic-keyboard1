package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.clip.ClipShareMessages
import org.junit.Assert.assertTrue
import org.junit.Test

class ClipShareMessagesTest {
    @Test
    fun shareWarningKeepsItsSecurityDisclosureAndRecipientRetentionWarning() {
        val warning = ClipShareMessages.SHARE_WARNING
        assertTrue(warning.contains("نسخة نصية قابلة للقراءة"))
        assertTrue(warning.contains("سيغادر المحتوى مساحة هذا التطبيق"))
        assertTrue(warning.contains("لا تمتد حماية الخزنة"))
        assertTrue(warning.contains("قد يحتفظ التطبيق المستقبِل"))
    }

    @Test
    fun shareFlowMessagesRemainAvailableOutsideViewerMessages() {
        assertTrue(ClipShareMessages.PREPARING_SHARE.isNotBlank())
        assertTrue(ClipShareMessages.SHARE_FAILED.isNotBlank())
        assertTrue(ClipShareMessages.CLIP_MISSING.isNotBlank())
        assertTrue(ClipShareMessages.CHOOSER_TITLE.isNotBlank())
        assertTrue(ClipShareMessages.SHARE_PROCEED.isNotBlank())
        assertTrue(ClipShareMessages.SHARE_CANCEL.isNotBlank())
    }
}
