package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.clip.ClipLimits
import com.arabicsmart.keyboard.clip.ClipLimits.TextStats
import com.arabicsmart.keyboard.clip.ClipLimits.Violation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ClipLimitsTest {

    @Test
    fun exactlyTenThousandLinesIsAccepted() {
        val text = "x\n".repeat(9_999) + "x"
        val stats = ClipLimits.statsOf(text)

        assertEquals(10_000, stats.lines)
        assertNull(ClipLimits.checkPerClip(stats))
    }

    @Test
    fun tenThousandAndOneLinesIsRejected() {
        val stats = ClipLimits.statsOf("\n".repeat(10_000))

        assertEquals(10_001, stats.lines)
        assertEquals(Violation.TOO_MANY_LINES, ClipLimits.checkPerClip(stats))
    }

    @Test
    fun codePointLimitIsInclusive() {
        assertNull(ClipLimits.checkPerClip(TextStats(1, 1_000_000, 1)))
        assertEquals(
            Violation.TOO_LONG,
            ClipLimits.checkPerClip(TextStats(1, 1_000_001, 1))
        )
    }

    @Test
    fun lineLimitIsCheckedBeforeLength() {
        assertEquals(
            Violation.TOO_MANY_LINES,
            ClipLimits.checkPerClip(TextStats(10_001, 2_000_000, 1))
        )
    }

    @Test
    fun clipCountLimitAppliesToNewClipsOnly() {
        val stats = TextStats(1, 1, 1)

        assertEquals(
            Violation.TOO_MANY_CLIPS,
            ClipLimits.checkCapacity(stats, 300, 0L, true)
        )
        assertNull(ClipLimits.checkCapacity(stats, 299, 0L, true))
        assertNull(ClipLimits.checkCapacity(stats, 300, 0L, false))
    }

    @Test
    fun totalStorageCapIsEnforced() {
        val used = ClipLimits.MAX_TOTAL_BYTES - 10

        assertEquals(
            Violation.STORAGE_FULL,
            ClipLimits.checkCapacity(TextStats(1, 1, 11), 1, used, true)
        )
        assertNull(ClipLimits.checkCapacity(TextStats(1, 1, 10), 1, used, true))
    }

    @Test
    fun replacingFreesTheReplacedBytes() {
        val used = ClipLimits.MAX_TOTAL_BYTES

        assertEquals(
            Violation.STORAGE_FULL,
            ClipLimits.checkCapacity(TextStats(1, 1, 50), 1, used, false)
        )
        assertNull(ClipLimits.checkCapacity(TextStats(1, 1, 50), 1, used, false, 100L))
    }

    @Test
    fun totalCapIsOneHundredMiB() {
        assertEquals(104_857_600L, ClipLimits.MAX_TOTAL_BYTES)
    }
}
