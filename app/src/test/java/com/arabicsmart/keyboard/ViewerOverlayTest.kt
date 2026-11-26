package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.clip.ViewerOverlay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ViewerOverlayTest {

    @Test
    fun overlayFillsWhatIsLeftAboveTheKeyboard() {
        assertEquals(1480, ViewerOverlay.overlayHeight(2400, 80, 800, 40, 400))
    }

    @Test
    fun overlayNeverShrinksBelowTheMinimum() {
        assertEquals(300, ViewerOverlay.overlayHeight(800, 60, 700, 40, 300))
    }

    @Test
    fun noOverlayLeavesInsetsUntouched() {
        val insets = ViewerOverlay.insets(120, 140, 0)

        assertEquals(120, insets.contentTop)
        assertEquals(140, insets.visibleTop)
    }

    @Test
    fun overlayShiftsBothInsetsByItsHeightAndKeepsTheirDifference() {
        val insets = ViewerOverlay.insets(0, 30, 1500)

        assertEquals(1500, insets.contentTop)
        assertEquals(1530, insets.visibleTop)
        assertEquals(30, insets.visibleTop - insets.contentTop)
    }

    @Test
    fun hostContentAreaEndsAtTheSameLineAsWithTheNormalKeyboard() {
        val screen = 2400
        val keyboard = 800
        val overlay = ViewerOverlay.overlayHeight(screen, 80, keyboard, 40, 400)

        // نافذة الإدخال محاذية للأسفل وارتفاعها = لوحة المفاتيح + العارض.
        val windowTop = screen - (keyboard + overlay)
        val insets = ViewerOverlay.insets(0, 0, overlay)

        val hostBottomWithOverlay = windowTop + insets.contentTop
        val hostBottomNormal = screen - keyboard

        assertEquals(hostBottomNormal, hostBottomWithOverlay)
    }

    @Test
    fun overlayWindowDoesNotReachTheStatusBar() {
        val screen = 2400
        val topInset = 80
        val overlay = ViewerOverlay.overlayHeight(screen, topInset, 800, 40, 400)
        val windowTop = screen - (800 + overlay)

        assertTrue(windowTop >= topInset)
    }
}
