package com.arabicsmart.keyboard.settings

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import com.arabicsmart.keyboard.clip.ClipManager
import com.arabicsmart.keyboard.clip.ClipboardPinPolicy
import com.arabicsmart.keyboard.clip.ClipboardPinPolicyStore
import com.arabicsmart.keyboard.vault.AuthOutcome
import com.arabicsmart.keyboard.vault.DeviceAuth
import com.arabicsmart.keyboard.vault.PinKdf
import com.arabicsmart.keyboard.vault.VaultError
import com.arabicsmart.keyboard.vault.VaultImeBridge
import com.arabicsmart.keyboard.vault.VaultManager
import com.arabicsmart.keyboard.vault.VaultOutcome
import com.arabicsmart.keyboard.vault.VaultPhase
import com.arabicsmart.keyboard.vault.VaultState

/** إعداد الحماية. حالة تفعيل PIN مشتقة من سجل الخزنة الفعلي، وليست Boolean مستقلة. */
class ProtectionActivity : Activity() {
    private enum class AuthAction { SETUP }
    private enum class DialogAction { SETUP, CHANGE }
    private class PendingAuth(val action: AuthAction, val pin: CharArray)

    private lateinit var manager: VaultManager
    private lateinit var policyStore: ClipboardPinPolicyStore
    private lateinit var root: FrameLayout
    private lateinit var content: LinearLayout
    private var state: VaultState? = null
    private var message = ""
    private var busy = false
    private var pending: PendingAuth? = null
    private var authSignal: CancellationSignal? = null
    private var imeResetHost = false
    private var imeResetStarted = false
    private var imeResetCompleted = false
    private var imeResetRequestId = 0L
    private var dialogLayer: FrameLayout? = null
    private val pinFields = ArrayList<EditText>()
    private var dialogMessage: TextView? = null
    private var dialogSave: TextView? = null
    private var dialogCancel: TextView? = null
    private var dialogBusy = false
    private var selectedPolicy: ClipboardPinPolicy? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        manager = VaultManager.get(this)
        policyStore = ClipManager.get(this).pinPolicyStore
        imeResetHost = intent?.action == VaultImeBridge.ACTION_DEVICE_VERIFIED_RESET
        if (imeResetHost) {
            window.requestFeature(android.view.Window.FEATURE_NO_TITLE)
            imeResetRequestId = intent.getLongExtra(VaultImeBridge.EXTRA_REQUEST_ID, 0L)
            val host = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER }
            host.addView(TextView(this).apply { text = "جارٍ التحقق من قفل الجهاز…"; textSize = 14f; gravity = Gravity.CENTER })
            window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
            window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            window.attributes = window.attributes.apply {
                width = dp(300); height = WindowManager.LayoutParams.WRAP_CONTENT
                gravity = Gravity.CENTER; dimAmount = 0.28f
            }
            setContentView(host)
            return
        }
        title = ProtectionMessages.TITLE
        root = FrameLayout(this).apply { setBackgroundColor(Color.rgb(248, 249, 251)) }
        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setPadding(dp(20), dp(20), dp(20), dp(24))
        }
        root.addView(ScrollView(this).apply { addView(content) }, FrameLayout.LayoutParams(-1, -1))
        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        if (imeResetHost) {
            if (!imeResetStarted) {
                imeResetStarted = true
                if (VaultImeBridge.hasPendingReset(imeResetRequestId)) startAuth("تأكيد قفل الجهاز لإعادة تعيين الرقم السري")
                else completeImeReset(AuthOutcome.CANCELED)
            }
            return
        }
        manager.refresh { onState(it.state) }
    }

    override fun onStop() {
        if (!imeResetHost) { authSignal?.cancel(); authSignal = null }
        super.onStop()
    }

    override fun onDestroy() {
        wipePending()
        clearDialog()
        if (imeResetHost && !imeResetCompleted && !isChangingConfigurations) completeImeReset(AuthOutcome.CANCELED)
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode == REQ_AUTH) { onAuthOutcome(DeviceAuth.outcomeForCredentialResult(resultCode)); return }
        @Suppress("DEPRECATION") super.onActivityResult(requestCode, resultCode, data)
    }

    private fun onState(value: VaultState) { state = value; render() }

    private fun render() {
        if (imeResetHost) return
        content.removeAllViews()
        val current = state ?: return
        addText(ProtectionMessages.TITLE, 21f, true)
        addText(ProtectionMessages.vaultLine(current), 16f, true)
        addText(ProtectionMessages.CONTENT_PROTECTION_LINE, 13f)
        addText(ProtectionMessages.VAULT_NOTE, 12f)
        if (current.fault.deviceRecoveryUnavailable) addText(ProtectionMessages.faultText(current.fault), 13f)
        if (current.retryAfterMillis > 0L && current.phase == VaultPhase.LOCKED) addText(ProtectionMessages.lockoutLine(current.retryAfterMillis), 13f)
        if (message.isNotEmpty()) addText(message, 13f)
        when (current.phase) {
            VaultPhase.UNINITIALIZED -> renderSetup()
            VaultPhase.LOCKED -> renderLocked()
            VaultPhase.UNLOCKED -> if (manager.currentSession() == null) renderAccessBlocked() else renderUnlocked()
            VaultPhase.FAULT -> renderFault(current)
        }
    }

    private fun renderSetup() {
        addSwitch(false, true)
        addText("فعّل كلمة المرور لإنشاء خزنة محمية برقم من " + PinKdf.PIN_LENGTH + " أرقام.", 14f)
        addButton("تفعيل كلمة المرور") { showPinDialog(DialogAction.SETUP) }
        if (!DeviceAuth.isDeviceSecure(this)) {
            addText("يلزم قفل شاشة آمن من Android لإنشاء الخزنة.", 13f)
            addButton("فتح إعدادات الأمان") { startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS)) }
        }
    }

    private fun renderLocked() {
        addSwitch(true, false)
        addText("كلمة المرور مفعّلة. افتح الحافظة من لوحة المفاتيح وأدخل PIN للمصادقة قبل تعديل الإعدادات.", 14f)
        addButton("العودة إلى لوحة المفاتيح") { finish() }
    }

    private fun renderAccessBlocked() {
        addSwitch(true, false)
        addText("الوصول محجوب حتى ينجح القفل الطبيعي. لا يمكن عرض محتوى الحافظة.", 14f)
        addButton("إعادة محاولة القفل") { retryNaturalLock() }
    }

    private fun renderUnlocked() {
        addSwitch(true, false)
        addButton("تغيير كلمة المرور") { showPinDialog(DialogAction.CHANGE) }
        renderPolicyOptions()
        addButton("قفل الآن") { lockFromSettings() }
    }

    private fun renderFault(current: VaultState) {
        addSwitch(manager.exists(), false)
        addText(ProtectionMessages.faultText(current.fault), 14f)
        if (current.fault.recoverableByDeviceReset) addText("ابدأ استعادة الوصول من واجهة PIN في الحافظة عبر «نسيت كلمة المرور؟».", 13f)
    }

    private fun addSwitch(enabled: Boolean, canActivate: Boolean) {
        content.addView(Switch(this).apply {
            text = "تفعيل كلمة المرور"
            isChecked = enabled
            isEnabled = canActivate
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setOnCheckedChangeListener { _, checked ->
                if (checked && canActivate) { isChecked = false; showPinDialog(DialogAction.SETUP) }
                else if (!checked && !canActivate) isChecked = true
            }
        }, LinearLayout.LayoutParams(-1, dp(52)))
        if (enabled && !canActivate) addText("لا يتيح نموذج المفاتيح الحالي تعطيل PIN بعد تهيئة الخزنة بأمان.", 12f)
    }

    private fun renderPolicyOptions() {
        selectedPolicy = policyStore.load()
        addText("طريقة طلب الرقم السري", 17f, true)
        val group = RadioGroup(this).apply { orientation = RadioGroup.VERTICAL; layoutDirection = View.LAYOUT_DIRECTION_RTL }
        ClipboardPinPolicy.values().forEach { policy ->
            val radio = RadioButton(this).apply {
                id = View.generateViewId()
                text = policy.title + "\n" + policy.description
                textSize = 14f
                layoutDirection = View.LAYOUT_DIRECTION_RTL
                isChecked = selectedPolicy == policy
            }
            radio.setOnClickListener { selectedPolicy = policy }
            group.addView(radio, RadioGroup.LayoutParams(-1, -2).apply { setMargins(0, dp(6), 0, dp(6)) })
        }
        group.setOnCheckedChangeListener { _, checkedId ->
            val chosen = group.findViewById<RadioButton>(checkedId)
            selectedPolicy = ClipboardPinPolicy.values().firstOrNull { chosen?.text?.startsWith(it.title) == true }
        }
        content.addView(group)
        if (selectedPolicy == null) addText("اختر سياسة واحدة واحفظها قبل فتح محتوى الحافظة.", 13f)
        addButton("حفظ سياسة طلب PIN") {
            val policy = selectedPolicy
            if (policy == null) message = "اختر إحدى السياسات الثلاث أولًا."
            else if (policyStore.save(policy)) message = "تم حفظ سياسة طلب PIN."
            else message = "تعذر حفظ السياسة. لم يتغير الاختيار المحفوظ."
            render()
        }
    }

    private fun showPinDialog(action: DialogAction) {
        if (dialogLayer != null || dialogBusy) return
        val layer = FrameLayout(this)
        layer.addView(View(this).apply { setBackgroundColor(Color.argb(145, 0, 0, 0)); isClickable = true },
            FrameLayout.LayoutParams(-1, -1))
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setPadding(dp(20), dp(22), dp(20), dp(18))
            background = rounded(Color.WHITE, 18, Color.rgb(220, 226, 232))
            elevation = dp(14).toFloat()
        }
        card.addView(TextView(this).apply {
            text = if (action == DialogAction.SETUP) "إنشاء كلمة المرور" else "تغيير كلمة المرور"
            textSize = 20f; setTextColor(Color.rgb(20, 25, 32)); setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER; setPadding(0, 0, 0, dp(16))
        }, LinearLayout.LayoutParams(-1, -2))
        if (action == DialogAction.CHANGE) addPinField(card, "أدخل كلمة المرور الحالية")
        addPinField(card, "أدخل كلمة المرور الجديدة")
        addPinField(card, "تأكيد كلمة المرور")
        dialogMessage = TextView(this).apply {
            textSize = 12f; setTextColor(Color.rgb(180, 45, 45)); gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, dp(8))
        }
        card.addView(dialogMessage, LinearLayout.LayoutParams(-1, -2))
        val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; layoutDirection = View.LAYOUT_DIRECTION_LTR }
        dialogCancel = dialogButton("إلغاء", false).apply { setOnClickListener { if (!dialogBusy) clearDialog() } }
        dialogSave = dialogButton("حفظ", true).apply { setOnClickListener { savePinDialog(action) } }
        buttons.addView(dialogCancel, LinearLayout.LayoutParams(0, dp(48), 1f).apply { setMargins(0, 0, dp(8), 0) })
        buttons.addView(dialogSave, LinearLayout.LayoutParams(0, dp(48), 1f).apply { setMargins(dp(8), 0, 0, 0) })
        card.addView(buttons, LinearLayout.LayoutParams(-1, -2))
        val width = minOf(dp(360), resources.displayMetrics.widthPixels - dp(32))
        layer.addView(card, FrameLayout.LayoutParams(width, -2, Gravity.CENTER))
        root.addView(layer, FrameLayout.LayoutParams(-1, -1))
        dialogLayer = layer
        pinFields.firstOrNull()?.requestFocus()
    }

    private fun addPinField(card: LinearLayout, hint: String) {
        val field = EditText(this).apply {
            this.hint = hint
            textSize = 15f
            gravity = Gravity.CENTER
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
            filters = arrayOf(android.text.InputFilter.LengthFilter(PinKdf.PIN_LENGTH))
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            setSingleLine(true)
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }
        pinFields.add(field)
        card.addView(field, LinearLayout.LayoutParams(-1, dp(48)).apply { setMargins(0, dp(5), 0, dp(5)) })
    }

    private fun takePin(field: EditText): CharArray {
        val editable = field.text
        val value = CharArray(editable.length)
        editable.getChars(0, editable.length, value, 0)
        editable.clear()
        return value
    }

    private fun validateNewPin(first: CharArray, second: CharArray): Boolean {
        if (!PinKdf.isValidPin(first)) {
            first.fill('\u0000'); second.fill('\u0000')
            showDialogError(ProtectionMessages.errorText(VaultError.INVALID_PIN))
            return false
        }
        if (!first.contentEquals(second)) {
            first.fill('\u0000'); second.fill('\u0000')
            showDialogError(ProtectionMessages.PIN_MISMATCH)
            return false
        }
        return true
    }

    private fun savePinDialog(action: DialogAction) {
        if (dialogBusy) return
        val values = pinFields.map { takePin(it) }
        if (action == DialogAction.SETUP) {
            val newPin = values.getOrNull(0) ?: CharArray(0)
            val confirmation = values.getOrNull(1) ?: CharArray(0)
            if (!validateNewPin(newPin, confirmation)) return
            confirmation.fill('\u0000')
            dialogBusy = true
            showDialogBusy("جارٍ تجهيز الخزنة…")
            manager.beginSetup { outcome ->
                if (isFinishing || isDestroyed) {
                    newPin.fill('\u0000')
                    if (outcome.ok) manager.cancelSetup { }
                } else if (!outcome.ok) {
                    newPin.fill('\u0000')
                    dialogBusy = false
                    showDialogError(ProtectionMessages.errorText(outcome.error!!, outcome.retryAfterMillis))
                } else {
                    pending = PendingAuth(AuthAction.SETUP, newPin)
                    startAuth("تأكيد قفل الجهاز لإنشاء الخزنة")
                }
            }
            return
        }

        val oldPin = values.getOrNull(0) ?: CharArray(0)
        val newPin = values.getOrNull(1) ?: CharArray(0)
        val confirmation = values.getOrNull(2) ?: CharArray(0)
        if (!PinKdf.isValidPin(oldPin)) {
            oldPin.fill('\u0000'); newPin.fill('\u0000'); confirmation.fill('\u0000')
            showDialogError(ProtectionMessages.errorText(VaultError.INVALID_PIN))
            return
        }
        if (!validateNewPin(newPin, confirmation)) {
            oldPin.fill('\u0000')
            return
        }
        confirmation.fill('\u0000')
        dialogBusy = true
        showDialogBusy("جارٍ تغيير كلمة المرور…")
        manager.changePin(oldPin, newPin) { outcome ->
            if (outcome.ok) {
                message = ProtectionMessages.CHANGE_DONE
                clearDialog()
            } else {
                dialogBusy = false
                showDialogError(ProtectionMessages.errorText(outcome.error!!, outcome.retryAfterMillis))
            }
            onState(outcome.state)
        }
    }

    private fun showDialogBusy(text: String) {
        dialogMessage?.text = text
        dialogMessage?.setTextColor(Color.rgb(65, 105, 145))
        dialogSave?.isEnabled = false; dialogCancel?.isEnabled = false
        pinFields.forEach { it.isEnabled = false }
    }

    private fun showDialogError(text: String) {
        dialogMessage?.text = text
        dialogMessage?.setTextColor(Color.rgb(180, 45, 45))
        dialogSave?.isEnabled = true; dialogCancel?.isEnabled = true
        pinFields.forEach { it.isEnabled = true }
    }

    private fun clearDialog() {
        pinFields.forEach { it.text?.clear() }
        pinFields.clear()
        dialogLayer?.let { root.removeView(it) }
        dialogLayer = null
        dialogMessage = null; dialogSave = null; dialogCancel = null
        dialogBusy = false
    }

    private fun startAuth(description: String) {
        busy = true; dialogBusy = true
        showDialogBusy(ProtectionMessages.BUSY)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            authSignal = DeviceAuth.authenticate(this, ProtectionMessages.TITLE, description) { onAuthOutcome(it) }
        } else {
            val intent = DeviceAuth.confirmCredentialIntent(this, ProtectionMessages.TITLE, description)
            if (intent == null) onAuthOutcome(AuthOutcome.UNAVAILABLE)
            else {
                @Suppress("DEPRECATION")
                startActivityForResult(intent, REQ_AUTH)
            }
        }
    }

    private fun onAuthOutcome(outcome: AuthOutcome) {
        authSignal = null
        if (imeResetHost) { completeImeReset(outcome); return }
        val request = pending
        pending = null
        if (request == null) {
            busy = false; dialogBusy = false; showDialogError(ProtectionMessages.AUTH_LOST); return
        }
        if (outcome != AuthOutcome.SUCCESS) {
            request.pin.fill('\u0000')
            if (request.action == AuthAction.SETUP) {
                manager.cancelSetup { cleanup ->
                    busy = false
                    dialogBusy = false
                    if (cleanup.ok) showDialogError(ProtectionMessages.authText(outcome))
                    else showDialogError(ProtectionMessages.errorText(cleanup.error!!, cleanup.retryAfterMillis))
                }
            } else {
                busy = false; dialogBusy = false
                showDialogError(ProtectionMessages.authText(outcome))
            }
            return
        }
        when (request.action) {
            AuthAction.SETUP -> manager.completeSetup(request.pin) { result ->
                if (result.ok) {
                    busy = false
                    message = ProtectionMessages.SETUP_DONE
                    clearDialog()
                    onState(result.state)
                } else {
                    // إذا لم يُكتب سجل الخزنة، نظّف مفتاح الجهاز اليتيم من خطوة beginSetup.
                    manager.cancelSetup { cleanup ->
                        busy = false
                        dialogBusy = false
                        val shown = if (cleanup.ok) result else cleanup
                        showDialogError(
                            ProtectionMessages.errorText(shown.error!!, shown.retryAfterMillis)
                        )
                        onState(shown.state)
                    }
                }
            }
        }
    }

    private fun completeImeReset(outcome: AuthOutcome) {
        if (imeResetCompleted) return
        imeResetCompleted = true
        VaultImeBridge.finishAuthentication(this, imeResetRequestId, outcome)
        finish()
    }

    private fun wipePending() {
        val request = pending
        pending = null
        request?.pin?.fill('\u0000')
        if (request?.action == AuthAction.SETUP && !imeResetHost) {
            try { manager.cancelSetup { } } catch (_: Exception) { }
        }
    }

    private fun lockFromSettings() {
        if (busy || !manager.blockAccessUntilLock(preserveOnFailure = false)) {
            message = "لا توجد جلسة مفتوحة يمكن قفلها."
            render()
            return
        }
        busy = true
        render()
        manager.lock { outcome ->
            busy = false
            if (outcome.ok) message = ""
            else {
                manager.clearAccessBlockAfterRejectedManualLock()
                message = ProtectionMessages.errorText(outcome.error!!, outcome.retryAfterMillis)
            }
            onState(outcome.state)
        }
    }

    private fun retryNaturalLock() {
        if (busy) return
        busy = true
        render()
        manager.lock { outcome ->
            busy = false
            if (outcome.ok) message = ""
            else message = ProtectionMessages.errorText(outcome.error!!, outcome.retryAfterMillis)
            onState(outcome.state)
        }
    }

    private fun addText(value: String, size: Float, bold: Boolean = false): TextView {
        val view = TextView(this).apply {
            text = value; textSize = size; gravity = Gravity.END
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setTextColor(Color.rgb(35, 40, 48))
            if (bold) setTypeface(typeface, Typeface.BOLD)
            setPadding(0, dp(9), 0, dp(5))
        }
        content.addView(view, LinearLayout.LayoutParams(-1, -2))
        return view
    }

    private fun addButton(value: String, action: () -> Unit) {
        val button = TextView(this).apply {
            text = value; textSize = 15f; gravity = Gravity.CENTER
            setTextColor(Color.WHITE); background = rounded(Color.rgb(28, 145, 230), 12)
            setPadding(dp(14), dp(13), dp(14), dp(13))
            setOnClickListener { action() }
        }
        content.addView(button, LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(7), 0, dp(7)) })
    }

    private fun dialogButton(value: String, filled: Boolean): TextView =
        TextView(this).apply {
            text = value; textSize = 14f; gravity = Gravity.CENTER
            setTextColor(if (filled) Color.WHITE else Color.rgb(28, 145, 230))
            background = rounded(if (filled) Color.rgb(28, 145, 230) else Color.WHITE, 28,
                if (filled) null else Color.rgb(28, 145, 230))
            isClickable = true
        }

    private fun rounded(fill: Int, radius: Int, stroke: Int? = null): GradientDrawable =
        GradientDrawable().apply {
            setColor(fill); cornerRadius = dp(radius).toFloat()
            if (stroke != null) setStroke(dp(1), stroke)
        }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private companion object { const val REQ_AUTH = 4801 }
}
