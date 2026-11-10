package com.arabicsmart.keyboard.ime

object LogicalRecovery {
    /**
     * يستعيد النص المنطقي من نص حقل سبق إصلاحه ثم أُضيف إليه شيء في أوله أو آخره.
     * يعيد null إذا لم يُعرف الأصل أو عُدّل الناتج من الداخل أو تكرر.
     */
    fun recover(current: String, lastOriginal: String?, lastFixed: String?): String? {
        if (lastOriginal == null || lastFixed == null || lastFixed.isEmpty()) return null
        if (current == lastFixed) return lastOriginal
        val index = current.indexOf(lastFixed)
        if (index < 0) return null
        if (current.lastIndexOf(lastFixed) != index) return null
        return current.substring(0, index) + lastOriginal +
            current.substring(index + lastFixed.length)
    }
}
