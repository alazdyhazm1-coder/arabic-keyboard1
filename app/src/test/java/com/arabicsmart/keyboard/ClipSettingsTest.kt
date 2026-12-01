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
    fun captureIsOffByDefault() {
        val s = ClipSettings(File(tmp.root, "clips/settings.properties"))

        assertFalse(s.enabled)
        assertEquals(0L, s.lastClipTimestamp)
    }

    @Test
    fun valuesPersistAcrossInstances() {
        val file = File(tmp.root, "clips/settings.properties")
        val first = ClipSettings(file)

        first.enabled = true
        first.lastClipTimestamp = 123L

        val second = ClipSettings(file)

        assertTrue(second.enabled)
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

    private fun legacyFile(vararg lines: String): File {
        val file = File(tmp.root, "clips/settings.properties")
        file.parentFile!!.mkdirs()
        file.writeText(lines.joinToString("\n") + "\n")
        return file
    }

    private fun text(file: File) = file.readText()

    @Test
    fun legacyPausedTrueTurnsCaptureOffAndRemovesTheKey() {
        val file = legacyFile("enabled=1", "paused=1", "last_clip_timestamp=9")
        val s = ClipSettings(file)

        assertFalse(s.enabled)
        assertEquals(9L, s.lastClipTimestamp)
        assertFalse(text(file).contains("paused"))
        assertFalse(ClipSettings(file).enabled)
    }

    @Test
    fun legacyPausedFalseKeepsEnabledAndRemovesTheKey() {
        val on = legacyFile("enabled=1", "paused=0")
        assertTrue(ClipSettings(on).enabled)
        assertFalse(text(on).contains("paused"))

        val off = File(tmp.root, "other/settings.properties")
        off.parentFile!!.mkdirs()
        off.writeText("enabled=0\npaused=0\n")
        assertFalse(ClipSettings(off).enabled)
        assertFalse(text(off).contains("paused"))
    }

    @Test
    fun missingPausedKeyLeavesEnabledAsIsAndWritesNothing() {
        val file = legacyFile("enabled=1")
        val before = text(file)

        assertTrue(ClipSettings(file).enabled)
        assertEquals(before, text(file))
    }

    @Test
    fun migrationIsIdempotentAndNeverResumesCapture() {
        val file = legacyFile("enabled=1", "paused=1")

        repeat(3) { assertFalse(ClipSettings(file).enabled) }

        val s = ClipSettings(file)
        s.enabled = true

        assertTrue(ClipSettings(file).enabled)
        assertFalse(text(file).contains("paused"))
    }
}
