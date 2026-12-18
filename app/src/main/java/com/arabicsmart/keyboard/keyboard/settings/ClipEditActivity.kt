package com.arabicsmart.keyboard.settings

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.text.TextWatcher
import android.text.Editable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import com.arabicsmart.keyboard.clip.AfterSave
import com.arabicsmart.keyboard.clip.ClipAccessDeniedException
import com.arabicsmart.keyboard.clip.ClipAccessLease
import com.arabicsmart.keyboard.clip.ClipAccessWatch
import com.arabicsmart.keyboard.clip.ClipDraftStore
import com.arabicsmart.keyboard.clip.ClipDraftCoordinator
import com.arabicsmart.keyboard.clip.ClipEditLogic
import com.arabicsmart.keyboard.clip.ClipEditMessages
import com.arabicsmart.keyboard.clip.ClipEditSaver
import com.arabicsmart.keyboard.clip.ClipEditSession
import com.arabicsmart.keyboard.clip.ClipManager
import com.arabicsmart.keyboard.clip.ClipMessages
import com.arabicsmart.keyboard.clip.ClipPaths
import com.arabicsmart.keyboard.clip.ClipSwitchController
import com.arabicsmart.keyboard.clip.ClipSwitchLogic
import com.arabicsmart.keyboard.clip.DialogKind
import com.arabicsmart.keyboard.clip.DraftAction
import com.arabicsmart.keyboard.clip.EditFocusLogic
import com.arabicsmart.keyboard.clip.FocusRestoreGate
import com.arabicsmart.keyboard.clip.ImeVisibilityTracker
import com.arabicsmart.keyboard.clip.ClipEditHost
import com.arabicsmart.keyboard.clip.EditRequestTarget
import com.arabicsmart.keyboard.clip.PendingSwitch
import com.arabicsmart.keyboard.clip.RequestGate
import com.arabicsmart.keyboard.clip.SwitchPhase
import com.arabicsmart.keyboard.clip.SwitchRequest
import com.arabicsmart.keyboard.clip.TxOutcome
import com.arabicsmart.keyboard.clip.EditSnapshot
import com.arabicsmart.keyboard.clip.EditStateCodec
import com.arabicsmart.keyboard.clip.UpdateResult
import com.arabicsmart.keyboard.clip.StorageState
import com.arabicsmart.keyboard.ArabicSmartKeyboardApplication
import java.io.File

/**
 * شاشة تعديل نص عنصر من الحافظة: Activity عادية مستقلة تمامًا عن خدمة لوحة المفاتيح.
 * - يصلها معرّف العنصر فقط (لا نص في الـIntent)، وتقرأ النص من مستودع الحافظة المشترك نفسه
 *   (ClipManager الوحيد في العملية، فلا قاعدة ثانية).
 * - لا تفتح لوحة المفاتيح عند الفتح؛ أول ضغطة تنقل المؤشر إلى النهاية ثم تعمل اللمسات طبيعيًا.
 * - الحفظ يقرأ editText.text.toString() لحظة الضغط، ويكتب عبر جلسة محتفظ بها (ClipEditSession)
 *   فلا تضيع النتيجة عند تدوير الشاشة أثناء الحفظ.
 * - مسودة محلية تُكتب عند الإيقاف وتُستعاد بعد موت العملية، دون استبدال نص العنصر المخزّن.
 * - لا تعتمد على أي كائن من خدمة لوحة المفاتيح، فيصح التبديل إلى لوحة أخرى أثناء التحرير.
 */
class ClipEditActivity : Activity(), EditRequestTarget, ClipDraftCoordinator.EditorController {

    private lateinit var manager: ClipManager
    private lateinit var drafts: ClipDraftStore
    private lateinit var session: ClipEditSession
    private lateinit var editText: FlingEditText
    private lateinit var saveButton: Button

    private var clipId = NO_ID
    private var original = ""
    private var loaded = false
    private var encryptedClip = false
    private var protectedDraftSession = false
    private var draftCoordinator: ClipDraftCoordinator? = null
    private var draftRegistered = false
    private var suppressDraftUpdates = false
    private var draftFrozenForLock = false
    private var vaultLockInvalidated = false
    private var draftReadinessPending = false
    private var loadDenialReason: ClipAccessDeniedException.Reason? = null
    private var editorAccessLease: ClipAccessLease? = null
    private var editorAccessWatch: ClipAccessWatch? = null
    private var accessRevokedMessage: String? = null
    private var firstTapDone = false
    private var discardDialog: AlertDialog? = null
    private var backCallback: Any? = null

    // بوابة صلاحية التحميل: نتيجة تحميل عنصر سابق لا تُطبَّق بعد الانتقال إلى عنصر آخر.
    private val loadGate = RequestGate()

    /** يمحو حالة المحرر المحمية بعد اعتماد القفل؛ لا يحذف ملف المسودة المشفر. */
    private val vaultLockListener: () -> Unit = {
        if (protectedDraftSession || session.protectedDraftSession || encryptedClip || vaultLockInvalidated) {
            loadGate.next()
            clearSensitiveEditorState()
        }
    }

    // استعادة تركيز الحقل ولوحة المفاتيح بعد التدوير (تُسلَّح فقط من حالة محفوظة كان فيها الحقل مركّزًا).
    private val focusGate = FocusRestoreGate()
    private val imeTracker = ImeVisibilityTracker()

    // حالة الانتقال بين العناصر (نقية وقابلة للاختبار) وحوارها الظاهر.
    private val switcher = ClipSwitchController()
    private var switchDialog: AlertDialog? = null
    private var resumed = false
    private var deferredRequestId = NO_ID
    private var selStartAtRequest = 0
    private var selEndAtRequest = 0

    private class LoadResult(
        val stored: String?,
        val choice: ClipEditLogic.StartChoice,
        val draft: EditSnapshot?,
        val storageState: Int? = null,
        val accessLease: ClipAccessLease? = null
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        manager = ClipManager.get(this)
        manager.addVaultLockListener(vaultLockListener)
        drafts = ClipDraftStore(File(ClipPaths.root(this), "drafts"))
        clipId = intent?.getLongExtra(EXTRA_CLIP_ID, NO_ID) ?: NO_ID

        @Suppress("DEPRECATION")
        val retainedSession = lastNonConfigurationInstance as? ClipEditSession

        session = if (retainedSession != null && retainedSession.clipId == clipId) {
            retainedSession
        } else {
            ClipEditSession(clipId)
        }
        encryptedClip = session.encryptedClip
        protectedDraftSession = session.protectedDraftSession ||
            (application as ArabicSmartKeyboardApplication).vaultManager.currentSession() != null
        session.protectedDraftSession = protectedDraftSession

        if (session.saving && session.saveTarget != NO_ID) {
            // أُعيد إنشاء الشاشة أثناء معاملة حفظ-وانتقال: لا يُعاد الحفظ ولا تُقبل طلبات جديدة.
            switcher.resumeSwitchSave()
        }

        ClipEditHost.register(this)

        buildUi()
        installDraftObservers()
        registerBackCallback()

        if (clipId == NO_ID) {
            closeWithMessage(ClipEditMessages.NOT_FOUND_ON_OPEN)
            return
        }

        val retained = if (retainedSession != null) session.snapshot else null

        if (protectedDraftSession) {
            val coordinator = (application as ArabicSmartKeyboardApplication).draftCoordinator
            draftCoordinator = coordinator
            draftReadinessPending = true
            setEditable(false)
            coordinator.awaitMigrationReady { ready ->
                draftReadinessPending = false
                if (!ready || isFinishing || isDestroyed) {
                    if (!isFinishing) {
                        toast("تعذر تجهيز مسودات الخزنة بأمان.")
                        finish()
                    }
                    return@awaitMigrationReady
                }
                continueEditorLoad(retained, savedInstanceState)
            }
        } else {
            continueEditorLoad(retained, savedInstanceState)
        }
    }

    private fun continueEditorLoad(retained: EditSnapshot?, savedInstanceState: Bundle?) {
        if (isFinishing || isDestroyed) return

        if (protectedDraftSession && retained == null) {
            val coordinator = draftCoordinator ?: run {
                closeWithMessage("تعذر استعادة المسودة المشفرة.")
                return
            }
            val app = application as ArabicSmartKeyboardApplication
            val expectedVaultSession = app.vaultManager.currentSession()
            if (expectedVaultSession == null) {
                closeWithMessage("تعذر استعادة المسودة المشفرة.")
                return
            }
            coordinator.restoreEncryptedDraft(clipId) { result ->
                if (isFinishing || isDestroyed || vaultLockInvalidated) return@restoreEncryptedDraft
                // قد تصل النتيجة بعد أن أُبطلت الجلسة عقب انتهاء القراءة وقبل تنفيذ callback على Main.
                // لا نسمح لنتيجة قديمة بإعادة إنشاء نص أو حالة محرر بعد القفل.
                if (app.vaultManager.currentSession() !== expectedVaultSession) {
                    vaultLockInvalidated = true
                    clearSensitiveEditorState()
                    return@restoreEncryptedDraft
                }
                when (result) {
                    is ClipDraftCoordinator.RestoreResult.Found -> {
                        session.olderDraft = result.snapshot
                        session.draftGeneration = result.generation
                        restore(result.snapshot)
                        finishEditorLoad()
                    }
                    ClipDraftCoordinator.RestoreResult.Missing -> {
                        continueEditorLoadFromStorage(null, savedInstanceState)
                    }
                    ClipDraftCoordinator.RestoreResult.Failed -> {
                        closeWithMessage("تعذر التحقق من المسودة المشفرة؛ لم يُفتح المحرر.")
                    }
                }
            }
            return
        }

        continueEditorLoadFromStorage(retained, savedInstanceState)
    }

    private fun continueEditorLoadFromStorage(retained: EditSnapshot?, savedInstanceState: Bundle?) {
        if (isFinishing || isDestroyed) return

        @Suppress("DEPRECATION")
        val fromBundle = if (!protectedDraftSession && retained == null && savedInstanceState != null) {
            EditStateCodec.decode({ key -> savedInstanceState.get(key) }, clipId)
        } else {
            null
        }

        val snapshot = ClipEditLogic.startSnapshot(retained, fromBundle)
        if (snapshot != null) {
            // لقطة الذاكرة/Bundle لا تحمل تفويضًا؛ أعد إصدار lease قبل استعادة أي نص في الواجهة.
            val token = loadGate.next()
            loadDenialReason = null
            manager.runWithDenial<ClipAccessLease>(
                { repo ->
                    repo.accessLease(clipId)
                        ?: throw IllegalStateException("clip access lease unavailable")
                },
                { reason ->
                    if (loadGate.isCurrent(token)) loadDenialReason = reason
                }
            ) { lease ->
                if (!loadGate.isCurrent(token) || isFinishing || isDestroyed) return@runWithDenial
                val denied = loadDenialReason
                loadDenialReason = null
                if (denied != null) {
                    invalidateEditorAccess(ClipMessages.accessDenied(denied))
                    return@runWithDenial
                }
                if (lease == null) {
                    closeWithMessage(ClipEditMessages.NOT_FOUND_ON_OPEN)
                    return@runWithDenial
                }
                try {
                    lease.withAccess {
                        installEditorAccessLease(lease)
                        if (retained == null) {
                            session.sessionWroteDraft = true
                            session.olderDraft = null
                        }
                        restore(snapshot)
                        finishEditorLoad()
                    }
                } catch (e: ClipAccessDeniedException) {
                    invalidateEditorAccess(ClipMessages.accessDenied(e.reason))
                }
            }
        } else {
            loadFromStorage()
            finishEditorLoad()
        }
    }

    private fun finishEditorLoad() {
        restorePendingDialog()
        // آخر خطوة: قد تصل هنا نتيجة حفظ انتهى أثناء غياب الشاشة (تدوير أثناء الحفظ).
        session.attach { result -> onSaveResult(result) }
    }

    // ------------------------------------------------------------------
    // الواجهة
    // ------------------------------------------------------------------

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun buildUi() {
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL

        // الجذر يأخذ التركيز الأولي كي لا يأخذه حقل التحرير فتظهر لوحة المفاتيح عند الفتح؛
        // لا يُطلب التركيز ولا يُعرض الإدخال برمجيًا.
        root.isFocusable = true
        root.isFocusableInTouchMode = true
        root.descendantFocusability = ViewGroup.FOCUS_BEFORE_DESCENDANTS

        val padding = dp(8)
        root.setPadding(padding, padding, padding, padding)

        // الشريط العلوي: سهم + «رجوع»، باتجاه RTL.
        val back = TextView(this)
        back.text = ClipEditMessages.BACK
        back.textSize = 18f
        back.gravity = Gravity.START or Gravity.CENTER_VERTICAL
        back.layoutDirection = View.LAYOUT_DIRECTION_RTL
        back.setPadding(dp(12), dp(12), dp(12), dp(12))
        back.isClickable = true
        back.setOnClickListener { requestExit() }

        root.addView(
            back,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        editText = FlingEditText(this)
        editText.inputType = InputType.TYPE_CLASS_TEXT or
            InputType.TYPE_TEXT_FLAG_MULTI_LINE or
            InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        editText.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI
        // اتجاه ومحاذاة بحسب الفقرة لا بحسب الشاشة (8.1-د):
        // - ANY_RTL: الفقرة RTL إن احتوت أي محرف عربي/عبري قوي، فلا تصير فقرة عربية تبدأ بكلمة أو اسم ملف
        //   إنجليزي فقرة LTR (كان FIRST_STRONG يحسمها بأول حرف قوي فقط). الأرقام والرموز والأقواس وMarkdown
        //   الخام محايدة فلا تغيّر الاتجاه، ويُحتفظ بترتيبها وفق خوارزمية BiDi دون المساس بسلسلة النص.
        // - GRAVITY مع START: محاذاة «بداية الفقرة»؛ الفقرة العربية يمينًا دائمًا والإنجليزية الخالصة يسارًا،
        //   مستقلة عن لغة الجهاز (VIEW_START كان يحاذي كل الفقرات إلى جهة واحدة بحسب اتجاه الشاشة).
        editText.gravity = Gravity.TOP or Gravity.START
        editText.textDirection = View.TEXT_DIRECTION_ANY_RTL
        editText.textAlignment = View.TEXT_ALIGNMENT_GRAVITY
        editText.isSaveEnabled = false
        editText.isEnabled = false

        // الطلب المعلّق ينتظر وجود التخطيط؛ يُنفَّذ في الإطار التالي لا أثناء مرحلة التخطيط نفسها.
        editText.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (focusGate.isPending) {
                editText.post { tryRestoreFocus() }
            }
        }

        // أول لمسة فقط تنقل المؤشر إلى نهاية النص (حتى فوق مساحة فارغة داخل الحقل)،
        // وبعدها تعمل اللمسات بطريقة التحرير الطبيعية.
        editText.setOnTouchListener { v, event ->
            if (!firstTapDone && event.actionMasked == MotionEvent.ACTION_UP && loaded) {
                firstTapDone = true
                publishDraftSnapshot()

                v.post {
                    editText.setSelection(editText.text.length)
                }
            }

            false
        }

        // حقل التحرير ومقبض التمرير في حاوية مشتركة: المقبض طبقة مستقلة على الحافة اليسرى (بصريًا)
        // بعرض 28dp، والنص محجوز له حشوة بالعرض نفسه فلا يتداخل معه. الحاوية تأخذ مكان الحقل في الشريط.
        val thumbWidth = dp(ScrollThumbView.TOUCH_TARGET_DP.toInt())

        editText.setPadding(
            editText.paddingLeft + thumbWidth,
            editText.paddingTop,
            editText.paddingRight,
            editText.paddingBottom
        )

        val editFrame = FrameLayout(this)

        editFrame.addView(
            editText,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
        editFrame.addView(
            ScrollThumbView(this, editText),
            FrameLayout.LayoutParams(thumbWidth, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.LEFT)
        )

        root.addView(editFrame, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        saveButton = Button(this)
        saveButton.text = ClipEditMessages.SAVE
        saveButton.isEnabled = false
        saveButton.setOnClickListener { save() }

        root.addView(
            saveButton,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        // يبقى زر «حفظ» فوق لوحة المفاتيح حتى مع فرض الواجهة الحافة-إلى-الحافة (Android 15).
        root.setOnApplyWindowInsetsListener { v, insets ->
            val (top, bottom) = verticalInsets(insets)

            imeTracker.onInsets(isImeVisible(insets))

            v.setPadding(padding, padding + top, padding, padding + bottom)
            insets
        }

        setContentView(root)
    }

    /** هل لوحة المفاتيح ظاهرة بحسب إطارات النافذة؟ (API 30+ مباشرة، وقبله بمقارنة الإطار السفلي بالثابت). */
    @Suppress("DEPRECATION")
    private fun isImeVisible(insets: WindowInsets): Boolean {
        if (Build.VERSION.SDK_INT >= 30) {
            return insets.isVisible(WindowInsets.Type.ime())
        }

        return EditFocusLogic.legacyImeVisible(insets.systemWindowInsetBottom, insets.stableInsetBottom)
    }

    /** (أعلى، أسفل) = أشرطة النظام، وأسفلها يشمل لوحة المفاتيح عند ظهورها. */
    @Suppress("DEPRECATION")
    private fun verticalInsets(insets: WindowInsets): Pair<Int, Int> {
        if (Build.VERSION.SDK_INT >= 30) {
            val bars = insets.getInsets(WindowInsets.Type.systemBars())
            val ime = insets.getInsets(WindowInsets.Type.ime())

            return Pair(bars.top, maxOf(bars.bottom, ime.bottom))
        }

        return Pair(insets.systemWindowInsetTop, insets.systemWindowInsetBottom)
    }

    private fun toast(text: String) {
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
    }

    private fun closeWithMessage(text: String) {
        toast(text)
        finish()
    }

    // ------------------------------------------------------------------
    // التحميل والاستعادة
    // ------------------------------------------------------------------

    private fun loadFromStorage() {
        val id = clipId
        val store = drafts
        val token = loadGate.next()

        if (ClipEditLogic.isNewClip(id)) {
            loadNewClip(id, store, token)
            return
        }

        loadDenialReason = null
        manager.runWithDenial<LoadResult>({ repo ->
            // نقرأ حالة التخزين من الصف نفسه قبل الجسم؛ ACTIVE لا يُحمّل إلا عبر المستودع المشفر.
            val meta = repo.meta(id)
            if (meta == null) {
                store.delete(id)
                LoadResult(null, ClipEditLogic.StartChoice.STORED, null)
            } else {
                val lease = repo.accessLease(id)
                    ?: throw IllegalStateException("clip access lease unavailable")
                val stored = repo.readText(id)
                if (stored == null) {
                    store.delete(id)
                    LoadResult(null, ClipEditLogic.StartChoice.STORED, null, meta.storageState)
                } else {
                    // الجلسات المحمية تستعيد المسودة المشفرة قبل الوصول إلى هنا؛ لا تقرأ ملفات legacy النصية.
                    val read = if (protectedDraftSession) {
                        ClipDraftStore.ReadResult.Missing
                    } else {
                        store.read(id)
                    }

                    val draft = when (read) {
                        is ClipDraftStore.ReadResult.Valid -> read.draft
                        else -> null
                    }

                    if (!protectedDraftSession && read is ClipDraftStore.ReadResult.Invalid) {
                        store.delete(id)
                    }

                    val choice = ClipEditLogic.chooseStart(stored, draft)

                    if (choice == ClipEditLogic.StartChoice.STALE_DRAFT) {
                        store.delete(id)
                    }

                    LoadResult(stored, choice, draft, meta.storageState, lease)
                }
            }
        }, { reason ->
            if (reason == ClipAccessDeniedException.Reason.NO_SESSION ||
                reason == ClipAccessDeniedException.Reason.NO_GRANT ||
                reason == ClipAccessDeniedException.Reason.GRANT_EXPIRED
            ) {
                // لا نترك مسودة نصية لمقطع مشفر بعد رفض فتحه والخزنة مقفلة.
                drafts.delete(id)
            }
            if (loadGate.isCurrent(token) && !isFinishing && !isDestroyed) {
                loadDenialReason = reason
            }
        }) { result ->
            if (loadGate.isCurrent(token) && !isFinishing && !isDestroyed) {
                val denied = loadDenialReason
                loadDenialReason = null

                if (denied != null) {
                    closeWithMessage(ClipMessages.accessDenied(denied))
                } else if (result?.accessLease != null) {
                    try {
                        result.accessLease.withAccess {
                            installEditorAccessLease(result.accessLease)
                            onLoaded(result)
                        }
                    } catch (e: ClipAccessDeniedException) {
                        closeWithMessage(ClipMessages.accessDenied(e.reason))
                    }
                } else {
                    onLoaded(result)
                }
            }
        }
    }

    /**
     * جلسة «مقطع جديد»: لا قراءة من القاعدة ولا سجل. الحقل يبدأ فارغًا، وتُستعاد مسودة هذا الهدف
     * وحدها إن وُجدت (ملفها مستقل عن مسودات المقاطع القائمة).
     */
    private fun loadNewClip(id: Long, store: ClipDraftStore, token: Int) {
        manager.run<LoadResult>({ _ ->
            val read = if (protectedDraftSession) {
                ClipDraftStore.ReadResult.Missing
            } else {
                store.read(id)
            }

            val draft = when (read) {
                is ClipDraftStore.ReadResult.Valid -> read.draft
                else -> null
            }

            if (!protectedDraftSession && read is ClipDraftStore.ReadResult.Invalid) {
                store.delete(id)
            }

            LoadResult("", ClipEditLogic.chooseStart("", draft), draft)
        }) { result ->
            if (loadGate.isCurrent(token) && !isFinishing && !isDestroyed) {
                onLoaded(result)
            }
        }
    }

    private fun installEditorAccessLease(lease: ClipAccessLease) {
        editorAccessWatch?.close()
        editorAccessLease = lease
        editorAccessWatch = ClipAccessWatch(manager, lease) {
            invalidateEditorAccess(ClipMessages.CLIP_LOCKED)
        }
    }

    private fun invalidateEditorAccess(message: String) {
        accessRevokedMessage = message
        unregisterDraftSession(retainForRotation = false)
        clearSensitiveEditorState()
    }

    private fun onLoaded(result: LoadResult?) {
        val stored = result?.stored

        if (result == null || stored == null) {
            // لا يُنشأ عنصر بديل: رسالة قصيرة ثم إغلاق آمن.
            closeWithMessage(ClipEditMessages.NOT_FOUND_ON_OPEN)
            return
        }

        encryptedClip = result.storageState == StorageState.ACTIVE
        session.encryptedClip = encryptedClip
        val draft = result.draft

        if (result.choice == ClipEditLogic.StartChoice.DRAFT && draft != null) {
            session.olderDraft = draft
            restore(draft)
            toast(ClipEditMessages.DRAFT_RESTORED)
            return
        }

        if (result.choice == ClipEditLogic.StartChoice.STALE_DRAFT) {
            toast(ClipEditMessages.DRAFT_STALE)
        }

        original = stored
        suppressDraftUpdates = true
        try { editText.setText(stored) } finally { suppressDraftUpdates = false }
        markLoaded()
    }

    private fun restore(snapshot: EditSnapshot) {
        original = snapshot.original
        firstTapDone = snapshot.firstTapDone
        suppressDraftUpdates = true
        val (start, end) = try {
            editText.setText(snapshot.current)
            ClipEditLogic.clampSelection(
                snapshot.selStart,
                snapshot.selEnd,
                editText.text.length
            )
        } finally { suppressDraftUpdates = false }

        suppressDraftUpdates = true
        try { editText.setSelection(start, end) } finally { suppressDraftUpdates = false }

        // يُسلَّح قبل التفعيل: التركيز لا يُطلب على حقل معطّل، فيُنفَّذ حين تصير الواجهة جاهزة.
        focusGate.arm(snapshot.hadFocus, snapshot.imeShown, start, end)
        markLoaded()
    }

    private fun markLoaded() {
        loaded = true
        registerProtectedDraftSession()
        if (!loaded) return
        setEditable(!switcher.isWorking && !draftFrozenForLock)
    }

    private fun installDraftObservers() {
        editText.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                publishDraftSnapshot()
            }
        })
        editText.onSelectionPositionChanged = { _, _ -> publishDraftSnapshot() }
    }

    private fun registerProtectedDraftSession() {
        val app = application as ArabicSmartKeyboardApplication
        if (app.vaultManager.currentSession() == null) return
        protectedDraftSession = true
        session.protectedDraftSession = true
        val coordinator = app.draftCoordinator
        if (!coordinator.register(session.sessionId, clipId, this, session.draftGeneration)) {
            loaded = false
            setEditable(false)
            toast("هذا المقطع مفتوح بالفعل في محرر آخر.")
            finish()
            return
        }
        draftCoordinator = coordinator
        draftRegistered = true
        publishDraftSnapshot()
    }

    private fun publishDraftSnapshot() {
        if (suppressDraftUpdates || !loaded || !protectedDraftSession || !draftRegistered ||
            draftFrozenForLock || session.clipId != clipId
        ) return
        val current = snapshot() ?: return
        if (current.clipId != session.clipId) return
        session.snapshot = current
        draftCoordinator?.update(session.sessionId, current)
    }

    private fun unregisterDraftSession(retainForRotation: Boolean) {
        if (!draftRegistered) return
        draftCoordinator?.unregister(session.sessionId, retainForRotation)
        draftRegistered = false
        if (!retainForRotation) draftCoordinator = null
    }

    override fun freezeForVaultLock(): EditSnapshot? {
        if (!protectedDraftSession || !loaded || isFinishing || isDestroyed) return null
        val latest = snapshot() ?: return null
        if (latest.clipId != session.clipId) return null
        draftFrozenForLock = true
        setEditable(false)
        return latest
    }

    override fun resumeAfterVaultLockRejected() {
        if (!protectedDraftSession || !loaded || isFinishing || isDestroyed) return
        draftFrozenForLock = false
        setEditable(!switcher.isWorking)
    }

    override fun clearSensitiveEditorState() {
        vaultLockInvalidated = true
        draftFrozenForLock = true
        loaded = false
        encryptedClip = false
        protectedDraftSession = false
        draftRegistered = false
        draftCoordinator = null
        original = ""
        firstTapDone = false
        session.clearSensitiveState()
        if (::editText.isInitialized) {
            suppressDraftUpdates = true
            try { editText.text?.clear() } finally { suppressDraftUpdates = false }
            editText.isEnabled = false
        }
        if (::saveButton.isInitialized) saveButton.isEnabled = false
        editorAccessWatch?.close()
        editorAccessWatch = null
        editorAccessLease = null
        val message = accessRevokedMessage
            ?: ClipMessages.accessDenied(ClipAccessDeniedException.Reason.NO_SESSION)
        accessRevokedMessage = null
        if (!isFinishing) {
            toast(message)
            finish()
        }
    }

    private fun setEditable(enabled: Boolean) {
        editText.isEnabled = enabled
        saveButton.isEnabled = enabled && !session.saving

        if (enabled && focusGate.isPending) {
            editText.post { tryRestoreFocus() }
        }
    }

    /**
     * ينفّذ طلب استعادة التركيز المعلّق إن صارت الواجهة جاهزة (نافذة مركّزة + تخطيط + حقل مفعّل)،
     * وإلا يبقى الطلب معلّقًا حتى المحاولة التالية (تخطيط، تفعيل الحقل، أو عودة تركيز النافذة).
     */
    private fun tryRestoreFocus() {
        if (isFinishing || isDestroyed) {
            return
        }

        val ready = EditFocusLogic.ready(
            loaded = loaded,
            enabled = editText.isEnabled,
            attached = editText.isAttachedToWindow,
            windowFocused = hasWindowFocus(),
            hasLayout = editText.layout != null
        )

        val request = focusGate.takeIfReady(ready) ?: return

        EditFocusRestorer.apply(editText, request)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)

        // فقد تركيز النافذة (تدوير/حوار/إيقاف) يخفي اللوحة بفعل النظام: لا يُحسب اختيارًا للمستخدم.
        if (hasFocus) {
            imeTracker.unfreeze()
            window.decorView.requestApplyInsets()
            tryRestoreFocus()
        } else {
            imeTracker.freeze()
        }
    }

    private fun snapshot(): EditSnapshot? {
        if (!loaded) {
            return null
        }

        val focus = focusGate.effective(editText.hasFocus(), imeTracker.visible)

        return EditSnapshot(
            clipId,
            original,
            editText.text.toString(),
            editText.selectionStart,
            editText.selectionEnd,
            firstTapDone,
            focus.hadFocus,
            focus.imeShown
        )
    }

    /** يحتفظ بالجلسة وحالتها عبر تدوير الشاشة بلا حد Bundle (ذاكرة فقط). */
    @Suppress("DEPRECATION")
    override fun onRetainNonConfigurationInstance(): Any? {
        session.encryptedClip = encryptedClip
        session.protectedDraftSession = protectedDraftSession
        session.snapshot = snapshot()
        if (draftRegistered) unregisterDraftSession(retainForRotation = true)
        return session
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)

        // ACTIVE يحافظ على شرط الحماية القديم، والمسودات المحمية تشمل أيضًا NEW_CLIP.
        if (encryptedClip) return
        if (protectedDraftSession) return

        val map = snapshot()?.let { EditStateCodec.encode(it) } ?: return

        for ((key, value) in map) {
            when (value) {
                is String -> outState.putString(key, value)
                is Int -> outState.putInt(key, value)
                is Long -> outState.putLong(key, value)
                is Boolean -> outState.putBoolean(key, value)
            }
        }
    }

    /**
     * مسودة محلية عند إيقاف الشاشة (تُستعاد بعد موت العملية للنصوص التي لا تتسع لـBundle).
     * لا تُكتب أثناء تغيير الإعدادات (الجلسة المحتفظ بها تكفي) ولا عند الإغلاق.
     */
    override fun onStop() {
        super.onStop()

        if (!loaded || isFinishing || isChangingConfigurations) {
            return
        }

        if (protectedDraftSession) {
            if (ClipSwitchLogic.mayWriteDraftOnStop(switcher.phase)) {
                draftCoordinator?.flush(session.sessionId)
            }
            return
        }

        // أثناء تنفيذ «تجاهل التعديلات» لا يُعاد حفظ ما جرى تجاهله.
        if (!ClipSwitchLogic.mayWriteDraftOnStop(switcher.phase)) {
            return
        }

        val snap = snapshot() ?: return
        val store = drafts
        val dirty = ClipEditLogic.hasChanges(snap.original, snap.current)

        if (dirty) {
            session.sessionWroteDraft = true
        }

        manager.run({
            if (dirty) {
                store.write(snap)
            } else {
                store.delete(snap.clipId)
            }
        }, { })
    }

    // ------------------------------------------------------------------
    // الحفظ
    // ------------------------------------------------------------------

    private fun save() {
        if (!loaded || session.saving || switcher.isWorking) {
            return
        }

        // النص المعتمد للحفظ هو ما في الحقل لحظة الضغط، كما كتبه المستخدم تمامًا (بلا trim).
        val text = editText.text.toString()

        if (ClipEditLogic.validate(text) == ClipEditLogic.Validation.BLANK) {
            toast(ClipEditMessages.EMPTY_NOT_SAVED)
            return
        }

        saveButton.isEnabled = false

        if (!session.save(text, ClipEditSaver(manager, drafts))) {
            return
        }
    }

    private fun deleteLegacyDraftAfterSuccessfulSave() {
        manager.run({ drafts.delete(clipId) }, { })
    }

    private fun onSaveResult(result: UpdateResult?) {
        if (vaultLockInvalidated || isFinishing || isDestroyed) return
        val switchTarget = session.saveTarget

        if (switchTarget != NO_ID) {
            // حفظ ضمن معاملة انتقال: نتيجته لا تغلق الشاشة، وتعالج في مسار الانتقال.
            onSwitchSaveResult(switchTarget, result)
            return
        }

        when (result) {
            is UpdateResult.Updated -> {
                deleteLegacyDraftAfterSuccessfulSave()
                if (ClipSwitchLogic.afterIndependentSave(result, session.switchRejectedDuringSave) == AfterSave.STAY) {
                    if (ClipEditLogic.isNewClip(clipId)) {
                        // صار المقطع موجودًا فعلًا: تتابع الشاشة على معرّفه الحقيقي لا على مفتاح الجديد،
                        // كي لا ينشئ حفظ لاحق مقطعًا آخر.
                        switchTo(result.id)
                    } else {
                        stayAfterSave()
                    }
                } else {
                    finish()
                }
            }

            is UpdateResult.MergedInto -> {
                deleteLegacyDraftAfterSuccessfulSave()
                toast(ClipEditMessages.MERGED)
                finish()
            }

            is UpdateResult.NotFound -> failSave(ClipEditMessages.NOT_FOUND_ON_SAVE)
            is UpdateResult.Rejected -> failSave(ClipMessages.rejected(result.violation))
            is UpdateResult.Denied -> failSave(ClipMessages.accessDenied(result.reason))
            is UpdateResult.Failed -> failSave(ClipEditMessages.SAVE_FAILED)
            null -> failSave(ClipEditMessages.SAVE_FAILED)
        }
    }

    private fun failSave(message: String) {
        // لا يُغلق ولا يُفقد النص؛ يُعاد تفعيل الزر.
        if (!isFinishing && !isDestroyed) {
            toast(message)
            saveButton.isEnabled = loaded
        }
    }

    // ------------------------------------------------------------------
    // الانتقال إلى عنصر آخر أثناء فتح الشاشة
    // ------------------------------------------------------------------

    private fun failMessage(result: UpdateResult?): String = when (result) {
        is UpdateResult.NotFound -> ClipEditMessages.NOT_FOUND_ON_SAVE
        is UpdateResult.Rejected -> ClipMessages.rejected(result.violation)
        is UpdateResult.Denied -> ClipMessages.accessDenied(result.reason)
        else -> ClipEditMessages.SAVE_FAILED
    }

    /** نجح حفظ مستقل بعد رفض طلب انتقال: يبقى A مفتوحًا، والنص المحفوظ هو الأصل الجديد. */
    private fun stayAfterSave() {
        session.switchRejectedDuringSave = false
        original = session.saveText
        setEditable(true)
    }

    /** نتيجة حفظ A ضمن معاملة الانتقال؛ الهدف ثابت كما وافق عليه المستخدم ولا يغيّره ناتج الدمج. */
    private fun onSwitchSaveResult(target: Long, result: UpdateResult?) {
        switcher.workDone()

        if (ClipSwitchLogic.afterTransactionSave(result) == TxOutcome.SWITCH) {
            if (result is UpdateResult.MergedInto) {
                toast(ClipEditMessages.MERGED)
            }

            original = session.saveText
            switchTo(target)
            return
        }

        setEditable(true)
        failSave(failMessage(result))
    }

    /**
     * يصل Intent جديد إلى النسخة القائمة (إطلاق NEW_TASK من الخدمة والشاشة جذر مهمتها) بدل إنشاء
     * نسخة جديدة. لا يُستبدل Intent الشاشة ولا يُمس شيء قبل قرار المستخدم.
     */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)

        onOpenRequest(intent.getLongExtra(EXTRA_CLIP_ID, NO_ID))
    }

    override fun canReceiveNow(): Boolean = !isFinishing && !isDestroyed && resumed

    /**
     * نقطة الدخول الوحيدة لطلب فتح عنصر آخر (من الخدمة مباشرة، أو من onNewIntent إن سلّمه النظام).
     * الطلب المكرر لنفس الهدف آمن (تعالجه آلة الحالة). وإن وصل قبل onResume (تسليم النظام) يُؤجَّل
     * إلى onResume؛ والتأجيل لا يُطلق أي شاشة، فيُعالج داخل هذه الشاشة وحدها.
     */
    override fun onOpenRequest(id: Long) {
        if (isFinishing || isDestroyed) {
            return
        }

        if (!resumed) {
            deferredRequestId = id
            return
        }

        handleOpenRequest(id)
    }

    override fun onResume() {
        super.onResume()

        resumed = true

        val id = deferredRequestId

        if (id != NO_ID) {
            deferredRequestId = NO_ID
            handleOpenRequest(id)
        }
    }

    override fun onPause() {
        resumed = false
        imeTracker.freeze()

        super.onPause()
    }

    private fun handleOpenRequest(requestedId: Long) {
        if (!switcher.isWorking && switcher.phase == SwitchPhase.IDLE) {
            selStartAtRequest = editText.selectionStart
            selEndAtRequest = editText.selectionEnd
        }

        when (switcher.onRequest(clipId, requestedId, loaded, session.saving)) {
            SwitchRequest.IGNORE, SwitchRequest.NOOP, SwitchRequest.KEEP_PENDING -> Unit

            SwitchRequest.CANCEL_PENDING -> {
                closeSwitchDialog()
                session.pendingSwitch = null
                restoreSelection()
            }

            SwitchRequest.REJECT_BUSY -> toast(ClipEditMessages.SWITCH_BLOCKED_SAVING)

            SwitchRequest.REJECT_SAVING -> {
                session.switchRejectedDuringSave = true
                toast(ClipEditMessages.SWITCH_BLOCKED_SAVING)
            }

            SwitchRequest.REJECT_NOT_READY -> toast(ClipEditMessages.SWITCH_NOT_READY)

            SwitchRequest.BEGIN -> beginSwitch(requestedId)
        }
    }

    private fun beginSwitch(target: Long) {
        closeSwitchDialog()
        session.pendingSwitch = null

        val token = switcher.seq

        // معاينة قصيرة لعنوان B من بياناته الوصفية دون قراءة جسمه ودون إنشاء جلسة له.
        manager.run<String?>({ repo ->
            if (ClipEditLogic.isNewClip(target)) ClipEditMessages.NEW_CLIP_LABEL else repo.meta(target)?.preview
        }) { preview ->
            onPreviewReady(token, target, preview)
        }
    }

    private fun onPreviewReady(token: Int, target: Long, preview: String?) {
        if (isFinishing || isDestroyed) {
            return
        }

        if (preview == null) {
            if (switcher.dropPreview(token, target)) {
                toast(ClipEditMessages.NOT_FOUND_ON_OPEN)
            }
            return
        }

        if (!loaded) {
            if (switcher.dropPreview(token, target)) {
                toast(ClipEditMessages.SWITCH_NOT_READY)
            }
            return
        }

        if (session.saving) {
            if (switcher.dropPreview(token, target)) {
                session.switchRejectedDuringSave = true
                toast(ClipEditMessages.SWITCH_BLOCKED_SAVING)
            }
            return
        }

        if (discardDialog?.isShowing == true) {
            switcher.dropPreview(token, target)
            return
        }

        if (!switcher.previewReady(token, target)) {
            return
        }

        showSwitchDialog(token, target, ClipEditMessages.previewOf(preview))
    }

    /** الحوار مرتبط برمزه وهدفه المعروض فيه؛ أي طلب أحدث يغلقه ويُبطل أزراره. */
    private fun showSwitchDialog(token: Int, target: Long, previewB: String) {
        val previewA = if (ClipEditLogic.isNewClip(clipId)) {
            ClipEditMessages.NEW_CLIP_LABEL
        } else {
            ClipEditMessages.previewOf(original)
        }

        val kind = ClipSwitchLogic.dialogKind(original, editText.text.toString())
        val builder = AlertDialog.Builder(this)

        session.pendingSwitch = PendingSwitch(target, previewB)

        if (kind == DialogKind.CLEAN) {
            builder
                .setMessage(ClipEditMessages.switchCleanMessage(previewA, previewB))
                .setPositiveButton(ClipEditMessages.SWITCH_REPLACE) { _, _ -> onReplace(token, target) }
                .setNegativeButton(ClipEditMessages.keepEditingLabel(previewA)) { _, _ -> onKeepEditing(token) }
        } else {
            builder
                .setMessage(ClipEditMessages.switchDirtyMessage(previewA, previewB))
                .setPositiveButton(ClipEditMessages.SWITCH_SAVE) { _, _ -> onSaveAndSwitch(token, target) }
                .setNegativeButton(ClipEditMessages.SWITCH_DISCARD) { _, _ -> onDiscardAndSwitch(token, target) }
                .setNeutralButton(ClipEditMessages.keepEditingLabel(previewA)) { _, _ -> onKeepEditing(token) }
        }

        switchDialog = builder
            .setOnCancelListener { onKeepEditing(token) }
            .show()
    }

    /** بعد إعادة إنشاء الشاشة: يُعاد عرض الحوار للهدف نفسه الذي رآه المستخدم، دون تنفيذ تلقائي. */
    private fun restorePendingDialog() {
        val pendingSwitch = session.pendingSwitch ?: return

        if (!loaded || session.saving || switcher.phase != SwitchPhase.IDLE) {
            session.pendingSwitch = null
            return
        }

        val token = switcher.reopen(pendingSwitch.targetId)

        showSwitchDialog(token, pendingSwitch.targetId, pendingSwitch.targetPreview)
    }

    private fun closeSwitchDialog() {
        switchDialog?.setOnCancelListener(null)
        switchDialog?.dismiss()
        switchDialog = null
    }

    private fun restoreSelection() {
        val (s, e) = ClipEditLogic.clampSelection(selStartAtRequest, selEndAtRequest, editText.text.length)
        editText.setSelection(s, e)
    }

    /** «متابعة تعديل A» أو إلغاء الحوار: لا حفظ ولا تجاهل ولا جلسة جديدة؛ النص والمؤشر كما كانا. */
    private fun onKeepEditing(token: Int) {
        if (isFinishing || isDestroyed) {
            return
        }

        if (switcher.keepEditing(token)) {
            session.pendingSwitch = null
            restoreSelection()
        }
    }

    /** استبدال نظيف: A غير معدّل، فيصير B هو محتوى المحرر. لا كتابة على أي سجل. */
    private fun onReplace(token: Int, target: Long) {
        if (isFinishing || isDestroyed || !switcher.choose(token, target, SwitchPhase.IDLE)) {
            return
        }

        session.pendingSwitch = null
        switchTo(target)
    }

    /** «حفظ التعديلات»: كتابة أصل A عبر المسار المعتمد؛ لا انتقال إلا بعد نجاحها، والهدف B ثابت. */
    private fun onSaveAndSwitch(token: Int, target: Long) {
        if (isFinishing || isDestroyed || !switcher.choose(token, target, SwitchPhase.SAVING_SWITCH)) {
            return
        }

        session.pendingSwitch = null

        val text = editText.text.toString()

        if (ClipEditLogic.validate(text) == ClipEditLogic.Validation.BLANK) {
            switcher.workDone()
            toast(ClipEditMessages.EMPTY_NOT_SAVED)
            restoreSelection()
            return
        }

        setEditable(false)

        if (!session.save(text, ClipEditSaver(manager, drafts), target)) {
            switcher.workDone()
            setEditable(true)
        }
    }

    /** «تجاهل التعديلات»: لا حفظ لها ولا كتابة مسودة؛ أي مسودة أقدم تبقى، ثم ينتقل. */
    private fun onDiscardAndSwitch(token: Int, target: Long) {
        if (isFinishing || isDestroyed || !switcher.choose(token, target, SwitchPhase.DISCARDING)) {
            return
        }

        session.pendingSwitch = null

        val action = ClipSwitchLogic.draftActionOnDiscard(session.sessionWroteDraft, session.olderDraft)

        if (action == DraftAction.KEEP) {
            switcher.workDone()
            switchTo(target)
            return
        }

        val id = clipId
        val store = drafts
        val older = session.olderDraft

        setEditable(false)

        manager.run<Boolean>({
            if (action == DraftAction.RESTORE_OLDER && older != null) {
                store.write(older)
            } else {
                store.delete(id)
            }

            true
        }) { ok ->
            onDiscardCleaned(ok == true, target, id)
        }
    }

    private fun onDiscardCleaned(ok: Boolean, target: Long, id: Long) {
        if (isFinishing || isDestroyed || clipId != id || switcher.phase != SwitchPhase.DISCARDING) {
            return
        }

        switcher.workDone()

        if (!ok) {
            setEditable(true)
            toast(ClipEditMessages.SWITCH_DISCARD_FAILED)
            return
        }

        switchTo(target)
    }

    /**
     * يجعل [newId] هو العنصر الجاري فعلًا: جلسة جديدة معزولة، وحالة نظيفة، وIntent محدَّث كي لا
     * تعيد إعادة الإنشاء (تدوير الشاشة) العنصر القديم. نتائج التحميل القديمة تُهمل ببوابة الصلاحية.
     */
    private fun switchTo(newId: Long) {
        closeSwitchDialog()
        switcher.reset()

        discardDialog?.setOnDismissListener(null)
        discardDialog?.dismiss()
        discardDialog = null

        unregisterDraftSession(retainForRotation = false)
        editorAccessWatch?.close()
        editorAccessWatch = null
        editorAccessLease = null
        session.detach()

        clipId = newId
        session = ClipEditSession(newId)
        original = ""
        loaded = false
        encryptedClip = false
        protectedDraftSession = false
        draftFrozenForLock = false
        firstTapDone = false

        setIntent(ClipEditActivity.intent(this, newId))

        editText.isEnabled = false
        editText.setText("")
        saveButton.isEnabled = false

        session.attach { result -> onSaveResult(result) }

        val app = application as ArabicSmartKeyboardApplication
        protectedDraftSession = app.vaultManager.currentSession() != null
        session.protectedDraftSession = protectedDraftSession
        if (protectedDraftSession) {
            draftCoordinator = app.draftCoordinator
            draftReadinessPending = true
            setEditable(false)
            app.draftCoordinator.awaitMigrationReady { ready ->
                draftReadinessPending = false
                if (!ready || isFinishing || isDestroyed) {
                    if (!isFinishing) closeWithMessage("تعذر تجهيز مسودات الخزنة بأمان.")
                } else {
                    continueEditorLoad(null, null)
                }
            }
        } else {
            loadFromStorage()
        }
    }

    // ------------------------------------------------------------------
    // الرجوع (قرار واحد لكل الوسائل)
    // ------------------------------------------------------------------

    /** Android 13+: رجوع حديث (زر/إيماءة النظام) يمر بالقرار الموحد نفسه. */
    private fun registerBackCallback() {
        if (Build.VERSION.SDK_INT >= 33) {
            val callback = OnBackInvokedCallback { requestExit() }

            onBackInvokedDispatcher.registerOnBackInvokedCallback(
                OnBackInvokedDispatcher.PRIORITY_DEFAULT,
                callback
            )

            backCallback = callback
        }
    }

    /** Android 12 وما قبله (وأي مسار تقليدي): القرار الموحد نفسه، ولا يتكرر الحوار. */
    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        requestExit()
    }

    private fun requestExit() {
        if (session.saving || switcher.isWorking) {
            return
        }

        if (switcher.phase == SwitchPhase.PREPARING) {
            // طلب انتقال في مرحلة المعاينة: يُلغى قبل قرار الرجوع.
            switcher.reset()
            session.pendingSwitch = null
        }

        val current = if (loaded) editText.text.toString() else original

        when (ClipEditLogic.onBack(original, current)) {
            ClipEditLogic.BackAction.CLOSE -> finish()
            ClipEditLogic.BackAction.ASK_DISCARD -> showDiscardDialog()
        }
    }

    private fun discardAndFinish() {
        if (protectedDraftSession) {
            val coordinator = draftCoordinator
            if (coordinator == null) {
                toast("تعذر تجاهل المسودة المشفرة بأمان.")
                return
            }
            setEditable(false)
            coordinator.discard(session.sessionId) { deleted ->
                if (deleted) {
                    finish()
                } else if (!isFinishing && !isDestroyed) {
                    registerProtectedDraftSession()
                    publishDraftSnapshot()
                    setEditable(true)
                    toast("تعذر حذف المسودة المشفرة؛ بقيت بياناتك محفوظة.")
                }
            }
            return
        }

        val id = clipId
        val store = drafts
        manager.run({ store.delete(id) }, { })
        finish()
    }

    private fun showDiscardDialog() {
        if (discardDialog?.isShowing == true) {
            return
        }

        val start = editText.selectionStart
        val end = editText.selectionEnd

        discardDialog = AlertDialog.Builder(this)
            .setTitle(ClipEditMessages.DISCARD_TITLE)
            .setPositiveButton(ClipEditMessages.DISCARD) { _, _ -> discardAndFinish() }
            .setNegativeButton(ClipEditMessages.KEEP_EDITING) { dialog, _ -> dialog.dismiss() }
            .setOnDismissListener {
                // العودة إلى الحقل بنصه ومؤشره وتحديده كما كانت.
                val (s, e) = ClipEditLogic.clampSelection(start, end, editText.text.length)
                editText.setSelection(s, e)
            }
            .show()
    }

    override fun onDestroy() {
        manager.removeVaultLockListener(vaultLockListener)
        ClipEditHost.unregister(this)
        unregisterDraftSession(retainForRotation = isChangingConfigurations)

        session.detach()
        editorAccessWatch?.close()
        editorAccessWatch = null
        editorAccessLease = null

        discardDialog?.setOnDismissListener(null)
        discardDialog?.dismiss()
        discardDialog = null

        // الحوار فقط يُغلق؛ الهدف المعلّق يبقى في الجلسة ليُعاد عرضه بعد إعادة الإنشاء.
        closeSwitchDialog()

        if (Build.VERSION.SDK_INT >= 33) {
            (backCallback as? OnBackInvokedCallback)?.let {
                onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it)
            }
        }

        super.onDestroy()
    }

    companion object {
        const val EXTRA_CLIP_ID = "clip_id"
        private const val NO_ID = ClipEditLogic.NO_ID

        /** نية الفتح: معرّف العنصر فقط، ولا نص في أي حقل. */
        fun intent(context: Context, clipId: Long): Intent =
            Intent(context, ClipEditActivity::class.java).putExtra(EXTRA_CLIP_ID, clipId)

        /** نية «مقطع جديد»: الـActivity نفسها بهدف NEW_CLIP؛ لا معرّف مقطع ولا نص. */
        fun newClipIntent(context: Context): Intent = intent(context, ClipEditLogic.NEW_CLIP_KEY)
    }
}
