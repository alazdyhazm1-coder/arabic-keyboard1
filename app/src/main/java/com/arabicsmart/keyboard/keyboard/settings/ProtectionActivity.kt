package com.arabicsmart.keyboard.settings

import android.app.Activity
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.arabicsmart.keyboard.vault.AuthOutcome
import com.arabicsmart.keyboard.vault.DeviceAuth
import com.arabicsmart.keyboard.vault.PinKdf
import com.arabicsmart.keyboard.vault.VaultError
import com.arabicsmart.keyboard.vault.VaultManager
import com.arabicsmart.keyboard.vault.VaultOutcome
import com.arabicsmart.keyboard.vault.VaultPaths
import com.arabicsmart.keyboard.vault.VaultPhase
import com.arabicsmart.keyboard.vault.VaultState

/**
 * شاشة الخزنة (8.2-B2-1): إعداد الرقم السري وتأكيده، الفتح، القفل، تغيير الرقم بطلب القديم، وإعادة
 * التعيين بمصادقة الجهاز. تعرض «حالة الخزنة» و«حماية محتويات الحافظة» في سطرين منفصلين؛ الثانية غير
 * مفعّلة في هذه الدفعة. لا تلمس ClipManager ولا المستودع.
 *
 * الرقم السري يُقرأ إلى CharArray ويُمسح بعد الاستعمال (لا String)، ولا يدخل Bundle؛ والنافذة FLAG_SECURE.
 */
class ProtectionActivity : Activity() {

    private enum class AuthAction { SETUP, RESET }

    private class PendingAuth(val action: AuthAction, val pin: CharArray)

    private lateinit var manager: VaultManager
    private lateinit var content: LinearLayout

    private var state: VaultState? = null
    private var message: String = ""
    private var busy = false
    private var pending: PendingAuth? = null
    private var authSignal: CancellationSignal? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        title = ProtectionMessages.TITLE

        manager = VaultManager.get(this)

        content = LinearLayout(this)
        content.orientation = LinearLayout.VERTICAL

        val pad = (20 * resources.displayMetrics.density).toInt()
        content.setPadding(pad, pad, pad, pad)

        val scroll = ScrollView(this)
        scroll.addView(content)
        setContentView(scroll)
    }

    override fun onResume() {
        super.onResume()

        manager.refresh { outcome -> onState(outcome.state) }
    }

    override fun onStop() {
        authSignal?.cancel()
        authSignal = null

        super.onStop()
    }

    override fun onDestroy() {
        wipePending()

        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode == REQ_AUTH) {
            onAuthOutcome(DeviceAuth.outcomeForCredentialResult(resultCode))

            return
        }

        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
    }

    // ---------------- الحالة والعرض ----------------

    private fun onState(newState: VaultState) {
        state = newState
        render()
    }

    private fun render() {
        val current = state ?: return

        content.removeAllViews()

        addText(ProtectionMessages.vaultLine(current), 17f)
        addText(ProtectionMessages.CONTENT_PROTECTION_LINE, 14f)
        addText(ProtectionMessages.VAULT_NOTE, 12f)

        if (current.fault.deviceRecoveryUnavailable) {
            addText(ProtectionMessages.faultText(current.fault), 13f)
        }

        if (current.retryAfterMillis > 0L && current.phase == VaultPhase.LOCKED) {
            addText(ProtectionMessages.lockoutLine(current.retryAfterMillis), 13f)
        }

        if (busy) {
            addText(ProtectionMessages.BUSY, 14f)
        } else if (message.isNotEmpty()) {
            addText(message, 14f)
        }

        when (current.phase) {
            VaultPhase.UNINITIALIZED -> renderSetup()
            VaultPhase.LOCKED -> renderLocked()
            VaultPhase.UNLOCKED -> renderUnlocked()
            VaultPhase.FAULT -> renderFault(current)
        }

        addText(VaultPaths.diagnostics(this), 11f)
    }

    private fun renderSetup() {
        if (!DeviceAuth.isDeviceSecure(this)) {
            addText(
                "لإنشاء الخزنة يلزم قفل شاشة آمن (رقم أو نمط أو كلمة مرور). فعّله ثم ارجع إلى هذه الشاشة.",
                14f
            )
            addButton("فتح إعدادات الأمان") {
                startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS))
            }

            return
        }

        addText("إنشاء رقم سري من 6 أرقام", 15f)

        val pin = addPinField("الرقم السري")
        val confirm = addPinField("تأكيد الرقم السري")

        addButton("إنشاء الخزنة") {
            if (busy) {
                return@addButton
            }

            val first = takePin(pin)
            val second = takePin(confirm)

            if (!validNew(first, second)) {
                return@addButton
            }

            second.fill('\u0000')
            busy = true
            message = ""
            render()

            manager.beginSetup { outcome ->
                if (!outcome.ok) {
                    first.fill('\u0000')
                    fail(outcome)
                } else {
                    pending = PendingAuth(AuthAction.SETUP, first)
                    startAuth("تأكيد قفل الجهاز لإنشاء الخزنة")
                }
            }
        }
    }

    private fun renderLocked() {
        addText("فتح الخزنة", 15f)

        val pin = addPinField("الرقم السري")

        addButton("فتح") {
            if (busy) {
                return@addButton
            }

            val entered = takePin(pin)

            busy = true
            message = ""
            render()

            manager.unlock(entered) { outcome -> done(outcome, "") }
        }

        renderChangePin()
        renderReset(forgot = true)
    }

    private fun renderUnlocked() {
        addButton("قفل الآن") {
            message = ""
            manager.lock { outcome -> done(outcome, "") }
        }

        renderChangePin()
        renderReset(forgot = false)
    }

    private fun renderFault(current: VaultState) {
        addText(ProtectionMessages.faultText(current.fault), 14f)

        if (current.fault.recoverableByDeviceReset) {
            renderReset(forgot = true)
        }
    }

    private fun renderChangePin() {
        addText("تغيير الرقم السري", 15f)

        val old = addPinField("الرقم الحالي")
        val new1 = addPinField("الرقم الجديد")
        val new2 = addPinField("تأكيد الرقم الجديد")

        addButton("تغيير") {
            if (busy) {
                return@addButton
            }

            val oldPin = takePin(old)
            val first = takePin(new1)
            val second = takePin(new2)

            if (!PinKdf.isValidPin(oldPin) || !validNew(first, second)) {
                oldPin.fill('\u0000')
                first.fill('\u0000')
                second.fill('\u0000')

                if (message.isEmpty()) {
                    message = ProtectionMessages.errorText(VaultError.INVALID_PIN)
                    render()
                }

                return@addButton
            }

            second.fill('\u0000')
            busy = true
            message = ""
            render()

            manager.changePin(oldPin, first) { outcome -> done(outcome, ProtectionMessages.CHANGE_DONE) }
        }
    }

    private fun renderReset(forgot: Boolean) {
        val current = state

        if (current != null && current.fault.deviceRecoveryUnavailable) {
            return
        }

        addText(if (forgot) "نسيت الرقم؟ إعادة التعيين بقفل الجهاز" else "إعادة تعيين الرقم بقفل الجهاز", 15f)

        val new1 = addPinField("الرقم الجديد")
        val new2 = addPinField("تأكيد الرقم الجديد")

        addButton("إعادة تعيين") {
            if (busy) {
                return@addButton
            }

            val first = takePin(new1)
            val second = takePin(new2)

            if (!validNew(first, second)) {
                return@addButton
            }

            second.fill('\u0000')
            message = ""
            pending = PendingAuth(AuthAction.RESET, first)
            startAuth("تأكيد قفل الجهاز لإعادة تعيين الرقم")
        }
    }

    /** يتحقق من الرقم الجديد وتأكيده؛ يمسح المصفوفتين ويعرض الخطأ عند الفشل. */
    private fun validNew(first: CharArray, second: CharArray): Boolean {
        if (!PinKdf.isValidPin(first)) {
            first.fill('\u0000')
            second.fill('\u0000')
            message = ProtectionMessages.errorText(VaultError.INVALID_PIN)
            render()

            return false
        }

        if (!first.contentEquals(second)) {
            first.fill('\u0000')
            second.fill('\u0000')
            message = ProtectionMessages.PIN_MISMATCH
            render()

            return false
        }

        return true
    }

    // ---------------- مصادقة الجهاز ----------------

    private fun startAuth(description: String) {
        busy = true
        render()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            authSignal = DeviceAuth.authenticate(this, ProtectionMessages.TITLE, description) { outcome ->
                onAuthOutcome(outcome)
            }

            return
        }

        val intent = DeviceAuth.confirmCredentialIntent(this, ProtectionMessages.TITLE, description)

        if (intent == null) {
            onAuthOutcome(AuthOutcome.UNAVAILABLE)

            return
        }

        @Suppress("DEPRECATION")
        startActivityForResult(intent, REQ_AUTH)
    }

    private fun onAuthOutcome(outcome: AuthOutcome) {
        authSignal = null

        val request = pending

        pending = null

        if (request == null) {
            busy = false
            message = ProtectionMessages.AUTH_LOST
            render()

            return
        }

        if (outcome != AuthOutcome.SUCCESS) {
            request.pin.fill('\u0000')
            busy = false
            message = ProtectionMessages.authText(outcome)
            render()

            return
        }

        when (request.action) {
            AuthAction.SETUP -> manager.completeSetup(request.pin) { result ->
                done(result, ProtectionMessages.SETUP_DONE)
            }

            AuthAction.RESET -> manager.resetPin(request.pin) { result ->
                done(result, ProtectionMessages.RESET_DONE)
            }
        }
    }

    // ---------------- مساعدات ----------------

    private fun done(outcome: VaultOutcome, successMessage: String) {
        busy = false

        if (outcome.ok) {
            message = successMessage
        } else {
            message = ProtectionMessages.errorText(outcome.error!!, outcome.retryAfterMillis)
        }

        onState(outcome.state)
    }

    private fun fail(outcome: VaultOutcome) {
        done(outcome, "")
    }

    private fun wipePending() {
        pending?.pin?.fill('\u0000')
        pending = null
    }

    /** يقرأ الحقل إلى CharArray ثم يفرغه؛ لا يُنشأ String. */
    private fun takePin(field: EditText): CharArray {
        val editable = field.text
        val chars = CharArray(editable.length)

        editable.getChars(0, editable.length, chars, 0)
        editable.clear()

        return chars
    }

    private fun addText(text: String, size: Float): TextView {
        val view = TextView(this)

        view.text = text
        view.textSize = size
        view.setPadding(0, 12, 0, 4)
        content.addView(view)

        return view
    }

    private fun addButton(text: String, onClick: () -> Unit): Button {
        val button = Button(this)

        button.text = text
        button.setOnClickListener { onClick() }
        content.addView(button)

        return button
    }

    private fun addPinField(hint: String): EditText {
        val field = EditText(this)

        field.hint = hint
        field.gravity = Gravity.CENTER
        field.inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
        field.filters = arrayOf(android.text.InputFilter.LengthFilter(PinKdf.PIN_LENGTH))
        field.importantForAutofill = android.view.View.IMPORTANT_FOR_AUTOFILL_NO
        content.addView(field)

        return field
    }

    private companion object {
        const val REQ_AUTH = 4801
    }
}
