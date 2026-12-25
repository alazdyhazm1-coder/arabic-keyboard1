package com.arabicsmart.keyboard.clip

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextUtils
import android.text.format.DateUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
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
    private val callbacks: Callbacks
) {

    interface Callbacks {
        fun onBack()

        /** إنشاء مقطع جديد (قلم+): يفتح ClipEditActivity الحالية بوضع NEW_CLIP. */
        fun onNewClip()
        fun onPaste(id: Long)
        fun onView(id: Long)

        /** القلم في بطاقة العنصر: فتح شاشة التعديل المستقلة. */
        fun onEdit(id: Long)

        /** المشاركة من بطاقة العنصر: تأكيد مستقل ثم مسار المشاركة المشترك (تعود الواجهة تلقائيًا). */
        fun onShare(id: Long)
        fun onLock(id: Long)
        fun onUnlock(id: Long)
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
    private val selected = HashSet<Long>()

    private val adapter = ItemsAdapter()

    // بطاقة العنصر المنبثقة (طبقة داخل اللوحة، ليست Dialog ولا نافذة مستقلة).
    private var cardLayer: FrameLayout? = null
    private var cardClipId = NONE
    private var cardTextRequest = 0L
    private var cardBody: TextView? = null
    private var cardScroll: FlashScrollView? = null
    private var cardHint: TextView? = null
    private var cardPinButton: ImageView? = null
    private var cardDeleteButton: ImageView? = null
    private var cardDeleteArmed = false

    // شريط إجراءات النقاط الثلاث (طبقة شفافة + شريط عائم، شريط واحد فقط).
    private var barLayer: FrameLayout? = null
    private var barClipId = NONE
    private var barDeleteButton: ImageView? = null
    private var barDeleteArmed = false
    private val reloadGate = RequestGate()
    private var grantExpiryRunnable: Runnable? = null
    private var disposed = false

    // يُسجَّل عند ارتباط اللوحة بالنافذة ويُلغى عند فصلها (تحديث القائمة بعد تعديل خارجي).
    private val changeListener: () -> Unit = {
        if (!disposed) {
            concealTemporaryAccessProjection()
            reload()
        }
    }

    /** لا تبقى بطاقة/معاينة/تحديد قديم ظاهرًا بعد القفل، حتى قبل اكتمال إعادة تحميل القائمة. */
    private val vaultLockListener: () -> Unit = {
        cancelGrantExpiryTimer()
        reloadGate.next()
        closeBar()
        closeCard()
        closeConfirm()
        selected.clear()
        for (index in 0 until listView.childCount) {
            clearRenderedText(listView.getChildAt(index))
        }
        items = emptyList()
        adapter.notifyDataSetChanged()
        refreshChrome()
    }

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
        build()
        reload()
    }

    // ------------------------------------------------------------------
    // أدوات مساعدة
    // ------------------------------------------------------------------

    private fun dp(value: Int): Int =
        (value * context.resources.displayMetrics.density).toInt()

    private fun color(slot: ThemeSlot): Int = theme.color(slot)

    private fun hasTemporaryAccess(meta: ClipMeta): Boolean =
        meta.hasTemporaryAccessAt(SystemClock.elapsedRealtime())

    private fun isAccessProtected(meta: ClipMeta): Boolean =
        meta.isAccessProtectedAt(SystemClock.elapsedRealtime())

    private fun sanitizeExpiredMeta(meta: ClipMeta, now: Long): ClipMeta {
        val deadline = meta.temporaryAccessExpiresAtElapsedRealtime
        if (!meta.locked || deadline == null || now < deadline) return meta
        return meta.copy(
            preview = "",
            previewTail = "",
            lineCount = 0,
            charCount = 0,
            byteCount = 0L,
            temporaryAccessExpiresAtElapsedRealtime = null
        )
    }

    private fun cancelGrantExpiryTimer() {
        grantExpiryRunnable?.let(main::removeCallbacks)
        grantExpiryRunnable = null
    }

    /**
     * يخفي أي إسقاط مؤقت قبل إعادة سؤال السلطة (تغيير/عودة من الخلفية).
     * يعيد snapshot الحي المعاينة فقط إن بقيت المنحة صالحة للمعرّف نفسه.
     */
    private fun concealTemporaryAccessProjection() {
        val temporaryIds = items.filter {
            it.locked && it.temporaryAccessExpiresAtElapsedRealtime != null
        }.map { it.id }.toSet()
        if (temporaryIds.isEmpty()) return

        if (cardClipId in temporaryIds) {
            cardTextRequest++
            cardBody?.text = ""
            cardHint?.text = ""
        }
        if (barClipId in temporaryIds) closeBar()
        items = items.map { meta ->
            if (meta.id in temporaryIds) {
                meta.copy(
                    preview = "",
                    previewTail = "",
                    lineCount = 0,
                    charCount = 0,
                    byteCount = 0L,
                    temporaryAccessExpiresAtElapsedRealtime = null
                )
            } else {
                meta
            }
        }
        for (index in 0 until listView.childCount) clearRenderedText(listView.getChildAt(index))
        adapter.notifyDataSetChanged()
    }

    private fun expireTemporaryRows(now: Long) {
        val expiredIds = items.filter { meta ->
            meta.locked && meta.temporaryAccessExpiresAtElapsedRealtime?.let { now >= it } == true
        }.map { it.id }.toSet()
        if (expiredIds.isEmpty()) return

        if (cardClipId in expiredIds) closeCard()
        if (barClipId in expiredIds) closeBar()
        selected.removeAll(expiredIds)
        items = items.map { sanitizeExpiredMeta(it, now) }
        for (index in 0 until listView.childCount) clearRenderedText(listView.getChildAt(index))
        adapter.notifyDataSetChanged()
        refreshChrome()
    }

    private fun scheduleGrantExpiryTimer() {
        cancelGrantExpiryTimer()
        if (disposed) return

        val now = SystemClock.elapsedRealtime()
        val deadline = items.asSequence()
            .filter { it.locked }
            .mapNotNull { it.temporaryAccessExpiresAtElapsedRealtime }
            .minOrNull() ?: return

        // قد تنتهي المهلة بين إنشاء snapshot وجدولة المؤقت؛ لا تُسقط الموعد المنقضي بصمت.
        if (now >= deadline) {
            expireTemporaryRows(now)
            reload()
            return
        }

        val task = Runnable {
            grantExpiryRunnable = null
            if (disposed) return@Runnable
            val current = SystemClock.elapsedRealtime()
            if (current < deadline) {
                scheduleGrantExpiryTimer()
            } else {
                expireTemporaryRows(current)
                reload()
            }
        }
        grantExpiryRunnable = task
        main.postDelayed(task, (deadline - now).coerceAtLeast(0L))
    }

    /** إعادة التحقق من مواعيد المنح والسلطة عند عودة لوحة الحافظة إلى الواجهة. */
    fun revalidateAccessOnResume() {
        if (disposed) return
        expireTemporaryRows(SystemClock.elapsedRealtime())
        concealTemporaryAccessProjection()
        reload()
    }

    /** ينظف مؤقتات الواجهة والطبقات عند انتقال الخدمة من القائمة إلى شاشة أخرى. */
    fun dispose() {
        if (disposed) return
        disposed = true
        cancelGrantExpiryTimer()
        reloadGate.next()
        manager.removeChangeListener(changeListener)
        manager.removeVaultLockListener(vaultLockListener)
        closeBar()
        closeCard()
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
        content.setBackgroundColor(color(ThemeSlot.KEYBOARD_BG))
        content.setPadding(dp(4), dp(2), dp(4), dp(2))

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
                concealTemporaryAccessProjection()
                closeBar()
                closeCard()
                selected.clear()
                reload()
            }

            override fun onViewDetachedFromWindow(v: View) {
                cancelGrantExpiryTimer()
                reloadGate.next()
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
            closeBar()
            closeCard()
            callbacks.onNewClip()
        }

        manageButton = barIcon(R.drawable.ic_clip_manage, "إدارة") {
            closeBar()
            manageMode = !manageMode
            selected.clear()
            expandedId = NONE
            confirmDeleteId = NONE
            refreshChrome()
            adapter.notifyDataSetChanged()
        }

        infoButton = barIcon(R.drawable.ic_clip_info, "معلومات الحافظة") { toggleInfo() }

        for (button in listOf(back, create, manageButton, infoButton)) {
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
        closeBar()
        closeCard()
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

    fun reload() {
        if (disposed) return
        val token = reloadGate.next()
        manager.run({ it.snapshot() }) { snapshot ->
            if (!disposed && reloadGate.isCurrent(token) && snapshot != null) {
                // القائمة عند أعلاها: يبقى أعلاها ظاهرًا فيظهر العنصر الجديد (يُدرج في المقدمة)؛ وإلا
                // يحتفظ ListView بالعنصر الظاهر نفسه (بمعرّفه) فلا تقفز القائمة.
                val first = listView.getChildAt(0)
                val atTop = listView.firstVisiblePosition == 0 &&
                    (first == null || first.top >= listView.paddingTop)

                val now = SystemClock.elapsedRealtime()
                items = snapshot.items.map { sanitizeExpiredMeta(it, now) }
                // يُحتفظ بالتحديد فقط للمقاطع التي لا تزال محمية وفق موعد المنحة الحالي.
                selected.retainAll(items.filterNot { isAccessProtected(it) }.map { it.id }.toSet())
                applySnapshot(snapshot)
                refreshChrome()
                adapter.notifyDataSetChanged()

                if (atTop) {
                    listView.setSelection(0)
                }

                refreshCardState()
                refreshBarState()
                scheduleGrantExpiryTimer()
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
            return if (hasTemporaryAccess(meta)) {
                "محتوى محمي · الوصول المؤقت متاح"
            } else {
                "محتوى محمي"
            }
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
    private fun rowView(meta: ClipMeta): View {
        val wrapper = LinearLayout(context)
        wrapper.orientation = LinearLayout.VERTICAL
        wrapper.setPadding(0, dp(3), 0, dp(3))

        val card = LinearLayout(context)
        card.orientation = LinearLayout.HORIZONTAL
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
        column.setPadding(dp(8), dp(6), dp(8), dp(6))

        val preview = text(14f, ThemeSlot.KEY_TEXT)
        applyPreview(preview, meta)

        val metaText = text(11f, ThemeSlot.STATUS_TEXT)
        metaText.text = metaLine(meta)
        metaText.isSingleLine = true

        column.gravity = Gravity.CENTER_VERTICAL
        column.addView(preview)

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
                val current = items.firstOrNull { it.id == meta.id }
                if (current != null) {
                    if (isAccessProtected(current)) {
                        if (supportsIndividualLock(current)) {
                            callbacks.onUnlock(current.id)
                        } else {
                            showLockedClipMessage()
                        }
                    } else {
                        openCard(meta.id)
                    }
                }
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
            // بعد النص باتجاه اليسار: أيقونة التثبيت ثم النقاط الثلاث، متجاورتين بلا فراغ لمس.
            card.addView(pinButton(meta), LinearLayout.LayoutParams(dp(PIN_WIDTH_DP), fill))
            card.addView(moreButton(meta), LinearLayout.LayoutParams(dp(MORE_WIDTH_DP), fill))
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
        if (isAccessProtected(meta)) {
            target.text = "مقطع محمي"
            target.isSingleLine = true
            target.maxLines = 1
            target.ellipsize = null
            return
        }

        val rowWidth = if (listView.width > 0) listView.width else context.resources.displayMetrics.widthPixels
        val reserved = if (manageMode) dp(48) else dp(ACTION_SLOT_DP + PIN_WIDTH_DP + MORE_WIDTH_DP)
        val available = (rowWidth - reserved - dp(24)).coerceAtLeast(dp(60)).toFloat()
        val paint = target.paint

        val result = CompactPreview.build(meta.preview, meta.previewTail, meta.charCount) { candidate ->
            paint.measureText(candidate) <= available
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
        if (isAccessProtected(meta)) {
            return View(context)
        }

        val kind = ClipRowIcons.actionKindFor(meta, recentId) ?: return View(context)
        val b = ImageView(context)

        b.setImageResource(
            when (kind) {
                ClipRowIcons.Kind.COPY -> R.drawable.ic_clip_copy
                ClipRowIcons.Kind.PASTE -> R.drawable.ic_clip_paste
                ClipRowIcons.Kind.EDIT -> R.drawable.ic_clip_edit
                ClipRowIcons.Kind.PIN_MARK -> R.drawable.ic_clip_pin
                ClipRowIcons.Kind.UNPIN_MARK -> R.drawable.ic_clip_pin_off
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

    /** أيقونة تثبيت مستقلة بجوار المقطع: ممتلئة بلون الإبراز عند التثبيت، وباهتة عند عدمه. */
    private fun pinButton(meta: ClipMeta): ImageView {
        val b = ImageView(context)

        b.setImageResource(R.drawable.ic_clip_pin)
        b.scaleType = ImageView.ScaleType.CENTER_INSIDE
        b.setPadding(dp(6), dp(8), dp(6), dp(8))

        if (meta.locked) {
            b.setColorFilter(
                if (hasTemporaryAccess(meta)) color(ThemeSlot.POPUP_HIGHLIGHT)
                else theme.toolStyle(ToolIds.CLIPBOARD).icon
            )
            b.alpha = if (hasTemporaryAccess(meta)) 1f else LOCKED_ACTION_ALPHA
            b.contentDescription = if (hasTemporaryAccess(meta)) {
                "محتوى المقطع محمي، والوصول المؤقت متاح"
            } else {
                "المقطع محمي"
            }
        } else if (meta.pinned) {
            b.setColorFilter(color(ThemeSlot.POPUP_HIGHLIGHT))
            b.alpha = 1f
            b.contentDescription = "إلغاء التثبيت"
        } else {
            b.setColorFilter(theme.toolStyle(ToolIds.CLIPBOARD).icon)
            b.alpha = UNPINNED_ALPHA
            b.contentDescription = "تثبيت"
        }

        b.isEnabled = !isAccessProtected(meta)
        b.isClickable = !isAccessProtected(meta)
        b.setOnClickListener {
            val current = items.firstOrNull { it.id == meta.id } ?: return@setOnClickListener
            if (isAccessProtected(current)) {
                return@setOnClickListener
            }
            togglePinned(current)
        }

        return b
    }

    private fun togglePinned(meta: ClipMeta) {
        manager.run({ it.setPinned(meta.id, !meta.pinned) }) { reload() }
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
        LOCK_UNLOCK(R.drawable.ic_clip_lock, "تغيير حماية المقطع"),
        EDIT(R.drawable.ic_clip_edit, "تعديل"),
        SHARE(R.drawable.ic_clip_share, "مشاركة"),
        DELETE(R.drawable.ic_clip_delete, "حذف")
    }

    private fun supportsIndividualLock(meta: ClipMeta): Boolean =
        meta.storageState == StorageState.ACTIVE &&
            meta.pendingKind == PendingKind.NONE &&
            meta.formatVersion == BodyFormat.ENCRYPTED_V1

    private fun barActionsFor(meta: ClipMeta): List<BarAction> =
        if (meta.locked || supportsIndividualLock(meta)) {
            listOf(BarAction.OPEN, BarAction.LOCK_UNLOCK, BarAction.EDIT, BarAction.SHARE, BarAction.DELETE)
        } else {
            BAR_ACTIONS
        }

    private fun openBar(id: Long, anchor: View) {
        closeBar()
        val meta = items.firstOrNull { it.id == id } ?: return

        barClipId = id
        val actions = barActionsFor(meta)
        val protected = isAccessProtected(meta)
        val canUnlock = supportsIndividualLock(meta) && protected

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

        for (action in actions) {
            val button = ImageView(context)

            button.setImageResource(
                if (action == BarAction.LOCK_UNLOCK && meta.locked) {
                    R.drawable.ic_clip_unlock
                } else {
                    action.icon
                }
            )
            button.setColorFilter(Color.WHITE)
            button.contentDescription = if (action == BarAction.LOCK_UNLOCK) {
                when {
                    protected -> "فتح قفل المقطع"
                    meta.locked -> "المقطع محمي؛ الوصول المؤقت متاح"
                    else -> "قفل المقطع"
                }
            } else {
                action.description
            }
            val actionEnabled = if (action == BarAction.LOCK_UNLOCK) {
                !meta.locked || canUnlock
            } else {
                !protected
            }
            button.isEnabled = actionEnabled
            button.isClickable = actionEnabled
            button.alpha = if (actionEnabled) 1f else LOCKED_ACTION_ALPHA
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

        val barWidth = dp(BAR_BUTTON_DP) * actions.size + dp(8)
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

        val current = items.firstOrNull { it.id == id }
        val protected = current?.let(::isAccessProtected) ?: true
        if (current == null ||
            (protected && action != BarAction.LOCK_UNLOCK) ||
            (action == BarAction.LOCK_UNLOCK &&
                (!supportsIndividualLock(current) || (current.locked && !protected)))
        ) {
            closeBar()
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

            BarAction.LOCK_UNLOCK -> {
                closeBar()
                if (current.locked) callbacks.onUnlock(id) else callbacks.onLock(id)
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
        val current = items.firstOrNull { it.id == barClipId }
        if (barLayer != null && (current == null || isAccessProtected(current))) {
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

    /** حوار تأكيد مستقل (8.1 §10): لا يبدأ أي حذف قبل «حذف»، و«إلغاء» أو اللمس خارجه يغلقه فقط. */
    private fun showDeleteUnpinnedConfirm() {
        closeBar()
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

    private fun openCard(id: Long) {
        val current = items.firstOrNull { it.id == id } ?: return
        if (isAccessProtected(current)) {
            closeCard()
            showLockedClipMessage()
            return
        }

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

        val scroll = FlashScrollView(context)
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
        cardScroll = scroll
        cardHint = hint

        refreshCardState()
    }

    private fun closeCard() {
        // إبطال أي قراءة سابقة حتى لو احتُفظ بمرجع عابر إلى البطاقة.
        cardTextRequest++
        // إزالة الطبقة وحدها لا تمحو النص الذي بقي في TextView إذا احتُفظ بمرجع عابر.
        cardBody?.text = ""
        cardHint?.text = ""
        cardLayer?.let {
            view.removeView(it)
        }

        cardLayer = null
        cardBody = null
        cardScroll = null
        cardHint = null
        cardPinButton = null
        cardDeleteButton = null
        cardDeleteArmed = false
        cardClipId = NONE
    }

    /** إصدار PUBLISH_TEXT قبل القراءة، ثم إعادة التحقق الذري قبل نشر النص على Main. */
    private fun loadCardText() {
        val id = cardClipId
        if (id == NONE) return

        val request = ++cardTextRequest
        cardBody?.text = ""

        manager.issueClipOperation(id, ClipAccessOperation.PUBLISH_TEXT) { start ->
            if (request != cardTextRequest || cardClipId != id || cardLayer == null) return@issueClipOperation
            val context = (start as? ClipOperationStart.Issued)?.context
            if (context == null) {
                cardBody?.takeIf { cardClipId == id }?.text = ""
                return@issueClipOperation
            }

            manager.run({ it.readText(id) }) { text ->
                val body = cardBody
                if (request != cardTextRequest || body == null || cardLayer == null || cardClipId != id) {
                    return@run
                }
                try {
                    manager.withAuthorizedEffect(context, id, ClipAccessOperation.PUBLISH_TEXT) {
                        if (request == cardTextRequest && cardBody === body && cardClipId == id) {
                            body.text = text ?: ClipMessages.CLIP_MISSING
                        }
                    }
                    if (cardBody === body && cardClipId == id && request == cardTextRequest) {
                        flashScrollBarWhenMeasured()
                    }
                } catch (_: ClipAccessDeniedException) {
                    if (request == cardTextRequest && cardBody === body) body.text = ""
                }
            }
        }
    }

    /**
     * بعد اكتمال تخطيط النص: إن كان أطول من مساحة العرض (maxScrollY > 0 بالقياس الفعلي) يُظهر مؤشر
     * التمرير الأصلي ثانية واحدة (1000ms) ثم يختفي؛ وإلا لا يظهر. لا مقبض مخصص، والتمرير يبقى متاحًا.
     * البطاقة نص للقراءة فقط (لا مؤشر كتابة فيها): لا يتحرك شيء تلقائيًا ولا يظهر مؤشر.
     */
    private fun flashScrollBarWhenMeasured() {
        val scroll = cardScroll ?: return
        val body = cardBody ?: return
        val clipId = cardClipId

        scroll.viewTreeObserver.addOnGlobalLayoutListener(object : ViewTreeObserver.OnGlobalLayoutListener {
            override fun onGlobalLayout() {
                val observer = scroll.viewTreeObserver

                if (observer.isAlive) {
                    observer.removeOnGlobalLayoutListener(this)
                }

                if (cardClipId != clipId || cardScroll !== scroll || scroll.height <= 0) {
                    return
                }

                val viewport = ScrollMath.viewportHeight(scroll.height, scroll.paddingTop, scroll.paddingBottom)

                if (ScrollMath.isScrollable(ScrollMath.maxScrollY(body.height, viewport))) {
                    scroll.flashScrollBar(SCROLLBAR_FLASH_MS)
                }
            }
        })

        // التخطيط قد لا يتغير (نص بنفس الارتفاع): نضمن تمريرة قياس واحدة على الأقل.
        scroll.requestLayout()
    }

    private fun refreshCardState() {
        if (cardLayer == null) {
            return
        }

        val current = items.firstOrNull { it.id == cardClipId }
        if (current == null || isAccessProtected(current)) {
            closeCard()
            return
        }

        cardPinButton?.background = rounded(
            if (current.pinned) color(ThemeSlot.POPUP_HIGHLIGHT) else theme.toolStyle(ToolIds.CLIPBOARD).background
        )

        cardPinButton?.contentDescription = if (current.pinned) "إلغاء التثبيت" else "تثبيت"
        loadCardText()
    }

    private fun onCardAction(action: CardAction) {
        val id = cardClipId
        val current = items.firstOrNull { it.id == id }

        if (id == NONE || current == null || isAccessProtected(current)) {
            closeCard()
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
                manager.run({ it.setPinned(id, !current.pinned) }) { reload() }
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
        private const val PIN_WIDTH_DP = 36
        private const val ACTION_SLOT_DP = 32
        private const val SCROLLBAR_FLASH_MS = 1000
        private const val BOTTOM_BAR_DP = 48
        private const val ROW_MIN_DP = 44
        private const val MORE_WIDTH_DP = 48
        private const val UNPINNED_ALPHA = 0.45f
        private const val LOCKED_ACTION_ALPHA = 0.32f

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

/** ScrollView يُظهر مؤشر التمرير الأصلي لمدة محددة ثم يخفيه (awakenScrollBars محمية في View). */
private class FlashScrollView(context: Context) : ScrollView(context) {

    fun flashScrollBar(durationMs: Int) {
        isVerticalScrollBarEnabled = true
        isScrollbarFadingEnabled = true
        awakenScrollBars(durationMs)
    }
}
