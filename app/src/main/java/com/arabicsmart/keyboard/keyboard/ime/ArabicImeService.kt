package com.arabicsmart.keyboard.ime

import android.inputmethodservice.InputMethodService
import android.os.SystemClock
import android.text.InputType
import android.view.View
import android.view.inputmethod.EditorInfo
import com.arabicsmart.keyboard.display.CompatibilityProfile
import com.arabicsmart.keyboard.display.Strategy
import com.arabicsmart.keyboard.display.TextProcessingCoordinator
import com.arabicsmart.keyboard.display.TextProcessingSession
import com.arabicsmart.keyboard.keyboard.ArabicLayout
import com.arabicsmart.keyboard.keyboard.EnglishLayout
import com.arabicsmart.keyboard.keyboard.Key
import com.arabicsmart.keyboard.keyboard.KeyAction
import com.arabicsmart.keyboard.keyboard.KeyboardView
import com.arabicsmart.keyboard.keyboard.SymbolsLayout
import com.arabicsmart.keyboard.keyboard.ToolbarState

class ArabicImeService : InputMethodService(), KeyboardView.Listener {

    private enum class Language { ARABIC, ENGLISH }
    private enum class FixOutcome { FIXED, NOTHING, FAILED, SELECTION, EMPTY }

    private var keyboardView: KeyboardView? = null
    private lateinit var input: InputConnectionManager
    private lateinit var editor: FieldTextEditor
    private lateinit var store: AppSettingsStore
    private val session = TextProcessingSession()

    private var language = Language.ARABIC
    private var shifted = false
    private var symbols = false

    private var currentPackage: String? = null
    private var currentFieldKey: String? = null
    private var passwordField = false
    private var settings = AppSettings(0, Strategy.NATIVE_UNICODE, false)

    private var statusText: String? = null
    private var statusWarning = false
    private var lastOriginal: String? = null
    private var lastFixed: String? = null
    private var lastSendTime = 0L

    override fun onCreate() {
        super.onCreate()
        input = InputConnectionManager(
            { currentInputConnection },
            { currentInputEditorInfo }
        )
        editor = FieldTextEditor({ currentInputConnection })
        store = AppSettingsStore(this)
    }

    override fun onCreateInputView(): View {
        val view = KeyboardView(this, this)
        keyboardView = view
        render()
        refreshToolbar()
        return view
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        val pkg = info?.packageName
        val fieldKey = pkg + ":" + (info?.fieldId ?: 0)
        // ذاكرة الجلسة تُمسح عند تغير التطبيق أو الحقل
        if (fieldKey != currentFieldKey) clearHistory()
        currentPackage = pkg
        currentFieldKey = fieldKey
        passwordField = isPasswordField(info)
        settings = if (passwordField) {
            AppSettings(0, Strategy.NATIVE_UNICODE, false)
        } else {
            store.load(pkg)
        }
        statusText = null
        statusWarning = false
        shifted = false
        symbols = false
        render()
        refreshToolbar()
    }

    private fun clearHistory() {
        session.clear()
        lastOriginal = null
        lastFixed = null
    }

    // ---------- المفاتيح ----------

    override fun onKey(key: Key) {
        if (statusText != null) {
            statusText = null
            statusWarning = false
            refreshToolbar()
        }
        when (key.action) {
            KeyAction.CHAR -> {
                input.commit(key.output)
                if (language == Language.ENGLISH && shifted) {
                    shifted = false
                    renderLater()
                }
            }
            KeyAction.SPACE -> input.commit(" ")
            KeyAction.BACKSPACE -> input.deleteBackward()
            KeyAction.ENTER -> onEnterPressed()
            KeyAction.SHIFT -> {
                shifted = !shifted
                renderLater()
            }
            KeyAction.SWITCH_LANGUAGE -> {
                language =
                    if (language == Language.ARABIC) Language.ENGLISH else Language.ARABIC
                shifted = false
                symbols = false
                renderLater()
            }
            KeyAction.SHOW_SYMBOLS -> {
                symbols = true
                renderLater()
            }
            KeyAction.SHOW_LETTERS -> {
                symbols = false
                renderLater()
            }
        }
    }

    private fun enterAction(): EnterAction =
        EnterPolicy.decide(passwordField, settings.mode, settings.strategy, sendAvailable())

    private fun onEnterPressed() {
        val action = enterAction()
        if (action == EnterAction.PLAIN_ENTER) {
            input.enter(false)
            return
        }
        // لا إرسال مزدوج: تُتجاهل الضغطة القريبة من إرسال سابق
        if (SystemClock.elapsedRealtime() - lastSendTime < SEND_GUARD_MS) return

        when (action) {
            EnterAction.SEND_ONLY -> if (!fieldIsEmpty()) sendNow()
            EnterAction.FIX_AND_SEND -> {
                val outcome = fixField()
                if (outcome == FixOutcome.FIXED || outcome == FixOutcome.NOTHING) sendNow()
            }
            EnterAction.FIX_ONLY -> fixField()
            EnterAction.PLAIN_ENTER -> input.enter(false)
        }
    }

    /** الضغط المطوّل: سطر جديد واحد، بلا معالجة ولا إرسال. */
    override fun onEnterLongPress() {
        val info = currentInputEditorInfo
        if (info == null || !NewlineSupport.canInsert(info.inputType, passwordField)) {
            setStatus(Labels.NO_NEWLINE, true)
            return
        }
        val selected = currentInputConnection?.getSelectedText(0)
        if (!selected.isNullOrEmpty()) {
            setStatus(Labels.SELECTION, true)
            return
        }
        input.commit("\n")
    }

    private fun sendNow() {
        lastSendTime = SystemClock.elapsedRealtime()
        val ok = input.enter(settings.sendVerified)
        if (ok) {
            // لا نمسح السجل هنا: إن تجاهلت اللعبة الأمر، تعيد ✓ إرسال النص نفسه.
            // يُمسح عند رؤية حقل فارغ أو تغير الحقل أو التطبيق.
            refreshToolbar()
        } else {
            setStatus(Labels.SEND_FAILED, true)
        }
    }

    private fun fieldIsEmpty(): Boolean {
        val ic = currentInputConnection ?: return false
        val before = ic.getTextBeforeCursor(1, 0)
        val after = ic.getTextAfterCursor(1, 0)
        return before != null && after != null && before.isEmpty() && after.isEmpty()
    }

    // ---------- شريط الأدوات ----------

    override fun onUndoClick() {
        val read = editor.read()
        if (read !is FieldTextEditor.Read.Ok) {
            setStatus(Labels.UNDO_FAILED, true)
            return
        }
        // يعمل حتى لو أُضيف نص بعد الإصلاح، ما دام الناتج سليمًا داخل الحقل
        val logical = LogicalRecovery.recover(read.snapshot.text, lastOriginal, lastFixed)
        if (logical == null) {
            setStatus(Labels.UNDO_FAILED, true)
            return
        }
        if (editor.replace(read.snapshot, logical)) {
            clearHistory()
            setStatus(Labels.UNDONE, false)
        } else {
            setStatus(Labels.UNDO_FAILED, true)
        }
    }

    override fun onModeClick() {
        if (passwordField) return
        settings = settings.copy(mode = (settings.mode + 1) % 3)
        saveAndRefresh()
    }

    override fun onStrategyClick() {
        if (passwordField) return
        val all = Strategy.values()
        settings = settings.copy(strategy = all[(settings.strategy.ordinal + 1) % all.size])
        saveAndRefresh()
    }

    override fun onSendToggleClick() {
        if (passwordField) return
        settings = settings.copy(sendVerified = !settings.sendVerified)
        saveAndRefresh()
    }

    // ---------- الإصلاح ----------

    private fun fixField(): FixOutcome {
        // الأولوية للنص المحدد إن وُجد
        val selection = editor.readSelection()
        if (selection is FieldTextEditor.SelectionRead.Ok) {
            return fixSelection(selection.context)
        }

        val read = editor.read()
        val snapshot = when (read) {
            is FieldTextEditor.Read.Ok -> read.snapshot
            is FieldTextEditor.Read.HasSelection -> {
                setStatus(Labels.SELECTION, true)
                return FixOutcome.FAILED
            }
            else -> {
                setStatus(Labels.READ_FAILED, true)
                return FixOutcome.FAILED
            }
        }
        val current = snapshot.text
        if (current.isEmpty()) {
            // حقل فارغ: لا إصلاح ولا إرسال، ونمسح ما تبقى من الرسالة السابقة
            clearHistory()
            return FixOutcome.EMPTY
        }

        // نص الحقل هو بعينه ناتج آخر إصلاح: لا شيء يُعاد
        if (current == lastFixed) {
            setStatus(Labels.NOTHING, false)
            return FixOutcome.NOTHING
        }

        // إن سبق إصلاح النص ثم أُضيف إليه شيء، نعالج النص المنطقي المستعاد
        val logical = LogicalRecovery.recover(current, lastOriginal, lastFixed) ?: current

        val result = session.process(logical, currentProfile())
        if (result.warnings.contains("ENGINE_ERROR")) {
            setStatus(Labels.ENGINE_FAILED, true)
            return FixOutcome.FAILED
        }
        if (result.warnings.contains("ALREADY_PROCESSED")) {
            // نص مشكَّل لا نعرف أصله (عُدّل من وسطه): لا نعالجه ولا نرسله
            setStatus(Labels.EDITED_INSIDE, true)
            return FixOutcome.FAILED
        }
        if (!result.changed) {
            setStatus(Labels.NOTHING, false)
            return FixOutcome.NOTHING
        }
        if (!editor.replace(snapshot, result.finalText)) {
            setStatus(Labels.REPLACE_FAILED, true)
            return FixOutcome.FAILED
        }
        lastOriginal = logical
        lastFixed = result.finalText
        setStatus(Labels.FIXED, false)
        return FixOutcome.FIXED
    }

    /** يعالج المحدد وحده. لا يُرسل شيء أبدًا بعده. */
    private fun fixSelection(context: FieldTextEditor.SelectionContext): FixOutcome {
        val result = TextProcessingCoordinator.process(context.selected, currentProfile())
        if (result.warnings.contains("ENGINE_ERROR")) {
            setStatus(Labels.ENGINE_FAILED, true)
            return FixOutcome.SELECTION
        }
        if (!result.changed) {
            setStatus(Labels.NOTHING, false)
            return FixOutcome.SELECTION
        }
        if (!editor.replaceSelection(context, result.finalText)) {
            setStatus(Labels.REPLACE_FAILED, true)
            return FixOutcome.SELECTION
        }
        lastOriginal = context.selected
        lastFixed = result.finalText
        setStatus(Labels.SELECTION_FIXED, false)
        return FixOutcome.SELECTION
    }

    private fun currentProfile() = CompatibilityProfile(
        packageName = currentPackage ?: "",
        strategy = settings.strategy,
        sendVerified = settings.sendVerified
    )

    private fun sendAvailable(): Boolean {
        val info = currentInputEditorInfo ?: return false
        return SendSupport.canSend(info.inputType, info.imeOptions, settings.sendVerified)
    }

    // ---------- واجهة ----------

    private fun saveAndRefresh() {
        store.save(currentPackage, settings)
        statusText = null
        statusWarning = false
        refreshToolbar()
    }

    private fun setStatus(text: String, warning: Boolean) {
        statusText = text
        statusWarning = warning
        refreshToolbar()
    }

    private fun refreshToolbar() {
        val view = keyboardView ?: return
        val sendOk = sendAvailable()
        val modeUnavailable = settings.mode == 1 && !passwordField && !sendOk
        val text = statusText
            ?: if (modeUnavailable) Labels.MODE1_UNAVAILABLE else (currentPackage ?: "")
        view.setToolbar(
            ToolbarState(
                undoEnabled = lastOriginal != null,
                modeLabel = Labels.MODE + settings.mode,
                strategyLabel = Labels.strategy(settings.strategy),
                sendLabel = Labels.send(settings.sendVerified),
                status = text,
                warning = statusWarning || (statusText == null && modeUnavailable)
            )
        )
        when (EnterPolicy.decide(passwordField, settings.mode, settings.strategy, sendOk)) {
            EnterAction.FIX_AND_SEND -> view.setEnterKey("\u2713", GREEN)
            EnterAction.FIX_ONLY -> view.setEnterKey(Labels.FIX, TEAL)
            else -> view.setEnterKey(null, 0)
        }
    }

    private fun renderLater() {
        keyboardView?.post { render() }
    }

    private fun render() {
        val view = keyboardView ?: return
        val layout = when {
            symbols -> SymbolsLayout.layout(
                if (language == Language.ARABIC) "\u0623\u0628" else "ABC"
            )
            language == Language.ARABIC -> ArabicLayout.layout
            shifted -> EnglishLayout.upper
            else -> EnglishLayout.lower
        }
        view.show(layout)
    }

    private fun isPasswordField(info: EditorInfo?): Boolean {
        if (info == null) return false
        val cls = info.inputType and InputType.TYPE_MASK_CLASS
        val variation = info.inputType and InputType.TYPE_MASK_VARIATION
        return when (cls) {
            InputType.TYPE_CLASS_TEXT ->
                variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                    variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
                    variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
            InputType.TYPE_CLASS_NUMBER ->
                variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
            else -> false
        }
    }

    private companion object {
        const val SEND_GUARD_MS = 700L
        const val GREEN = 0xFF2E7D32.toInt()
        const val TEAL = 0xFF00695C.toInt()
    }
}
