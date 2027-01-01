
package com.arabicsmart.keyboard.ime

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.res.Configuration
import com.arabicsmart.keyboard.keyboard.KeySizes

import android.inputmethodservice.InputMethodService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.view.inputmethod.EditorInfo
import com.arabicsmart.keyboard.display.CompatibilityProfile
import com.arabicsmart.keyboard.display.Strategy
import com.arabicsmart.keyboard.display.TextProcessingCoordinator
import com.arabicsmart.keyboard.display.TextProcessingSession
import com.arabicsmart.keyboard.keyboard.ArabicLayout
import com.arabicsmart.keyboard.keyboard.CodeLayout
import com.arabicsmart.keyboard.keyboard.ShortcutKeys
import com.arabicsmart.keyboard.keyboard.EnglishLayout
import com.arabicsmart.keyboard.keyboard.Key
import com.arabicsmart.keyboard.keyboard.KeyAction
import com.arabicsmart.keyboard.keyboard.KeyboardView
import com.arabicsmart.keyboard.keyboard.SymbolsLayout
import com.arabicsmart.keyboard.keyboard.ToolbarState
import com.arabicsmart.keyboard.clip.ClipCapture
import com.arabicsmart.keyboard.clip.ClipboardPinEntryAction
import com.arabicsmart.keyboard.clip.ClipboardPinEntryPolicy
import com.arabicsmart.keyboard.clip.ClipboardPinPolicy
import com.arabicsmart.keyboard.clip.ClipEditHost
import com.arabicsmart.keyboard.clip.ClipEditLogic
import com.arabicsmart.keyboard.clip.ClipAccessDeniedException
import com.arabicsmart.keyboard.clip.ClipAccessOperation
import com.arabicsmart.keyboard.clip.ClipOperationStart
import com.arabicsmart.keyboard.clip.ClipManager
import com.arabicsmart.keyboard.clip.ClipPinAction
import com.arabicsmart.keyboard.clip.ClipPinResult
import com.arabicsmart.keyboard.clip.ClipMessages
import com.arabicsmart.keyboard.clip.ClipAction
import com.arabicsmart.keyboard.clip.ClipPaster
import com.arabicsmart.keyboard.clip.ClipboardPanel
import com.arabicsmart.keyboard.settings.ClipEditActivity
import com.arabicsmart.keyboard.keyboard.KeyboardTheme
import com.arabicsmart.keyboard.vault.VaultError
import com.arabicsmart.keyboard.vault.VaultImeBridge
import com.arabicsmart.keyboard.vault.VaultOutcome
import com.arabicsmart.keyboard.vault.VaultPhase
import com.arabicsmart.keyboard.vault.VaultState
import com.arabicsmart.keyboard.vault.VaultPinPanel
import com.arabicsmart.keyboard.clip.FieldKey
import com.arabicsmart.keyboard.clip.ClipShareEngine
import com.arabicsmart.keyboard.clip.ClipShareDelivery
import com.arabicsmart.keyboard.clip.ShareConfirmPanel
import com.arabicsmart.keyboard.clip.ShareFlow
import com.arabicsmart.keyboard.clip.ShareFiles
import com.arabicsmart.keyboard.clip.ShareReturn
import com.arabicsmart.keyboard.clip.ClipShareMessages
import java.io.File

internal object ImeWindowSecurityPolicy {
    fun requiresSecureFlag(
        clipboardPanelVisible: Boolean,
        panelOpen: Boolean,
        exclusiveOpen: Boolean,
        allowClipboardCapture: Boolean
    ): Boolean = exclusiveOpen ||
        ((clipboardPanelVisible || panelOpen) &&
            !(clipboardPanelVisible && panelOpen && allowClipboardCapture))

    /**
     * يضبط العلم على نافذة Android التي يمررها المستدعي.
     * لا يثبت هذا المساعد وحده أن نافذة InputMethodService الفعلية محمية.
     */
    fun applyToWindow(
        window: android.view.Window,
        clipboardPanelVisible: Boolean,
        panelOpen: Boolean,
        exclusiveOpen: Boolean,
        allowClipboardCapture: Boolean
    ): Boolean {
        val secure = requiresSecureFlag(
            clipboardPanelVisible = clipboardPanelVisible,
            panelOpen = panelOpen,
            exclusiveOpen = exclusiveOpen,
            allowClipboardCapture = allowClipboardCapture
        )
        if (secure) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        return secure
    }
}

class ArabicImeService : InputMethodService(), KeyboardView.Listener {

    private enum class Language { ARABIC, ENGLISH }
    private enum class FixOutcome { FIXED, NOTHING, FAILED, SELECTION, EMPTY }

    private var keyboardView: KeyboardView? = null
    private var imeOverlayHost: FrameLayout? = null
    private var imeOverlayLayer: FrameLayout? = null
    private var serviceDestroyed = false
    private lateinit var input: InputConnectionManager
    private lateinit var editor: FieldTextEditor
    private lateinit var store: AppSettingsStore
    private lateinit var themeStore: ThemeStore
    private lateinit var layoutPrefs: LayoutPrefs
    private lateinit var cursor: CursorMover
    private lateinit var pairing: AutoPairing
    private lateinit var shortcuts: EditShortcuts

    /** Ctrl لمرة واحدة: يُستهلك مع المفتاح التالي. */
    private var ctrlArmed = false

    // الحافظة: تُزاد قيمة الرمز مع كل جلسة إدخال، فيتوقف اللصق إن تغيّر الحقل.
    private lateinit var clipManager: ClipManager
    private var vaultPinPanel: VaultPinPanel? = null
    private var deviceAuthInProgress = false
    private sealed class PendingVaultAction {
        data class OpenClipboard(val token: ClipboardAccessRequestGate.Token) : PendingVaultAction()
    }
    private val clipboardAccessRequestGate = ClipboardAccessRequestGate()
    private var pendingVaultAction: PendingVaultAction? = null
    private var entryPinSatisfiedForRequest = false
    private var clipboardAccessCheckInFlightFor: ClipboardAccessRequestGate.Token? = null
    private var clipboardSectionActive = false
    private var protectionActivityInFlight = false
    private var awaitingPolicySelection = false
    private var lockRetryInProgress = false
    private var screenOffReceiverRegistered = false

    private val screenOffReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_SCREEN_OFF) handleSystemScreenOff()
        }
    }

    private data class PendingClipPinAction(
        val clipId: Long,
        val action: ClipPinAction,
        val inputToken: Int,
        val optionsSessionToken: Long,
        val keyboard: KeyboardView,
        var pinOperationInFlight: Boolean = false
    )
    private var pendingClipPinAction: PendingClipPinAction? = null

    // رفض الوصول إلى مقطع مشفر (خزنة مقفلة/لا جلسة): رسالة حالة مفهومة بدل «تعذر القراءة» العامة.
    private val clipDenialListener: (ClipAccessDeniedException.Reason) -> Unit = { reason ->
        setStatus(ClipMessages.accessDenied(reason), true)
    }
    private lateinit var clipCapture: ClipCapture
    private lateinit var clipPaster: ClipPaster
    private lateinit var shareFiles: ShareFiles
    private var clipboardPanel: ClipboardPanel? = null
    private val shareReturn = ShareReturn()
    private val shareEngineDelegate = lazy { ClipShareEngine(this, clipManager) }
    private val shareEngine by shareEngineDelegate
    private val shareFlow = ShareFlow()
    private var shareFieldKey: String? = null

    /** يبطل اللصق/المشاركة المعلّقين فور قفل الخزنة؛ لا تُرسل دفعات نصية بعد القفل. */
    private val vaultLockListener: () -> Unit = {
        inputToken++
        if (this::clipPaster.isInitialized) {
            clipPaster.stop()
        }
        shareFlow.reset()
        shareReturn.cancel()
        invalidateClipboardAccessRequest()
        vaultPinPanel?.dispose()
        vaultPinPanel = null
        pendingClipPinAction = null
        clipboardSectionActive = false
        clipboardPanel?.dispose()
        clipboardPanel = null
        keyboardView?.closePanel()
        deviceAuthInProgress = false
        VaultImeBridge.cancelPendingReset()
        closeExclusiveAndSync()
    }
    private var inputToken = 0
    private val session = TextProcessingSession()

    private var language = Language.ARABIC
    private var shifted = false
    private var symbols = false

    private var currentPackage: String? = null
    private var currentFieldKey: String? = null
    private var passwordField = false

    // حالة جلسة الإدخال لبوابة الالتقاط: تبدأ في onStartInput وتنتهي في onFinishInput.
    private val captureSession = com.arabicsmart.keyboard.clip.CaptureSession()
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
        themeStore = ThemeStore(this)
        layoutPrefs = LayoutPrefs(this)
        cursor = CursorMover { currentInputConnection }
        pairing = AutoPairing(
            InputConnectionPairEditor { currentInputConnection },
            { SystemClock.uptimeMillis() }
        )
        shortcuts = EditShortcuts { currentInputConnection }

        clipManager = ClipManager.get(this)
        registerScreenOffReceiver()
        clipManager.addDenialListener(clipDenialListener)
        clipManager.addVaultLockListener(vaultLockListener)
        clipManager.start()

        // تنظيف ملفات المشاركة الأقدم من 24 ساعة عند بدء الخدمة (في خيط الحافظة).
        shareFiles = ShareFiles(File(cacheDir, ShareFiles.DIR_NAME)) { System.currentTimeMillis() }
        clipManager.run({ shareFiles.cleanup() }, { })

        clipCapture = ClipCapture(
            this,
            clipManager,
            { captureSession.action() },
            { text, warning -> setStatus(text, warning) }
        )
        clipCapture.start()

        clipPaster = ClipPaster(
            Handler(Looper.getMainLooper()),
            { currentInputConnection },
            { inputToken },
            { pairing.invalidate() },
            { text, warning -> setStatus(text, warning) },
            { active -> keyboardView?.setPasteActive(active) },
            { context, clipId, operation, effect ->
                clipManager.withAuthorizedEffect(context, clipId, operation, effect)
            }
        )
    }

    override fun onCreateInputView(): View {
        val overlayHost = FrameLayout(this).apply {
            isClickable = false
            isFocusable = false
        }
        val overlayLayer = FrameLayout(this).apply {
            visibility = View.INVISIBLE
            isClickable = false
            isFocusable = false
        }
        overlayHost.addView(
            overlayLayer,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        val view = KeyboardView(this, this, overlayHost)
        view.applyTheme(themeStore.load())
        view.applySizes(layoutPrefs.load(resources.configuration.orientation))
        keyboardView = view
        imeOverlayHost = overlayHost
        imeOverlayLayer = overlayLayer

        val inputRoot = FrameLayout(this)
        inputRoot.addView(
            view,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        inputRoot.addView(
            overlayHost,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        render()
        refreshToolbar()
        syncClipboardWindowSecurity()

        return inputRoot
    }

    /**
     * يحمي نافذة حوار InputMethodService فقط عند وجود سطح حافظة حساس.
     * مصدر الحقيقة هو حالة KeyboardView الحية؛ لا توجد نسخة حالة موازية قابلة للانحراف.
     */
    private fun syncClipboardWindowSecurity() {
        val imeWindow = getWindow().window ?: return
        val keyboard = keyboardView
        val clipboardPanelVisible = clipboardPanel?.let { panel ->
            keyboard != null &&
                keyboard.isPanelOpen() &&
                !keyboard.isExclusiveOpen() &&
                panel.view.parent === keyboard &&
                panel.view.visibility == View.VISIBLE
        } == true
        val allowClipboardCapture =
            applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
        val secure = ImeWindowSecurityPolicy.requiresSecureFlag(
            clipboardPanelVisible = clipboardPanelVisible,
            panelOpen = keyboard?.isPanelOpen() == true,
            exclusiveOpen = keyboard?.isExclusiveOpen() == true,
            allowClipboardCapture = allowClipboardCapture
        )
        if (secure) imeWindow.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        else imeWindow.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }

    private fun registerScreenOffReceiver() {
        if (screenOffReceiverRegistered) return
        val filter = IntentFilter(Intent.ACTION_SCREEN_OFF)
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(screenOffReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(screenOffReceiver, filter)
        }
        screenOffReceiverRegistered = true
    }

    private fun unregisterScreenOffReceiver() {
        if (!screenOffReceiverRegistered) return
        try { unregisterReceiver(screenOffReceiver) } catch (_: Exception) { }
        screenOffReceiverRegistered = false
    }

    private fun openProtectionSettings(forPolicySelection: Boolean = false) {
        try {
            protectionActivityInFlight = true
            if (forPolicySelection) awaitingPolicySelection = true
            VaultImeBridge.openProtectionSettings(this)
        } catch (_: Exception) {
            protectionActivityInFlight = false
            if (forPolicySelection) awaitingPolicySelection = false
            setStatus("تعذر فتح إعدادات حماية الحافظة.", true)
        }
    }

    private fun invalidateClipboardAccessRequest() {
        clipboardAccessRequestGate.invalidate()
        clipboardAccessCheckInFlightFor = null
        pendingVaultAction = null
        entryPinSatisfiedForRequest = false
    }

    /** يُبطل محتويات الحافظة وعملياتها قبل انتظار تحضير المسودات. */
    private fun hideClipboardForLock() {
        inputToken++
        if (this::clipPaster.isInitialized) clipPaster.stop()
        if (shareEngineDelegate.isInitialized()) shareEngine.cancel()
        shareFlow.reset()
        shareReturn.cancel()
        vaultPinPanel?.dispose()
        vaultPinPanel = null
        invalidateClipboardAccessRequest()
        pendingClipPinAction = null
        clipboardPanel?.dispose()
        clipboardPanel = null
        keyboardView?.closeExclusive()
        keyboardView?.closePanel()
        clipboardSectionActive = false
        syncClipboardWindowSecurity()
    }

    private fun handleSystemScreenOff() {
        if (serviceDestroyed) return
        if (!ClipboardPinEntryPolicy.shouldRelockOnScreenOff(clipManager.pinPolicyStore.load())) return

        val accessBlocked = VaultImeBridge.blockAccessUntilLock(this, preserveOnFailure = true)
        entryPinSatisfiedForRequest = false
        invalidateClipboardAccessRequest()
        hideClipboardForLock()
        if (!accessBlocked) {
            setStatus("تعذر إنشاء حاجز الوصول بعد قفل الشاشة؛ بقيت الحافظة مخفية ولم يبدأ القفل.", true)
            return
        }
        if (lockRetryInProgress) return
        lockRetryInProgress = true
        VaultImeBridge.lock(this) { outcome ->
            lockRetryInProgress = false
            if (serviceDestroyed) return@lock
            if (!(outcome.ok && outcome.state.phase == VaultPhase.LOCKED) ||
                VaultImeBridge.isAccessBlockedUntilLock(this)
            ) {
                setStatus("تعذر إغلاق جلسة الحافظة بعد قفل الشاشة. بقي الوصول محجوبًا؛ أعد المحاولة عند العودة.", true)
            }
        }
    }

    private fun closeExclusiveAndSync() {
        keyboardView?.closeExclusive()
        syncClipboardWindowSecurity()
    }

    private fun closeExclusiveAndSync(expectedView: View) {
        keyboardView?.closeExclusive(expectedView)
        syncClipboardWindowSecurity()
    }

    override fun onStartInput(attribute: EditorInfo?, restarting: Boolean) {
        super.onStartInput(attribute, restarting)

        // تُحدَّث الحالة في بداية الجلسة، قبل أي محاولة التقاط.
        captureSession.start(attribute?.inputType)
        passwordField = isPasswordField(attribute)
    }

    override fun onFinishInput() {
        // انتهت الجلسة: لا يستخدم مستمع الحافظة سياقًا قديمًا، ويتوقف أي لصق جارٍ.
        captureSession.finish()
        inputToken++

        super.onFinishInput()
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)

        keyboardView?.applyTheme(themeStore.load())
        keyboardView?.applySizes(layoutPrefs.load(resources.configuration.orientation))

        val pkg = info?.packageName
        val fieldKey = pkg + ":" + (info?.fieldId ?: 0)

        // ذاكرة الجلسة تُمسح عند تغير التطبيق أو الحقل.
        if (fieldKey != currentFieldKey) {
            clearHistory()
            lastSendTime = 0L
        }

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
        ctrlArmed = false

        pairing.setCodeMode(settings.codeMode)
        updatePairing(info, true)

        inputToken++
        if (pendingClipPinAction != null) {
            pendingClipPinAction = null
            if (!deviceAuthInProgress) {
                val pendingPinPanel = vaultPinPanel
                pendingPinPanel?.dispose()
                if (vaultPinPanel === pendingPinPanel) vaultPinPanel = null
                invalidateClipboardAccessRequest()
                if (pendingPinPanel != null) closeExclusiveAndSync(pendingPinPanel.view)
                else syncClipboardWindowSecurity()
            }
        }

        // العودة من نافذة المشاركة: الحالة تُسلَّم مرة واحدة فقط وبشرط تطابق قرائن الحقل وضمن المدة.
        val key = FieldKey.of(
            pkg,
            info?.fieldId ?: 0,
            info?.fieldName,
            info?.inputType ?: 0,
            info?.imeOptions ?: 0,
            info?.actionId ?: 0
        )
        shareFieldKey = key

        // لا تستعاد عند العودة من المشاركة إلا قائمة الحافظة، وبقرينة الحقل والمهلة فقط.
        val returningFromProtection = protectionActivityInFlight
        val returnToList = if (passwordField) {
            shareReturn.cancel()
            false
        } else {
            shareReturn.consume(key, SystemClock.elapsedRealtime())
        }

        if (returnToList && keyboardView?.isExclusiveOpen() == true && shareFlow.returned()) {
            closeExclusiveAndSync()
        } else if (returningFromProtection) {
            protectionActivityInFlight = false
            keyboardView?.post {
                clipboardPanel?.revalidateAccessOnResume()
                syncClipboardWindowSecurity()
            }
        } else {
            closeClipPanels()
            if (returnToList) {
                keyboardView?.post {
                    if (!passwordField && shareFieldKey == key) showClipList()
                }
            }
        }

        val activePinPanel = vaultPinPanel
        if (activePinPanel != null) {
            keyboardView?.post {
                val currentView = keyboardView
                if (vaultPinPanel === activePinPanel && currentView != null && !currentView.isExclusiveOpen()) {
                    currentView.showExclusive(activePinPanel.view)
                    syncClipboardWindowSecurity()
                }
            }
        }

        clipCapture.newSession()
        clipCapture.checkNow()

        render()
        refreshToolbar()
    }

    /** الأقواس تعمل فقط للتطبيق الذي فعّلها وفي حقول النص العادية. */
    private fun updatePairing(info: EditorInfo?, newSession: Boolean) {
        val eligible = settings.autoPairs &&
            !passwordField &&
            info != null &&
            AutoPairing.eligibleField(info.inputType, passwordField)

        if (newSession) {
            pairing.startSession(
                eligible,
                info?.initialSelStart ?: -1,
                info?.initialSelEnd ?: -1
            )
        } else {
            pairing.setEligible(eligible)
        }
    }

    override fun onUpdateSelection(
        oldSelStart: Int,
        oldSelEnd: Int,
        newSelStart: Int,
        newSelEnd: Int,
        candidatesStart: Int,
        candidatesEnd: Int
    ) {
        super.onUpdateSelection(
            oldSelStart,
            oldSelEnd,
            newSelStart,
            newSelEnd,
            candidatesStart,
            candidatesEnd
        )

        pairing.onSelectionUpdate(newSelStart, newSelEnd)
    }

    private fun clearHistory() {
        session.clear()
        lastOriginal = null
        lastFixed = null
    }

    // ---------- المفاتيح ----------

    private fun clearStatusForKey() {
        if (statusText != null) {
            statusText = null
            statusWarning = false
            refreshToolbar()
        }
    }

    override fun onKey(key: Key) {
        clearStatusForKey()

        // Ctrl يُستهلك مع المفتاح التالي؛ تبديل الصفحة أو Shift لا يستهلكه.
        if (ctrlArmed) {
            when (key.action) {
                KeyAction.CHAR,
                KeyAction.CTRL,
                KeyAction.SHIFT,
                KeyAction.SHOW_SYMBOLS,
                KeyAction.SHOW_LETTERS -> Unit

                else -> {
                    ctrlArmed = false
                    renderLater()
                }
            }
        }

        when (key.action) {
            KeyAction.CHAR -> {
                if (ctrlArmed) {
                    applyCtrlToChar(key.output)
                } else if (!pairing.onChar(key.output)) {
                    input.commit(key.output)
                }

                if ((language == Language.ENGLISH || settings.codeMode) && shifted) {
                    shifted = false
                    renderLater()
                }
            }

            KeyAction.SPACE -> {
                if (!pairing.onChar(" ")) {
                    input.commit(" ")
                }
            }

            // الضغطة الأولى تحذف مجموعة محارف واحدة.
            KeyAction.BACKSPACE -> {
                if (!pairing.onBackspace()) {
                    input.deleteBackward()
                }
            }

            KeyAction.ENTER -> {
                pairing.invalidate()
                onEnterPressed()
            }

            KeyAction.SHIFT -> {
                shifted = !shifted
                renderLater()
            }

            KeyAction.SWITCH_LANGUAGE -> {
                // داخل وضع المبرمج هذا المفتاح يخرج من الوضع ولا يبدّل اللغة.
                if (settings.codeMode) {
                    exitCodeMode()
                    return
                }

                language =
                    if (language == Language.ARABIC) {
                        Language.ENGLISH
                    } else {
                        Language.ARABIC
                    }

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

            KeyAction.TAB -> {
                if (!pairing.onChar("\t")) {
                    input.commit("\t")
                }
            }

            KeyAction.CTRL -> {
                // لا يُسلَّح Ctrl دون اتصال إدخال.
                ctrlArmed = !ctrlArmed && currentInputConnection != null
                renderLater()
            }

            // نتيجة الإرسال تعني قبول الطلب فقط لا تنفيذ التطبيق له.
            KeyAction.SHORTCUT -> {
                pairing.invalidate()
                shortcuts.perform(key.output)
            }
        }
    }

    /**
     * تكرار الحذف أثناء الإمساك.
     * يحدد KeyboardView متى يتحول من حذف المحارف إلى حذف الوحدات.
     */
    override fun onBackspaceRepeat(wordMode: Boolean) {
        clearStatusForKey()
        pairing.invalidate()
        input.deleteBackward(wordMode)
    }

    /** اختيار بديل أو علامة تشكيل من قائمة الضغط المطوّل على حرف. */
    override fun onAlternateSelected(text: String, replaceBase: Boolean) {
        clearStatusForKey()

        // الحرف الأصلي كُتب عند اللمس، فالبديل يستبدله والتشكيل يُضاف بعده
        if (replaceBase) {
            when (pairing.beforeReplaceBase()) {
                // الحرف الأصلي أنشأ زوجًا لم يعد مؤكدًا: لا نغيّر شيئًا.
                ReplaceDecision.CANCEL -> return

                // حُذف الزوج كله؛ يُدرج البديل (وقد يُنشئ زوجه هو).
                ReplaceDecision.PAIR_REMOVED -> {
                    if (!pairing.onChar(text)) {
                        input.commit(text)
                    }

                    return
                }

                ReplaceDecision.NORMAL -> {
                    input.deleteBackward()
                    input.commit(text)
                    pairing.noteReplaced(1, text.length)
                    return
                }
            }
        }

        if (!pairing.onChar(text)) {
            input.commit(text)
        }
    }

    private fun enterAction(): EnterAction =
        EnterPolicy.decide(
            passwordField,
            settings.mode,
            settings.strategy,
            sendAvailable()
        )

    private fun onEnterPressed() {
        // وضع المبرمج: سطر جديد دائمًا، دون إصلاح أو إرسال أو إجراء المحرر.
        if (settings.codeMode) {
            input.commit("\n")
            return
        }

        val action = enterAction()

        if (action == EnterAction.PLAIN_ENTER) {
            input.enter(false)
            return
        }

        // لا إرسال مزدوج: تُتجاهل الضغطة القريبة من إرسال ناجح سابق.
        // لا تمنع هذه الحماية أول إرسال بعد تشغيل الجهاز.
        if (
            lastSendTime > 0L &&
            SystemClock.elapsedRealtime() - lastSendTime < SEND_GUARD_MS
        ) {
            return
        }

        when (action) {
            EnterAction.SEND_ONLY -> {
                if (fieldIsBlank()) {
                    clearHistory()
                } else {
                    sendNow()
                }
            }

            EnterAction.FIX_AND_SEND -> {
                val outcome = fixField()

                if (
                    outcome == FixOutcome.FIXED ||
                    outcome == FixOutcome.NOTHING
                ) {
                    sendNow()
                }
            }

            EnterAction.FIX_ONLY -> fixField()

            EnterAction.PLAIN_ENTER -> input.enter(false)
        }
    }

    /**
     * الضغط المطوّل:
     * محاولة إدراج سطر واحد، دون معالجة النص أو إرسال الرسالة.
     */
    override fun onEnterLongPress() {
        pairing.invalidate()

        // في وضع المبرمج الإدخال سطر جديد فقط؛ لا شيء للضغط المطوّل.
        if (settings.codeMode) return

        val info = currentInputEditorInfo

        if (
            info == null ||
            !NewlineSupport.canAttempt(info.inputType, passwordField)
        ) {
            setStatus(Labels.NO_NEWLINE, true)
            return
        }

        when (NewlineSupport.insertLineBreak(currentInputConnection)) {
            NewlineSupport.InsertResult.INSERTED -> {
                statusText = null
                statusWarning = false
                refreshToolbar()
            }

            NewlineSupport.InsertResult.SELECTION -> {
                setStatus(Labels.SELECTION, true)
            }

            NewlineSupport.InsertResult.NO_CONNECTION,
            NewlineSupport.InsertResult.REJECTED -> {
                setStatus(Labels.NO_NEWLINE, true)
            }

            NewlineSupport.InsertResult.UNVERIFIED -> {
                setStatus(Labels.NEWLINE_UNVERIFIED, true)
            }
        }
    }

    private fun sendNow() {
        val ok = input.enter(settings.sendVerified)

        if (ok) {
            // تُسجّل المهلة بعد قبول عملية الإرسال، لا قبلها.
            lastSendTime = SystemClock.elapsedRealtime()

            // لا نمسح السجل هنا: إن تجاهلت اللعبة الأمر،
            // تعيد ✓ إرسال النص نفسه.
            // يُمسح عند رؤية حقل فارغ أو تغير الحقل أو التطبيق.
            setStatus(Labels.SENT, false)
        } else {
            setStatus(Labels.SEND_FAILED, true)
        }
    }

    /**
     * true فقط إذا أمكن قراءة أجزاء الحقل وكانت كلها فراغات.
     * عند تعذر القراءة لا نفترض أن الحقل فارغ.
     */
    private fun fieldIsBlank(): Boolean {
        val ic = currentInputConnection ?: return false

        val before = ic.getTextBeforeCursor(FIELD_CHECK_LIMIT, 0)
            ?: return false

        val after = ic.getTextAfterCursor(FIELD_CHECK_LIMIT, 0)
            ?: return false

        if (
            before.length >= FIELD_CHECK_LIMIT ||
            after.length >= FIELD_CHECK_LIMIT
        ) {
            return false
        }

        val selected = ic.getSelectedText(0)?.toString().orEmpty()

        return (before.toString() + selected + after.toString()).isBlank()
    }

    // ---------- شريط الأدوات ----------

    override fun onUndoClick() {
        pairing.invalidate()
        val read = editor.read()

        if (read !is FieldTextEditor.Read.Ok) {
            setStatus(Labels.UNDO_FAILED, true)
            return
        }

        // يعمل حتى لو أُضيف نص بعد الإصلاح،
        // ما دام الناتج سليمًا داخل الحقل.
        val logical = LogicalRecovery.recover(
            read.snapshot.text,
            lastOriginal,
            lastFixed
        )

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

        settings = settings.copy(
            strategy = all[(settings.strategy.ordinal + 1) % all.size]
        )

        saveAndRefresh()
    }

    override fun onDirectionClick() {
        if (passwordField) return

        val next = if (settings.strategy == Strategy.LEGACY_VISUAL_RTL) {
            Strategy.NATIVE_UNICODE
        } else {
            Strategy.LEGACY_VISUAL_RTL
        }

        settings = settings.copy(strategy = next)
        saveAndRefresh()
    }

    override fun onCursorMove(steps: Int) {
        pairing.invalidate()
        cursor.move(steps)
    }

    override fun onCodeClick() {
        if (passwordField) return

        val next = !settings.codeMode

        settings = settings.copy(codeMode = next)
        shifted = false
        symbols = false
        ctrlArmed = false
        pairing.setCodeMode(next)
        saveAndRefresh()
        render()
    }

    private fun exitCodeMode() {
        settings = settings.copy(codeMode = false)
        shifted = false
        symbols = false
        ctrlArmed = false
        pairing.setCodeMode(false)
        saveAndRefresh()
        renderLater()
    }

    /** Ctrl + مفتاح حرفي: يُرسل اختصارًا إن كان للرمز مفتاح، وإلا يُستهلك Ctrl ويُدرج الرمز عاديًا. */
    private fun applyCtrlToChar(text: String) {
        ctrlArmed = false
        renderLater()

        if (currentInputConnection == null) return

        val c = text.singleOrNull()
        val code = if (c != null) ShortcutKeys.keyCodeFor(c) else null

        if (c != null && code != null) {
            pairing.invalidate()
            shortcuts.sendCtrlCombo(code, ShortcutKeys.needsShift(c))
        } else if (!pairing.onChar(text)) {
            input.commit(text)
        }
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        super.onFinishInputView(finishingInput)
        ctrlArmed = false
        inputToken++
        pendingClipPinAction = null

        // إغلاق لوحة المفاتيح لا يمس سجل المهلة الدائم؛ ينظف فقط الواجهة والعملية المعلقة.
        if (!deviceAuthInProgress) {
            val activePinPanel = vaultPinPanel
            if (activePinPanel != null) {
                activePinPanel.dispose()
                if (vaultPinPanel === activePinPanel) vaultPinPanel = null
                invalidateClipboardAccessRequest()
                VaultImeBridge.cancelPendingReset()
                closeExclusiveAndSync(activePinPanel.view)
            }
        }
        // لا يُمسح العلم لمجرد إخفاء نافذة IME: تُفحص الأسطح الباقية فعليًا.
        syncClipboardWindowSecurity()
    }

    override fun onWindowShown() {
        super.onWindowShown()
        syncClipboardWindowSecurity()
        if (awaitingPolicySelection) {
            awaitingPolicySelection = false
            if (clipManager.pinPolicyStore.load() != null) continuePendingClipboardAccess()
            else setStatus("اختر سياسة طلب الرقم السري من إعدادات الحماية قبل فتح الحافظة.", true)
        } else if (pendingVaultAction != null) {
            continuePendingClipboardAccess()
        } else {
            clipboardPanel?.revalidateAccessOnResume()
        }
    }

    override fun onDestroy() {
        serviceDestroyed = true
        unregisterScreenOffReceiver()
        val activePinPanel = vaultPinPanel
        activePinPanel?.dispose()
        vaultPinPanel = null
        if (activePinPanel != null) keyboardView?.closeExclusive(activePinPanel.view)
        clipManager.removeDenialListener(clipDenialListener)
        clipManager.removeVaultLockListener(vaultLockListener)
        invalidateClipboardAccessRequest()
        pendingClipPinAction = null
        clipboardSectionActive = false
        deviceAuthInProgress = false
        VaultImeBridge.cancelPendingReset()
        clipboardPanel?.dispose()
        clipboardPanel = null
        if (shareEngineDelegate.isInitialized()) {
            shareEngine.dispose()
        }
        clipPaster.stop()
        clipCapture.stop()
        imeOverlayLayer?.removeAllViews()
        imeOverlayLayer?.visibility = View.INVISIBLE
        imeOverlayHost?.visibility = View.GONE
        keyboardView = null
        imeOverlayLayer = null
        imeOverlayHost = null
        super.onDestroy()
    }

    override fun onClipboardClick() {
        val view = keyboardView ?: return

        if (view.isPanelOpen()) {
            closeClipPanels()
            return
        }

        if (passwordField) {
            setStatus(ClipMessages.PASSWORD_BLOCKED, true)
            return
        }

        requestClipboardAccess()
    }

    /** يبدأ PIN فرديًا بعد التحقق من UNLOCKED والجلسة الحية ونافذة الخيارات المالكة للطلب. */
    private fun requestClipPinAction(id: Long, action: ClipPinAction) {
        if (serviceDestroyed || passwordField) {
            setStatus(ClipMessages.PASSWORD_BLOCKED, true)
            return
        }
        val keyboard = keyboardView ?: return
        invalidateClipboardAccessRequest()

        val optionsSessionToken = clipboardPanel?.optionsSessionTokenForPin(id)
        if (optionsSessionToken == null) {
            pendingClipPinAction = null
            return
        }

        val request = PendingClipPinAction(
            clipId = id,
            action = action,
            inputToken = inputToken,
            optionsSessionToken = optionsSessionToken,
            keyboard = keyboard
        )
        pendingClipPinAction = request

        VaultImeBridge.refresh(this) { outcome ->
            if (pendingClipPinAction !== request) return@refresh
            if (!isCurrentPendingClipPinRequest(request, keyboard)) {
                if (pendingClipPinAction === request) pendingClipPinAction = null
                return@refresh
            }

            if (outcome.state.phase != VaultPhase.UNLOCKED) {
                pendingClipPinAction = null
                setStatus("افتح الخزنة أولًا ثم أعد محاولة قفل المقطع أو فتحه.", true)
                return@refresh
            }

            showVaultPin(outcome)
            vaultPinPanel?.showMessage(
                if (action == ClipPinAction.LOCK) "أدخل الرقم السري لتأكيد قفل المقطع"
                else "أدخل الرقم السري لفتح قفل المقطع"
            )
        }
    }

    private fun isCurrentPendingClipPinRequest(
        request: PendingClipPinAction,
        keyboard: KeyboardView
    ): Boolean =
        !serviceDestroyed &&
            pendingClipPinAction === request &&
            request.inputToken == inputToken &&
            !passwordField &&
            keyboardView === keyboard &&
            request.keyboard === keyboard &&
            keyboard.isPanelOpen() &&
            clipboardPanel?.isOptionsSessionCurrent(
                request.clipId,
                request.optionsSessionToken
            ) == true

    private fun isCurrentClipPinRequest(
        request: PendingClipPinAction,
        panel: VaultPinPanel
    ): Boolean =
        !serviceDestroyed &&
            pendingClipPinAction === request &&
            vaultPinPanel === panel &&
            request.inputToken == inputToken &&
            !passwordField &&
            keyboardView === request.keyboard &&
            request.keyboard.isExclusiveShowing(panel.view) &&
            clipboardPanel?.isOptionsSessionCurrent(
                request.clipId,
                request.optionsSessionToken
            ) == true

    private fun submitPendingClipPin(
        request: PendingClipPinAction,
        panel: VaultPinPanel,
        pin: CharArray
    ) {
        if (!isCurrentClipPinRequest(request, panel)) {
            pin.fill('\u0000')
            if (pendingClipPinAction === request && vaultPinPanel === panel) {
                pendingClipPinAction = null
            }
            return
        }

        if (request.pinOperationInFlight) {
            pin.fill('\u0000')
            return
        }
        request.pinOperationInFlight = true
        clipManager.runPinOperation(request.clipId, request.action, pin) { result ->
            request.pinOperationInFlight = false
            if (!isCurrentClipPinRequest(request, panel)) return@runPinOperation

            when (result) {
                ClipPinResult.Success -> {
                    pendingClipPinAction = null
                    panel.dispose()
                    if (vaultPinPanel === panel) vaultPinPanel = null
                    closeExclusiveAndSync(panel.view)
                    clipboardPanel?.refreshOptionsAfterPin(request.clipId)
                }
                ClipPinResult.NotApplicable ->
                    panel.showMessage("تعذر تنفيذ العملية على هذا المقطع. لم تتغير بياناته.", true)
                is ClipPinResult.AccessDenied ->
                    panel.showMessage(ClipMessages.accessDenied(result.reason), true)
                is ClipPinResult.VaultFailure -> {
                    val retry = maxOf(0L, result.retryAfterMillis)
                    panel.showOutcome(
                        VaultOutcome(
                            result.error,
                            retry,
                            VaultState(VaultPhase.UNLOCKED, retryAfterMillis = retry)
                        )
                    )
                }
                ClipPinResult.Failed ->
                    panel.showMessage("تعذر إكمال العملية. لم تتغير بيانات المقطع.", true)
            }
        }
    }

    /** لا تظهر القائمة المشفرة قبل وجود جلسة خزنة مفتوحة. العملية المعلقة هنا هي فتح الحافظة فقط. */
    private fun requestClipboardAccess() {
        pendingClipPinAction = null
        val token = clipboardAccessRequestGate.begin()
        pendingVaultAction = PendingVaultAction.OpenClipboard(token)
        entryPinSatisfiedForRequest = false
        continuePendingClipboardAccess()
    }

    private fun continuePendingClipboardAccess() {
        val request = pendingVaultAction as? PendingVaultAction.OpenClipboard ?: return
        val token = request.token
        if (serviceDestroyed ||
            !clipboardAccessRequestGate.isCurrent(token) ||
            clipboardAccessCheckInFlightFor === token ||
            lockRetryInProgress
        ) return

        if (VaultImeBridge.isAccessBlockedUntilLock(this)) {
            lockRetryInProgress = true
            VaultImeBridge.lock(this) { outcome ->
                lockRetryInProgress = false
                if (serviceDestroyed ||
                    !clipboardAccessRequestGate.isCurrent(token) ||
                    pendingVaultAction !== request
                ) return@lock
                if (outcome.ok && outcome.state.phase == VaultPhase.LOCKED &&
                    !VaultImeBridge.isAccessBlockedUntilLock(this)
                ) continuePendingClipboardAccess()
                else setStatus("تعذر إغلاق جلسة الحافظة بأمان؛ لا يمكن عرض محتواها حتى نجاح إعادة المحاولة.", true)
            }
            return
        }

        clipboardAccessCheckInFlightFor = token
        VaultImeBridge.refresh(this) { outcome ->
            if (serviceDestroyed ||
                !clipboardAccessRequestGate.isCurrent(token) ||
                pendingVaultAction !== request ||
                clipboardAccessCheckInFlightFor !== token
            ) return@refresh

            if (clipboardAccessCheckInFlightFor === token) {
                clipboardAccessCheckInFlightFor = null
            }
            when (ClipboardPinEntryPolicy.decide(
                outcome.state.phase,
                clipManager.pinPolicyStore.load(),
                entryPinSatisfiedForRequest
            )) {
                ClipboardPinEntryAction.OPEN -> showClipList()
                ClipboardPinEntryAction.UNLOCK -> showVaultPin(outcome, verifyCurrentSession = false)
                ClipboardPinEntryAction.VERIFY -> showVaultPin(outcome, verifyCurrentSession = true)
                ClipboardPinEntryAction.REQUIRE_POLICY -> openProtectionSettings(forPolicySelection = true)
                ClipboardPinEntryAction.DENY -> {
                    if (outcome.state.fault.recoverableByDeviceReset) showVaultPin(outcome, verifyCurrentSession = false)
                    else {
                        invalidateClipboardAccessRequest()
                        setStatus("تعذر فتح الحافظة المحمية. راجع إعدادات الحماية.", true)
                    }
                }
            }
        }
    }

    /** يبقي الإجراء معلقًا حتى اجتياز سياسة الدخول، ولا يعرض القائمة مباشرة. */
    private fun resumePendingVaultAction() {
        val request = pendingVaultAction as? PendingVaultAction.OpenClipboard ?: return
        if (!clipboardAccessRequestGate.isCurrent(request.token)) return
        entryPinSatisfiedForRequest = true
        continuePendingClipboardAccess()
    }

    private fun lockClipboardGlobally() {
        if (!VaultImeBridge.blockAccessUntilLock(this, preserveOnFailure = false)) {
            openProtectionSettings()
            return
        }
        hideClipboardForLock()
        lockRetryInProgress = true
        VaultImeBridge.lock(this) { outcome ->
            lockRetryInProgress = false
            if (serviceDestroyed) return@lock
            if (outcome.ok && outcome.state.phase == VaultPhase.LOCKED) {
                setStatus("تم قفل الحافظة.", false)
            } else {
                VaultImeBridge.clearAccessBlockAfterRejectedManualLock(this)
                setStatus("لم يُقفل قسم الحافظة؛ ما زالت الجلسة مفتوحة. أعد فتح الحافظة وحاول مجددًا.", true)
            }
        }
    }

    private fun showVaultPin(initial: VaultOutcome, verifyCurrentSession: Boolean = false) {
        if (serviceDestroyed) return
        val keyboard = keyboardView ?: return
        val individualPinRequest = pendingClipPinAction
        vaultPinPanel?.dispose()

        lateinit var panel: VaultPinPanel
        panel = VaultPinPanel(
            this,
            { keyboardView?.currentTheme() ?: KeyboardTheme.DEFAULT },
            object : VaultPinPanel.Callbacks {
                override fun onUnlock(pin: CharArray) {
                    if (serviceDestroyed ||
                        vaultPinPanel !== panel ||
                        !keyboard.isExclusiveShowing(panel.view)
                    ) {
                        pin.fill('\u0000')
                        return
                    }
                    if (individualPinRequest != null) {
                        if (pendingClipPinAction !== individualPinRequest) {
                            pin.fill('\u0000')
                            return
                        }
                        submitPendingClipPin(individualPinRequest, panel, pin)
                        return
                    }

                    val completeEntry: (VaultOutcome) -> Unit = { outcome ->
                        if (!serviceDestroyed && vaultPinPanel === panel && keyboard.isExclusiveShowing(panel.view)) {
                            if (outcome.ok) {
                                panel.dispose()
                                if (vaultPinPanel === panel) vaultPinPanel = null
                                closeExclusiveAndSync(panel.view)
                                resumePendingVaultAction()
                            } else panel.showOutcome(outcome)
                        }
                    }
                    if (verifyCurrentSession) {
                        VaultImeBridge.verifyPinForCurrentSession(this@ArabicImeService, pin, completeEntry)
                    } else {
                        VaultImeBridge.unlock(this@ArabicImeService, pin, completeEntry)
                    }
                }

                override fun onReset(pin: CharArray) {
                    if (serviceDestroyed ||
                        vaultPinPanel !== panel ||
                        !keyboard.isExclusiveShowing(panel.view)
                    ) {
                        pin.fill('\u0000')
                        return
                    }
                    beginDeviceVerifiedReset(pin, panel)
                }

                override fun onBack() {
                    if (serviceDestroyed ||
                        vaultPinPanel !== panel ||
                        !keyboard.isExclusiveShowing(panel.view)
                    ) return
                    VaultImeBridge.cancelPendingReset()
                    deviceAuthInProgress = false
                    pendingClipPinAction = null
                    panel.dispose()
                    vaultPinPanel = null
                    invalidateClipboardAccessRequest()
                    closeExclusiveAndSync(panel.view)
                }

                override fun onRetryWindowEnded() {
                    if (serviceDestroyed ||
                        vaultPinPanel !== panel ||
                        !keyboard.isExclusiveShowing(panel.view)
                    ) return
                    VaultImeBridge.refresh(this@ArabicImeService) { latest ->
                        if (!serviceDestroyed &&
                            vaultPinPanel === panel &&
                            keyboard.isExclusiveShowing(panel.view)
                        ) panel.showState(latest.state)
                    }
                }
            }
        )
        vaultPinPanel = panel
        val secureWindow = getWindow().window
        if (secureWindow != null) ImeWindowSecurityPolicy.applyToWindow(
            secureWindow, clipboardPanelVisible = false,
            panelOpen = keyboard.isPanelOpen(), exclusiveOpen = true,
            allowClipboardCapture = applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
        )
        keyboard.showExclusive(panel.view)
        panel.showState(initial.state)
        syncClipboardWindowSecurity()
    }

    /** تُطلب مصادقة Android الرسمية عبر مضيف واجهة الإدارة الحالي؛ لا يمر PIN عبر Intent أو Bundle. */
    private fun beginDeviceVerifiedReset(pin: CharArray, panel: VaultPinPanel) {
        // اختيار إعادة التعيين يلغي الطلب الفردي؛ لن ينفذ تلقائيًا بالرقم الجديد.
        pendingClipPinAction = null
        deviceAuthInProgress = true
        VaultImeBridge.requestDeviceVerifiedReset(this, pin) { result ->
            deviceAuthInProgress = false
            if (serviceDestroyed ||
                vaultPinPanel !== panel ||
                keyboardView?.isExclusiveShowing(panel.view) != true
            ) return@requestDeviceVerifiedReset
            val auth = result.authOutcome
            if (auth != null) {
                panel.showMessage(
                    if (auth == com.arabicsmart.keyboard.vault.AuthOutcome.CANCELED)
                        "أُلغيت مصادقة الجهاز؛ لم يتغير الرقم السري."
                    else "تعذرت مصادقة الجهاز؛ لم يتغير الرقم السري.",
                    true
                )
                return@requestDeviceVerifiedReset
            }

            val outcome = result.vaultOutcome
            if (outcome == null) {
                panel.showMessage("تعذرت استعادة الوصول. أعد المحاولة.", true)
            } else if (outcome.ok) {
                panel.dispose()
                if (vaultPinPanel === panel) vaultPinPanel = null
                closeExclusiveAndSync(panel.view)
                // لا يُنفَّذ القفل/الفتح الفردي بعد إعادة تعيين PIN؛ يلزم اختيار وإدخال جديدان.
                resumePendingVaultAction()
            } else {
                panel.showOutcome(outcome)
            }
        }
    }

    private fun showClipList() {
        if (VaultImeBridge.isAccessBlockedUntilLock(this)) return
        if (!VaultImeBridge.isUnlocked(this)) return
        val view = keyboardView ?: return

        clipboardPanel?.dispose()
        clipboardPanel = null

        val panel = ClipboardPanel(
            this,
            { view.currentTheme() },
            clipManager,
            object : ClipboardPanel.Callbacks {
                override fun isClipboardAccessValid(): Boolean =
                    VaultImeBridge.isUnlocked(this@ArabicImeService) &&
                        !VaultImeBridge.isAccessBlockedUntilLock(this@ArabicImeService)

                override fun onBack() {
                    closeClipPanels()
                }

                override fun onPaste(id: Long) {
                    // الرمز يُلتقط الآن عند ضغط المستخدم، قبل القراءة غير المتزامنة.
                    val tokenAtClick = inputToken
                    closeClipPanels()
                    pasteClip(id, tokenAtClick)
                }

                override fun onEdit(id: Long) {
                    openEditScreen(id)
                }

                override fun onNewClip() {
                    // الـActivity نفسها بهدف NEW_CLIP: شاشة حية تتلقى الطلب عبر آلية الانتقال القائمة.
                    openEditScreen(ClipEditLogic.NEW_CLIP_KEY)
                }

                override fun onShare(id: Long) {
                    // مسار مشاركة واحد: تأكيد مستقل ثم تجهيز وإطلاق، والقائمة محفوظة خلفه بموضعها.
                    requestShare(id)
                }

                override fun onLock(id: Long) {
                    requestClipPinAction(id, ClipPinAction.LOCK)
                }

                override fun onUnlock(id: Long) {
                    requestClipPinAction(id, ClipPinAction.UNLOCK)
                }

                override fun onLockSettings() {
                    openProtectionSettings()
                }

                override fun onGlobalLock() {
                    if (VaultImeBridge.isAccessBlockedUntilLock(this@ArabicImeService)) {
                        setStatus("قفل الحافظة قيد المعالجة؛ لا يمكن عرض المحتوى الآن.", true)
                    } else lockClipboardGlobally()
                }
            },
            imeOverlayHost ?: return,
            imeOverlayLayer ?: return
        )

        clipboardPanel = panel
        val secureWindow = getWindow().window
        if (secureWindow != null) ImeWindowSecurityPolicy.applyToWindow(
            secureWindow, clipboardPanelVisible = true, panelOpen = true, exclusiveOpen = false,
            allowClipboardCapture = applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
        )
        clipboardSectionActive = true
        view.showPanel(panel.view)
        syncClipboardWindowSecurity()
        invalidateClipboardAccessRequest()
    }

    /** يُغلق أي لوحة حافظة (قائمة أو عارض) ويُلغي عمليات العارض الجارية. */
    private fun closeClipPanels() {
        clipboardSectionActive = false
        invalidateClipboardAccessRequest()
        clipboardPanel?.dispose()
        clipboardPanel = null
        pendingClipPinAction = null
        shareEngine.cancel()
        shareFlow.reset()
        shareReturn.cancel()
        keyboardView?.closeExclusive()
        keyboardView?.closePanel()
        syncClipboardWindowSecurity()
    }

    /**
     * يفتح شاشة التعديل المستقلة: المعرّف فقط في الـIntent، ولا يمرّر نصًا. بعد الإطلاق لا
     * علاقة للخدمة بالتحرير ولا بالحفظ.
     */
    private fun openEditScreen(id: Long) {
        try {
            // مساران بديلان: شاشة تعديل حية وظاهرة (نفس العملية) تتلقى الطلب وتعرض حوار الانتقال
            // فوقها دون إطلاق شيء؛ وإن لم توجد تُفتح شاشة جديدة للعنصر.
            ClipEditHost.open(id) {
                startActivity(ClipEditActivity.intent(this, id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        } catch (e: Exception) {
            setStatus(ClipMessages.EDIT_OPEN_FAILED, true)
        }
    }

    /**
     * مسار مشاركة موحد من نافذة الخيارات: القائمة تبقى خلف سطح التأكيد الحاجب.
     * لا يحمل طلب العودة سوى قرينة الحقل ووقت البدء، ويعيد قائمة الحافظة فقط.
     */
    private fun requestShare(id: Long) {
        val view = keyboardView ?: return
        if (shareFlow.coversKeyboard || view.isExclusiveOpen()) return
        if (passwordField) {
            setStatus(ClipMessages.PASSWORD_BLOCKED, true)
            return
        }
        if (!shareFlow.begin()) return

        val panel = ShareConfirmPanel(
            this,
            { view.currentTheme() },
            object : ShareConfirmPanel.Callbacks {
                override fun onProceed() {
                    startShare(id)
                }

                override fun onCancel() {
                    if (shareFlow.cancel()) {
                        view.closeExclusive()
                        syncClipboardWindowSecurity()
                    }
                }
            }
        )
        val secureWindow = getWindow().window
        if (secureWindow != null) ImeWindowSecurityPolicy.applyToWindow(
            secureWindow, clipboardPanelVisible = true, panelOpen = true, exclusiveOpen = true,
            allowClipboardCapture = applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
        )
        view.showExclusive(panel.view)
        syncClipboardWindowSecurity()
    }

    private fun startShare(id: Long) {
        val ticket = shareFlow.proceed()
        if (ticket == ShareFlow.NONE) return
        val key = shareFieldKey
        if (key == null) {
            abortShare(ticket, ClipShareMessages.SHARE_FAILED)
            return
        }

        shareEngine.prepare(id) { result ->
            if (shareFlow.readyToLaunch(ticket)) {
                when (result) {
                    is ClipShareEngine.Result.Ready -> launchShare(ticket, result, key, id)
                    is ClipShareEngine.Result.Missing -> abortShare(ticket, ClipShareMessages.CLIP_MISSING)
                    is ClipShareEngine.Result.Failed -> abortShare(ticket, ClipShareMessages.SHARE_FAILED)
                }
            } else if (result is ClipShareEngine.Result.Ready) {
                shareEngine.discard(result)
            }
        }
    }

    private fun launchShare(
        ticket: Int,
        prepared: ClipShareEngine.Result.Ready,
        key: String,
        clipId: Long
    ) {
        shareReturn.begin(key, SystemClock.elapsedRealtime())
        if (!shareFlow.launched(ticket)) {
            shareReturn.cancel()
            shareEngine.discard(prepared)
            return
        }

        val launched = ClipShareDelivery.deliver(
            prepared.context,
            clipId,
            { context, id, operation, effect ->
                clipManager.withAuthorizedEffect(context, id, operation, effect)
            },
            { startActivity(prepared.intent) },
            { clipManager.recordAction(clipId, ClipAction.SHARE) }
        )
        if (!launched) {
            shareReturn.cancel()
            shareEngine.discard(prepared)
            abortShare(ticket, ClipShareMessages.SHARE_FAILED)
            return
        }
        shareEngine.markLaunched(prepared)
    }

    /** فشل التجهيز أو الإطلاق: تزال الشاشة الحاجبة وتبقى قائمة الحافظة خلفها. */
    private fun abortShare(ticket: Int, message: String) {
        if (shareFlow.failed(ticket)) {
            keyboardView?.closeExclusive()
            syncClipboardWindowSecurity()
            setStatus(message, true)
        }
    }

    private fun pasteClip(id: Long, tokenAtClick: Int) {
        clipManager.issueClipOperation(id, ClipAccessOperation.PASTE) { authorization ->
            when (authorization) {
                is ClipOperationStart.Issued -> {
                    var deniedDuringRead = false
                    clipManager.runWithDenial(
                        work = { it.readText(id) },
                        onDenied = { reason ->
                            deniedDuringRead = true
                            setStatus(ClipMessages.accessDenied(reason), true)
                        }
                    ) { text ->
                        if (!deniedDuringRead) {
                            if (text == null) {
                                setStatus(ClipMessages.CLIP_MISSING, true)
                            } else if (currentInputConnection == null) {
                                setStatus(ClipMessages.NO_INPUT_CONNECTION, true)
                            } else {
                                clipPaster.paste(text, tokenAtClick, id, authorization.context) {
                                    clipManager.recordAction(id, ClipAction.PASTE)
                                }
                            }
                        }
                    }
                }
                is ClipOperationStart.Denied ->
                    setStatus(ClipMessages.accessDenied(authorization.reason), true)
                ClipOperationStart.NotFound ->
                    setStatus(ClipMessages.CLIP_MISSING, true)
            }
        }
    }

    override fun onStopPasteClick() {
        clipPaster.stop()
    }

    override fun onPairsClick() {
        if (passwordField) return

        settings = settings.copy(autoPairs = !settings.autoPairs)
        updatePairing(currentInputEditorInfo, false)
        saveAndRefresh()
    }

    override fun onKeySizesChanged(sizes: KeySizes) {
        layoutPrefs.save(resources.configuration.orientation, sizes)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        keyboardView?.applySizes(layoutPrefs.load(newConfig.orientation))
    }

    override fun onSendToggleClick() {
        if (passwordField) return

        settings = settings.copy(sendVerified = !settings.sendVerified)
        saveAndRefresh()
    }

    // ---------- الإصلاح ----------

    private fun fixField(): FixOutcome {
        // الأولوية للنص المحدد إن وُجد.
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

        if (current.isBlank()) {
            // الحقل الفارغ أو المؤلف من فراغات:
            // لا إصلاح ولا إرسال.
            clearHistory()
            return FixOutcome.EMPTY
        }

        // نص الحقل هو بعينه ناتج آخر إصلاح: لا شيء يُعاد.
        if (current == lastFixed) {
            setStatus(Labels.NOTHING, false)
            return FixOutcome.NOTHING
        }

        // إن سبق إصلاح النص ثم أُضيف إليه شيء،
        // نعالج النص المنطقي المستعاد.
        val logical = LogicalRecovery.recover(
            current,
            lastOriginal,
            lastFixed
        ) ?: current

        val result = session.process(logical, currentProfile())

        if (result.warnings.contains("ENGINE_ERROR")) {
            setStatus(Labels.ENGINE_FAILED, true)
            return FixOutcome.FAILED
        }

        if (result.warnings.contains("ALREADY_PROCESSED")) {
            // نص مشكَّل لا نعرف أصله (عُدّل من وسطه):
            // لا نعالجه ولا نرسله.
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

    /**
     * يعالج المحدد وحده.
     * لا يُرسل شيء بعده؛ تُعالج الرسالة كاملة عند الضغط التالي.
     */
    private fun fixSelection(
        context: FieldTextEditor.SelectionContext
    ): FixOutcome {
        val result = TextProcessingCoordinator.process(
            context.selected,
            currentProfile()
        )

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

        return SendSupport.canSend(
            info.inputType,
            info.imeOptions,
            settings.sendVerified
        )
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

        val modeUnavailable =
            settings.mode == 1 && !passwordField && !sendOk

        val text = statusText
            ?: if (modeUnavailable) {
                Labels.MODE1_UNAVAILABLE
            } else {
                currentPackage ?: ""
            }

        view.setToolbar(
            ToolbarState(
                undoEnabled = lastOriginal != null,
                modeLabel = Labels.MODE + settings.mode,
                strategyLabel = Labels.strategy(settings.strategy),
                sendLabel = Labels.send(settings.sendVerified),
                directionActive = settings.strategy == Strategy.LEGACY_VISUAL_RTL,
                pairsActive = settings.autoPairs,
                codeActive = settings.codeMode,
                status = text,
                warning = statusWarning ||
                    (statusText == null && modeUnavailable)
            )
        )

        if (settings.codeMode) {
            view.setEnterKey(null, 0)
            return
        }

        when (
            EnterPolicy.decide(
                passwordField,
                settings.mode,
                settings.strategy,
                sendOk
            )
        ) {
            EnterAction.FIX_AND_SEND -> {
                view.setEnterKey("\u2713", GREEN)
            }

            EnterAction.FIX_ONLY -> {
                view.setEnterKey(Labels.FIX, TEAL)
            }

            else -> {
                view.setEnterKey(null, 0)
            }
        }
    }

    private fun renderLater() {
        keyboardView?.post { render() }
    }

    private fun render() {
        val view = keyboardView ?: return

        val layout = when {
            settings.codeMode && symbols -> CodeLayout.symbols()

            settings.codeMode -> CodeLayout.letters(shifted, ctrlArmed)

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

        return com.arabicsmart.keyboard.clip.CaptureGate.isPasswordInputType(info.inputType)
    }

    private companion object {
        const val SEND_GUARD_MS = 700L
        const val FIELD_CHECK_LIMIT = 4000

        const val GREEN = 0xFF2E7D32.toInt()
        const val TEAL = 0xFF00695C.toInt()
    }
}
