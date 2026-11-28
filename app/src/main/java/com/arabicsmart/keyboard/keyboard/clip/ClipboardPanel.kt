package com.arabicsmart.keyboard.clip

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.text.format.DateUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Toast
import android.widget.AbsListView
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
    resume: ViewerState? = null
) {

    interface Callbacks {
        fun onBack()
        fun onPaste(id: Long)
        fun onView(id: Long)

        /** القلم في بطاقة العنصر: فتح شاشة التعديل المستقلة. */
        fun onEdit(id: Long)

        /** المشاركة من بطاقة العنصر: تُنفَّذ عبر مسار المشاركة القائم في العارض. */
        fun onShare(id: Long)

        /** يطلب المستخدم صراحةً العودة إلى العارض المحفوظ قبل المشاركة. */
        fun onResume(state: ViewerState)
    }

    /** جذر اللوحة: يحمل المحتوى وطبقة البطاقة المنبثقة فوقه (داخل نافذة لوحة المفاتيح نفسها). */
    val view = FrameLayout(context)

    private val content = LinearLayout(context)

    private val main = Handler(Looper.getMainLooper())
    private val theme: KeyboardTheme get() = themeProvider()

    private var items: List<ClipMeta> = emptyList()
    private var expandedId = NONE
    private var confirmDeleteId = NONE
    private var manageMode = false
    private var showDisclosure = false
    private var resumePending: ViewerState? = resume
    private val selected = HashSet<Long>()

    private val adapter = ItemsAdapter()

    // بطاقة العنصر المنبثقة (طبقة داخل اللوحة، ليست Dialog ولا نافذة مستقلة).
    private var cardLayer: FrameLayout? = null
    private var cardClipId = NONE
    private var cardBody: TextView? = null
    private var cardHint: TextView? = null
    private var cardPinButton: ImageView? = null
    private var cardDeleteButton: ImageView? = null
    private var cardDeleteArmed = false

    // شريط إجراءات النقاط الثلاث (طبقة شفافة + شريط عائم، شريط واحد فقط).
    private var barLayer: FrameLayout? = null
    private var barClipId = NONE
    private var barDeleteButton: ImageView? = null
    private var barDeleteArmed = false

    // يُسجَّل عند ارتباط اللوحة بالنافذة ويُلغى عند فصلها (تحديث القائمة بعد تعديل خارجي).
    private val changeListener: () -> Unit = {
        reload()

        if (cardLayer != null) {
            loadCardText()
        }
    }

    private lateinit var manageButton: TextView
    private lateinit var captureButton: TextView
    private lateinit var pauseButton: TextView
    private lateinit var disclosureCard: LinearLayout
    private lateinit var resumeCard: LinearLayout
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
        build()
        reload()
    }

    // ------------------------------------------------------------------
    // أدوات مساعدة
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
        content.setBackgroundColor(color(ThemeSlot.KEYBOARD_BG))
        content.setPadding(dp(4), dp(2), dp(4), dp(2))

        content.addView(buildTopBar())

        disclosureCard = buildDisclosure()
        content.addView(disclosureCard)

        resumeCard = buildResumeCard()
        content.addView(resumeCard)

        content.addView(buildStatusBlock())

        val frame = FrameLayout(context)

        listView = ListView(context)
        listView.adapter = adapter
        listView.divider = null
        listView.dividerHeight = 0

        // أي تمرير للقائمة يغلق الشريط (يرتبط الشريط بالمقطع المحدد في موضعه).
        listView.setOnScrollListener(object : AbsListView.OnScrollListener {
            override fun onScrollStateChanged(v: AbsListView?, scrollState: Int) {
                if (scrollState != AbsListView.OnScrollListener.SCROLL_STATE_IDLE) {
                    closeBar()
                }
            }

            override fun onScroll(v: AbsListView?, first: Int, visible: Int, total: Int) {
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

        content.addView(frame, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        manageBar = buildManageBar()
        content.addView(manageBar)

        view.addView(
            content,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                manager.addChangeListener(changeListener)
            }

            override fun onViewDetachedFromWindow(v: View) {
                manager.removeChangeListener(changeListener)
            }
        })

        refreshChrome()
    }

    private fun buildTopBar(): LinearLayout {
        val bar = LinearLayout(context)
        bar.orientation = LinearLayout.HORIZONTAL
        bar.gravity = Gravity.CENTER_VERTICAL

        val back = button("رجوع") { callbacks.onBack() }

        val title = text(14f, ThemeSlot.KEY_TEXT)
        title.text = "الحافظة"
        title.gravity = Gravity.CENTER

        manageButton = button("إدارة") {
            closeBar()
            manageMode = !manageMode
            selected.clear()
            expandedId = NONE
            confirmDeleteId = NONE
            refreshChrome()
            adapter.notifyDataSetChanged()
        }

        captureButton = button("") {
            val settings = manager.settings

            if (settings.enabled) {
                settings.enabled = false
                settings.paused = false
            } else {
                showDisclosure = true
            }

            refreshChrome()
        }

        pauseButton = button("") {
            manager.settings.paused = !manager.settings.paused
            refreshChrome()
        }

        bar.addView(back, weighted(back))
        bar.addView(title, weighted(title, 1.2f))
        bar.addView(manageButton, weighted(manageButton))
        bar.addView(captureButton, weighted(captureButton, 1.4f))
        bar.addView(pauseButton, weighted(pauseButton, 1.2f))

        return bar
    }

    /**
     * اقتراح العودة إلى العارض بعد المشاركة. لا يُفتح العارض تلقائيًا لأن تطابق الحقل لا يمكن
     * إثباته من واجهات Android؛ المستخدم هو من يؤكد السياق.
     */
    private fun buildResumeCard(): LinearLayout {
        val card = LinearLayout(context)
        card.orientation = LinearLayout.VERTICAL
        card.background = rounded(color(ThemeSlot.LETTER_KEY_BG))
        card.setPadding(dp(8), dp(6), dp(8), dp(6))
        card.visibility = View.GONE

        val body = text(12f, ThemeSlot.KEY_TEXT)
        body.text = ViewerMessages.RESUME_PROMPT
        card.addView(body)

        val row = LinearLayout(context)
        row.orientation = LinearLayout.HORIZONTAL

        val resumeButton = button("متابعة العرض") {
            val state = resumePending
            resumePending = null
            refreshChrome()

            if (state != null) {
                callbacks.onResume(state)
            }
        }

        val dismiss = button("تجاهل") {
            resumePending = null
            refreshChrome()
        }

        row.addView(resumeButton, weighted(resumeButton))
        row.addView(dismiss, weighted(dismiss))
        card.addView(row)

        return card
    }

    private fun buildDisclosure(): LinearLayout {
        val card = LinearLayout(context)
        card.orientation = LinearLayout.VERTICAL
        card.background = rounded(color(ThemeSlot.LETTER_KEY_BG))
        card.setPadding(dp(8), dp(6), dp(8), dp(6))
        card.visibility = View.GONE

        val body = text(12f, ThemeSlot.KEY_TEXT)
        body.text = ClipMessages.DISCLOSURE
        card.addView(body)

        val row = LinearLayout(context)
        row.orientation = LinearLayout.HORIZONTAL

        val enable = button("تفعيل الالتقاط") {
            manager.settings.enabled = true
            manager.settings.paused = false
            showDisclosure = false
            refreshChrome()
        }

        val cancel = button("إلغاء") {
            showDisclosure = false
            refreshChrome()
        }

        row.addView(enable, weighted(enable))
        row.addView(cancel, weighted(cancel))
        card.addView(row)

        return card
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

        fullText = text(12f, ThemeSlot.WARNING_TEXT)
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
            manager.run({ it.deleteMany(ids) }) { reload() }
        }

        val deleteUnpinned = confirmButton(
            "حذف غير المثبتة",
            { "تأكيد حذف غير المثبتة" },
            { true }
        ) {
            selected.clear()
            manager.run({ it.deleteUnpinned() }) { reload() }
        }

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

        val row2 = LinearLayout(context)
        row2.orientation = LinearLayout.HORIZONTAL

        val up = button("المثبت: أعلى") { moveSelected(true) }
        val down = button("المثبت: أسفل") { moveSelected(false) }

        row2.addView(up, weighted(up))
        row2.addView(down, weighted(down))

        bar.addView(row1)
        bar.addView(row2)

        return bar
    }

    private fun moveSelected(up: Boolean) {
        if (selected.size != 1) {
            return
        }

        val id = selected.first()
        val meta = items.firstOrNull { it.id == id }

        if (meta == null || !meta.pinned) {
            return
        }

        manager.run({ it.movePinned(id, up) }) { reload() }
    }

    // ------------------------------------------------------------------
    // الحالة والبيانات
    // ------------------------------------------------------------------

    private fun refreshChrome() {
        val settings = manager.settings

        captureButton.text = if (settings.enabled) "إيقاف الالتقاط" else "تفعيل الالتقاط"

        pauseButton.visibility = if (settings.enabled) View.VISIBLE else View.GONE
        pauseButton.text = if (settings.paused) "استئناف" else "إيقاف مؤقت"

        disclosureCard.visibility =
            if (showDisclosure && !settings.enabled) View.VISIBLE else View.GONE

        resumeCard.visibility = if (resumePending != null) View.VISIBLE else View.GONE

        manageButton.text = if (manageMode) "إنهاء الإدارة" else "إدارة"
        manageBar.visibility = if (manageMode) View.VISIBLE else View.GONE

        emptyText.text =
            if (settings.enabled) ClipMessages.EMPTY_LIST else ClipMessages.EMPTY_LIST_DISABLED

        emptyText.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
    }

    fun reload() {
        manager.run({ it.snapshot() }) { snapshot ->
            if (snapshot != null) {
                // القائمة عند أعلاها: يبقى أعلاها ظاهرًا فيظهر العنصر الجديد (يُدرج في المقدمة)؛ وإلا
                // يحتفظ ListView بالعنصر الظاهر نفسه (بمعرّفه) فلا تقفز القائمة.
                val first = listView.getChildAt(0)
                val atTop = listView.firstVisiblePosition == 0 &&
                    (first == null || first.top >= listView.paddingTop)

                items = snapshot.items
                applySnapshot(snapshot)
                refreshChrome()
                adapter.notifyDataSetChanged()

                if (atTop) {
                    listView.setSelection(0)
                }

                refreshCardState()
                refreshBarState()
            }
        }
    }

    private fun applySnapshot(snapshot: ClipSnapshot) {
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
        val parts = ArrayList<String>()

        if (meta.pinned) {
            parts.add("★ مثبت")
        }

        parts.add(meta.lineCount.toString() + " سطر")
        parts.add(ClipMessages.sizeText(meta.byteCount))
        parts.add(
            DateUtils.getRelativeTimeSpanString(
                meta.updatedAt,
                System.currentTimeMillis(),
                DateUtils.MINUTE_IN_MILLIS
            ).toString()
        )

        return parts.joinToString(" · ")
    }

    /**
     * صف العنصر: [تثبيت] [النص] [⋮]. لا يملك الصف نفسه أي معالج لمس: كل بكسل فيه تابع لأحد
     * ثلاثة عناصر متجاورة بلا فراغات (التثبيت وزر النقاط يملآن ارتفاع الصف كاملًا)، فلا تتحول
     * لمسة قرب زر النقاط إلى لصق. النص وحده يلصق (ضغط عادي) أو يفتح البطاقة (ضغط مطوّل).
     */
    private fun rowView(meta: ClipMeta): View {
        val wrapper = LinearLayout(context)
        wrapper.orientation = LinearLayout.VERTICAL
        wrapper.setPadding(0, dp(3), 0, dp(3))

        val card = LinearLayout(context)
        card.orientation = LinearLayout.HORIZONTAL
        card.background = rounded(color(ThemeSlot.LETTER_KEY_BG))

        val fill = ViewGroup.LayoutParams.MATCH_PARENT

        if (manageMode) {
            val check = CheckBox(context)
            check.isChecked = meta.id in selected
            check.isClickable = false
            check.isFocusable = false
            check.setPadding(dp(8), 0, dp(8), 0)
            card.addView(check, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, fill))
        } else {
            card.addView(pinButton(meta), LinearLayout.LayoutParams(dp(PIN_WIDTH_DP), fill))
        }

        val column = LinearLayout(context)
        column.orientation = LinearLayout.VERTICAL
        column.setPadding(dp(8), dp(6), dp(8), dp(6))

        val preview = text(14f, ThemeSlot.KEY_TEXT)
        preview.text = meta.preview
        preview.maxLines = 2
        preview.ellipsize = TextUtils.TruncateAt.END

        val metaText = text(11f, ThemeSlot.STATUS_TEXT)
        metaText.text = metaLine(meta)
        metaText.isSingleLine = true

        column.addView(preview)
        column.addView(metaText)

        // منطقة النص وحدها: لصق بالضغط العادي، وبطاقة العنصر بالضغط المطوّل.
        column.isClickable = true
        column.isLongClickable = true

        column.setOnLongClickListener {
            if (manageMode) {
                false
            } else {
                openCard(meta.id)
                true
            }
        }

        column.setOnClickListener {
            if (manageMode) {
                if (!selected.add(meta.id)) {
                    selected.remove(meta.id)
                }

                adapter.notifyDataSetChanged()
            } else {
                callbacks.onPaste(meta.id)
            }
        }

        card.addView(column, LinearLayout.LayoutParams(0, fill, 1f))

        if (!manageMode) {
            card.addView(moreButton(meta), LinearLayout.LayoutParams(dp(MORE_WIDTH_DP), fill))
        }

        wrapper.addView(card)

        return wrapper
    }

    /** أيقونة تثبيت مستقلة بجوار المقطع: ممتلئة بلون الإبراز عند التثبيت، وباهتة عند عدمه. */
    private fun pinButton(meta: ClipMeta): ImageView {
        val b = ImageView(context)

        b.setImageResource(R.drawable.ic_clip_pin)
        b.scaleType = ImageView.ScaleType.CENTER_INSIDE
        b.setPadding(dp(10), dp(8), dp(10), dp(8))

        if (meta.pinned) {
            b.setColorFilter(color(ThemeSlot.POPUP_HIGHLIGHT))
            b.alpha = 1f
            b.contentDescription = "إلغاء التثبيت"
        } else {
            b.setColorFilter(theme.toolStyle(ToolIds.CLIPBOARD).icon)
            b.alpha = UNPINNED_ALPHA
            b.contentDescription = "تثبيت"
        }

        b.isClickable = true
        b.setOnClickListener {
            manager.run({ it.setPinned(meta.id, !meta.pinned) }) { reload() }
        }

        return b
    }

    /** زر النقاط الثلاث: يملأ الجزء الطرفي من الصف بكامل ارتفاعه (منطقة لمس مستقلة عن النص). */
    private fun moreButton(meta: ClipMeta): TextView {
        val b = TextView(context)

        b.text = "⋮"
        b.textSize = 22f
        b.gravity = Gravity.CENTER
        b.setTextColor(theme.toolStyle(ToolIds.CLIPBOARD).icon)
        b.contentDescription = "خيارات المقطع"
        b.isClickable = true

        b.setOnClickListener {
            if (barClipId == meta.id && barLayer != null) {
                closeBar()
            } else {
                openBar(meta.id, b)
            }
        }

        return b
    }

    // ------------------------------------------------------------------
    // شريط إجراءات النقاط الثلاث (عائم فوق المقطع المحدد)
    // ------------------------------------------------------------------

    private enum class BarAction(val icon: Int, val description: String) {
        OPEN(R.drawable.ic_clip_open, "فتح المقطع"),
        EDIT(R.drawable.ic_clip_edit, "تعديل"),
        SHARE(R.drawable.ic_clip_share, "مشاركة"),
        DELETE(R.drawable.ic_clip_delete, "حذف")
    }

    private fun openBar(id: Long, anchor: View) {
        closeBar()

        barClipId = id

        // طبقة شفافة تغطي اللوحة: أي لمسة خارج الشريط تغلقه فقط وتُستهلك، فلا تصل إلى القائمة
        // (لا لصق عرضي ولا فتح شريط ثانٍ). شريط واحد فقط في أي وقت.
        val layer = FrameLayout(context)
        layer.isClickable = true

        layer.setOnTouchListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                closeBar()
            }

            true
        }

        val bar = LinearLayout(context)
        bar.orientation = LinearLayout.HORIZONTAL
        bar.layoutDirection = View.LAYOUT_DIRECTION_RTL
        bar.background = rounded(BAR_GRAY, 22)
        bar.setPadding(dp(4), dp(4), dp(4), dp(4))
        bar.isClickable = true // يستهلك اللمس داخل الشريط.

        for (action in BAR_ACTIONS) {
            val button = ImageView(context)

            button.setImageResource(action.icon)
            button.setColorFilter(Color.WHITE)
            button.contentDescription = action.description
            button.scaleType = ImageView.ScaleType.CENTER_INSIDE
            button.setPadding(dp(10), dp(10), dp(10), dp(10))
            button.setOnClickListener { onBarAction(action) }

            if (action == BarAction.DELETE) {
                barDeleteButton = button
            }

            bar.addView(button, LinearLayout.LayoutParams(dp(BAR_BUTTON_DP), dp(BAR_BUTTON_DP)))
        }

        // الموضع: فوق المقطع المحدد (وتحته إن لم يتسع فوقه)، ومحاذٍ لزر النقاط داخل حدود اللوحة.
        val panelLoc = IntArray(2)
        val anchorLoc = IntArray(2)
        view.getLocationOnScreen(panelLoc)
        anchor.getLocationOnScreen(anchorLoc)

        val barWidth = dp(BAR_BUTTON_DP) * BAR_ACTIONS.size + dp(8)
        val barHeight = dp(BAR_BUTTON_DP) + dp(8)

        val maxLeft = maxOf(dp(4), view.width - barWidth - dp(4))
        val left = (anchorLoc[0] - panelLoc[0]).coerceIn(dp(4), maxLeft)

        var top = anchorLoc[1] - panelLoc[1] - barHeight - dp(2)

        if (top < 0) {
            top = anchorLoc[1] - panelLoc[1] + anchor.height + dp(2)
        }

        val params = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )

        params.gravity = Gravity.TOP or Gravity.LEFT
        params.leftMargin = left
        params.topMargin = top

        layer.addView(bar, params)

        view.addView(
            layer,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        barLayer = layer
    }

    private fun closeBar() {
        barLayer?.let {
            view.removeView(it)
        }

        barLayer = null
        barClipId = NONE
        barDeleteButton = null
        barDeleteArmed = false
    }

    private fun onBarAction(action: BarAction) {
        val id = barClipId

        if (id == NONE) {
            return
        }

        when (action) {
            BarAction.OPEN -> {
                closeBar()
                openCard(id)
            }

            BarAction.EDIT -> {
                closeBar()
                callbacks.onEdit(id)
            }

            BarAction.SHARE -> {
                closeBar()
                callbacks.onShare(id)
            }

            BarAction.DELETE -> deleteFromBar(id)
        }
    }

    /** حذف بتأكيد من خطوتين كما كان في القائمة (سياسة الحذف المعتمدة نفسها). */
    private fun deleteFromBar(id: Long) {
        val layer = barLayer

        if (barDeleteArmed) {
            barDeleteArmed = false
            closeBar()
            manager.run({ it.delete(id) }) { reload() }
            return
        }

        barDeleteArmed = true
        barDeleteButton?.background = rounded(DANGER_COLOR, 18)
        Toast.makeText(context, ClipEditMessages.CARD_DELETE_CONFIRM, Toast.LENGTH_SHORT).show()

        main.postDelayed({
            if (barLayer === layer && barDeleteArmed) {
                barDeleteArmed = false
                barDeleteButton?.background = null
            }
        }, CONFIRM_MS)
    }

    /** يُغلق الشريط إن اختفى مقطعه (حُذف من مكان آخر) بعد تحديث القائمة. */
    private fun refreshBarState() {
        if (barLayer != null && items.none { it.id == barClipId }) {
            closeBar()
        }
    }

    // ------------------------------------------------------------------
    // بطاقة العنصر المنبثقة (ضغط مطوّل)
    // ------------------------------------------------------------------

    private enum class CardAction(val icon: Int, val description: String) {
        DELETE(R.drawable.ic_clip_delete, "حذف"),
        SHARE(R.drawable.ic_clip_share, "مشاركة"),
        EDIT(R.drawable.ic_clip_edit, "تعديل"),
        PIN(R.drawable.ic_clip_pin, "تثبيت"),
        SEND(R.drawable.ic_clip_send, "إرسال")
    }

    private fun iconButton(
        icon: Int,
        description: String,
        onClick: () -> Unit
    ): ImageView {
        val style = theme.toolStyle(ToolIds.CLIPBOARD)
        val b = ImageView(context)

        b.setImageResource(icon)
        b.setColorFilter(style.icon)
        b.contentDescription = description
        b.background = rounded(style.background)
        b.scaleType = ImageView.ScaleType.CENTER_INSIDE
        b.setPadding(dp(10), dp(8), dp(10), dp(8))
        b.setOnClickListener { onClick() }

        return b
    }

    private fun openCard(id: Long) {
        closeCard()

        cardClipId = id

        val layer = FrameLayout(context)
        layer.setBackgroundColor(SCRIM_COLOR)

        // الضغط خارج البطاقة يغلقها فقط ولا ينفذ أي إجراء (ولا يصل إلى القائمة تحتها).
        layer.isClickable = true
        layer.setOnClickListener { closeCard() }

        val card = LinearLayout(context)
        card.orientation = LinearLayout.VERTICAL
        card.layoutDirection = View.LAYOUT_DIRECTION_RTL
        card.background = rounded(color(ThemeSlot.KEYBOARD_BG), 10)
        card.setPadding(dp(8), dp(6), dp(8), dp(6))
        card.isClickable = true // يستهلك اللمس داخلها فلا يغلقها.

        // أعلى البطاقة: زر «×».
        val top = LinearLayout(context)
        top.orientation = LinearLayout.HORIZONTAL
        top.gravity = Gravity.CENTER_VERTICAL

        val close = iconButton(R.drawable.ic_clip_close, "إغلاق") { closeCard() }
        top.addView(close, LinearLayout.LayoutParams(dp(40), dp(32)))

        card.addView(top)

        // النص الكامل بعدة أسطر مع تمرير عمودي (لا مقتطف القائمة ولا اقتطاع صامت).
        val body = text(15f, ThemeSlot.KEY_TEXT)
        body.text = ClipEditMessages.CARD_LOADING
        body.setPadding(dp(4), dp(4), dp(4), dp(4))
        body.textAlignment = View.TEXT_ALIGNMENT_TEXT_START

        val scroll = ScrollView(context)
        scroll.addView(
            body,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        card.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        val hint = text(11f, ThemeSlot.WARNING_TEXT)
        hint.visibility = View.GONE
        card.addView(hint)

        // شريط الإجراءات: حذف، مشاركة، قلم، تثبيت، إرسال (الأول عند أقصى اليمين في RTL).
        val actions = LinearLayout(context)
        actions.orientation = LinearLayout.HORIZONTAL
        actions.layoutDirection = View.LAYOUT_DIRECTION_RTL

        for (action in CARD_ACTIONS) {
            val button = iconButton(action.icon, action.description) { onCardAction(action) }

            if (action == CardAction.PIN) {
                cardPinButton = button
            }

            if (action == CardAction.DELETE) {
                cardDeleteButton = button
            }

            actions.addView(
                button,
                LinearLayout.LayoutParams(0, dp(44), 1f).also { it.setMargins(dp(2), dp(4), dp(2), 0) }
            )
        }

        card.addView(actions)

        layer.addView(
            card,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            ).also { it.setMargins(dp(8), dp(8), dp(8), dp(8)) }
        )

        view.addView(
            layer,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        cardLayer = layer
        cardBody = body
        cardHint = hint

        refreshCardState()
        loadCardText()
    }

    private fun closeCard() {
        cardLayer?.let {
            view.removeView(it)
        }

        cardLayer = null
        cardBody = null
        cardHint = null
        cardPinButton = null
        cardDeleteButton = null
        cardDeleteArmed = false
        cardClipId = NONE
    }

    /** يقرأ النص الكامل الحالي من المستودع في كل فتح (فيظهر النص المحدّث بعد التعديل). */
    private fun loadCardText() {
        val id = cardClipId

        if (id == NONE) {
            return
        }

        manager.run({ it.readText(id) }) { text ->
            val body = cardBody

            if (body != null && cardClipId == id) {
                body.text = text ?: ClipMessages.CLIP_MISSING
            }
        }
    }

    private fun refreshCardState() {
        if (cardLayer == null) {
            return
        }

        val pinned = items.firstOrNull { it.id == cardClipId }?.pinned == true

        cardPinButton?.background = rounded(
            if (pinned) color(ThemeSlot.POPUP_HIGHLIGHT) else theme.toolStyle(ToolIds.CLIPBOARD).background
        )

        cardPinButton?.contentDescription = if (pinned) "إلغاء التثبيت" else "تثبيت"
    }

    private fun onCardAction(action: CardAction) {
        val id = cardClipId

        if (id == NONE) {
            return
        }

        when (action) {
            CardAction.DELETE -> deleteFromCard(id)

            CardAction.SHARE -> {
                closeCard()
                callbacks.onShare(id)
            }

            CardAction.EDIT -> {
                closeCard()
                callbacks.onEdit(id)
            }

            CardAction.PIN -> {
                val pinned = items.firstOrNull { it.id == id }?.pinned == true
                manager.run({ it.setPinned(id, !pinned) }) { reload() }
            }

            CardAction.SEND -> {
                // مسار اللصق القائم نفسه (InputConnection الخدمة، مع رمز الإدخال عند الضغط).
                closeCard()
                callbacks.onPaste(id)
            }
        }
    }

    /** حذف بتأكيد من خطوتين كما في القائمة (سياسة الحذف المعتمدة). */
    private fun deleteFromCard(id: Long) {
        val layer = cardLayer

        if (cardDeleteArmed) {
            cardDeleteArmed = false
            closeCard()
            manager.run({ it.delete(id) }) { reload() }
            return
        }

        cardDeleteArmed = true
        cardDeleteButton?.background = rounded(DANGER_COLOR)
        cardHint?.text = ClipEditMessages.CARD_DELETE_CONFIRM
        cardHint?.visibility = View.VISIBLE

        main.postDelayed({
            if (cardLayer === layer && cardDeleteArmed) {
                cardDeleteArmed = false
                cardDeleteButton?.background = rounded(theme.toolStyle(ToolIds.CLIPBOARD).background)
                cardHint?.visibility = View.GONE
            }
        }, CONFIRM_MS)
    }

    companion object {
        /** ترتيب أزرار الشريط (الأول عند أقصى اليمين في RTL): فتح، تعديل، مشاركة، حذف. */
        private val BAR_ACTIONS = listOf(
            BarAction.OPEN,
            BarAction.EDIT,
            BarAction.SHARE,
            BarAction.DELETE
        )

        private const val BAR_GRAY = 0xE6424242.toInt()
        private const val BAR_BUTTON_DP = 44
        private const val PIN_WIDTH_DP = 44
        private const val MORE_WIDTH_DP = 48
        private const val UNPINNED_ALPHA = 0.45f

        /** ترتيب أزرار البطاقة (الأول عند أقصى اليمين في الاتجاه RTL). */
        private val CARD_ACTIONS = listOf(
            CardAction.DELETE,
            CardAction.SHARE,
            CardAction.EDIT,
            CardAction.PIN,
            CardAction.SEND
        )

        private const val SCRIM_COLOR = 0x99000000.toInt()
        private const val NONE = -1L
        private const val CONFIRM_MS = 4000L
        private const val DANGER_COLOR = 0xFFB71C1C.toInt()
    }
}
