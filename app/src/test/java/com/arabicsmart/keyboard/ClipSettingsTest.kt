package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.clip.ClipSettings
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ClipSettingsTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun captureIsOffAndNotPausedByDefault() {
        val s = ClipSettings(File(tmp.root, "clips/settings.properties"))

        assertFalse(s.enabled)
        assertFalse(s.paused)
        assertEquals(0L, s.lastClipTimestamp)
    }

    @Test
    fun valuesPersistAcrossInstances() {
        val file = File(tmp.root, "clips/settings.properties")
        val first = ClipSettings(file)

        first.enabled = true
        first.paused = true
        first.lastClipTimestamp = 123L

        val second = ClipSettings(file)

        assertTrue(second.enabled)
        assertTrue(second.paused)
        assertEquals(123L, second.lastClipTimestamp)
    }

    @Test
    fun corruptFileFallsBackToDefaults() {
        val file = File(tmp.root, "settings.properties")
        file.writeBytes(byteArrayOf(0x5C, 0x75, 0x00, 0x01))

        val s = ClipSettings(file)

        assertFalse(s.enabled)
    }

    @Test
    fun skippedTimestampIsSeparateFromTheCapturedOne() {
        val file = File(tmp.root, "clips/settings.properties")
        val first = ClipSettings(file)

        first.lastSkippedTimestamp = 77L

        val second = ClipSettings(file)

        assertEquals(77L, second.lastSkippedTimestamp)
        assertEquals(0L, second.lastClipTimestamp)

        second.lastClipTimestamp = 5L

        assertEquals(77L, ClipSettings(file).lastSkippedTimestamp)
        assertEquals(5L, ClipSettings(file).lastClipTimestamp)
    }
}
