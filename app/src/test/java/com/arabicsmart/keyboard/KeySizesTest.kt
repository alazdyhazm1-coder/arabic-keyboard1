package com.arabicsmart.keyboard

import com.arabicsmart.keyboard.keyboard.KeySizes
import org.junit.Assert.assertEquals
import org.junit.Test

class KeySizesTest {

    @Test
    fun defaultsMatchStable2() {
        assertEquals(48, KeySizes.DEFAULT.keyHeightDp)
        assertEquals(1f, KeySizes.DEFAULT.textScale, 0f)
    }

    @Test
    fun heightIsClamped() {
        assertEquals(KeySizes.MIN_HEIGHT_DP, KeySizes().withHeight(1).keyHeightDp)
        assertEquals(KeySizes.MAX_HEIGHT_DP, KeySizes().withHeight(999).keyHeightDp)
    }

    @Test
    fun scaleIsClampedAndRounded() {
        assertEquals(KeySizes.MAX_SCALE, KeySizes().withScale(9f).textScale, 0f)
        assertEquals(1.1f, KeySizes().withScale(1.1f).textScale, 0.0001f)
    }
}
