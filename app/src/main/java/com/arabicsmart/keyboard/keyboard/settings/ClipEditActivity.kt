package com.arabicsmart.keyboard.settings

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import com.arabicsmart.keyboard.clip.ClipDraftStore
import com.arabicsmart.keyboard.clip.ClipEditLogic
import com.arabicsmart.keyboard.clip.ClipEditMessages
import com.arabicsmart.keyboard.clip.ClipEditSaver
import com.arabicsmart.keyboard.clip.ClipEditSession
import com.arabicsmart.keyboard.clip.ClipManager
import com.arabicsmart.keyboard.clip.ClipMessages
import com.arabicsmart.keyboard.clip.ClipPaths
import com.arabicsmart.keyboard.clip.EditSnapshot
import com.arabicsmart.keyboard.clip.EditStateCodec
import com.arabicsmart.keyboard.clip.UpdateResult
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
class ClipEditActivity : Activity() {

    private lateinit var manager: ClipManager
    private lateinit var drafts: ClipDraftStore
    private lateinit var session: ClipEditSession
    private lateinit var editText: EditText
    private lateinit var saveButton: Button

    private var clipId = NO_ID
    private var original = ""
    private var loaded = false
    private var firstTapDone = false
    private var discardDialog: AlertDialog? = null
    private var backCallback: Any? = null

    private class LoadResult(
        val stored: String?,
        val choice: ClipEditLogic.StartChoice,
        val draft: EditSnapshot?
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        manager = ClipManager.get(this)
        drafts = ClipDraftStore(File(ClipPaths.root(this), "drafts"))
        clipId = intent?.getLongExtra(EXTRA_CLIP_ID, NO_ID) ?: NO_ID

        @Suppress("DEPRECATION")
        val retainedSession = lastNonConfigurationInstance as? ClipEditSession

        session = if (retainedSession != null && retainedSession.clipId == clipId) {
            retainedSession
        } else {
            ClipEditSession(clipId)
        }

        buildUi()
        registerBackCallback()

        if (clipId == NO_ID) {
            closeWithMessage(ClipEditMessages.NOT_FOUND_ON_OPEN)
            return
        }

        val retained = if (retainedSession != null) session.snapshot else null

        @Suppress("DEPRECATION")
        val fromBundle = if (retained == null && savedInstanceState != null) {
            EditStateCodec.decode({ key -> savedInstanceState.get(key) }, clipId)
        } else {
            null
        }

        val snapshot = ClipEditLogic.startSnapshot(retained, fromBundle)

        if (snapshot != null) {
            // استعادة: لا يُعاد التحميل من التخزين فوق النص الجاري تعديله.
            restore(snapshot)
        } else {
            loadFromStorage()
        }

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

        editText = EditText(this)
        editText.inputType = InputType.TYPE_CLASS_TEXT or
            InputType.TYPE_TEXT_FLAG_MULTI_LINE or
            InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        editText.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI
        editText.gravity = Gravity.TOP
        editText.textDirection = View.TEXT_DIRECTION_FIRST_STRONG
        editText.textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        editText.isSaveEnabled = false
        editText.isEnabled = false

        // أول لمسة فقط تنقل المؤشر إلى نهاية النص (حتى فوق مساحة فارغة داخل الحقل)،
        // وبعدها تعمل اللمسات بطريقة التحرير الطبيعية.
        editText.setOnTouchListener { v, event ->
            if (!firstTapDone && event.actionMasked == MotionEvent.ACTION_UP && loaded) {
                firstTapDone = true

                v.post {
                    editText.setSelection(editText.text.length)
                }
            }

            false
        }

        root.addView(editText, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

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

            v.setPadding(padding, padding + top, padding, padding + bottom)
            insets
        }

        setContentView(root)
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

        manager.run<LoadResult>({ repo ->
            val stored = repo.readText(id)

            if (stored == null) {
                store.delete(id)
                LoadResult(null, ClipEditLogic.StartChoice.STORED, null)
            } else {
                val read = store.read(id)

                val draft = when (read) {
                    is ClipDraftStore.ReadResult.Valid -> read.draft
                    else -> null
                }

                if (read is ClipDraftStore.ReadResult.Invalid) {
                    store.delete(id)
                }

                val choice = ClipEditLogic.chooseStart(stored, draft)

                if (choice == ClipEditLogic.StartChoice.STALE_DRAFT) {
                    store.delete(id)
                }

                LoadResult(stored, choice, draft)
            }
        }) { result ->
            if (!isFinishing && !isDestroyed) {
                onLoaded(result)
            }
        }
    }

    private fun onLoaded(result: LoadResult?) {
        val stored = result?.stored

        if (result == null || stored == null) {
            // لا يُنشأ عنصر بديل: رسالة قصيرة ثم إغلاق آمن.
            closeWithMessage(ClipEditMessages.NOT_FOUND_ON_OPEN)
            return
        }

        val draft = result.draft

        if (result.choice == ClipEditLogic.StartChoice.DRAFT && draft != null) {
            restore(draft)
            toast(ClipEditMessages.DRAFT_RESTORED)
            return
        }

        if (result.choice == ClipEditLogic.StartChoice.STALE_DRAFT) {
            toast(ClipEditMessages.DRAFT_STALE)
        }

        original = stored
        editText.setText(stored)
        markLoaded()
    }

    private fun restore(snapshot: EditSnapshot) {
        original = snapshot.original
        firstTapDone = snapshot.firstTapDone
        editText.setText(snapshot.current)

        val (start, end) = ClipEditLogic.clampSelection(
            snapshot.selStart,
            snapshot.selEnd,
            editText.text.length
        )

        editText.setSelection(start, end)
        markLoaded()
    }

    private fun markLoaded() {
        loaded = true
        editText.isEnabled = true
        saveButton.isEnabled = !session.saving
    }

    private fun snapshot(): EditSnapshot? {
        if (!loaded) {
            return null
        }

        return EditSnapshot(
            clipId,
            original,
            editText.text.toString(),
            editText.selectionStart,
            editText.selectionEnd,
            firstTapDone
        )
    }

    /** يحتفظ بالجلسة وحالتها عبر تدوير الشاشة بلا حد Bundle (ذاكرة فقط). */
    @Suppress("DEPRECATION")
    override fun onRetainNonConfigurationInstance(): Any? {
        session.snapshot = snapshot()
        return session
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)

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

        val snap = snapshot() ?: return
        val store = drafts

        manager.run({
            if (ClipEditLogic.hasChanges(snap.original, snap.current)) {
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
        if (!loaded || session.saving) {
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

    private fun onSaveResult(result: UpdateResult?) {
        when (result) {
            is UpdateResult.Updated -> finish()

            is UpdateResult.MergedInto -> {
                toast(ClipEditMessages.MERGED)
                finish()
            }

            is UpdateResult.NotFound -> failSave(ClipEditMessages.NOT_FOUND_ON_SAVE)
            is UpdateResult.Rejected -> failSave(ClipMessages.rejected(result.violation))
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
        if (session.saving) {
            return
        }

        val current = if (loaded) editText.text.toString() else original

        when (ClipEditLogic.onBack(original, current)) {
            ClipEditLogic.BackAction.CLOSE -> finish()
            ClipEditLogic.BackAction.ASK_DISCARD -> showDiscardDialog()
        }
    }

    private fun discardAndFinish() {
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
        session.detach()

        discardDialog?.setOnDismissListener(null)
        discardDialog?.dismiss()
        discardDialog = null

        if (Build.VERSION.SDK_INT >= 33) {
            (backCallback as? OnBackInvokedCallback)?.let {
                onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it)
            }
        }

        super.onDestroy()
    }

    companion object {
        const val EXTRA_CLIP_ID = "clip_id"
        private const val NO_ID = -1L

        /** نية الفتح: معرّف العنصر فقط، ولا نص في أي حقل. */
        fun intent(context: Context, clipId: Long): Intent =
            Intent(context, ClipEditActivity::class.java).putExtra(EXTRA_CLIP_ID, clipId)
    }
}
