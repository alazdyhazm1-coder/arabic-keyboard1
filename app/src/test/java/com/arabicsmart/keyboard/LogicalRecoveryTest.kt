package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.ime.LogicalRecovery
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LogicalRecoveryTest {

    @Test
    fun theFixedTextAloneReturnsTheOriginal() {
        assertEquals("abc", LogicalRecovery.recover("XYZ", "abc", "XYZ"))
    }

    @Test
    fun textAddedAfterOrBeforeIsKept() {
        assertEquals("abc def", LogicalRecovery.recover("XYZ def", "abc", "XYZ"))
        assertEquals("go abc", LogicalRecovery.recover("go XYZ", "abc", "XYZ"))
        assertEquals("go abc end", LogicalRecovery.recover("go XYZ end", "abc", "XYZ"))
    }

    @Test
    fun anEditInsideTheFixedTextIsRefused() {
        assertNull(LogicalRecovery.recover("XY", "abc", "XYZ"))
        assertNull(LogicalRecovery.recover("XYQZ", "abc", "XYZ"))
        assertNull(LogicalRecovery.recover("XYZ XYZ", "abc", "XYZ"))
    }

    @Test
    fun withoutHistoryNothingIsRecovered() {
        assertNull(LogicalRecovery.recover("x", null, null))
        assertNull(LogicalRecovery.recover("x", "a", ""))
    }
}
