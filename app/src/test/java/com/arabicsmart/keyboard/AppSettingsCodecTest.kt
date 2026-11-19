package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.display.Strategy
import com.arabicsmart.keyboard.ime.AppSettings
import com.arabicsmart.keyboard.ime.AppSettingsCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppSettingsCodecTest {

    private val default = AppSettings(0, Strategy.NATIVE_UNICODE, false)

    @Test
    fun legacyThreePartValueKeepsNewFeaturesOff() {
        val s = AppSettingsCodec.parse("1|LEGACY_VISUAL_RTL|1", default)

        assertEquals(1, s.mode)
        assertEquals(Strategy.LEGACY_VISUAL_RTL, s.strategy)
        assertTrue(s.sendVerified)
        assertFalse(s.autoPairs)
        assertFalse(s.codeMode)
    }

    @Test
    fun legacyFourPartValueKeepsCodeModeOff() {
        val s = AppSettingsCodec.parse("0|NATIVE_UNICODE|0|1", default)

        assertTrue(s.autoPairs)
        assertFalse(s.codeMode)
    }

    @Test
    fun fivePartValueRoundTrips() {
        val original = AppSettings(
            2, Strategy.NATIVE_UNICODE, false,
            autoPairs = true, codeMode = true
        )
        val parsed = AppSettingsCodec.parse(AppSettingsCodec.format(original), default)

        assertEquals(original, parsed)
    }

    @Test
    fun newFeaturesAreOffByDefault() {
        assertFalse(default.autoPairs)
        assertFalse(default.codeMode)
    }

    @Test
    fun malformedValueFallsBackToDefault() {
        assertEquals(default, AppSettingsCodec.parse("garbage", default))
        assertEquals(default, AppSettingsCodec.parse("1|NOPE|1", default))
        assertEquals(default, AppSettingsCodec.parse("x|NATIVE_UNICODE|1", default))
        assertEquals(default, AppSettingsCodec.parse("0|NATIVE_UNICODE|0|0|0|0", default))
    }
}
