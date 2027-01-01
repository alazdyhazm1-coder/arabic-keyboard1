package com.arabicsmart.keyboard.clip

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.text.format.DateUtils
import android.view.Gravity
import android.view.MotionEvent
import android.graphics.Rect
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.Toast
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView
import com.arabicsmart.keyboard.R
import com.arabicsmart.keyboard.keyboard.KeyboardTheme
import com.arabicsmart.keyboard.keyboard.ThemeSlot
import com.arabicsmart.keyboard.keyboard.ToolIds

/**
 * لوحة الحافظة: تحل مكان منطقة المفاتيح. قائمة بالمقاطع (معاينة فقط، لا تحميل للنصوص)،
 * ولصق بالضغط على العنصر، وتثبيت وحذف بتأكيد من خطوتين، ووضع إدارة، وتفعيل الالتقاط بإفصاح.
 * المساحة المحفوظة (ضمن الحصة) والمساحة الإضافية (خارجها) تُعرضان منفصلتين.
 */
class ClipboardPanel(
    private val context: Context,
    private val themeProvider: () -> KeyboardTheme,
    private val manager: ClipManager,
    private val callbacks: Callbacks,
    private val imeOverlayHost: FrameLayout,
    private val imeOverlayLayer: FrameLayout
) {

    interface Callbacks {
        fun onBack()

        /** إنشاء مقطع جديد (قلم+): يفتح ClipEditActivity الحالية بوضع NEW_CLIP. */
        fun onNewClip()
        fun onPaste(id: Long)

        /** القلم في بطاقة العنصر: فتح شاشة التعديل المستقلة. */
        fun onEdit(id: Long)

        /** المشاركة من بطاقة العنصر: تأكيد مستقل ثم مسار المشاركة المشترك (تعود الواجهة تلقائيًا). */
        fun onShare(id: Long)
        fun onLock(id: Long)
        fun onUnlock(id: Long)
        fun onLockSettings() = Unit
        fun onGlobalLock() = Unit
        fun isClipboardAccessValid(): Boolean = true
    }

    /** جذر اللوحة: يبطل نص البطاقة عند إخفائها خلف شاشة PIN ويعيد قراءة الحالة عند عودتها. */
    val view = object : FrameLayout(context) {
        override fun onVisibilityChanged(changedView: View, visibility: Int) {
            super.onVisibilityChanged(changedView, visibility)
            if (changedView !== this) return

            if (visibility != View.VISIBLE) {
                invalidateCardText()
                if (imeOverlayLayer.tag === this@ClipboardPanel) imeOverlayLayer.visibility = View.INVISIBLE
            } else {
                if (imeOverlayLayer.tag === this@ClipboardPanel && optionsBar == null) {
                    imeOverlayLayer.visibility = View.VISIBLE
                }
                main.post {
                    if (!disposed && cardLayer != null && isShown) reload()
                }
            }
        }
    }

    private val content = LinearLayout(context)

    private val theme: KeyboardTheme get() = themeProvider()

    private var items: List<ClipMeta> = emptyList()
    private var expandedId = NONE
    private var confirmDeleteId = NONE
    private var manageMode = false
    private val selected = HashSet<Long>()

    private val adapter = ItemsAdapter()

    private val main = Handler(Looper.getMainLooper())
    private var disposed = false

    // بطاقة العنصر المنبثقة (طبقة داخل اللوحة، ليست Dialog ولا نافذة مستقلة).
    private var cardLayer: FrameLayout? = null
    private var cardClipId = NONE
    private var cardExpanded = false
    private var optionsAnchor: View? = null
    private var optionsBar: LinearLayout? = null
    private val barButtons = LinkedHashMap<BarAction, ImageView>()
    private val optionsSession = ClipOptionsSession()
    private var cardTextRequest = 0L
    private var cardBody: TextView? = null
    private var cardHint: TextView? = null
    private var cardDeleteButton: ImageView? = null
    private val optionButtons = LinkedHashMap<OptionAction, ImageView>()
    private var cardDeleteArmed = false
    private var lockedScrollStartY = 0f
    private var lockedScrollAttempt = false

    private val reloadGate = RequestGate()
    private var reloadDispatchPending = false
    private var reloadInFlight = false
    private var reloadRequested = false

    // يُسجَّل عند ارتباط اللوحة بالنافذة ويُلغى عند فصلها (تحديث القائمة بعد تعديل خارجي).
    private val changeListener: () -> Unit = {
        if (!disposed) {
            clearPreviousClipProjection()
            reload()
        }
    }

    /** لا تبقى بطاقة/معاينة/تحديد قديم ظاهرًا بعد القفل، حتى قبل اكتمال إعادة تحميل القائمة. */
    private val vaultLockListener: () -> Unit = { clearClipboardProjection() }

    private lateinit var manageButton: ImageView
    private lateinit var infoButton: ImageView
    private lateinit var infoPage: ScrollView
    private lateinit var captureStateText: TextView
    private var infoOpen = false
    private var recentId: Long? = null
    private var confirmLayer: FrameLayout? = null
    private lateinit var countText: TextView
    private lateinit var quotaText: TextView
    private lateinit var quotaFill: View
    private lateinit var quotaRest: View
    private lateinit var extraText: TextView
    private lateinit var fullText: TextView
    private lateinit var emptyText: TextView
    private lateinit var listView: ListView
    private lateinit var manageBar: LinearLayout

    init {
        require(imeOverlayLayer.parent === imeOverlayHost) {
            "imeOverlayLayer must remain a child of imeOverlayHost"
        }
        build()
        reload()
    }

    // ------------------------------------------------------------------
    // أدوات مساعدة
    // ------------------------------------------------------------------

    private fun dp(value: Int): Int =
        (value * context.resources.displayMetrics.density).toInt()

    private fun color(slot: ThemeSlot): Int = theme.color(slot)

    /** حالة الحماية دائمة وتُحسم من locked وحده؛ لا توجد منح أو مؤقتات واجهة. */
    private fun isAccessProtected(meta: ClipMeta): Boolean = meta.locked

    /** يعيد قراءة السلطة والـpreview المشفر بعد العودة إلى اللوحة. */
    fun revalidateAccessOnResume() {
        if (!disposed) reload()
    }

    /** يبطل طلب القراءة الجاري ويمسح أي نص سابق قبل إعادة طلب إسقاط حديث من الجلسة الحالية. */
    private fun clearPreviousClipProjection() {
        invalidateCardText()
    }

    private fun invalidateCardText() {
        cardTextRequest++
        cardBody?.text = ""
        cardHint?.text = ""
        cardHint?.visibility = View.GONE
    }

    /** Clears all rendered clipboard data and invalidates pending reload/body callbacks. */
    private fun clearClipboardProjection() {
        reloadGate.next()
        reloadRequested = false
        closeOptions()
        closeConfirm()
        selected.clear()
        invalidateCardText()
        recentId = null
        items = emptyList()
        for (index in 0 until listView.childCount) clearRenderedText(listView.getChildAt(index))
        applySnapshot(ClipSnapshot(emptyList(), 0, 0L, 0L, null))
        adapter.notifyDataSetChanged()
        refreshChrome()
    }

    /** يفصل المستمعات والطبقات عند انتقال الخدمة من القائمة إلى شاشة أخرى. */
    fun dispose() {
        if (disposed) return
        disposed = true
        reloadRequested = false
        reloadGate.next()
        manager.removeChangeListener(changeListener)
        manager.removeVaultLockListener(vaultLockListener)
        closeOptions()
        closeConfirm()
        selected.clear()
        items = emptyList()
        for (index in 0 until listView.childCount) clearRenderedText(listView.getChildAt(index))
        adapter.notifyDataSetChanged()
    }

    private fun showLockedClipMessage() {
        Toast.makeText(
            context,
            "المقطع محمي، ألغ قفله ثم حاول مجددًا",
            Toast.LENGTH_SHORT
        ).show()
    }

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
        b.textSize = 12f
        b.isSingleLine = true
        b.setTextColor(style.icon)
        b.background = rounded(style.background)
        b.setPadding(dp(8), dp(6), dp(8), dp(6))
        b.setOnClickListener { onClick() }

        return b
    }

    /** زر بتأكيد من خطوتين: الضغطة الأولى تُسلّحه لبضع ثوانٍ، والثانية تنفذ. */
    private fun confirmButton(
        label: String,
        confirmLabel: () -> String,
        enabled: () -> Boolean,
        action: () -> Unit
    ): TextView {
        val b = button(label) {}
        var armed = false

        b.setOnClickListener {
            if (enabled()) {
                if (armed) {
                    armed = false
                    b.text = label
                    b.background = rounded(theme.toolStyle(ToolIds.CLIPBOARD).background)
                    action()
                } else {
                    armed = true
                    b.text = confirmLabel()
                    b.background = rounded(DANGER_COLOR)

                    main.postDelayed({
                        if (armed) {
                            armed = false
                            b.text = label
                            b.background = rounded(theme.toolStyle(ToolIds.CLIPBOARD).background)
                        }
                    }, CONFIRM_MS)
                }
            }
        }

        return b
    }

    private fun weighted(child: View, weight: Float = 1f): LinearLayout.LayoutParams {
        val params = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, weight)
        params.setMargins(dp(2), dp(2), dp(2), dp(2))
        return params
    }

    private fun text(size: Float, slot: ThemeSlot): TextView {
        val t = TextView(context)
        t.textSize = size
        t.setTextColor(color(slot))
        t.textDirection = View.TEXT_DIRECTION_FIRST_STRONG
        return t
    }

    // ------------------------------------------------------------------
    // البناء
    // ------------------------------------------------------------------

    private fun build() {
        content.orientation = LinearLayout.VERTICAL
        content.layoutDirection = View.LAYOUT_DIRECTION_RTL
        content.setBackgroundColor(color(ThemeSlot.LETTER_KEY_BG))
        content.setPadding(dp(4), dp(2), dp(4), dp(2))

        val frame = FrameLayout(context)

        listView = ListView(context)
        listView.adapter = adapter
        listView.divider = null
        listView.dividerHeight = 0
        listView.setOnScrollListener(object : AbsListView.OnScrollListener {
            override fun onScrollStateChanged(view: AbsListView?, scrollState: Int) {
                updateOptionsBarPosition()
            }
            override fun onScroll(view: AbsListView?, firstVisibleItem: Int, visibleItemCount: Int, totalItemCount: Int) {
                updateOptionsBarPosition()
            }
        })

        emptyText = text(13f, ThemeSlot.STATUS_TEXT)
        emptyText.gravity = Gravity.CENTER

        frame.addView(
            listView,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        frame.addView(
            emptyText,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
        )

        // صفحة المعلومات تستبدل القائمة مؤقتًا داخل الإطار نفسه (لا Activity ولا إعادة بناء للقائمة).
        infoPage = buildInfoPage()
        infoPage.visibility = View.GONE
        frame.addView(
            infoPage,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        content.addView(frame, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        manageBar = buildManageBar()
        content.addView(manageBar)

        content.addView(buildBottomBar())

        view.addView(
            content,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                if (disposed) return
                manager.addChangeListener(changeListener)
                manager.addVaultLockListener(vaultLockListener)
                // أخفِ أي معاينة قديمة قبل طلب لقطة جديدة من السلطة عند إعادة الإرفاق.
                clearPreviousClipProjection()
                closeOptions()
                selected.clear()
                reload()
            }

            override fun onViewDetachedFromWindow(v: View) {
                reloadGate.next()
                closeOptions()
                manager.removeChangeListener(changeListener)
                manager.removeVaultLockListener(vaultLockListener)
            }
        })

        refreshChrome()
    }

    /**
     * الشريط السفلي الثابت (8.1 §4.2): أربع أيقونات متساوية بلا عناوين مرئية، من اليمين إلى اليسار:
     * رجوع، مقطع جديد، إدارة، معلومات. الشريط ظاهر في القائمة وفي صفحة المعلومات.
     */
    private fun buildBottomBar(): LinearLayout {
        val bar = LinearLayout(context)
        bar.orientation = LinearLayout.HORIZONTAL
        bar.layoutDirection = View.LAYOUT_DIRECTION_RTL
        bar.gravity = Gravity.CENTER_VERTICAL

        val back = barIcon(R.drawable.ic_clip_back, "رجوع") { callbacks.onBack() }

        val create = barIcon(R.drawable.ic_clip_new, "مقطع جديد") {
            closeOptions()
            callbacks.onNewClip()
        }

        manageButton = barIcon(R.drawable.ic_clip_manage, "إدارة") {
            closeOptions()
            manageMode = !manageMode
            selected.clear()
            expandedId = NONE
            confirmDeleteId = NONE
            refreshChrome()
            adapter.notifyDataSetChanged()
        }

        val globalLock = barIcon(R.drawable.ic_clip_lock, "قفل الحافظة") {
            closeOptions()
            callbacks.onGlobalLock()
        }
        val lockSettings = barIcon(android.R.drawable.ic_menu_manage, "إعدادات قفل الحافظة") {
            closeOptions()
            callbacks.onLockSettings()
        }
        infoButton = barIcon(R.drawable.ic_clip_info, "معلومات الحافظة") { toggleInfo() }

        // تبقى الوظائف الأربع الأصلية، والزرّان الجديدان متجاوران في الشريط RTL.
        for (button in listOf(back, create, globalLock, lockSettings, manageButton, infoButton)) {
            bar.addView(button, LinearLayout.LayoutParams(0, dp(BOTTOM_BAR_DP), 1f))
        }

        return bar
    }

    private fun barIcon(icon: Int, description: String, onClick: () -> Unit): ImageView {
        val b = ImageView(context)

        b.setImageResource(icon)
        b.setColorFilter(theme.toolStyle(ToolIds.CLIPBOARD).icon)
        b.contentDescription = description
        b.scaleType = ImageView.ScaleType.CENTER_INSIDE
        b.setPadding(dp(12), dp(10), dp(12), dp(10))
        b.isClickable = true
        b.setOnClickListener { onClick() }

        return b
    }

    /** يبدّل بين القائمة وصفحة المعلومات؛ القائمة نفسها تبقى كما هي فتعود بحالة تمريرها. */
    private fun toggleInfo() {
        closeOptions()
        closeConfirm()

        infoOpen = !infoOpen
        refreshChrome()
    }

    private fun buildInfoPage(): ScrollView {
        val column = LinearLayout(context)
        column.orientation = LinearLayout.VERTICAL
        column.layoutDirection = View.LAYOUT_DIRECTION_RTL
        column.setPadding(dp(8), dp(8), dp(8), dp(8))

        val title = text(14f, ThemeSlot.KEY_TEXT)
        title.text = "معلومات الحافظة"
        column.addView(title)

        column.addView(buildStatusBlock())

        // قراءة فقط: التفعيل والإيقاف من إعدادات التطبيق لا من هنا.
        captureStateText = text(12f, ThemeSlot.STATUS_TEXT)
        captureStateText.setPadding(dp(4), dp(8), dp(4), dp(2))
        column.addView(captureStateText)

        val scroll = ScrollView(context)
        scroll.addView(
            column,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        return scroll
    }

    private fun buildStatusBlock(): LinearLayout {
        val block = LinearLayout(context)
        block.orientation = LinearLayout.VERTICAL
        block.setPadding(dp(4), dp(2), dp(4), dp(2))

        countText = text(11f, ThemeSlot.STATUS_TEXT)
        quotaText = text(11f, ThemeSlot.KEY_TEXT)

        val bar = LinearLayout(context)
        bar.orientation = LinearLayout.HORIZONTAL
        bar.layoutDirection = View.LAYOUT_DIRECTION_LTR

        quotaFill = View(context)
        quotaFill.background = rounded(color(ThemeSlot.POPUP_HIGHLIGHT), 3)
        quotaRest = View(context)
        quotaRest.background = rounded(color(ThemeSlot.LETTER_KEY_BG), 3)

        bar.addView(quotaFill, LinearLayout.LayoutParams(0, dp(5), 0.001f))
        bar.addView(quotaRest, LinearLayout.LayoutParams(0, dp(5), 0.999f))

        val divider = View(context)
        divider.setBackgroundColor(color(ThemeSlot.LETTER_KEY_BG))

        // المساحة الإضافية خارج الحصة: سطر مستقل مميز عن سطر الحصة.
        extraText = text(11f, ThemeSlot.STATUS_TEXT)

        fullText = text(12f, ThemeSlot.STATUS_TEXT)
        fullText.visibility = View.GONE

        block.addView(countText)
        block.addView(quotaText)
        block.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(5)))
        block.addView(
            divider,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)).also {
                it.setMargins(0, dp(4), 0, dp(4))
            }
        )
        block.addView(extraText)
        block.addView(fullText)

        return block
    }

    private fun buildManageBar(): LinearLayout {
        val bar = LinearLayout(context)
        bar.orientation = LinearLayout.VERTICAL
        bar.visibility = View.GONE

        val row1 = LinearLayout(context)
        row1.orientation = LinearLayout.HORIZONTAL

        val deleteSelected = confirmButton(
            "حذف المحدد",
            { "تأكيد حذف " + selected.size },
            { selected.isNotEmpty() }
        ) {
            val ids = selected.toList()
            selected.clear()
            manager.deleteSelected(ids) { reload() }
        }

        val deleteUnpinned = button("حذف غير المثبتة") { showDeleteUnpinnedConfirm() }

        val clearAll = confirmButton(
            "مسح الكل",
            { "تأكيد مسح الكل (مع المثبتة)" },
            { true }
        ) {
            selected.clear()
            manager.run({ it.clearAll() }) { reload() }
        }

        row1.addView(deleteSelected, weighted(deleteSelected))
        row1.addView(deleteUnpinned, weighted(deleteUnpinned, 1.2f))
        row1.addView(clearAll, weighted(clearAll, 1.2f))

        bar.addView(row1)

        return bar
    }

    // ------------------------------------------------------------------
    // الحالة والبيانات
    // ------------------------------------------------------------------

    private fun refreshChrome() {
        val settings = manager.settings

        manageButton.background = if (manageMode) rounded(color(ThemeSlot.LETTER_KEY_BG), 12) else null
        manageButton.contentDescription = if (manageMode) "إنهاء الإدارة" else "إدارة"
        infoButton.background = if (infoOpen) rounded(color(ThemeSlot.LETTER_KEY_BG), 12) else null
        infoButton.contentDescription = if (infoOpen) "العودة إلى القائمة" else "معلومات الحافظة"

        manageBar.visibility = if (manageMode && !infoOpen) View.VISIBLE else View.GONE
        listView.visibility = if (infoOpen) View.GONE else View.VISIBLE
        infoPage.visibility = if (infoOpen) View.VISIBLE else View.GONE

        captureStateText.text = if (settings.enabled) {
            "التقاط الحافظة: مفعّل. يمكن تغيير ذلك من إعدادات التطبيق."
        } else {
            "التقاط الحافظة: معطّل. يمكن تغيير ذلك من إعدادات التطبيق."
        }

        emptyText.text =
            if (settings.enabled) ClipMessages.EMPTY_LIST else ClipMessages.EMPTY_LIST_DISABLED

        emptyText.visibility = if (items.isEmpty() && !infoOpen) View.VISIBLE else View.GONE
    }

    /** يعيد قراءة metadata بعد نتيجة PIN مع الاحتفاظ بنافذة الخيارات وجلسة الطلب نفسيهما. */
    fun refreshOptionsAfterPin(clipId: Long) {
        if (!hasCurrentOptionsWindow(clipId)) return
        reload()
    }

    /**
     * صلاحية جلسة الخيارات مستقلة عن ظهور المضيف؛ يُخفى المضيف أثناء PIN
     * وتبقى الطبقة في مكانها الثابت حتى تعود الحافظة وتُعاد محاذاتها.
     */
    private fun hasCurrentOptionsWindow(clipId: Long): Boolean =
        !disposed &&
            cardClipId == clipId &&
            imeOverlayLayer.tag === this &&
            optionsSession.tokenFor(clipId) != null

    fun optionsSessionTokenForPin(clipId: Long): Long? {
        if (!hasCurrentOptionsWindow(clipId)) return null
        return optionsSession.tokenFor(clipId)
    }

    fun isOptionsSessionCurrent(clipId: Long, token: Long): Boolean =
        hasCurrentOptionsWindow(clipId) && optionsSession.isCurrent(clipId, token)

    fun reload() {
        if (disposed) return
        reloadRequested = true
        if (reloadInFlight) reloadGate.next()
        scheduleReload()
    }

    private fun scheduleReload() {
        if (disposed || reloadDispatchPending || reloadInFlight || !reloadRequested) return
        if (!callbacks.isClipboardAccessValid()) {
            clearClipboardProjection()
            return
        }
        reloadDispatchPending = true
        main.post {
            reloadDispatchPending = false
            if (disposed || !reloadRequested) return@post
            if (!callbacks.isClipboardAccessValid()) {
                clearClipboardProjection()
                return@post
            }
            reloadRequested = false
            reloadInFlight = true
            val token = reloadGate.next()
            manager.run({ it.snapshot() }) { snapshot ->
                reloadInFlight = false
                if (!disposed && reloadGate.isCurrent(token)) {
                    if (!callbacks.isClipboardAccessValid()) {
                        clearClipboardProjection()
                    } else if (snapshot != null) {
                        val first = listView.getChildAt(0)
                        val atTop = listView.firstVisiblePosition == 0 &&
                            (first == null || first.top >= listView.paddingTop)
                        items = snapshot.items
                        selected.retainAll(items.filterNot { isAccessProtected(it) }.map { it.id }.toSet())
                        applySnapshot(snapshot)
                        refreshChrome()
                        adapter.notifyDataSetChanged()
                        if (atTop) listView.setSelection(0)
                        refreshOptionsState()
                    }
                }
                if (!disposed && reloadRequested) scheduleReload()
            }
        }
    }

    private fun applySnapshot(snapshot: ClipSnapshot) {
        recentId = snapshot.recentId
        countText.text = ClipMessages.countLine(snapshot.items.size, snapshot.pinnedCount)
        quotaText.text = ClipMessages.quotaLine(snapshot.usedBytes)
        extraText.text = ClipMessages.extraLine(snapshot.extraBytes)

        val fraction = (snapshot.usedBytes.toDouble() / ClipLimits.MAX_TOTAL_BYTES.toDouble())
            .coerceIn(0.001, 1.0)
            .toFloat()

        (quotaFill.layoutParams as LinearLayout.LayoutParams).weight = fraction
        (quotaRest.layoutParams as LinearLayout.LayoutParams).weight = 1f - fraction
        quotaFill.requestLayout()
        quotaRest.requestLayout()

        val full = snapshot.items.size >= ClipLimits.MAX_CLIPS ||
            snapshot.usedBytes >= ClipLimits.MAX_TOTAL_BYTES

        fullText.visibility = if (full) View.VISIBLE else View.GONE
        fullText.text = "الحافظة ممتلئة. لا تُحفظ مقاطع جديدة حتى تحذف بعضها (وضع «إدارة»)."
    }

    // ------------------------------------------------------------------
    // عناصر القائمة
    // ------------------------------------------------------------------

    private inner class ItemsAdapter : BaseAdapter() {
        override fun getCount(): Int = items.size
        override fun getItem(position: Int): Any = items[position]
        override fun getItemId(position: Int): Long = items[position].id

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View =
            rowView(items[position])
    }

    private fun metaLine(meta: ClipMeta): String {
        if (meta.locked) {
            val action = ClipRowIcons.actionLabel(meta.lastAction)
            if (action == null || meta.lastActionAt <= 0L) return "محتوى محمي"
            val whenText = DateUtils.getRelativeTimeSpanString(
                meta.lastActionAt,
                System.currentTimeMillis(),
                DateUtils.MINUTE_IN_MILLIS
            ).toString()
            return "محتوى محمي · " + action + " " + whenText
        }

        val parts = ArrayList<String>()

        if (meta.pinned) {
            parts.add("★ مثبت")
        }

        parts.add(meta.lineCount.toString() + " سطر")
        parts.add(ClipMessages.sizeText(meta.byteCount))
        // آخر إجراء ووقته (إن وُجد) منفصلان عن تاريخ تحديث المحتوى.
        val action = ClipRowIcons.actionLabel(meta.lastAction)
        val whenMillis = if (action != null && meta.lastActionAt > 0L) meta.lastActionAt else meta.updatedAt
        val whenText = DateUtils.getRelativeTimeSpanString(
            whenMillis,
            System.currentTimeMillis(),
            DateUtils.MINUTE_IN_MILLIS
        ).toString()

        parts.add(if (action != null && meta.lastActionAt > 0L) action + " " + whenText else whenText)

        return parts.joinToString(" · ")
    }

    /**
     * صف العنصر: [تثبيت] [النص] [⋮]. لا يملك الصف نفسه أي معالج لمس: كل بكسل فيه تابع لأحد
     * ثلاثة عناصر متجاورة بلا فراغات (التثبيت وزر النقاط يملآن ارتفاع الصف كاملًا)، فلا تتحول
     * لمسة قرب زر النقاط إلى لصق. النص وحده يلصق (ضغط عادي) أو يفتح البطاقة (ضغط مطوّل).
     */
    private inner class RowPreviewTextView(private val boundMeta: ClipMeta) : TextView(context) {
        private var lastMeasuredWidth = -1
        private var lastLayoutDirection = layoutDirection

        init {
            tag = boundMeta.id
            textSize = 14f
            setTextColor(color(ThemeSlot.KEY_TEXT))
            textDirection = View.TEXT_DIRECTION_FIRST_STRONG
            addOnLayoutChangeListener { changed, left, _, right, _, _, _, _, _ ->
                if ((changed.tag as? Long) != boundMeta.id) return@addOnLayoutChangeListener
                val measured = right - left
                val direction = changed.layoutDirection
                if (measured > 0 && (measured != lastMeasuredWidth || direction != lastLayoutDirection)) {
                    lastMeasuredWidth = measured
                    lastLayoutDirection = direction
                    applyPreview(this, boundMeta)
                }
            }
        }

        override fun onRtlPropertiesChanged(layoutDirection: Int) {
            super.onRtlPropertiesChanged(layoutDirection)
            lastLayoutDirection = layoutDirection
            post {
                if ((tag as? Long) == boundMeta.id) applyPreview(this, boundMeta)
            }
        }
    }

    private fun rowView(meta: ClipMeta): View {
        val wrapper = LinearLayout(context)
        wrapper.orientation = LinearLayout.VERTICAL
        wrapper.setPadding(0, dp(3), 0, dp(3))

        val card = LinearLayout(context)
        card.orientation = LinearLayout.HORIZONTAL
        card.layoutDirection = View.LAYOUT_DIRECTION_RTL
        card.background = rounded(color(ThemeSlot.LETTER_KEY_BG))

        val fill = ViewGroup.LayoutParams.MATCH_PARENT

        if (manageMode) {
            val selectable = !isAccessProtected(meta)
            val check = CheckBox(context)
            check.isChecked = selectable && meta.id in selected
            // مربع الاختيار مرئي فقط؛ الصف المقفول باهت وغير قابل للتحديد.
            check.isClickable = false
            check.isFocusable = false
            check.isEnabled = selectable
            check.alpha = if (selectable) 1f else LOCKED_ACTION_ALPHA
            check.setPadding(dp(8), 0, dp(8), 0)
            card.addView(check, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, fill))
            card.isEnabled = selectable
            card.isClickable = selectable
            card.isFocusable = selectable
            card.alpha = if (selectable) 1f else 0.68f
            if (selectable) {
                card.setOnClickListener { toggleSelection(meta.id) }
            }
        } else {
            // RTL: أقصى اليمين خانة آخر إجراء (محجوزة دائمًا كي يبدأ النص بمحاذاة واحدة)، ثم النص.
            card.addView(actionSlot(meta), LinearLayout.LayoutParams(dp(ACTION_SLOT_DP), fill))
        }

        val column = LinearLayout(context)
        column.orientation = LinearLayout.VERTICAL
        column.setPadding(dp(3), dp(6), dp(3), dp(6))

        val preview = RowPreviewTextView(meta)
        applyPreview(preview, meta)

        val metaText = text(11f, ThemeSlot.STATUS_TEXT)
        metaText.text = metaLine(meta)
        metaText.isSingleLine = true

        column.gravity = Gravity.CENTER_VERTICAL
        column.addView(
            preview,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        // سطر البيانات الإضافي لوضع الإدارة فقط؛ الوضع العادي صف مختصر بسطر واحد.
        if (manageMode) {
            column.addView(metaText)
        }

        // الوضع العادي: النص وحده يلصق/يفتح البطاقة. المقاطع المقفولة لا تدخل أي مسار محتوى.
        if (manageMode) {
            column.isClickable = false
            column.isLongClickable = false
        } else {
            column.isClickable = true
            column.isLongClickable = true

            column.setOnLongClickListener {
                if (items.any { it.id == meta.id }) openCard(meta.id)
                true
            }

            column.setOnClickListener {
                val current = items.firstOrNull { it.id == meta.id }
                if (current != null && isAccessProtected(current)) {
                    showLockedClipMessage()
                } else if (current != null) {
                    callbacks.onPaste(meta.id)
                }
            }
        }

        card.addView(column, LinearLayout.LayoutParams(0, fill, 1f))

        if (!manageMode) {
            // مجموعة واحدة يسار النص؛ ترتيب أطفالها RTL يجعل المرئي من اليسار: النقاط، التثبيت، القفل.
            val leftActions = LinearLayout(context)
            leftActions.orientation = LinearLayout.HORIZONTAL
            leftActions.layoutDirection = View.LAYOUT_DIRECTION_RTL
            leftActions.gravity = Gravity.CENTER_VERTICAL
            leftActions.addView(
                lockedRowIcon(meta),
                LinearLayout.LayoutParams(dp(LOCK_ICON_WIDTH_DP), fill)
            )
            leftActions.addView(pinButton(meta), LinearLayout.LayoutParams(dp(PIN_WIDTH_DP), fill))
            leftActions.addView(moreButton(meta), LinearLayout.LayoutParams(dp(MORE_WIDTH_DP), fill))
            card.addView(
                leftActions,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, fill)
            )
        }

        card.minimumHeight = dp(ROW_MIN_DP)

        wrapper.addView(card)

        return wrapper
    }

    private fun clearRenderedText(target: View) {
        if (target is TextView) {
            target.text = ""
        }

        if (target is ViewGroup) {
            for (index in 0 until target.childCount) {
                clearRenderedText(target.getChildAt(index))
            }
        }
    }

    private fun toggleSelection(id: Long) {
        val current = items.firstOrNull { it.id == id }
        if (!manageMode || current == null || isAccessProtected(current)) {
            return
        }

        if (!selected.add(id)) {
            selected.remove(id)
        }

        adapter.notifyDataSetChanged()
    }

    /** معاينة الصف 27+3+27 بقياس العرض الفعلي دون تصغير الخط (8.1 §5). */
    private fun applyPreview(target: TextView, meta: ClipMeta) {
        if ((target.tag as? Long) != meta.id) return

        // تعرض المعاينة المقفلة فقط عند وجود إسقاط مفكوك من preview_blob؛ الصفوف القديمة بلا إسقاط تبقى محجوبة.
        if (isAccessProtected(meta) &&
            (!supportsIndividualLock(meta) || (meta.charCount == 0 && meta.preview.isEmpty()))
        ) {
            target.text = "مقطع محمي"
            target.isSingleLine = true
            target.maxLines = 1
            target.ellipsize = null
            return
        }

        val available = CompactPreview.textContentWidth(
            target.width,
            target.paddingLeft,
            target.paddingRight
        )
        if (target.width <= 0 || available <= 0) {
            target.text = ""
            target.isSingleLine = true
            target.maxLines = 1
            target.ellipsize = null
            return
        }

        val paint = target.paint
        val result = CompactPreview.build(meta.preview, meta.previewTail, meta.charCount) { candidate ->
            paint.measureText(candidate) <= available.toFloat()
        }

        target.text = result.text
        target.isSingleLine = true
        target.maxLines = 1
        target.ellipsize =
            if (result.mode == CompactPreview.Mode.FALLBACK) TextUtils.TruncateAt.END else null
    }

    /**
     * خانة آخر إجراء يمين النص دائمًا: علامة التثبيت/إلغاء التثبيت عند حاملها، وإجراء النسخ/اللصق/
     * التعديل/المشاركة في سطر الحداثة، وإلا خانة فارغة بالعرض نفسه (لا انزياح للنص بين الصفوف).
     */
    private fun actionSlot(meta: ClipMeta): View {
        val kind = ClipRowIcons.actionKindFor(meta, recentId) ?: return View(context)
        val b = ImageView(context)

        b.setImageResource(
            when (kind) {
                ClipRowIcons.Kind.COPY -> R.drawable.ic_clip_copy
                ClipRowIcons.Kind.PASTE -> R.drawable.ic_clip_paste
                ClipRowIcons.Kind.EDIT -> R.drawable.ic_clip_edit
                ClipRowIcons.Kind.PIN_MARK -> R.drawable.ic_clip_pin
                ClipRowIcons.Kind.UNPIN_MARK -> R.drawable.ic_clip_pin_off
                ClipRowIcons.Kind.LOCK -> R.drawable.ic_clip_lock
                ClipRowIcons.Kind.UNLOCK -> R.drawable.ic_clip_unlock
                else -> R.drawable.ic_clip_share
            }
        )
        b.scaleType = ImageView.ScaleType.CENTER_INSIDE
        b.setPadding(dp(6), dp(8), dp(6), dp(8))
        b.setColorFilter(color(ThemeSlot.POPUP_HIGHLIGHT))
        b.contentDescription = "آخر إجراء: " + (ClipRowIcons.actionLabel(meta.lastAction) ?: "")

        // عرض فقط: يستهلك اللمس فلا يصل إلى الصف، ولا يغيّر التثبيت (يُغيَّر من أيقونة التثبيت أو البطاقة).
        b.isClickable = true

        return b
    }

    /** أيقونة حماية مستقلة؛ لا تعتمد على سطر الحداثة أو آخر إجراء. */
    private fun lockedRowIcon(meta: ClipMeta): ImageView {
        val icon = ImageView(context)
        icon.setImageResource(R.drawable.ic_clip_lock)
        icon.scaleType = ImageView.ScaleType.CENTER_INSIDE
        icon.setPadding(dp(2), dp(8), dp(2), dp(8))
        icon.setColorFilter(color(ThemeSlot.POPUP_HIGHLIGHT))
        icon.visibility = if (meta.locked) View.VISIBLE else View.GONE
        icon.contentDescription = if (meta.locked) "المقطع مقفل" else null
        icon.isClickable = false
        icon.isFocusable = false
        return icon
    }

    /** أيقونة تثبيت مستقلة بجوار المقطع: ممتلئة بلون الإبراز عند التثبيت، وباهتة عند عدمه. */
    private fun pinButton(meta: ClipMeta): ImageView {
        val b = ImageView(context)

        b.setImageResource(R.drawable.ic_clip_pin)
        b.scaleType = ImageView.ScaleType.CENTER_INSIDE
        b.setPadding(dp(3), dp(8), dp(3), dp(8))

        // التثبيت metadata-only؛ يظل متاحًا للمقطع ACTIVE المقفل دون فتح جسمه.
        if (meta.pinned) {
            b.setColorFilter(color(ThemeSlot.POPUP_HIGHLIGHT))
            b.alpha = 1f
            b.contentDescription = "إلغاء التثبيت"
        } else {
            b.setColorFilter(theme.toolStyle(ToolIds.CLIPBOARD).icon)
            b.alpha = UNPINNED_ALPHA
            b.contentDescription = "تثبيت"
        }

        b.isEnabled = true
        b.isClickable = true
        b.setOnClickListener {
            val current = items.firstOrNull { it.id == meta.id } ?: return@setOnClickListener
            // التثبيت/إلغاؤه metadata-only ويظل مسموحًا للمقطع ACTIVE المقفل.
            togglePinned(current)
        }

        return b
    }

    private fun togglePinned(meta: ClipMeta) {
        manager.run({ it.setPinned(meta.id, !meta.pinned) }) { reload() }
    }

    /** زر النقاط الثلاث: يملأ الجزء الطرفي من الصف بكامل ارتفاعه (منطقة لمس مستقلة عن النص). */
    // ------------------------------------------------------------------
    // نافذة خيارات موحدة للضغط المطوّل وزر النقاط الثلاث؛ المعاينة من الإسقاط فقط.
    // لا يقرأ هذا السطح الجسم الكامل ولا يصدر PUBLISH_TEXT.
    // ------------------------------------------------------------------

    private enum class OptionAction(val icon: Int, val description: String) {
        DELETE(R.drawable.ic_clip_delete, "حذف"),
        SHARE(R.drawable.ic_clip_share, "مشاركة"),
        EDIT(R.drawable.ic_clip_edit, "تعديل"),
        PIN(R.drawable.ic_clip_pin, "تثبيت"),
        SEND(R.drawable.ic_clip_send, "إرسال"),
        LOCK_UNLOCK(R.drawable.ic_clip_lock, "قفل المقطع")
    }

    private fun supportsIndividualLock(meta: ClipMeta): Boolean =
        ClipOptionsPolicy.supportsIndividualLock(meta)

    private fun optionAllowed(meta: ClipMeta, action: OptionAction): Boolean =
        ClipOptionsPolicy.isAllowed(meta, ClipOptionsPolicy.Action.valueOf(action.name))

    private fun optionIcon(action: OptionAction, meta: ClipMeta): Int = when (action) {
        OptionAction.PIN -> if (meta.pinned) R.drawable.ic_clip_pin_off else R.drawable.ic_clip_pin
        OptionAction.LOCK_UNLOCK -> if (meta.locked) R.drawable.ic_clip_unlock else R.drawable.ic_clip_lock
        else -> action.icon
    }

    private fun optionDescription(action: OptionAction, meta: ClipMeta): String = when (action) {
        OptionAction.PIN -> if (meta.pinned) "إلغاء التثبيت" else "تثبيت"
        OptionAction.LOCK_UNLOCK -> if (meta.locked) "فتح قفل المقطع" else "قفل المقطع"
        else -> action.description
    }

    /** إسقاط المقطع المقفل من حقلي المعاينة فقط؛ لا يفتح جسم المقطع ولا يقرأه. */
    private fun applyLockedOptionsPreview(target: TextView, meta: ClipMeta) {
        target.text = CompactPreview.buildLockedCardPreview(
            meta.preview,
            meta.previewTail,
            meta.charCount
        ) ?: "مقطع محمي"
        target.maxLines = 4
        target.isSingleLine = false
        target.ellipsize = null
    }

    /** قراءة النص الكامل للمقطع المفتوح على منفذ الحافظة القائم بعد فحص metadata قبله وبعده. */
    private fun loadUnlockedOptionsText(meta: ClipMeta) {
        val id = meta.id
        val sessionToken = optionsSession.tokenFor(id) ?: return
        if (!hasCurrentOptionsWindow(id) || !view.isAttachedToWindow || !view.isShown) return
        val body = cardBody ?: return
        val requestToken = ++cardTextRequest

        body.text = ""
        body.maxLines = Int.MAX_VALUE
        body.isSingleLine = false
        body.ellipsize = null
        cardHint?.text = "جارٍ تحميل المحتوى..."
        cardHint?.visibility = View.VISIBLE

        manager.run({ operations ->
            val before = operations.meta(id)
            if (before == null || before.locked) {
                null
            } else {
                val content = operations.readText(id)
                if (content == null) {
                    null
                } else {
                    val after = operations.meta(id)
                    if (after == null || after.locked) null else after to content
                }
            }
        }) { result ->
            if (!isCurrentOptionsTextRequest(id, sessionToken, requestToken)) return@run
            if (result != null && !result.first.locked) {
                body.text = result.second
                cardHint?.text = ""
                cardHint?.visibility = View.GONE
            } else {
                body.text = ""
                cardHint?.text = "تعذر تحميل محتوى المقطع"
                cardHint?.visibility = View.VISIBLE
            }
        }
    }

    /** لا تُنشر نتيجة قراءة إلا للبطاقة والجلسة والطلب والاتصال والرؤية الحالية. */
    private fun isCurrentOptionsTextRequest(
        clipId: Long,
        sessionToken: Long,
        requestToken: Long
    ): Boolean =
        !disposed &&
            view.isAttachedToWindow &&
            view.isShown &&
            cardLayer === imeOverlayLayer &&
            cardLayer?.parent === imeOverlayHost &&
            imeOverlayLayer.tag === this &&
            cardClipId == clipId &&
            cardTextRequest == requestToken &&
            optionsSession.isCurrent(clipId, sessionToken) &&
            items.firstOrNull { it.id == clipId }?.locked == false

    /** يُعاد بناء المحتوى من لقطة metadata: إسقاط للمقفل وقراءة جديدة للمفتوح. */
    private fun refreshOptionsBody(meta: ClipMeta) {
        if (!view.isShown) {
            invalidateCardText()
            return
        }
        if (meta.locked) {
            cardTextRequest++
            cardBody?.let { applyLockedOptionsPreview(it, meta) }
            cardHint?.text = ""
            cardHint?.visibility = View.GONE
        } else {
            loadUnlockedOptionsText(meta)
        }
    }

    private fun optionButton(action: OptionAction, meta: ClipMeta): ImageView {
        val button = ImageView(context)
        button.setImageResource(optionIcon(action, meta))
        button.setColorFilter(0xFFFFFFFF.toInt())
        button.contentDescription = optionDescription(action, meta)
        button.background = rounded(CARD_ACTION_BACKGROUND_COLOR, 4)
        button.scaleType = ImageView.ScaleType.CENTER_INSIDE
        button.setPadding(dp(9), dp(7), dp(9), dp(7))
        button.isEnabled = true
        button.isClickable = true
        button.alpha = if (optionAllowed(meta, action)) 1f else LOCKED_ACTION_ALPHA
        button.setOnClickListener { onOptionAction(action) }
        optionButtons[action] = button
        if (action == OptionAction.DELETE) cardDeleteButton = button
        return button
    }

    /** حوار تأكيد مستقل (8.1 §10): لا يبدأ أي حذف قبل «حذف»، و«إلغاء» أو اللمس خارجه يغلقه فقط. */
    private fun showDeleteUnpinnedConfirm() {
        closeOptions()
        closeConfirm()

        val layer = FrameLayout(context)
        layer.setBackgroundColor(SCRIM_COLOR)
        layer.isClickable = true
        layer.setOnClickListener { closeConfirm() }

        val box = LinearLayout(context)
        box.orientation = LinearLayout.VERTICAL
        box.layoutDirection = View.LAYOUT_DIRECTION_RTL
        box.background = rounded(color(ThemeSlot.KEYBOARD_BG), 10)
        box.setPadding(dp(14), dp(12), dp(14), dp(10))
        box.isClickable = true

        val title = text(15f, ThemeSlot.KEY_TEXT)
        title.text = "تأكيد الحذف"

        val message = text(13f, ThemeSlot.KEY_TEXT)
        message.text = "سيؤدي الاستمرار إلى حذف جميع المقاطع غير المثبتة من الحافظة. لن تتأثر المقاطع المثبتة."
        message.setPadding(0, dp(8), 0, dp(10))

        val buttons = LinearLayout(context)
        buttons.orientation = LinearLayout.HORIZONTAL

        val delete = button("حذف") {
            closeConfirm()
            selected.clear()
            manager.deleteUnpinned { reload() }
        }

        delete.background = rounded(DANGER_COLOR)

        val cancel = button("إلغاء") { closeConfirm() }

        buttons.addView(delete, weighted(delete))
        buttons.addView(cancel, weighted(cancel))

        box.addView(title)
        box.addView(message)
        box.addView(buttons)

        layer.addView(
            box,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            ).also { it.setMargins(dp(16), 0, dp(16), 0) }
        )

        view.addView(
            layer,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        confirmLayer = layer
    }

    private fun closeConfirm() {
        confirmLayer?.let { view.removeView(it) }
        confirmLayer = null
    }

    /** زر النقاط الثلاث يفتح نافذة الخيارات الموحدة نفسها المستخدمة بالضغط المطوّل. */
    private fun moreButton(meta: ClipMeta): TextView {
        val b = TextView(context)
        b.text = "⋮"
        b.textSize = 22f
        b.gravity = Gravity.CENTER
        b.setTextColor(theme.toolStyle(ToolIds.CLIPBOARD).icon)
        b.contentDescription = "خيارات المقطع"
        b.tag = meta.id
        b.isClickable = true
        b.setOnClickListener {
            if (items.any { it.id == meta.id }) openOptions(meta.id, b)
        }
        return b
    }

    private enum class BarAction { DELETE, SHARE, EDIT, EXPAND, LOCK_UNLOCK }

    private fun barActionAllowed(meta: ClipMeta, action: BarAction): Boolean = when (action) {
        BarAction.DELETE -> optionAllowed(meta, OptionAction.DELETE)
        BarAction.SHARE -> optionAllowed(meta, OptionAction.SHARE)
        BarAction.EDIT -> optionAllowed(meta, OptionAction.EDIT)
        BarAction.EXPAND -> true
        BarAction.LOCK_UNLOCK -> optionAllowed(meta, OptionAction.LOCK_UNLOCK)
    }

    private fun barActionIcon(action: BarAction, meta: ClipMeta): Int = when (action) {
        BarAction.DELETE -> R.drawable.ic_clip_delete
        BarAction.SHARE -> R.drawable.ic_clip_share
        BarAction.EDIT -> R.drawable.ic_clip_edit
        BarAction.EXPAND -> R.drawable.ic_clip_expand
        BarAction.LOCK_UNLOCK -> if (meta.locked) R.drawable.ic_clip_unlock else R.drawable.ic_clip_lock
    }

    private fun openOptions(id: Long, anchor: View) {
        val current = items.firstOrNull { it.id == id } ?: return
        closeOptions()
        cardClipId = id
        cardExpanded = false
        optionsSession.open(id)
        optionsAnchor = anchor
        cardDeleteArmed = false

        val layer = imeOverlayLayer
        layer.tag = this
        layer.removeAllViews()
        layer.setBackgroundColor(Color.TRANSPARENT)
        layer.isClickable = true
        layer.setOnClickListener { if (layer.tag === this) closeOptions() }

        val bar = LinearLayout(context)
        bar.orientation = LinearLayout.HORIZONTAL
        bar.layoutDirection = View.LAYOUT_DIRECTION_LTR
        bar.gravity = Gravity.CENTER
        bar.setBackgroundColor(OPTIONS_BAR_COLOR)
        bar.isClickable = true
        val actions = listOf(
            BarAction.DELETE,
            BarAction.SHARE,
            BarAction.EDIT,
            BarAction.EXPAND,
            BarAction.LOCK_UNLOCK
        )
        for (action in actions) {
            val button = ImageView(context)
            button.setImageResource(barActionIcon(action, current))
            button.setColorFilter(0xFFFFFFFF.toInt())
            button.contentDescription = when (action) {
                BarAction.DELETE -> "حذف"
                BarAction.SHARE -> "مشاركة"
                BarAction.EDIT -> "تعديل"
                BarAction.EXPAND -> "توسيع"
                BarAction.LOCK_UNLOCK -> if (current.locked) "فتح القفل" else "قفل"
            }
            button.scaleType = ImageView.ScaleType.CENTER_INSIDE
            button.setPadding(dp(10), dp(8), dp(10), dp(8))
            button.isEnabled = action == BarAction.LOCK_UNLOCK || barActionAllowed(current, action)
            button.isClickable = true
            button.alpha = if (barActionAllowed(current, action)) 1f else LOCKED_ACTION_ALPHA
            button.setOnClickListener { onBarAction(action) }
            barButtons[action] = button
            if (action == BarAction.DELETE) cardDeleteButton = button
            bar.addView(button, LinearLayout.LayoutParams(0, dp(48), 1f))
        }
        layer.addView(bar, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        ))
        cardLayer = layer
        optionsBar = bar
        updateOptionsBarPosition()
    }

    private fun updateOptionsBarPosition() {
        val bar = optionsBar ?: return
        val layer = cardLayer ?: run { closeOptions(); return }
        val clipId = cardClipId
        if (clipId == NONE) {
            closeOptions()
            return
        }
        if (!view.isShown) {
            if (layer.tag === this) layer.visibility = View.INVISIBLE
            return
        }
        if (layer !== imeOverlayLayer ||
            layer.parent !== imeOverlayHost ||
            layer.tag !== this
        ) {
            closeOptions()
            return
        }

        val reboundAnchor: View? = listView.findViewWithTag<View>(clipId)
        fun isCurrentOptionsAnchor(candidate: View?): Boolean {
            val current = candidate ?: return false
            if (!current.isShown ||
                (current.tag as? Long) != clipId ||
                current.contentDescription != "خيارات المقطع" ||
                current.rootView !== imeOverlayHost.rootView
            ) return false

            val position = listView.getPositionForView(current)
            return position >= 0 && items.getOrNull(position)?.id == clipId
        }

        val anchor: View = optionsAnchor?.takeIf { isCurrentOptionsAnchor(it) }
            ?: reboundAnchor?.takeIf { isCurrentOptionsAnchor(it) }
            ?: run { closeOptions(); return }
        optionsAnchor = anchor

        val adapterPosition = listView.getPositionForView(anchor)
        if (adapterPosition < 0 || items.getOrNull(adapterPosition)?.id != clipId) {
            closeOptions()
            return
        }

        val anchorVisible = Rect()
        val panelVisible = Rect()
        val hostVisible = Rect()
        if (!anchor.getGlobalVisibleRect(anchorVisible) ||
            !view.getGlobalVisibleRect(panelVisible) ||
            !imeOverlayHost.getGlobalVisibleRect(hostVisible) ||
            !Rect.intersects(anchorVisible, panelVisible)
        ) {
            closeOptions()
            return
        }

        val height = dp(48)
        val width = minOf(dp(260), panelVisible.width() - dp(12))
        if (width <= 0 || hostVisible.width() < width) {
            closeOptions()
            return
        }

        val minLeft = panelVisible.left - hostVisible.left
        val maxLeft = panelVisible.right - hostVisible.left - width
        val y = anchorVisible.top - hostVisible.top - height
        if (maxLeft < minLeft || y < 0 || y + height > hostVisible.height()) {
            closeOptions()
            return
        }

        val x = (anchorVisible.centerX() - hostVisible.left - width / 2)
            .coerceIn(minLeft, maxLeft)
        bar.layoutParams = FrameLayout.LayoutParams(width, height).also {
            it.leftMargin = x
            it.topMargin = y
        }
        bar.minimumHeight = height
        bar.requestLayout()
        layer.visibility = View.VISIBLE
    }

    private fun onBarAction(action: BarAction) {
        val id = cardClipId
        val current = items.firstOrNull { it.id == id }
        if (id == NONE || current == null) { closeOptions(); return }
        if (!barActionAllowed(current, action)) {
            val message = if (action == BarAction.LOCK_UNLOCK) {
                lockActionDenialMessage(current)
            } else {
                "هذا الإجراء غير متاح لهذا المقطع"
            }
            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
            return
        }
        when (action) {
            BarAction.DELETE -> deleteFromOptions(id)
            BarAction.SHARE -> { closeOptions(); callbacks.onShare(id) }
            BarAction.EDIT -> { closeOptions(); callbacks.onEdit(id) }
            BarAction.EXPAND -> openCard(id)
            BarAction.LOCK_UNLOCK -> {
                if (current.locked) cardTextRequest++ else invalidateCardText()
                if (current.locked) callbacks.onUnlock(id) else callbacks.onLock(id)
            }
        }
    }

    private fun openCard(id: Long) {
        val current = items.firstOrNull { it.id == id } ?: return
        closeOptions()
        cardClipId = id
        cardExpanded = true
        optionsSession.open(id)
        cardDeleteArmed = false

        val layer = imeOverlayLayer
        layer.tag = this
        layer.removeAllViews()
        layer.setBackgroundColor(SCRIM_COLOR)
        layer.isClickable = true
        layer.setOnClickListener { if (layer.tag === this) closeOptions() }

        val box = LinearLayout(context)
        box.orientation = LinearLayout.VERTICAL
        box.layoutDirection = View.LAYOUT_DIRECTION_RTL
        box.background = rounded(CARD_SURFACE_COLOR, 4)
        box.setPadding(dp(10), dp(2), dp(10), dp(8))
        box.isClickable = true
        box.setOnClickListener { /* consume taps inside the card */ }

        val header = LinearLayout(context)
        header.orientation = LinearLayout.HORIZONTAL
        header.layoutDirection = View.LAYOUT_DIRECTION_RTL
        header.gravity = Gravity.TOP or Gravity.START
        val close = iconButton(R.drawable.ic_clip_close, "إغلاق") { closeOptions() }
        close.setColorFilter(0xFFFFFFFF.toInt())
        close.minimumWidth = dp(40)
        close.minimumHeight = dp(36)
        close.translationY = -dp(2).toFloat()
        header.addView(close, LinearLayout.LayoutParams(dp(40), dp(36)))
        box.addView(header)

        val preview = text(14f, ThemeSlot.POPUP_TEXT)
        preview.setTextColor(0xFFFFFFFF.toInt())
        preview.setPadding(dp(8), dp(6), dp(8), dp(8))
        preview.gravity = Gravity.START
        preview.textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        preview.maxLines = Int.MAX_VALUE
        preview.isSingleLine = false
        cardBody = preview

        val hint = text(11f, ThemeSlot.POPUP_TEXT)
        hint.setTextColor(0xFFFFFFFF.toInt())
        hint.visibility = View.GONE
        cardHint = hint

        val actions = LinearLayout(context)
        actions.orientation = LinearLayout.HORIZONTAL
        actions.layoutDirection = View.LAYOUT_DIRECTION_LTR
        val ordered = ClipOptionsPolicy.ORDERED_ACTIONS.map { OptionAction.valueOf(it.name) }
        for (action in ordered) {
            val button = optionButton(action, current)
            actions.addView(button, LinearLayout.LayoutParams(0, dp(44), 1f).also {
                it.setMargins(dp(1), dp(2), dp(1), dp(2))
            })
        }

        val scroll = ScrollView(context)
        scroll.isFillViewport = false
        scroll.overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
        scroll.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> { lockedScrollStartY = event.y; lockedScrollAttempt = false }
                MotionEvent.ACTION_MOVE -> if (current.locked && lockedScrollStartY - event.y > dp(12)) {
                    lockedScrollAttempt = true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val child = scroll.getChildAt(0)
                    val atEndOrShort = child == null || child.height <= scroll.height ||
                        scroll.scrollY + scroll.height >= child.height - dp(2)
                    if (event.actionMasked == MotionEvent.ACTION_UP && current.locked && lockedScrollAttempt && atEndOrShort) {
                        showLockedPreviewLimit()
                    }
                    lockedScrollAttempt = false
                }
            }
            false
        }
        scroll.addView(
            preview,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )
        box.addView(
            scroll,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).also {
                it.topMargin = 0
                it.bottomMargin = dp(4)
            }
        )
        box.addView(
            hint,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )
        box.addView(
            actions,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )

        val panelVisible = Rect()
        val hostVisible = Rect()
        if (!view.getGlobalVisibleRect(panelVisible) ||
            !imeOverlayHost.getGlobalVisibleRect(hostVisible)
        ) {
            closeOptions()
            return
        }
        val cardWidth = minOf(
            (view.width * 0.80f).toInt().coerceAtLeast(dp(180)),
            panelVisible.width() - dp(24)
        )
        val cardHeight = minOf(
            (view.height * 0.76f).toInt().coerceAtLeast(dp(220)),
            panelVisible.height() - dp(24)
        )
        if (cardWidth <= 0 || cardHeight <= 0) {
            closeOptions()
            return
        }
        layer.addView(box, FrameLayout.LayoutParams(cardWidth, cardHeight).also {
            it.leftMargin = panelVisible.centerX() - hostVisible.left - cardWidth / 2
            it.topMargin = panelVisible.centerY() - hostVisible.top - cardHeight / 2
        })
        cardLayer = layer
        layer.visibility = View.VISIBLE
        refreshOptionsBody(current)
    }

    private fun showLockedPreviewLimit() {
        Toast.makeText(context, "النص مقفل، ألغ القفل لعرض المحتوى!", Toast.LENGTH_SHORT).show()
    }

    private fun closeOptions() {
        optionsSession.close()
        invalidateCardText()
        if (imeOverlayLayer.tag === this) {
            imeOverlayLayer.removeAllViews()
            imeOverlayLayer.setBackgroundColor(Color.TRANSPARENT)
            imeOverlayLayer.setOnClickListener(null)
            imeOverlayLayer.isClickable = false
            imeOverlayLayer.visibility = View.INVISIBLE
            imeOverlayLayer.tag = null
        }
        cardLayer = null
        cardBody = null
        cardHint = null
        cardDeleteButton = null
        optionButtons.clear()
        barButtons.clear()
        optionsBar = null
        optionsAnchor = null
        cardExpanded = false
        cardDeleteArmed = false
        lockedScrollAttempt = false
        cardClipId = NONE
    }

    private fun refreshOptionsState() {
        val layer = cardLayer ?: return
        val current = items.firstOrNull { it.id == cardClipId }
        if (current == null) {
            closeOptions()
            return
        }

        // لا نقرأ جسم البطاقة ولا نغلق الجلسة أثناء إخفاء الحافظة خلف PIN.
        if (!view.isShown) {
            layer.visibility = View.INVISIBLE
            return
        }
        if (layer !== imeOverlayLayer ||
            layer.parent !== imeOverlayHost ||
            layer.tag !== this
        ) {
            closeOptions()
            return
        }

        if (cardExpanded) {
            refreshOptionsBody(current)
            for ((action, button) in optionButtons) {
                button.setImageResource(optionIcon(action, current))
                button.contentDescription = optionDescription(action, current)
                button.isEnabled = true
                button.isClickable = true
                button.alpha = if (optionAllowed(current, action)) 1f else LOCKED_ACTION_ALPHA
            }
        }
        for ((action, button) in barButtons) {
            button.setImageResource(barActionIcon(action, current))
            button.contentDescription = when (action) {
                BarAction.DELETE -> "حذف"
                BarAction.SHARE -> "مشاركة"
                BarAction.EDIT -> "تعديل"
                BarAction.EXPAND -> "توسيع"
                BarAction.LOCK_UNLOCK -> if (current.locked) "فتح القفل" else "قفل"
            }
            button.isEnabled = action == BarAction.LOCK_UNLOCK || barActionAllowed(current, action)
            button.isClickable = true
            button.alpha = if (barActionAllowed(current, action)) 1f else LOCKED_ACTION_ALPHA
        }
        if (optionsBar != null) {
            val clipId = cardClipId
            listView.post {
                if (!disposed && cardClipId == clipId && view.isShown && optionsBar != null) {
                    updateOptionsBarPosition()
                }
            }
        } else {
            layer.visibility = View.VISIBLE
        }
    }

    private fun clearOptionHint() {
        cardHint?.text = ""
        cardHint?.visibility = View.GONE
    }

    private fun lockActionDenialMessage(meta: ClipMeta): String = when {
        meta.storageState == StorageState.PENDING || meta.pendingKind != PendingKind.NONE ->
            "المقطع قيد التهيئة، أعد المحاولة بعد اكتمالها."
        meta.storageState == StorageState.LEGACY_PLAINTEXT ->
            "يلزم تهيئة الخزنة وترحيل هذا المقطع قبل قفله."
        !ClipOptionsPolicy.supportsIndividualLock(meta) ->
            "لا يمكن تغيير حماية هذا المقطع حاليًا."
        else ->
            "افتح الخزنة أولًا ثم أعد محاولة قفل المقطع أو فتحه."
    }

    private fun showOptionDenial(meta: ClipMeta, action: OptionAction) {
        cardHint?.text = when {
            meta.locked && action != OptionAction.LOCK_UNLOCK && action != OptionAction.PIN ->
                "المقطع محمي، ألغ قفله ثم حاول مجددًا"
            action == OptionAction.LOCK_UNLOCK -> lockActionDenialMessage(meta)
            else -> "هذا الإجراء غير متاح لهذا المقطع"
        }
        cardHint?.visibility = View.VISIBLE
    }

    private fun onOptionAction(action: OptionAction) {
        val id = cardClipId
        val current = items.firstOrNull { it.id == id }
        if (id == NONE || current == null) {
            closeOptions()
            return
        }
        if (!optionAllowed(current, action)) {
            showOptionDenial(current, action)
            return
        }

        clearOptionHint()
        when (action) {
            OptionAction.DELETE -> deleteFromOptions(id)
            OptionAction.SHARE -> {
                closeOptions()
                callbacks.onShare(id)
            }
            OptionAction.EDIT -> {
                closeOptions()
                callbacks.onEdit(id)
            }
            OptionAction.PIN -> manager.run({ it.setPinned(id, !current.pinned) }) { reload() }
            OptionAction.SEND -> {
                closeOptions()
                callbacks.onPaste(id)
            }
            OptionAction.LOCK_UNLOCK -> {
                // امسح النص الكامل فور بدء القفل؛ إخفاء اللوحة خلف PIN يبطل أي قراءة معلقة.
                if (current.locked) {
                    cardTextRequest++
                    callbacks.onUnlock(id)
                } else {
                    invalidateCardText()
                    callbacks.onLock(id)
                }
            }
        }
    }

    private fun deleteFromOptions(id: Long) {
        val layer = cardLayer
        if (cardDeleteArmed) {
            cardDeleteArmed = false
            closeOptions()
            manager.run({ it.delete(id) }) { reload() }
            return
        }
        cardDeleteArmed = true
        cardDeleteButton?.background = rounded(DANGER_COLOR)
        cardHint?.text = "اضغط حذف مرة أخرى للتأكيد"
        cardHint?.visibility = if (cardExpanded) View.VISIBLE else View.GONE
        main.postDelayed({
            if (cardLayer === layer && cardDeleteArmed) {
                cardDeleteArmed = false
                cardDeleteButton?.background = rounded(theme.toolStyle(ToolIds.CLIPBOARD).background)
                cardHint?.visibility = View.GONE
            }
        }, CONFIRM_MS)
    }

    private fun iconButton(icon: Int, description: String, onClick: () -> Unit): ImageView {
        val button = ImageView(context)
        button.setImageResource(icon)
        button.setColorFilter(theme.toolStyle(ToolIds.CLIPBOARD).icon)
        button.contentDescription = description
        button.background = rounded(theme.toolStyle(ToolIds.CLIPBOARD).background)
        button.scaleType = ImageView.ScaleType.CENTER_INSIDE
        button.setPadding(dp(8), dp(6), dp(8), dp(6))
        button.setOnClickListener { onClick() }
        return button
    }

    companion object {
        private const val PIN_WIDTH_DP = 36
        private const val LOCK_ICON_WIDTH_DP = 24
        private const val ACTION_SLOT_DP = 32
        private const val BOTTOM_BAR_DP = 48
        private const val ROW_MIN_DP = 44
        private const val MORE_WIDTH_DP = 48
        private const val OPTIONS_BAR_COLOR = 0xFF555555.toInt()
        private const val CARD_SURFACE_COLOR = 0xFF37474F.toInt()
        private const val CARD_ACTION_BACKGROUND_COLOR = 0xFF455A64.toInt()
        private const val UNPINNED_ALPHA = 0.45f
        private const val LOCKED_ACTION_ALPHA = 0.32f

        private const val SCRIM_COLOR = 0x99000000.toInt()
        private const val NONE = -1L
        private const val CONFIRM_MS = 4000L
        private const val DANGER_COLOR = 0xFFB71C1C.toInt()
    }
}

