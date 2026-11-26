package com.arabicsmart.keyboard.clip

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.text.format.DateUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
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

        /** يطلب المستخدم صراحةً العودة إلى العارض المحفوظ قبل المشاركة. */
        fun onResume(state: ViewerState)
    }

    val view = LinearLayout(context)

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
        view.orientation = LinearLayout.VERTICAL
        view.layoutDirection = View.LAYOUT_DIRECTION_RTL
        view.setBackgroundColor(color(ThemeSlot.KEYBOARD_BG))
        view.setPadding(dp(4), dp(2), dp(4), dp(2))

        view.addView(buildTopBar())

        disclosureCard = buildDisclosure()
        view.addView(disclosureCard)

        resumeCard = buildResumeCard()
        view.addView(resumeCard)

        view.addView(buildStatusBlock())

        val frame = FrameLayout(context)

        listView = ListView(context)
        listView.adapter = adapter
        listView.divider = null
        listView.dividerHeight = 0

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

        view.addView(frame, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        manageBar = buildManageBar()
        view.addView(manageBar)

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
                items = snapshot.items
                applySnapshot(snapshot)
                refreshChrome()
                adapter.notifyDataSetChanged()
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

    private fun rowView(meta: ClipMeta): View {
        val wrapper = LinearLayout(context)
        wrapper.orientation = LinearLayout.VERTICAL
        wrapper.setPadding(0, dp(3), 0, dp(3))

        val card = LinearLayout(context)
        card.orientation = LinearLayout.VERTICAL
        card.background = rounded(color(ThemeSlot.LETTER_KEY_BG))
        card.setPadding(dp(8), dp(6), dp(8), dp(6))
        card.isClickable = true

        val top = LinearLayout(context)
        top.orientation = LinearLayout.HORIZONTAL
        top.gravity = Gravity.CENTER_VERTICAL

        if (manageMode) {
            val check = CheckBox(context)
            check.isChecked = meta.id in selected
            check.isClickable = false
            check.isFocusable = false
            top.addView(check)
        }

        val column = LinearLayout(context)
        column.orientation = LinearLayout.VERTICAL

        val preview = text(14f, ThemeSlot.KEY_TEXT)
        preview.text = meta.preview
        preview.maxLines = 2
        preview.ellipsize = TextUtils.TruncateAt.END

        val metaText = text(11f, ThemeSlot.STATUS_TEXT)
        metaText.text = metaLine(meta)
        metaText.isSingleLine = true

        column.addView(preview)
        column.addView(metaText)

        top.addView(column, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        if (!manageMode) {
            val more = button("⋮") {
                expandedId = if (expandedId == meta.id) NONE else meta.id
                confirmDeleteId = NONE
                adapter.notifyDataSetChanged()
            }

            top.addView(more, LinearLayout.LayoutParams(dp(36), ViewGroup.LayoutParams.WRAP_CONTENT))
        }

        card.addView(top)

        if (!manageMode && expandedId == meta.id) {
            card.addView(actionsRow(meta))
        }

        card.setOnClickListener {
            if (manageMode) {
                if (!selected.add(meta.id)) {
                    selected.remove(meta.id)
                }

                adapter.notifyDataSetChanged()
            } else {
                callbacks.onPaste(meta.id)
            }
        }

        wrapper.addView(card)

        return wrapper
    }

    private fun actionsRow(meta: ClipMeta): LinearLayout {
        val row = LinearLayout(context)
        row.orientation = LinearLayout.HORIZONTAL
        row.setPadding(0, dp(4), 0, 0)

        val pin = button(if (meta.pinned) "إلغاء التثبيت" else "تثبيت") {
            manager.run({ it.setPinned(meta.id, !meta.pinned) }) { reload() }
        }

        val confirming = confirmDeleteId == meta.id

        val delete = button(if (confirming) "تأكيد الحذف" else "حذف") {
            if (confirmDeleteId == meta.id) {
                confirmDeleteId = NONE
                expandedId = NONE
                manager.run({ it.delete(meta.id) }) { reload() }
            } else {
                confirmDeleteId = meta.id
                adapter.notifyDataSetChanged()

                main.postDelayed({
                    if (confirmDeleteId == meta.id) {
                        confirmDeleteId = NONE
                        adapter.notifyDataSetChanged()
                    }
                }, CONFIRM_MS)
            }
        }

        if (confirming) {
            delete.background = rounded(DANGER_COLOR)
        }

        val open = button("عرض") { callbacks.onView(meta.id) }

        row.addView(open, weighted(open))
        row.addView(pin, weighted(pin))
        row.addView(delete, weighted(delete))

        return row
    }

    companion object {
        private const val NONE = -1L
        private const val CONFIRM_MS = 4000L
        private const val DANGER_COLOR = 0xFFB71C1C.toInt()
    }
}
