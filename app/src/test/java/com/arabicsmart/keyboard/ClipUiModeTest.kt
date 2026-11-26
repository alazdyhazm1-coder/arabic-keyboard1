package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.clip.ClipUiMode
import com.arabicsmart.keyboard.clip.ClipUiTransitions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClipUiModeTest {

    private val t = ClipUiTransitions

    @Test
    fun clipboardButtonOpensListFromNormalAndClosesAnythingOpen() {
        assertEquals(ClipUiMode.LIST, t.onClipboardButton(ClipUiMode.NORMAL))
        assertEquals(ClipUiMode.NORMAL, t.onClipboardButton(ClipUiMode.LIST))
        assertEquals(ClipUiMode.NORMAL, t.onClipboardButton(ClipUiMode.VIEWER))
    }

    @Test
    fun viewerOpensOnlyFromTheList() {
        assertEquals(ClipUiMode.VIEWER, t.onOpenViewer(ClipUiMode.LIST))
        assertEquals(ClipUiMode.VIEWER, t.onOpenViewer(ClipUiMode.VIEWER))
        assertEquals(ClipUiMode.NORMAL, t.onOpenViewer(ClipUiMode.NORMAL))
    }

    @Test
    fun backGoesFromViewerToListThenToNormal() {
        assertEquals(ClipUiMode.LIST, t.onBack(ClipUiMode.VIEWER))
        assertEquals(ClipUiMode.NORMAL, t.onBack(ClipUiMode.LIST))
        assertEquals(ClipUiMode.NORMAL, t.onBack(ClipUiMode.NORMAL))
    }

    @Test
    fun inputRestartAlwaysReturnsToNormalSoNoStaleViewerSurvives() {
        for (mode in ClipUiMode.values()) {
            assertEquals(ClipUiMode.NORMAL, t.onInputRestart(mode))
        }
    }

    @Test
    fun keyboardStaysVisibleBelowTheViewerAndOnlyTheListHidesTheKeys() {
        assertTrue(t.overlayVisible(ClipUiMode.VIEWER))
        assertFalse(t.keysHidden(ClipUiMode.VIEWER))

        assertFalse(t.overlayVisible(ClipUiMode.LIST))
        assertTrue(t.keysHidden(ClipUiMode.LIST))

        assertFalse(t.overlayVisible(ClipUiMode.NORMAL))
        assertFalse(t.keysHidden(ClipUiMode.NORMAL))
    }

    @Test
    fun fullFlowNormalListViewerBackBack() {
        var mode = ClipUiMode.NORMAL

        mode = t.onClipboardButton(mode)
        assertEquals(ClipUiMode.LIST, mode)

        mode = t.onOpenViewer(mode)
        assertEquals(ClipUiMode.VIEWER, mode)

        mode = t.onBack(mode)
        assertEquals(ClipUiMode.LIST, mode)

        mode = t.onBack(mode)
        assertEquals(ClipUiMode.NORMAL, mode)
    }

    @Test
    fun viewerIsNeverReachableWithoutPassingThroughTheListFromNormal() {
        assertEquals(ClipUiMode.NORMAL, t.onOpenViewer(t.onInputRestart(ClipUiMode.VIEWER)))
    }
}
