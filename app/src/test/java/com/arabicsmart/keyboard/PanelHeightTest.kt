package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.keyboard.PanelHeight
import org.junit.Assert.assertEquals
import org.junit.Test

class PanelHeightTest {

    @Test
    fun measuredKeysHeightIsUsedAsIs() {
        assertEquals(500, PanelHeight.compute(500, 4, 96, 12))
        assertEquals(180, PanelHeight.compute(180, 6, 96, 12))
    }

    @Test
    fun estimateComesFromRowsKeyHeightAndMarginsWithNoFixedMinimum() {
        // ارتفاع مفتاح صغير (32dp عند كثافة 2): لا يُرفع إلى حد أدنى ثابت.
        assertEquals(4 * (64 + 12), PanelHeight.compute(0, 4, 64, 12))
        // ارتفاعات أخرى (48dp و80dp عند كثافة 2).
        assertEquals(4 * (96 + 12), PanelHeight.compute(0, 4, 96, 12))
        assertEquals(4 * (160 + 12), PanelHeight.compute(0, 4, 160, 12))
    }

    @Test
    fun sixRowCodeLayoutIsEstimatedFromItsOwnRowCount() {
        assertEquals(6 * (96 + 12), PanelHeight.compute(0, 6, 96, 12))
    }

    @Test
    fun invalidInputsFallBackToOneRowNotAFixedHeight() {
        assertEquals(96 + 12, PanelHeight.compute(0, 0, 96, 12))
        assertEquals(96 + 12, PanelHeight.compute(-5, -1, 96, 12))
    }

    @Test
    fun smallerKeysGiveASmallerPanelNeverALargerOne() {
        val small = PanelHeight.compute(0, 4, 64, 12)
        val large = PanelHeight.compute(0, 4, 160, 12)

        assertEquals(true, small < large)
    }
}
