package com.arabicsmart.keyboard.keyboard

/**
 * ارتفاع لوحة الحافظة (منطق نقي): تحل محل منطقة المفاتيح فلا تغيّر الارتفاع الإجمالي.
 * - إن توفر ارتفاع منطقة المفاتيح المقاس فعليًا فهو المعتمد.
 * - وإلا (قبل أول قياس) يُقدَّر من عدد صفوف التخطيط الحالي وارتفاع المفتاح الحالي وهوامش الصف،
 *   وهي المعادلة نفسها التي تبني بها اللوحة صفوفها. لا حد أدنى ثابت.
 */
object PanelHeight {

    fun compute(
        measuredKeysHeightPx: Int,
        rows: Int,
        keyHeightPx: Int,
        rowMarginsPx: Int
    ): Int {
        if (measuredKeysHeightPx > 0) {
            return measuredKeysHeightPx
        }

        val safeRows = if (rows < 1) 1 else rows

        return safeRows * (keyHeightPx + rowMarginsPx)
    }
}
