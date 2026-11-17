package com.arabicsmart.keyboard.keyboard

/**
 * ثوابت وحساب السحب الأفقي على زر المسافة لتحريك المؤشر.
 * - SLOP_DP: أقل مسافة يُعدّ بعدها اللمس سحبًا لا ضغطة.
 * - STEP_DP: مسافة الإصبع المقابلة لحركة مؤشر واحدة.
 * - MAX_STEPS: أقصى عدد حركات في حدث لمس واحد، حتى لا يقفز المؤشر.
 */
object SpaceDrag {
    const val SLOP_DP = 16
    const val STEP_DP = 12
    const val MAX_STEPS = 4

    /** يحوّل مسافة السحب إلى عدد حركات (موجب يمين، سالب يسار) مقرّبًا نحو الصفر. */
    fun steps(deltaPx: Float, stepPx: Float): Int {
        if (stepPx <= 0f) {
            return 0
        }

        return (deltaPx / stepPx).toInt().coerceIn(-MAX_STEPS, MAX_STEPS)
    }
}
