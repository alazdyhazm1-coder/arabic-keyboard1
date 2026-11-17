package com.arabicsmart.keyboard.keyboard

import kotlin.math.roundToInt

/** أحجام لوحة المفاتيح القابلة للتعديل: ارتفاع الصف وحجم النص. */
data class KeySizes(
    val keyHeightDp: Int = DEFAULT_HEIGHT_DP,
    val textScale: Float = 1f
) {
    fun withHeight(dp: Int): KeySizes =
        copy(keyHeightDp = dp.coerceIn(MIN_HEIGHT_DP, MAX_HEIGHT_DP))

    fun withScale(scale: Float): KeySizes {
        val rounded = (scale * 100f).roundToInt() / 100f
        return copy(textScale = rounded.coerceIn(MIN_SCALE, MAX_SCALE))
    }

    companion object {
        const val DEFAULT_HEIGHT_DP = 48
        const val MIN_HEIGHT_DP = 32
        const val MAX_HEIGHT_DP = 80
        const val MIN_SCALE = 0.7f
        const val MAX_SCALE = 1.6f
        const val HEIGHT_STEP_DP = 4
        const val SCALE_STEP = 0.1f

        val DEFAULT = KeySizes()
    }
}
