package com.arabicsmart.keyboard.vault

import android.app.Activity
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal

/** مضيف شفاف لمطالبة Android الرسمية؛ لا يعرض PIN ولا يملك منطق إعادة التعيين. */
class DeviceAuthActivity : Activity() {
    private var signal: CancellationSignal? = null
    private var delivered = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!DeviceAuth.isDeviceSecure(this)) {
            finishWith(AuthOutcome.UNAVAILABLE)
            return
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            signal = DeviceAuth.authenticate(
                this,
                "تأكيد قفل الهاتف",
                "تحقق من هويتك لإعادة تعيين رقم الحافظة السري"
            ) { outcome -> finishWith(outcome) }
        } else {
            val intent = DeviceAuth.confirmCredentialIntent(
                this,
                "تأكيد قفل الهاتف",
                "تحقق من هويتك لإعادة تعيين رقم الحافظة السري"
            )
            if (intent == null) {
                finishWith(AuthOutcome.UNAVAILABLE)
            } else {
                @Suppress("DEPRECATION")
                startActivityForResult(intent, REQUEST_CREDENTIAL)
            }
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode == REQUEST_CREDENTIAL) {
            finishWith(DeviceAuth.outcomeForCredentialResult(resultCode))
            return
        }
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
    }

    private fun finishWith(outcome: AuthOutcome) {
        if (delivered) return
        delivered = true
        DeviceAuthBridge.deliver(outcome)
        finish()
    }

    override fun onDestroy() {
        if (!delivered && isFinishing) {
            DeviceAuthBridge.deliver(AuthOutcome.CANCELED)
        }
        signal?.cancel()
        signal = null
        super.onDestroy()
    }

    companion object {
        private const val REQUEST_CREDENTIAL = 7402
    }
}
