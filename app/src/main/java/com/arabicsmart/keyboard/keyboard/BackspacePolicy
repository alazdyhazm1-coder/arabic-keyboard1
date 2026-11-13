
package com.arabicsmart.keyboard.keyboard

object BackspacePolicy {

    /** بعد هذه المدة يتحول تكرار الحذف إلى حذف الوحدات. */
    const val WORD_DELETE_AFTER_MS = 1000L

    fun useWordDelete(heldDurationMs: Long): Boolean {
        return heldDurationMs >= WORD_DELETE_AFTER_MS
    }
}
