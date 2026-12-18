package com.arabicsmart.keyboard.clip

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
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
            val lease: ClipAccessLease
        ) : OpenOutcome()
        object TooManyLines : OpenOutcome()
        object Missing : OpenOutcome()
        object Failed : OpenOutcome()
    }

    private sealed class LoadOutcome {
        class Ok(val batch: ViewBatch, val text: String, val lease: ClipAccessLease) : LoadOutcome()
        object Missing : LoadOutcome()
        object Failed : LoadOutcome()
    }

    val view = LinearLayout(context)

    private val theme: KeyboardTheme get() = themeProvider()
    private val viewGate = OperationGate()
    private val actionGate = OperationGate()

    private var restoreState: ViewerState? = restore
    private var disposed = false
    private val vaultLockListener: () -> Unit = {
        if (!disposed) {
            // إبطال أي نتيجة قراءة/نسخ معلقة قبل مغادرة العارض.
            viewGate.cancelAll()
            actionGate.cancelAll()
            currentText = ""
            currentBatch = null
            index = null
            accessWatch?.close()
            accessWatch = null
            accessLease = null
            if (::textView.isInitialized) {
                textView.text = ""
            }
            dispose()
            callbacks.onBack()
        }
    }
    private var index: ClipLineIndex? = null
    private var currentBatch: ViewBatch? = null
    private var currentText: String = ""
    private var accessLease: ClipAccessLease? = null
    private var accessWatch: ClipAccessWatch? = null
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
        manager.removeVaultLockListener(vaultLockListener)
        viewGate.cancelAll()
        actionGate.cancelAll()
        currentText = ""
        currentBatch = null
        index = null
        accessWatch?.close()
        accessWatch = null
        accessLease = null
        if (::textView.isInitialized) {
            textView.text = ""
        }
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
        val lease = repo.accessLease(clipId) ?: return OpenOutcome.Missing
        val meta = repo.meta(clipId) ?: return OpenOutcome.Missing
        val source = repo.openBody(clipId) ?: return OpenOutcome.Missing

        return try {
            when (val result = ClipLineIndexer.build(
                source,
                ViewerLimits.MAX_LINES,
                ViewerLimits.READ_BUFFER
            ) { token.isCancelled }) {
                is IndexResult.Built ->
                    OpenOutcome.Ready(result.index, meta.lineCount, meta.byteCount, lease)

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
        val ticket = viewGate.begin()
        loading = true
        refreshChrome()

        manager.run<OpenOutcome>({ repo -> openJob(repo, ticket.token) }) { outcome ->
            if (!disposed && viewGate.isCurrent(ticket)) {
                loading = false
                onOpened(outcome)
            }
        }
    }

    private fun onOpened(outcome: OpenOutcome?) {
        when (outcome) {
            is OpenOutcome.Ready -> {
                try {
                    outcome.lease.withAccess {
                        installAccessLease(outcome.lease)
                        index = outcome.index

                        // الملف هو المصدر الفعلي للعرض؛ التنبيه يصف الاختلاف الحقيقي (أسطر و/أو حجم).
                        fixedNotice = ViewerMessages.metadataNotice(
                            outcome.index.lineCount,
                            outcome.metaLines,
                            outcome.index.length,
                            outcome.metaBytes
                        )

                        beginFirstBatch(outcome.index)
                    }
                } catch (_: ClipAccessDeniedException) {
                    expireAccess()
                }
            }

            is OpenOutcome.TooManyLines -> failOpen(ViewerMessages.TOO_MANY_LINES)
            is OpenOutcome.Missing -> failOpen(ViewerMessages.CLIP_MISSING)
            is OpenOutcome.Failed -> failOpen(ViewerMessages.READ_FAILED)
            null -> failOpen(ViewerMessages.READ_FAILED)
        }
    }

    private fun installAccessLease(lease: ClipAccessLease) {
        accessWatch?.close()
        accessLease = lease
        accessWatch = ClipAccessWatch(manager, lease) { expireAccess() }
    }

    /** يمحو أي نص وفهرس أصبح تصريح الوصول إليه غير صالح، ثم يعيد المستخدم إلى القائمة. */
    private fun expireAccess() {
        if (disposed) return
        viewGate.cancelAll()
        actionGate.cancelAll()
        currentText = ""
        currentBatch = null
        index = null
        textView.text = ""
        dispose()
        callbacks.onStatus(ClipMessages.CLIP_LOCKED, true)
        callbacks.onBack()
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

    private fun beginFirstBatch(idx: ClipLineIndex) {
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
            showEmpty()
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
        val lease = repo.accessLease(clipId) ?: return LoadOutcome.Missing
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
                            LoadOutcome.Ok(batch, "", lease)
                        } else {
                            val text = ViewBatcher.readText(source, batch, cancelled)

                            if (text == null) {
                                LoadOutcome.Failed
                            } else {
                                LoadOutcome.Ok(batch, text, lease)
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
        val ticket = viewGate.begin()

        loading = true
        say(null, false)
        refreshChrome()

        manager.run<LoadOutcome>({ repo ->
            batchJob(repo, ticket.token, idx, start, previousOf)
        }) { outcome ->
            if (!disposed && viewGate.isCurrent(ticket)) {
                loading = false

                when (outcome) {
                    is LoadOutcome.Ok -> {
                        try {
                            outcome.lease.withAccess {
                                installAccessLease(outcome.lease)
                                onSuccess()
                                showBatch(outcome.batch, outcome.text)
                            }
                        } catch (_: ClipAccessDeniedException) {
                            expireAccess()
                        }
                    }

                    is LoadOutcome.Missing -> {
                        say(ViewerMessages.CLIP_MISSING, true)
                        refreshChrome()
                    }

                    is LoadOutcome.Failed -> {
                        say(ViewerMessages.READ_FAILED, true)
                        refreshChrome()
                    }

                    null -> {
                        say(ViewerMessages.READ_FAILED, true)
                        refreshChrome()
                    }
                }
            }
        }
    }

    private fun showBatch(batch: ViewBatch, original: String) {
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

        scrollView.post { scrollView.scrollTo(0, y) }

        refreshChrome()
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
        text: String,
        what: String,
        tooLong: String,
        lease: ClipAccessLease? = accessLease
    ) {
        val count = CopyPolicy.codePointsCapped(text, CopyPolicy.MAX)

        if (count > CopyPolicy.MAX) {
            say(tooLong, true)
        } else if (text.isEmpty()) {
            say(ViewerMessages.SELECT_FIRST, true)
        } else {
            val copied = try {
                lease?.withAccess { putOnClipboard(text) } == true
            } catch (_: ClipAccessDeniedException) {
                expireAccess()
                false
            }
            if (copied) {
                manager.recordAction(clipId, ClipAction.COPY)
                say(ViewerMessages.copied(what, count), false)
            } else if (!disposed) {
                say(ViewerMessages.COPY_FAILED, true)
            }
        }

        if (!disposed) refreshChrome()
    }

    private fun copyBatch() {
        val batch = currentBatch ?: return

        if (batch.oversizeCluster) {
            say(ViewerMessages.COPY_EXCLUDED, true)
            refreshChrome()
            return
        }

        finishCopy(currentText, "الدفعة", ViewerMessages.copyBatchTooLong())
    }

    private fun copySelection() {
        val batch = currentBatch ?: return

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

        // يُوسَّع التحديد المرئي أيضًا، ثم يُعاد العدّ بعد التوسيع.
        try {
            if (shown is Spannable) {
                Selection.setSelection(shown, range.start, range.end)
            }
        } catch (e: Exception) {
            // التوسيع المرئي اختياري؛ النسخ يستعمل المدى الآمن على أي حال.
        }

        finishCopy(
            currentText.substring(range.start, range.end),
            "التحديد",
            ViewerMessages.copySelectionTooLong()
        )
    }

    private data class CopyAllRead(val result: CappedText, val lease: ClipAccessLease)

    private fun readAllJob(repo: ClipOperations, token: CancelToken): CopyAllRead? {
        val lease = repo.accessLease(clipId) ?: return null
        val source = repo.openBody(clipId) ?: return null

        return try {
            CopyAllRead(ClipTextReader.readCapped(source, CopyPolicy.MAX) { token.isCancelled }, lease)
        } finally {
            try {
                source.close()
            } catch (e: Exception) {
                // لا شيء.
            }
        }
    }

    private fun copyAll() {
        if (index == null) {
            return
        }

        val ticket = actionGate.begin()
        say(ViewerMessages.LOADING, false)
        refreshChrome()

        manager.run<CopyAllRead?>({ repo -> readAllJob(repo, ticket.token) }) { outcome ->
            if (!disposed && actionGate.isCurrent(ticket)) {
                when (val result = outcome?.result) {
                    is CappedText.Text -> {
                        val lease = outcome!!.lease
                        try {
                            lease.withAccess {
                                installAccessLease(lease)
                                finishCopy(result.text, "النص كاملًا", ViewerMessages.copyAllTooLong(), lease)
                            }
                        } catch (_: ClipAccessDeniedException) {
                            expireAccess()
                        }
                    }

                    is CappedText.TooLong -> {
                        say(ViewerMessages.copyAllTooLong(), true)
                        refreshChrome()
                    }

                    is CappedText.Cancelled -> {
                        say(ViewerMessages.READ_FAILED, true)
                        refreshChrome()
                    }

                    null -> {
                        say(ViewerMessages.READ_FAILED, true)
                        refreshChrome()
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
