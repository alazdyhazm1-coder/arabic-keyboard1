package com.arabicsmart.keyboard.clip

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.graphics.drawable.GradientDrawable
import android.text.Selection
import android.text.Spannable
import android.view.ActionMode
import android.view.Gravity
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.arabicsmart.keyboard.keyboard.KeyboardTheme
import com.arabicsmart.keyboard.keyboard.ThemeSlot
import com.arabicsmart.keyboard.keyboard.ToolIds
import java.io.File

/**
 * عارض النصوص الطويلة داخل منطقة لوحة المفاتيح (7.2). يفهرس الملف بالتدفق، ويعرض دفعات
 * (40 سطرًا أو 64 KiB)، وينسخ ويشارك ضمن حد 50,000 نقطة Unicode. القراءة كلها على خيط الحافظة
 * الوحيد عبر [ClipManager.run]، والنتائج تُنشر على الخيط الرئيسي فقط إن كانت تذكرتها الحالية.
 * تُستدعى دوال هذا الصنف من الخيط الرئيسي فقط.
 */
class ClipViewerPanel(
    private val context: Context,
    private val themeProvider: () -> KeyboardTheme,
    private val manager: ClipManager,
    private val clipId: Long,
    restore: ViewerState?,
    private val callbacks: Callbacks
) {

    interface Callbacks {
        fun onBack()
        fun onStatus(text: String, warning: Boolean)

        /**
         * يطلب المستخدم مشاركة المقطع الحالي: الخدمة تعرض التأكيد المستقل ثم تجهّز المشاركة وتطلقها
         * عبر المسار المشترك (ClipShareEngine)، وتعيد العارض تلقائيًا بهذه الحالة بعد العودة.
         */
        fun onShareRequest(state: ViewerState)
    }

    private sealed class OpenOutcome {
        class Ready(
            val index: ClipLineIndex,
            val metaLines: Int,
            val metaBytes: Long,
            val temporaryAccessExpiresAtElapsedRealtime: Long?
        ) : OpenOutcome()
        object TooManyLines : OpenOutcome()
        object Missing : OpenOutcome()
        object Failed : OpenOutcome()
    }

    private sealed class LoadOutcome {
        class Ok(val batch: ViewBatch, val text: String) : LoadOutcome()
        object Missing : LoadOutcome()
        object Failed : LoadOutcome()
    }

    val view = LinearLayout(context)

    private val theme: KeyboardTheme get() = themeProvider()
    private val main = Handler(Looper.getMainLooper())
    private val viewGate = OperationGate()
    private val actionGate = OperationGate()

    private var restoreState: ViewerState? = restore
    private var disposed = false
    private var temporaryAccessExpiresAtElapsedRealtime: Long? = null
    private var grantExpiryRunnable: Runnable? = null
    private val changeListener: () -> Unit = {
        if (!disposed) revalidateAccessOnResume()
    }
    private val vaultLockListener: () -> Unit = {
        if (!disposed) {
            // قفل الخزنة يبطل التذكرة ويمحو الفهرس والدفعة والنص وكل حالة استعادة.
            clearProtectedContent()
            dispose()
            callbacks.onBack()
        }
    }
    private var index: ClipLineIndex? = null
    private var indexContext: ClipOperationContext? = null
    private var currentBatch: ViewBatch? = null
    private var currentText: String = ""
    private val history = ArrayList<Long>()
    private var loading = false
    private var gotoMode = false
    private val gotoDigits = StringBuilder()
    private var fixedNotice: String? = null
    private var message: String? = null
    private var messageWarning = false
    private var pendingScrollY = 0

    private lateinit var infoText: TextView
    private lateinit var noticeText: TextView
    private lateinit var messageText: TextView
    private lateinit var scrollView: ScrollView
    private lateinit var textView: TextView
    private lateinit var bottomRows: LinearLayout
    private lateinit var gotoPad: LinearLayout
    private lateinit var gotoDisplay: TextView
    private lateinit var prevButton: TextView
    private lateinit var nextButton: TextView
    private lateinit var gotoButton: TextView
    private lateinit var shareButton: TextView
    private lateinit var copyAllButton: TextView
    private lateinit var copyBatchButton: TextView
    private lateinit var copySelButton: TextView

    init {
        build()
        manager.addVaultLockListener(vaultLockListener)
        manager.addChangeListener(changeListener)
        view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                if (!disposed) revalidateAccessOnResume()
            }

            override fun onViewDetachedFromWindow(v: View) = Unit
        })
        startOpen()
    }

    // ------------------------------------------------------------------
    // دورة الحياة
    // ------------------------------------------------------------------

    /** يُلغي كل العمليات ويُبطل أي نتيجة قادمة (عند إغلاق العارض أو تغيّر السياق). */
    fun dispose() {
        if (disposed) {
            return
        }

        disposed = true
        clearGrantExpiryTimer()
        manager.removeVaultLockListener(vaultLockListener)
        manager.removeChangeListener(changeListener)
        viewGate.cancelAll()
        actionGate.cancelAll()
        temporaryAccessExpiresAtElapsedRealtime = null
        currentText = ""
        currentBatch = null
        index = null
        indexContext = null
        history.clear()
        restoreState = null
        fixedNotice = null
        loading = false
        gotoMode = false
        gotoDigits.setLength(0)
        pendingScrollY = 0
        if (::textView.isInitialized) {
            textView.text = ""
        }
    }

    /** إعادة التحقق من التذكرة نفسها عند عودة العارض أو تغير بيانات المقطع. */
    fun revalidateAccessOnResume() {
        if (disposed) return
        val deadline = temporaryAccessExpiresAtElapsedRealtime
        if (deadline != null && SystemClock.elapsedRealtime() >= deadline) {
            expireTemporaryAccess()
            return
        }
        val context = indexContext ?: return
        try {
            manager.withAuthorizedEffect(context, clipId, ClipAccessOperation.PUBLISH_TEXT) { Unit }
        } catch (_: ClipAccessDeniedException) {
            val now = SystemClock.elapsedRealtime()
            clearProtectedContent()
            say(
                when {
                    deadline != null && now >= deadline ->
                        "انتهت صلاحية الوصول المؤقت للمقطع. أعد إدخال PIN لفتحه."
                    deadline != null ->
                        "أُبطل الوصول المؤقت إلى هذا المقطع. أعد إدخال PIN لفتحه."
                    else -> ViewerMessages.READ_FAILED
                },
                true
            )
            refreshChrome()
        }
    }

    private fun clearGrantExpiryTimer() {
        grantExpiryRunnable?.let(main::removeCallbacks)
        grantExpiryRunnable = null
    }

    private fun scheduleGrantExpiryTimer() {
        clearGrantExpiryTimer()
        val deadline = temporaryAccessExpiresAtElapsedRealtime ?: return
        val now = SystemClock.elapsedRealtime()
        if (now >= deadline) {
            expireTemporaryAccess()
            return
        }
        val task = Runnable {
            grantExpiryRunnable = null
            if (disposed) return@Runnable
            if (SystemClock.elapsedRealtime() >= deadline) {
                expireTemporaryAccess()
            } else {
                scheduleGrantExpiryTimer()
            }
        }
        grantExpiryRunnable = task
        main.postDelayed(task, deadline - now)
    }

    private fun expireTemporaryAccess() {
        if (disposed) return
        viewGate.cancelAll()
        actionGate.cancelAll()
        loading = false
        restoreState = null
        clearProtectedContent()
        say("انتهت صلاحية الوصول المؤقت للمقطع. أعد إدخال PIN لفتحه.", true)
        refreshChrome()
    }

    /** حالة العارض للعودة من المشاركة (ذاكرة فقط، بلا نص). */
    fun snapshotState(): ViewerState {
        val idx = index
        val batch = currentBatch

        return ViewerState(
            clipId,
            batch?.start ?: 0L,
            ArrayList(history),
            scrollView.scrollY,
            idx?.length ?: 0L,
            idx?.lineCount ?: 0
        )
    }

    // ------------------------------------------------------------------
    // أدوات واجهة
    // ------------------------------------------------------------------

    private fun dp(value: Int): Int =
        (value * context.resources.displayMetrics.density).toInt()

    private fun color(slot: ThemeSlot): Int = theme.color(slot)

    private fun rounded(fill: Int, radiusDp: Int = 6): GradientDrawable {
        val shape = GradientDrawable()
        shape.setColor(fill)
        shape.cornerRadius = dp(radiusDp).toFloat()
        return shape
    }

    private fun button(label: String, onClick: () -> Unit): TextView {
        val style = theme.toolStyle(ToolIds.CLIPBOARD)
        val b = TextView(context)

        b.text = label
        b.gravity = Gravity.CENTER
        b.textSize = 14f
        b.isSingleLine = true
        b.setTextColor(style.icon)
        b.background = rounded(style.background)
        b.setPadding(dp(8), dp(10), dp(8), dp(10))
        b.setOnClickListener { onClick() }

        return b
    }

    private fun weighted(weight: Float = 1f): LinearLayout.LayoutParams {
        val params = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, weight)
        params.setMargins(dp(2), dp(2), dp(2), dp(2))
        return params
    }

    private fun label(size: Float, slot: ThemeSlot): TextView {
        val t = TextView(context)
        t.textSize = size
        t.setTextColor(color(slot))
        return t
    }

    private fun look(button: TextView, enabled: Boolean) {
        button.alpha = if (enabled) 1f else 0.4f
    }

    // ------------------------------------------------------------------
    // البناء
    // ------------------------------------------------------------------

    private fun build() {
        view.orientation = LinearLayout.VERTICAL
        view.layoutDirection = View.LAYOUT_DIRECTION_RTL
        view.setBackgroundColor(color(ThemeSlot.KEYBOARD_BG))
        view.setPadding(dp(8), dp(6), dp(8), dp(6))

        // الشريط العلوي: رجوع، مؤشر الأسطر، مشاركة.
        val top = LinearLayout(context)
        top.orientation = LinearLayout.HORIZONTAL
        top.gravity = Gravity.CENTER_VERTICAL

        // السهم يتجه يمينًا في واجهة RTL (يظهر عند أقصى اليمين قبل كلمة «رجوع»).
        val back = button("→  رجوع") { callbacks.onBack() }

        infoText = label(14f, ThemeSlot.KEY_TEXT)
        infoText.gravity = Gravity.CENTER

        shareButton = button("مشاركة") { onShareClick() }

        top.addView(back, weighted(1f))
        top.addView(infoText, weighted(3f))
        top.addView(shareButton, weighted(1.2f))
        view.addView(top)


        noticeText = label(11f, ThemeSlot.WARNING_TEXT)
        noticeText.visibility = View.GONE
        view.addView(noticeText)

        // النص المعروض: اتجاهه مستقل عن اتجاه الواجهة (لكل فقرة حسب محتواها).
        scrollView = ScrollView(context)
        scrollView.isFillViewport = true

        textView = ViewerTextView(context) { copySelection() }
        textView.textSize = 17f
        textView.setTextColor(color(ThemeSlot.KEY_TEXT))
        textView.textDirection = View.TEXT_DIRECTION_FIRST_STRONG
        textView.textAlignment = View.TEXT_ALIGNMENT_TEXT_START
        textView.setPadding(dp(6), dp(4), dp(6), dp(4))
        textView.setTextIsSelectable(true)
        textView.customSelectionActionModeCallback = SelectionCallback()

        scrollView.addView(
            textView,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        view.addView(scrollView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        messageText = label(11f, ThemeSlot.STATUS_TEXT)
        messageText.visibility = View.GONE
        view.addView(messageText)

        bottomRows = buildBottomRows()
        view.addView(bottomRows)

        gotoPad = buildGotoPad()
        view.addView(gotoPad)

        refreshChrome()
    }

    private fun buildBottomRows(): LinearLayout {
        val rows = LinearLayout(context)
        rows.orientation = LinearLayout.VERTICAL

        val nav = LinearLayout(context)
        nav.orientation = LinearLayout.HORIZONTAL

        prevButton = button("السابق") { goPrevious() }
        nextButton = button("اللاحق") { goNext() }
        gotoButton = button("انتقال لسطر") { openGoto() }

        nav.addView(prevButton, weighted())
        nav.addView(nextButton, weighted())
        nav.addView(gotoButton, weighted(1.3f))

        val copies = LinearLayout(context)
        copies.orientation = LinearLayout.HORIZONTAL

        copyAllButton = button("نسخ الكل") { copyAll() }
        copyBatchButton = button("نسخ الدفعة") { copyBatch() }
        copySelButton = button("نسخ التحديد") { copySelection() }

        copies.addView(copyAllButton, weighted())
        copies.addView(copyBatchButton, weighted())
        copies.addView(copySelButton, weighted())

        rows.addView(nav)
        rows.addView(copies)

        return rows
    }

    private fun buildGotoPad(): LinearLayout {
        val pad = LinearLayout(context)
        pad.orientation = LinearLayout.VERTICAL
        pad.visibility = View.GONE

        val digits = LinearLayout(context)
        digits.orientation = LinearLayout.HORIZONTAL
        digits.layoutDirection = View.LAYOUT_DIRECTION_LTR

        for (d in 0..9) {
            val b = button(d.toString()) { appendDigit(d) }
            digits.addView(b, weighted())
        }

        val row = LinearLayout(context)
        row.orientation = LinearLayout.HORIZONTAL

        gotoDisplay = label(14f, ThemeSlot.KEY_TEXT)
        gotoDisplay.gravity = Gravity.CENTER

        val erase = button("⌫") { eraseDigit() }
        val go = button("انتقال") { submitGoto() }
        val cancel = button("إلغاء") { closeGoto() }

        row.addView(gotoDisplay, weighted(1.5f))
        row.addView(erase, weighted())
        row.addView(go, weighted())
        row.addView(cancel, weighted())

        pad.addView(digits)
        pad.addView(row)

        return pad
    }

    // ------------------------------------------------------------------
    // الفتح والفهرسة
    // ------------------------------------------------------------------

    private fun openJob(repo: ClipOperations, token: CancelToken): OpenOutcome {
        val meta = repo.meta(clipId) ?: return OpenOutcome.Missing
        val source = repo.openBody(clipId) ?: return OpenOutcome.Missing

        return try {
            when (val result = ClipLineIndexer.build(
                source,
                ViewerLimits.MAX_LINES,
                ViewerLimits.READ_BUFFER
            ) { token.isCancelled }) {
                is IndexResult.Built ->
                    OpenOutcome.Ready(
                        result.index,
                        meta.lineCount,
                        meta.byteCount,
                        meta.temporaryAccessExpiresAtElapsedRealtime
                    )

                is IndexResult.TooManyLines -> OpenOutcome.TooManyLines
                is IndexResult.Cancelled -> OpenOutcome.Failed
                is IndexResult.Unreadable -> OpenOutcome.Failed
            }
        } catch (e: Exception) {
            OpenOutcome.Failed
        } finally {
            try {
                source.close()
            } catch (e: Exception) {
                // لا شيء.
            }
        }
    }

    private fun startOpen() {
        clearProtectedContent()
        val request = viewGate.begin()
        loading = true
        refreshChrome()

        manager.issueClipOperation(clipId, ClipAccessOperation.PUBLISH_TEXT) { start ->
            if (disposed || !viewGate.isCurrent(request)) return@issueClipOperation
            val context = (start as? ClipOperationStart.Issued)?.context
            if (context == null) {
                clearProtectedContent()
                loading = false
                failOpen(if (start is ClipOperationStart.Denied) ViewerMessages.READ_FAILED else ViewerMessages.CLIP_MISSING)
                return@issueClipOperation
            }

            manager.run<OpenOutcome>({ repo -> openJob(repo, request.token) }) { outcome ->
                if (!disposed && viewGate.isCurrent(request)) {
                    loading = false
                    onOpened(outcome, context)
                }
            }
        }
    }

    /** لا يُنشر الفهرس إلا ما دامت تذكرة النشر التي سبقت قراءته صالحة. */
    private fun onOpened(outcome: OpenOutcome?, context: ClipOperationContext) {
        when (outcome) {
            is OpenOutcome.Ready -> {
                try {
                    val deadline = outcome.temporaryAccessExpiresAtElapsedRealtime
                    if (deadline != null && SystemClock.elapsedRealtime() >= deadline) {
                        expireTemporaryAccess()
                        return
                    }
                    manager.withAuthorizedEffect(context, clipId, ClipAccessOperation.PUBLISH_TEXT) {
                        if (deadline != null && SystemClock.elapsedRealtime() >= deadline) {
                            throw ClipAccessDeniedException(ClipAccessDeniedException.Reason.NO_GRANT)
                        }
                        index = outcome.index
                        indexContext = context
                        temporaryAccessExpiresAtElapsedRealtime = deadline
                        val metadataNotice = ViewerMessages.metadataNotice(
                            outcome.index.lineCount,
                            outcome.metaLines,
                            outcome.index.length,
                            outcome.metaBytes
                        )
                        fixedNotice = if (deadline != null) {
                            "$metadataNotice\nالمقطع محمي في التخزين؛ الوصول المؤقت متاح حتى انتهاء المهلة."
                        } else {
                            metadataNotice
                        }
                    }
                    scheduleGrantExpiryTimer()
                    // لا نصدر تذكرة أو نُجدول callback أثناء قفل السلطة.
                    beginFirstBatch(outcome.index, context)
                } catch (_: ClipAccessDeniedException) {
                    clearProtectedContent()
                    failOpen(ViewerMessages.READ_FAILED)
                }
            }

            is OpenOutcome.TooManyLines -> failOpen(ViewerMessages.TOO_MANY_LINES)
            is OpenOutcome.Missing -> {
                clearProtectedContent()
                failOpen(ViewerMessages.CLIP_MISSING)
            }
            is OpenOutcome.Failed -> {
                clearProtectedContent()
                failOpen(ViewerMessages.READ_FAILED)
            }
            null -> {
                clearProtectedContent()
                failOpen(ViewerMessages.READ_FAILED)
            }
        }
    }

    private fun clearProtectedContent() {
        clearGrantExpiryTimer()
        viewGate.cancelAll()
        actionGate.cancelAll()
        loading = false
        temporaryAccessExpiresAtElapsedRealtime = null
        index = null
        indexContext = null
        currentBatch = null
        currentText = ""
        history.clear()
        pendingScrollY = 0
        gotoMode = false
        gotoDigits.setLength(0)
        if (::textView.isInitialized) {
            textView.text = ""
            if (::scrollView.isInitialized) scrollView.scrollTo(0, 0)
        }
        fixedNotice = null
        refreshChrome()
    }

    private fun failOpen(text: String) {
        if (restoreState != null) {
            // استعادة بعد المشاركة لم تنجح: لا نترك عارضًا فارغًا، بل نعود إلى القائمة.
            restoreState = null
            callbacks.onStatus(text, true)
            callbacks.onBack()
            return
        }

        say(text, true)
        refreshChrome()
    }

    private fun beginFirstBatch(idx: ClipLineIndex, context: ClipOperationContext) {
        val saved = restoreState
        restoreState = null

        var start = 0L

        if (saved != null) {
            val valid = saved.clipId == clipId &&
                saved.byteLength == idx.length &&
                saved.lineCount == idx.lineCount &&
                saved.batchStart in 0L..idx.length &&
                saved.history.all { it in 0L..idx.length }

            if (valid) {
                start = saved.batchStart
                history.addAll(saved.history)
                pendingScrollY = saved.scrollY
            } else {
                fixedNotice = ViewerMessages.RESTORE_MISMATCH
            }
        }

        if (idx.lineCount == 0) {
            try {
                manager.withAuthorizedEffect(context, clipId, ClipAccessOperation.PUBLISH_TEXT) {
                    showEmpty()
                }
            } catch (_: ClipAccessDeniedException) {
                clearProtectedContent()
                failOpen(ViewerMessages.READ_FAILED)
            }
            return
        }

        requestBatch(start, false) { }
    }

    private fun showEmpty() {
        currentBatch = null
        currentText = ""
        textView.setText(ViewerMessages.EMPTY_CLIP, TextView.BufferType.SPANNABLE)
        refreshChrome()
    }

    // ------------------------------------------------------------------
    // الدفعات والتنقل
    // ------------------------------------------------------------------

    private fun batchJob(
        repo: ClipOperations,
        token: CancelToken,
        idx: ClipLineIndex,
        start: Long,
        previousOf: Boolean
    ): LoadOutcome {
        val source = repo.openBody(clipId) ?: return LoadOutcome.Missing
        val cancelled = { token.isCancelled }

        return try {
            if (source.length != idx.length) {
                LoadOutcome.Failed
            } else {
                val planned = if (previousOf) {
                    ViewBatcher.planPrevious(source, idx, start, cancelled)
                } else {
                    ViewBatcher.plan(source, idx, start, idx.length, cancelled)
                }

                when (planned) {
                    is PlanResult.Ok -> {
                        val batch = planned.batch

                        if (batch.oversizeCluster) {
                            LoadOutcome.Ok(batch, "")
                        } else {
                            val text = ViewBatcher.readText(source, batch, cancelled)

                            if (text == null) {
                                LoadOutcome.Failed
                            } else {
                                LoadOutcome.Ok(batch, text)
                            }
                        }
                    }

                    is PlanResult.Cancelled -> LoadOutcome.Failed
                    is PlanResult.Unreadable -> LoadOutcome.Failed
                }
            }
        } catch (e: Exception) {
            LoadOutcome.Failed
        } finally {
            try {
                source.close()
            } catch (e: Exception) {
                // لا شيء.
            }
        }
    }

    private fun requestBatch(start: Long, previousOf: Boolean, onSuccess: () -> Unit) {
        val idx = index ?: return
        val indexedContext = indexContext ?: run {
            clearProtectedContent()
            return
        }
        val request = viewGate.begin()

        loading = true
        say(null, false)
        refreshChrome()

        // إصدار تذكرة نشر جديدة قبل فتح جسم الدفعة وقراءته.
        manager.issueClipOperation(clipId, ClipAccessOperation.PUBLISH_TEXT) { issued ->
            if (disposed || !viewGate.isCurrent(request)) return@issueClipOperation
            val context = (issued as? ClipOperationStart.Issued)?.context
            if (context == null) {
                clearProtectedContent()
                loading = false
                say(ViewerMessages.READ_FAILED, true)
                refreshChrome()
                return@issueClipOperation
            }

            manager.run<LoadOutcome>({ repo ->
                batchJob(repo, request.token, idx, start, previousOf)
            }) { outcome ->
                if (!disposed && viewGate.isCurrent(request)) {
                    loading = false
                    when (outcome) {
                        is LoadOutcome.Ok -> {
                            try {
                                // يمنع استخدام فهرس قديم حتى لو صدر تصريح جديد بعد تبديل الجسم.
                                val scrollY = manager.withAuthorizedEffect(indexedContext, clipId, ClipAccessOperation.PUBLISH_TEXT) {
                                    manager.withAuthorizedEffect(context, clipId, ClipAccessOperation.PUBLISH_TEXT) {
                                        onSuccess()
                                        showBatch(outcome.batch, outcome.text)
                                    }
                                }
                                // لا نُجدول callback حتى يُحرر قفل السلطة.
                                scrollView.post { scrollView.scrollTo(0, scrollY) }
                            } catch (_: ClipAccessDeniedException) {
                                clearProtectedContent()
                                say(ViewerMessages.READ_FAILED, true)
                                refreshChrome()
                            }
                        }
                        is LoadOutcome.Missing -> {
                            clearProtectedContent()
                            say(ViewerMessages.CLIP_MISSING, true)
                            refreshChrome()
                        }
                        is LoadOutcome.Failed, null -> {
                            clearProtectedContent()
                            say(ViewerMessages.READ_FAILED, true)
                            refreshChrome()
                        }
                    }
                }
            }
        }
    }

    private fun showBatch(batch: ViewBatch, original: String): Int {
        currentBatch = batch
        currentText = original

        val shown = if (batch.oversizeCluster) {
            UnicodeText.OVERSIZED_MARK
        } else {
            ViewText.toDisplay(original)
        }

        textView.setText(shown, TextView.BufferType.SPANNABLE)

        val y = pendingScrollY
        pendingScrollY = 0

        refreshChrome()
        return y
    }

    private fun goNext() {
        val batch = currentBatch ?: return
        val idx = index ?: return

        if (batch.end >= idx.length) {
            return
        }

        val from = batch.start

        requestBatch(batch.end, false) { history.add(from) }
    }

    private fun goPrevious() {
        val batch = currentBatch ?: return

        if (batch.start <= 0L) {
            return
        }

        if (history.isNotEmpty()) {
            val target = history[history.size - 1]

            requestBatch(target, false) {
                if (history.isNotEmpty()) {
                    history.removeAt(history.size - 1)
                }
            }
        } else {
            requestBatch(batch.start, true) { }
        }
    }

    private fun openGoto() {
        val idx = index ?: return

        if (idx.lineCount == 0) {
            return
        }

        gotoMode = true
        gotoDigits.setLength(0)
        refreshChrome()
    }

    private fun closeGoto() {
        gotoMode = false
        gotoDigits.setLength(0)
        refreshChrome()
    }

    private fun appendDigit(d: Int) {
        if (gotoDigits.length < MAX_GOTO_DIGITS) {
            gotoDigits.append(d)
            refreshChrome()
        }
    }

    private fun eraseDigit() {
        if (gotoDigits.isNotEmpty()) {
            gotoDigits.setLength(gotoDigits.length - 1)
            refreshChrome()
        }
    }

    private fun submitGoto() {
        val idx = index ?: return
        val line = gotoDigits.toString().toIntOrNull()

        if (line == null || line < 1 || line > idx.lineCount) {
            say(ViewerMessages.invalidLine(idx.lineCount), true)
            refreshChrome()
            return
        }

        gotoMode = false
        gotoDigits.setLength(0)

        // الانتقال يبدأ من إزاحة السطر نفسه، ثم يُقسَّم إن كان طويلًا.
        requestBatch(idx.lineStart(line - 1), false) { history.clear() }
    }

    // ------------------------------------------------------------------
    // النسخ (كلها بتسمية OWN_LABEL وضمن 50,000 نقطة Unicode)
    // ------------------------------------------------------------------

    private fun putOnClipboard(text: String): Boolean {
        return try {
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText(ClipCapture.OWN_LABEL, text))
            true
        } catch (e: Exception) {
            false
        }
    }

    private fun finishCopy(
        context: ClipOperationContext,
        indexedContext: ClipOperationContext,
        text: String,
        what: String,
        tooLong: String
    ) {
        val count = CopyPolicy.codePointsCapped(text, CopyPolicy.MAX)
        when {
            count > CopyPolicy.MAX -> say(tooLong, true)
            text.isEmpty() -> say(ViewerMessages.SELECT_FIRST, true)
            else -> {
                val copied = try {
                    manager.withAuthorizedEffect(indexedContext, clipId, ClipAccessOperation.PUBLISH_TEXT) {
                        manager.withAuthorizedEffect(context, clipId, ClipAccessOperation.COPY) {
                            putOnClipboard(text)
                        }
                    }
                } catch (_: ClipAccessDeniedException) {
                    false
                }
                if (copied) {
                    // التسجيل منفصل عن قفل السلطة ويحدث فقط بعد نجاح وضع المحتوى في الحافظة.
                    manager.recordAction(clipId, ClipAction.COPY)
                    say(ViewerMessages.copied(what, count), false)
                } else {
                    say(ViewerMessages.COPY_FAILED, true)
                }
            }
        }
        refreshChrome()
    }

    private fun copyBatch() {
        val batch = currentBatch ?: return
        val idx = index ?: return
        val indexedContext = indexContext ?: return
        if (batch.oversizeCluster) {
            say(ViewerMessages.COPY_EXCLUDED, true)
            refreshChrome()
            return
        }

        val request = actionGate.begin()
        say(ViewerMessages.LOADING, false)
        refreshChrome()
        // COPY ticket is issued before the content is read again for this clipboard operation.
        manager.issueClipOperation(clipId, ClipAccessOperation.COPY) { issued ->
            if (disposed || !actionGate.isCurrent(request)) return@issueClipOperation
            val context = (issued as? ClipOperationStart.Issued)?.context
            if (context == null) {
                say(ViewerMessages.COPY_FAILED, true)
                refreshChrome()
                return@issueClipOperation
            }
            manager.run<LoadOutcome>({ repo -> batchJob(repo, request.token, idx, batch.start, false) }) { result ->
                if (!disposed && actionGate.isCurrent(request)) {
                    if (currentBatch === batch && index === idx &&
                        result is LoadOutcome.Ok && result.batch.start == batch.start && result.batch.end == batch.end
                    ) {
                        finishCopy(context, indexedContext, result.text, "الدفعة", ViewerMessages.copyBatchTooLong())
                    } else {
                        say(ViewerMessages.COPY_FAILED, true)
                        refreshChrome()
                    }
                }
            }
        }
    }

    private fun copySelection() {
        val batch = currentBatch ?: return
        val idx = index ?: return
        val indexedContext = indexContext ?: return
        if (batch.oversizeCluster) {
            say(ViewerMessages.COPY_EXCLUDED, true)
            refreshChrome()
            return
        }

        val shown = textView.text
        if (shown.length != currentText.length) {
            say(ViewerMessages.COPY_FAILED, true)
            refreshChrome()
            return
        }
        val range = SelectionSafety.expand(currentText, textView.selectionStart, textView.selectionEnd)
        if (range == null) {
            say(ViewerMessages.SELECT_FIRST, true)
            refreshChrome()
            return
        }
        try {
            if (shown is Spannable) Selection.setSelection(shown, range.start, range.end)
        } catch (_: Exception) {
            // يظل نطاق النسخ الآمن هو المرجع.
        }

        val request = actionGate.begin()
        manager.issueClipOperation(clipId, ClipAccessOperation.COPY) { issued ->
            if (disposed || !actionGate.isCurrent(request)) return@issueClipOperation
            val context = (issued as? ClipOperationStart.Issued)?.context
            if (context == null) {
                say(ViewerMessages.COPY_FAILED, true)
                refreshChrome()
                return@issueClipOperation
            }
            manager.run<LoadOutcome>({ repo -> batchJob(repo, request.token, idx, batch.start, false) }) { result ->
                if (!disposed && actionGate.isCurrent(request)) {
                    if (currentBatch === batch && index === idx &&
                        result is LoadOutcome.Ok &&
                        result.batch.start == batch.start && result.batch.end == batch.end &&
                        range.start >= 0 && range.end <= result.text.length && range.start <= range.end
                    ) {
                        finishCopy(
                            context, indexedContext, result.text.substring(range.start, range.end),
                            "التحديد", ViewerMessages.copySelectionTooLong()
                        )
                    } else {
                        say(ViewerMessages.COPY_FAILED, true)
                        refreshChrome()
                    }
                }
            }
        }
    }

    private fun readAllJob(repo: ClipOperations, token: CancelToken): CappedText? {
        val source = repo.openBody(clipId) ?: return null

        return try {
            ClipTextReader.readCapped(source, CopyPolicy.MAX) { token.isCancelled }
        } finally {
            try {
                source.close()
            } catch (e: Exception) {
                // لا شيء.
            }
        }
    }

    private fun copyAll() {
        if (index == null) return
        val indexedContext = indexContext ?: return
        val request = actionGate.begin()
        say(ViewerMessages.LOADING, false)
        refreshChrome()

        // إصدار COPY يسبق قراءة الجسم كاملًا، ولا تُستحدث تذكرة بعد القراءة.
        manager.issueClipOperation(clipId, ClipAccessOperation.COPY) { issued ->
            if (disposed || !actionGate.isCurrent(request)) return@issueClipOperation
            val context = (issued as? ClipOperationStart.Issued)?.context
            if (context == null) {
                say(ViewerMessages.COPY_FAILED, true)
                refreshChrome()
                return@issueClipOperation
            }

            manager.run<CappedText?>({ repo -> readAllJob(repo, request.token) }) { result ->
                if (!disposed && actionGate.isCurrent(request)) {
                    when (result) {
                        is CappedText.Text -> finishCopy(
                            context, indexedContext, result.text, "النص كاملًا", ViewerMessages.copyAllTooLong()
                        )
                        is CappedText.TooLong -> {
                            say(ViewerMessages.copyAllTooLong(), true)
                            refreshChrome()
                        }
                        is CappedText.Cancelled, null -> {
                            say(ViewerMessages.READ_FAILED, true)
                            refreshChrome()
                        }
                    }
                }
            }
        }
    }

    /** يعترض إجراء Copy الافتراضي في TextView كي لا يتجاوز التسمية ولا الحد. */
    private inner class SelectionCallback : ActionMode.Callback {

        override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
            menu.clear()
            menu.add(0, ID_COPY, 0, "نسخ")
            return true
        }

        override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean {
            // لا يبقى في القائمة إلا إجراؤنا (يستبعد أي عناصر يضيفها النظام لاحقًا).
            var i = menu.size() - 1

            while (i >= 0) {
                val item = menu.getItem(i)

                if (item.itemId != ID_COPY) {
                    menu.removeItem(item.itemId)
                }

                i--
            }

            return true
        }

        override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
            if (item.itemId == ID_COPY) {
                copySelection()
                mode.finish()
                return true
            }

            return false
        }

        override fun onDestroyActionMode(mode: ActionMode) {
        }
    }

    // ------------------------------------------------------------------
    // المشاركة (بعد تأكيد صريح فقط)
    // ------------------------------------------------------------------

    private fun onShareClick() {
        if (index == null || disposed) {
            return
        }

        // التأكيد والتجهيز والإطلاق كلها في الخدمة (مسار واحد مشترك مع القائمة).
        callbacks.onShareRequest(snapshotState())
    }

    // ------------------------------------------------------------------
    // الحالة المرئية
    // ------------------------------------------------------------------

    private fun say(text: String?, warning: Boolean) {
        message = text
        messageWarning = warning
    }

    private fun refreshChrome() {
        val idx = index
        val batch = currentBatch

        infoText.text = when {
            idx == null -> if (loading) ViewerMessages.INDEXING else ""
            batch == null -> if (loading) ViewerMessages.LOADING else ""

            else -> {
                val line = ViewerMessages.rangeLine(
                    batch.firstLine,
                    batch.lastLine,
                    idx.lineCount,
                    batch.startsMidLine,
                    batch.endsMidLine
                )

                if (loading) "$line …" else line
            }
        }

        val notices = ArrayList<String>()
        fixedNotice?.let { notices.add(it) }

        if (batch != null && batch.oversizeCluster) {
            notices.add(ViewerMessages.EXCLUDED_NOTICE)
        }

        noticeText.text = notices.joinToString("\n")
        noticeText.visibility = if (notices.isEmpty()) View.GONE else View.VISIBLE

        val msg = message

        messageText.text = msg ?: ""
        messageText.setTextColor(color(if (messageWarning) ThemeSlot.WARNING_TEXT else ThemeSlot.STATUS_TEXT))
        messageText.visibility = if (msg.isNullOrEmpty()) View.GONE else View.VISIBLE

        bottomRows.visibility = if (gotoMode) View.GONE else View.VISIBLE
        gotoPad.visibility = if (gotoMode) View.VISIBLE else View.GONE
        gotoDisplay.text = if (gotoDigits.isEmpty()) "رقم السطر" else gotoDigits.toString()

        val ready = idx != null && idx.lineCount > 0

        look(prevButton, batch != null && batch.start > 0L)
        look(nextButton, batch != null && idx != null && batch.end < idx.length)
        look(gotoButton, ready)
        look(shareButton, idx != null)
        look(copyAllButton, ready)
        look(copyBatchButton, batch != null)
        look(copySelButton, batch != null)
    }

    companion object {
        private const val ID_COPY = 1001
        private const val MAX_GOTO_DIGITS = 6
    }
}

/**
 * TextView يعترض كل مسارات النسخ الافتراضية التي لا تمر بقائمة التحديد: اختصار Ctrl+C
 * من لوحة مفاتيح فعلية، وإجراءات إمكانية الوصول (ACTION_COPY)، وإجراء المشاركة النصية، وسحب
 * النص المحدد وإفلاته في تطبيق آخر (بمنع الضغطة الطويلة داخل التحديد). كلها تُوجَّه إلى مسار النسخ المخصص (OWN_LABEL وحد 50,000
 * نقطة وتوسيع حدود Unicode) أو تُمنع؛ فلا ينسخ TextView نصًا بنفسه أبدًا.
 */
private class ViewerTextView(
    context: Context,
    private val onCopy: () -> Unit
) : TextView(context) {

    override fun onTextContextMenuItem(id: Int): Boolean {
        return when (id) {
            android.R.id.copy, android.R.id.cut -> {
                onCopy()
                true
            }

            // مشاركة التحديد خارج مسار المشاركة المؤكَّد وحدّه ممنوعة.
            android.R.id.shareText -> true

            else -> super.onTextContextMenuItem(id)
        }
    }

    /**
     * View.startDragAndDrop نهائي (final) فلا يُستبدل. السحب يبدأ من ضغطة طويلة داخل تحديد
     * قائم، فتُمنع تلك الضغطة عند وجود تحديد (الضغطة الأولى التي تنشئ التحديد تعمل كالمعتاد).
     */
    override fun performLongClick(): Boolean {
        if (hasSelection()) {
            return true
        }

        return super.performLongClick()
    }
}
