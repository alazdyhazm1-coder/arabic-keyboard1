package com.arabicsmart.keyboard.vault

/** قناة داخل العملية لإعادة نتيجة Activity مصادقة النظام إلى واجهة لوحة المفاتيح. */
object DeviceAuthBridge {
    @Volatile private var callback: ((AuthOutcome) -> Unit)? = null

    @Synchronized
    fun register(listener: (AuthOutcome) -> Unit) {
        callback = listener
    }

    fun deliver(outcome: AuthOutcome) {
        val listener = synchronized(this) {
            val current = callback
            callback = null
            current
        }
        listener?.invoke(outcome)
    }

    @Synchronized
    fun clear() {
        callback = null
    }
}
