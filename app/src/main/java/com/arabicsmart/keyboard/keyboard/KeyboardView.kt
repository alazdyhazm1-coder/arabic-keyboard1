package com.arabicsmart.keyboard.keyboard

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView
import com.arabicsmart.keyboard.clip.ViewerOverlay
import kotlin.math.abs
import kotlin.math.roundToInt

data class ToolbarState(
    val undoEnabled: Boolean,
    val modeLabel: String,
    val strategyLabel: String,
    val sendLabel: String,
    val status: String,
    val warning: Boolean,
    val directionActive: Boolean = false,
    val pairsActive: Boolean = false,
    val codeActive: Boolean = false
)

class KeyboardView(
    context: Context,
    private val listener: Listener
) : LinearLayout(context) {

    interface Listener {
        fun onKey(key: Key)

        /** تكرار الحذف أثناء الإمساك، مع تحديد ما إذا كان حذف وحدة كاملة. */
        fun onBackspaceRepeat(wordMode: Boolean)

        /** اختيار بديل أو علامة تشكيل من قائمة الضغط المطوّل على حرف. */
        fun onAlternateSelected(text: String, replaceBase: Boolean)

        fun onEnterLongPress()
        fun onUndoClick()
        fun onModeClick()
        fun onStrategyClick()
        fun onSendToggleClick()
        fun onDirectionClick()

        /** تبديل الأقواس التلقائية للتطبيق الحالي. */
        fun onPairsClick()

        /** تبديل وضع المبرمج للتطبيق الحالي. */
        fun onCodeClick()

        /** فتح لوحة الحافظة أو إغلاقها. */
        fun onClipboardClick()

        /** إيقاف لصق مجزأ جارٍ. */
        fun onStopPasteClick()

        /** حركة المؤشر بالسحب على المسافة: موجب يمين، سالب يسار. */
        fun onCursorMove(steps: Int)

        /** يُستدعى عند انتهاء السحب أو تغيير الحجم لحفظ القيمة. */
        fun onKeySizesChanged(sizes: KeySizes)
    }

    private class PopupItem(
        val view: TextView,
        val output: String,
        val replaceBase: Boolean,
        val shortcut: Boolean = false
    )

    private val uiHandler = Handler(Looper.getMainLooper())
    private var repeater: Runnable? = null
    private var backspaceDownTime = 0L
    private var backspaceCancelled = false

    private var longPressTask: Runnable? = null
    private var longPressFired = false
    private var enterCancelled = false

    private var popupTask: Runnable? = null
    private var popupWindow: PopupWindow? = null
    private var popupItems: List<PopupItem> = emptyList()
    private var popupSelected: PopupItem? = null

    private var theme: KeyboardTheme = KeyboardTheme.DEFAULT
    private var currentLayout: KeyboardLayout? = null
    private var statusWarning = false
    private var sizes: KeySizes = KeySizes.DEFAULT

    private val handleView = LinearLayout(context)
    private val handleBar = View(context)
    private val toolsChip = TextView(context)
    private val dropRow = LinearLayout(context)
    private val resizeRow = LinearLayout(context)
    private val dropRow2 = LinearLayout(context)
    private val stopPasteChip = TextView(context)
    private var panelView: View? = null
    private var dragging = false
    private var dragStartY = 0f
    private var dragStartHeight = 0

    private var spacePending = false
    private var spaceDragging = false
    private var spaceDownX = 0f
    private var spaceAnchorX = 0f
    private var spaceKey: Key? = null

    private val toolbarRow = LinearLayout(context)
    private val toolButtons = LinkedHashMap<String, TextView>()
    private val toolDisabled = HashSet<String>()
    private val toolSelected = HashSet<String>()

    private val undoChip = TextView(context)
    private val modeChip = TextView(context)
    private val strategyChip = TextView(context)
    private val sendChip = TextView(context)
    private val statusView = TextView(context)
    private val keysContainer = LinearLayout(context)
    private var overlayHost: FrameLayout? = null
    private var overlayHeightPx = 0

    // شاشة مستقلة تحجب كل ما سواها (تأكيد المشاركة): ما كان ظاهرًا يُخفى ويُستعاد كما هو.
    private var exclusiveView: View? = null
    private val exclusiveHidden = ArrayList<View>()

    private var enterView: TextView? = null
    private var enterBaseLabel = ""
    private var enterLabel: String? = null
    private var enterColor = 0

    init {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(theme.color(ThemeSlot.KEYBOARD_BG))
        setPadding(dp(4), dp(6), dp(4), dp(6))

        buildToolbar()

        keysContainer.orientation = LinearLayout.VERTICAL

        addView(
            keysContainer,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )
    }

    override fun onDetachedFromWindow() {
        cancelPopupTask()
        dismissPopup()
        stopRepeat()
        cancelEnterLongPress()
        super.onDetachedFromWindow()
    }

    private fun buildToolbar() {
        buildHandle()

        toolbarRow.orientation = LinearLayout.HORIZONTAL
        toolbarRow.layoutDirection = View.LAYOUT_DIRECTION_LTR

        undoChip.text = "\u21B6"
        toolsChip.text = "▾"

        attachToolTo(ToolIds.UNDO, undoChip, toolbarRow) { listener.onUndoClick() }
        attachToolTo(ToolIds.MODE, modeChip, toolbarRow) { listener.onModeClick() }
        attachToolTo(ToolIds.STRATEGY, strategyChip, toolbarRow) { listener.onStrategyClick() }
        attachToolTo(ToolIds.SEND, sendChip, toolbarRow) { listener.onSendToggleClick() }
        attachToolTo(ToolIds.TOOLS, toolsChip, toolbarRow) { toggleDropRow() }
        attachToolTo(ToolIds.STOP_PASTE, stopPasteChip, toolbarRow) { listener.onStopPasteClick() }
        stopPasteChip.text = "إيقاف اللصق"
        stopPasteChip.visibility = View.GONE

        addView(
            toolbarRow,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )

        buildDropRows()

        statusView.textSize = 11f
        statusView.setTextColor(theme.color(ThemeSlot.STATUS_TEXT))
        statusView.isSingleLine = true
        statusView.ellipsize = TextUtils.TruncateAt.END
        statusView.gravity = Gravity.CENTER
        statusView.textDirection = View.TEXT_DIRECTION_FIRST_STRONG

        addView(
            statusView,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )
    }

    /** الصف المنسدل (أدوات) وصف الحجم الذي يظهر تحته؛ كلاهما مخفي افتراضيًا. */
    private fun buildDropRows() {
        dropRow.orientation = LinearLayout.HORIZONTAL
        dropRow.layoutDirection = View.LAYOUT_DIRECTION_LTR
        dropRow.visibility = View.GONE

        resizeRow.orientation = LinearLayout.HORIZONTAL
        resizeRow.layoutDirection = View.LAYOUT_DIRECTION_LTR
        resizeRow.visibility = View.GONE

        dropRow2.orientation = LinearLayout.HORIZONTAL
        dropRow2.layoutDirection = View.LAYOUT_DIRECTION_LTR
        dropRow2.visibility = View.GONE

        addToolLabel(ToolIds.CLIPBOARD, "الحافظة", dropRow2) {
            listener.onClipboardClick()
        }

        addToolLabel(ToolIds.DIRECTION, "اتجاه الألعاب", dropRow) {
            listener.onDirectionClick()
        }
        addToolLabel(ToolIds.PAIRS, "أقواس", dropRow) {
            listener.onPairsClick()
        }
        addToolLabel(ToolIds.CODE, "برمجة", dropRow) {
            listener.onCodeClick()
        }
        addToolLabel(ToolIds.RESIZE, "الحجم", dropRow) {
            toggleResizeRow()
        }

        addToolLabel(SIZE_HEIGHT_DOWN, "ارتفاع −", resizeRow) {
            changeSizes(sizes.withHeight(sizes.keyHeightDp - KeySizes.HEIGHT_STEP_DP))
        }
        addToolLabel(SIZE_HEIGHT_UP, "ارتفاع +", resizeRow) {
            changeSizes(sizes.withHeight(sizes.keyHeightDp + KeySizes.HEIGHT_STEP_DP))
        }
        addToolLabel(SIZE_TEXT_DOWN, "خط −", resizeRow) {
            changeSizes(sizes.withScale(sizes.textScale - KeySizes.SCALE_STEP))
        }
        addToolLabel(SIZE_TEXT_UP, "خط +", resizeRow) {
            changeSizes(sizes.withScale(sizes.textScale + KeySizes.SCALE_STEP))
        }
        addToolLabel(SIZE_RESET, "افتراضي", resizeRow) {
            changeSizes(KeySizes.DEFAULT)
        }

        addView(
            dropRow,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )
        addView(
            dropRow2,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )
        addView(
            resizeRow,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )
    }

    private fun addToolLabel(
        id: String,
        label: String,
        parent: LinearLayout,
        onClick: () -> Unit
    ) {
        val view = TextView(context)
        view.text = label
        attachToolTo(id, view, parent, onClick)
    }

    /** يستبدل منطقة المفاتيح بلوحة (الحافظة) بارتفاع أربعة صفوف على الأقل. */
    fun showPanel(panel: View) {
        closePanel()
        stopRepeat()
        cancelPopupTask()
        dismissPopup()

        // يُقرأ الارتفاع الفعلي قبل إخفاء منطقة المفاتيح، فتحل اللوحة محلها دون تغيير الارتفاع الكلي.
        val height = PanelHeight.compute(
            keysContainer.height,
            currentLayout?.rows?.size ?: 4,
            dp(sizes.keyHeightDp),
            dp(6)
        )

        keysContainer.visibility = View.GONE

        addView(
            panel,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, height)
        )

        panelView = panel
        setToolButtonState(ToolIds.CLIPBOARD, true, true)
    }

    fun closePanel() {
        panelView?.let {
            removeView(it)
        }

        panelView = null
        keysContainer.visibility = View.VISIBLE
        setToolButtonState(ToolIds.CLIPBOARD, true, false)
    }

    fun isPanelOpen(): Boolean = panelView != null

    /**
     * يعرض [content] (العارض الكبير) فوق لوحة المفاتيح: أول عنصر في الواجهة، وتبقى المفاتيح
     * والشريط ظاهرين أسفله. تكبر نافذة الإدخال إلى أعلى فقط؛ لا ملء شاشة رسمي ولا InputConnection.
     */
    fun showOverlay(content: View) {
        stopRepeat()
        cancelPopupTask()
        dismissPopup()

        val previous = overlayHeightPx
        closeOverlay()

        val measured = height - previous
        val keyboardPx = if (measured > 0) measured else dp(260)

        val overlayPx = ViewerOverlay.overlayHeight(
            resources.displayMetrics.heightPixels,
            statusBarHeightPx(),
            keyboardPx,
            dp(OVERLAY_MARGIN_DP),
            dp(OVERLAY_MIN_DP)
        )

        val host = FrameLayout(context)

        host.addView(
            content,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        addView(host, 0, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, overlayPx))

        overlayHost = host
        overlayHeightPx = overlayPx
        setToolButtonState(ToolIds.CLIPBOARD, true, true)
    }

    fun closeOverlay() {
        overlayHost?.let {
            removeView(it)
        }

        overlayHost = null
        overlayHeightPx = 0

        if (panelView == null) {
            setToolButtonState(ToolIds.CLIPBOARD, true, false)
        }
    }

    fun isOverlayOpen(): Boolean = overlayHost != null

    /**
     * يعرض [content] وحده: كل ما كان ظاهرًا (الشريط والمفاتيح واللوحة والعارض) يُخفى دون إزالته، فتبقى
     * حالته (موضع القائمة، تحديد العارض) كما هي عند الإغلاق. ارتفاع الشاشة المستقلة = ارتفاع الواجهة
     * الحالي كاملًا، فلا تتغير نافذة الإدخال ولا يتحرك التطبيق المضيف.
     */
    fun showExclusive(content: View) {
        closeExclusive()
        stopRepeat()
        cancelPopupTask()
        dismissPopup()

        val total = height

        for (i in 0 until childCount) {
            val child = getChildAt(i)

            if (child.visibility != View.GONE) {
                exclusiveHidden.add(child)
                child.visibility = View.GONE
            }
        }

        addView(
            content,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                if (total > 0) total else dp(260)
            )
        )

        exclusiveView = content
    }

    /** يُزيل الشاشة المستقلة ويعيد ظهور ما أُخفي لها كما كان. */
    fun closeExclusive() {
        val content = exclusiveView ?: return

        removeView(content)
        exclusiveView = null

        for (child in exclusiveHidden) {
            child.visibility = View.VISIBLE
        }

        exclusiveHidden.clear()
    }

    fun isExclusiveOpen(): Boolean = exclusiveView != null

    /**
     * مقدار تمدد نافذة الإدخال إلى أعلى بسبب العارض (0 بلا عارض). ارتفاع الواجهة بالعارض =
     * ارتفاعها العادي + هذا المقدار، والنافذة محاذية للأسفل، فحد محتوى التطبيق المضيف
     * (أعلى النافذة + هذا المقدار) يبقى كما هو مع لوحة المفاتيح العادية.
     */
    fun aboveKeyboardPx(): Int = if (overlayHost == null) 0 else overlayHeightPx

    private fun statusBarHeightPx(): Int {
        val id = resources.getIdentifier("status_bar_height", "dimen", "android")

        return if (id > 0) resources.getDimensionPixelSize(id) else dp(24)
    }

    fun currentTheme(): KeyboardTheme = theme

    /** يُظهر زر «إيقاف اللصق» في الشريط العلوي أثناء لصق مجزأ. */
    fun setPasteActive(active: Boolean) {
        stopPasteChip.visibility = if (active) View.VISIBLE else View.GONE
    }

    private fun toggleDropRow() {
        val open = dropRow.visibility != View.VISIBLE
        dropRow.visibility = if (open) View.VISIBLE else View.GONE
        dropRow2.visibility = if (open) View.VISIBLE else View.GONE

        if (!open) {
            resizeRow.visibility = View.GONE
        }

        syncToolSelection()
    }

    private fun toggleResizeRow() {
        val open = resizeRow.visibility != View.VISIBLE
        resizeRow.visibility = if (open) View.VISIBLE else View.GONE
        syncToolSelection()
    }

    private fun syncToolSelection() {
        setToolButtonState(ToolIds.TOOLS, true, dropRow.visibility == View.VISIBLE)
        setToolButtonState(ToolIds.RESIZE, true, resizeRow.visibility == View.VISIBLE)
    }

    /** مقبض السحب في أعلى اللوحة: السحب للأعلى يرفع ارتفاع الصفوف. */
    private fun buildHandle() {
        handleView.gravity = Gravity.CENTER

        val bar = GradientDrawable()
        bar.setColor(0x80FFFFFF.toInt())
        bar.cornerRadius = dp(2).toFloat()
        handleBar.background = bar
        handleView.addView(handleBar, LinearLayout.LayoutParams(dp(40), dp(4)))

        handleView.setOnTouchListener { _, event ->
            handleDrag(event)
            true
        }

        addView(
            handleView,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(16)
            )
        )
    }

    private fun handleDrag(event: MotionEvent) {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dragging = true
                dragStartY = event.rawY
                dragStartHeight = sizes.keyHeightDp
            }

            MotionEvent.ACTION_MOVE -> {
                if (dragging) {
                    // كل 4 dp من حركة الإصبع تقابلها 1 dp من ارتفاع الصف.
                    val deltaDp = (dragStartY - event.rawY) / resources.displayMetrics.density / 4f
                    val next = sizes.withHeight(dragStartHeight + deltaDp.roundToInt())

                    if (next != sizes) {
                        sizes = next
                        relayoutKeys()
                    }
                }
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (dragging) {
                    dragging = false
                    listener.onKeySizesChanged(sizes)
                }
            }
        }
    }

    /** يطبّق أحجامًا محفوظة دون إعادة حفظها (عند فتح اللوحة أو تدويرها). */
    fun applySizes(next: KeySizes) {
        if (next == sizes) {
            return
        }

        sizes = next
        relayoutKeys()
    }

    private fun changeSizes(next: KeySizes) {
        sizes = next
        relayoutKeys()
        listener.onKeySizesChanged(sizes)
    }

    /** يعدّل ارتفاع الصفوف وحجم الحروف للمفاتيح الموجودة دون إعادة بنائها. */
    private fun relayoutKeys() {
        for (i in 0 until keysContainer.childCount) {
            val line = keysContainer.getChildAt(i) as? LinearLayout ?: continue

            for (j in 0 until line.childCount) {
                val key = line.getChildAt(j) as? TextView ?: continue
                val lp = key.layoutParams as? LinearLayout.LayoutParams ?: continue

                lp.height = dp(sizes.keyHeightDp)
                key.layoutParams = lp

                val base = key.tag as? Float ?: continue
                key.textSize = base * sizes.textScale
            }
        }
    }

    /**
     * يضيف زرًا جديدًا إلى شريط الأدوات؛ يرث التنسيق العام للأدوات
     * ويمكن تخصيصه بمعرّفه عبر KeyboardTheme.toolOverrides.
     */
    fun addToolButton(id: String, label: String, onClick: () -> Unit): TextView {
        val view = TextView(context)
        view.text = label
        attachTool(id, view, onClick)
        return view
    }

    /** يحدد حالة التعطيل والتحديد لزر أدوات؛ يظهر أثرها حسب مظهر الزر. */
    fun setToolButtonState(id: String, enabled: Boolean, selected: Boolean = false) {
        if (enabled) toolDisabled.remove(id) else toolDisabled.add(id)
        if (selected) toolSelected.add(id) else toolSelected.remove(id)

        toolButtons[id]?.let {
            applyToolStyle(id, it)
        }
    }

    private fun attachTool(id: String, view: TextView, onClick: () -> Unit) {
        attachToolTo(id, view, toolbarRow, onClick)
    }

    private fun attachToolTo(
        id: String,
        view: TextView,
        parent: LinearLayout,
        onClick: () -> Unit
    ) {
        view.gravity = Gravity.CENTER
        view.isSingleLine = true
        view.setPadding(dp(2), 0, dp(2), 0)
        view.setOnClickListener {
            onClick()
        }

        val params = LinearLayout.LayoutParams(
            0,
            dp(theme.toolStyle(id).heightDp),
            1f
        )

        params.setMargins(dp(2), dp(2), dp(2), dp(2))
        parent.addView(view, params)
        toolButtons[id] = view

        applyToolStyle(id, view)
    }

    private fun applyToolStyle(id: String, view: TextView) {
        val style = theme.toolStyle(id)

        view.textSize = style.textSizeSp
        view.setTextColor(style.icon)

        val shape = GradientDrawable()
        shape.setColor(
            if (id in toolSelected) style.selectedBackground else style.background
        )
        shape.cornerRadius = dp(style.cornerDp).toFloat()

        view.background = shape
        view.alpha = if (id in toolDisabled) style.disabledAlpha else 1f

        val params = view.layoutParams

        if (params != null) {
            val height = dp(style.heightDp)

            if (params.height != height) {
                params.height = height
                view.layoutParams = params
            }
        }
    }

    /**
     * يطبّق مظهرًا جديدًا. لا يفعل شيئًا إذا كان المظهر مطابقًا للحالي،
     * وإلا يعيد تلوين الواجهة وإعادة بناء صفوف المفاتيح بالتخطيط الحالي.
     */
    fun applyTheme(newTheme: KeyboardTheme) {
        if (newTheme == theme) {
            return
        }

        theme = newTheme

        setBackgroundColor(theme.color(ThemeSlot.KEYBOARD_BG))
        statusView.setTextColor(statusColor())

        for ((id, view) in toolButtons) {
            applyToolStyle(id, view)
        }

        currentLayout?.let {
            show(it)
        }
    }

    private fun statusColor(): Int =
        theme.color(
            if (statusWarning) ThemeSlot.WARNING_TEXT else ThemeSlot.STATUS_TEXT
        )

    fun setToolbar(state: ToolbarState) {
        setToolButtonState(ToolIds.UNDO, state.undoEnabled)
        setToolButtonState(ToolIds.DIRECTION, true, state.directionActive)
        setToolButtonState(ToolIds.PAIRS, true, state.pairsActive)
        setToolButtonState(ToolIds.CODE, true, state.codeActive)

        modeChip.text = state.modeLabel
        strategyChip.text = state.strategyLabel
        sendChip.text = state.sendLabel

        statusView.text = state.status
        statusWarning = state.warning
        statusView.setTextColor(statusColor())
    }

    /** يغيّر شكل مفتاح الإدخال: label = null يعيد شكله الأصلي. */
    fun setEnterKey(label: String?, color: Int) {
        enterLabel = label
        enterColor = color

        enterView?.let {
            applyEnterStyle(it)
        }
    }

    private fun applyEnterStyle(view: TextView) {
        val text = enterLabel ?: enterBaseLabel
        val base = if (text.length > 2) 12f else 16f

        view.text = text
        view.tag = base
        view.textSize = base * sizes.textScale

        val shape = GradientDrawable()
        shape.setColor(
            if (enterColor != 0) enterColor else theme.color(ThemeSlot.ENTER_KEY_BG)
        )
        shape.cornerRadius = dp(6).toFloat()

        view.background = shape
        view.setTextColor(theme.color(ThemeSlot.ENTER_ICON))
    }

    fun show(layout: KeyboardLayout) {
        currentLayout = layout

        stopRepeat()
        cancelEnterLongPress()
        cancelPopupTask()
        dismissPopup()

        keysContainer.removeAllViews()
        enterView = null

        keysContainer.layoutDirection =
            if (layout.rtl) {
                View.LAYOUT_DIRECTION_RTL
            } else {
                View.LAYOUT_DIRECTION_LTR
            }

        for (row in layout.rows) {
            val line = LinearLayout(context)
            line.orientation = LinearLayout.HORIZONTAL

            for (key in row) {
                val params = LinearLayout.LayoutParams(
                    0,
                    dp(sizes.keyHeightDp),
                    key.weight
                )

                params.setMargins(dp(2), dp(3), dp(2), dp(3))

                line.addView(createKey(key), params)
            }

            keysContainer.addView(
                line,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            )
        }
    }

    private fun createKey(key: Key): TextView {
        val view = TextView(context)

        view.text = key.label
        view.gravity = Gravity.CENTER

        val baseSp = when {
            key.action == KeyAction.TAB ||
                key.action == KeyAction.CTRL ||
                key.action == KeyAction.SHORTCUT -> 13f

            key.isFunction || key.action == KeyAction.SPACE -> 16f

            else -> 20f
        }
        view.tag = baseSp
        view.textSize = baseSp * sizes.textScale

        view.setTextColor(theme.color(textSlot(key)))

        val shape = GradientDrawable()
        shape.setColor(theme.color(backgroundSlot(key)))
        shape.cornerRadius = dp(6).toFloat()

        view.background = shape
        view.isClickable = true

        if (key.action == KeyAction.ENTER) {
            enterView = view
            enterBaseLabel = key.label
            applyEnterStyle(view)
        }

        view.setOnTouchListener { v, event ->
            if (key.action == KeyAction.ENTER) {
                handleEnterTouch(v, event, key)
            } else {
                handleKeyTouch(v, event, key)
            }

            true
        }

        return view
    }

    private fun backgroundSlot(key: Key): ThemeSlot = when (key.action) {
        KeyAction.BACKSPACE -> ThemeSlot.BACKSPACE_KEY_BG
        KeyAction.ENTER -> ThemeSlot.ENTER_KEY_BG
        KeyAction.SPACE -> ThemeSlot.SPACE_KEY_BG
        KeyAction.CHAR ->
            if (isPunctuation(key)) {
                ThemeSlot.PUNCTUATION_KEY_BG
            } else {
                ThemeSlot.LETTER_KEY_BG
            }
        else -> ThemeSlot.FUNCTION_KEY_BG
    }

    private fun textSlot(key: Key): ThemeSlot = when (key.action) {
        KeyAction.BACKSPACE -> ThemeSlot.BACKSPACE_ICON
        KeyAction.ENTER -> ThemeSlot.ENTER_ICON
        KeyAction.SPACE -> ThemeSlot.SPACE_KEY_TEXT
        KeyAction.SHOW_SYMBOLS,
        KeyAction.SHOW_LETTERS,
        KeyAction.SWITCH_LANGUAGE,
        KeyAction.TAB,
        KeyAction.CTRL,
        KeyAction.SHORTCUT,
        KeyAction.SHIFT -> ThemeSlot.FUNCTION_KEY_TEXT
        KeyAction.CHAR ->
            if (isPunctuation(key)) {
                ThemeSlot.PUNCTUATION_KEY_TEXT
            } else {
                ThemeSlot.KEY_TEXT
            }
    }

    /** مفتاح حرفي لا يحوي أي حرف أو رقم (فاصلة، نقطة، رموز...). */
    private fun isPunctuation(key: Key): Boolean =
        key.label.isNotEmpty() && key.label.none { it.isLetterOrDigit() }

    /** باقي المفاتيح: تعمل عند اللمس مباشرة. */
    private fun handleKeyTouch(
        v: View,
        event: MotionEvent,
        key: Key
    ) {
        if (key.action == KeyAction.SPACE && spaceCursorEnabled()) {
            handleSpaceTouch(v, event, key)
            return
        }

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                v.alpha = 0.6f
                tapFeedback(v)
                flushPendingSpace()

                // الاختصارات تُنفَّذ عند رفع الإصبع كي يمكن للضغط المطوّل إظهار Redo.
                if (key.action != KeyAction.SHORTCUT) {
                    listener.onKey(key)
                }

                if (key.action == KeyAction.BACKSPACE) {
                    startRepeat()
                }

                schedulePopup(v, key)
            }

            MotionEvent.ACTION_MOVE -> {
                if (
                    key.action == KeyAction.BACKSPACE &&
                    !backspaceCancelled &&
                    !isInside(v, event)
                ) {
                    backspaceCancelled = true
                    stopRepeat()
                    v.alpha = 1f
                }

                if (popupWindow != null) {
                    updatePopupSelection(event)
                } else if (!isInside(v, event)) {
                    cancelPopupTask()
                }
            }

            MotionEvent.ACTION_UP -> {
                v.alpha = 1f
                stopRepeat()

                val popupShown = popupWindow != null

                finishPopup(event)

                if (
                    key.action == KeyAction.SHORTCUT &&
                    !popupShown &&
                    isInside(v, event)
                ) {
                    listener.onKey(key)
                }
            }

            MotionEvent.ACTION_CANCEL -> {
                v.alpha = 1f
                backspaceCancelled = true
                stopRepeat()
                cancelPopupTask()
                dismissPopup()
            }
        }
    }

    /**
     * الارتفاع المختار هو الأصل دائمًا ولا تُصغَّر المفاتيح لتعويض زيادة عدد الصفوف.
     * إذا تجاوزت اللوحة 85% من ارتفاع الشاشة (مثل الوضع الأفقي بستة صفوف) فقط،
     * يُخفَّض ارتفاع المفاتيح بالقدر اللازم لئلا تُقصّ أو يختفي الصف السفلي.
     */
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val desired = dp(sizes.keyHeightDp)
        setKeyRowHeight(desired)

        super.onMeasure(widthMeasureSpec, heightMeasureSpec)

        val rows = keysContainer.childCount
        val limit = (resources.displayMetrics.heightPixels * MAX_HEIGHT_FRACTION).toInt()

        if (rows > 0 && measuredHeight > limit) {
            val perRow = Math.ceil((measuredHeight - limit) / rows.toDouble()).toInt()
            val target = maxOf(dp(EMERGENCY_MIN_KEY_DP), desired - perRow)

            if (target < desired) {
                setKeyRowHeight(target)
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            }
        }
    }

    private fun setKeyRowHeight(px: Int) {
        for (i in 0 until keysContainer.childCount) {
            val line = keysContainer.getChildAt(i) as? LinearLayout ?: continue

            for (j in 0 until line.childCount) {
                val params = line.getChildAt(j).layoutParams as? LinearLayout.LayoutParams ?: continue
                params.height = px
            }
        }
    }

    private fun spaceCursorEnabled(): Boolean =
        context.getSharedPreferences(
            com.arabicsmart.keyboard.ime.KeyboardPrefs.FILE,
            Context.MODE_PRIVATE
        ).getBoolean(com.arabicsmart.keyboard.ime.KeyboardPrefs.SPACE_CURSOR, true)

    /**
     * المسافة: الضغطة العادية تُدرج مسافة عند رفع الإصبع، والسحب الأفقي
     * يحرك المؤشر دون إدراج شيء. إن لمس المستخدم مفتاحًا آخر قبل رفع إصبعه
     * عن المسافة تُدرج المسافة أولًا ليبقى ترتيب الكتابة صحيحًا.
     */
    private fun handleSpaceTouch(
        v: View,
        event: MotionEvent,
        key: Key
    ) {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                v.alpha = 0.6f
                tapFeedback(v)

                spacePending = true
                spaceDragging = false
                spaceKey = key
                spaceDownX = event.rawX
                spaceAnchorX = event.rawX
            }

            MotionEvent.ACTION_MOVE -> {
                if (!spacePending) {
                    return
                }

                if (!spaceDragging) {
                    if (abs(event.rawX - spaceDownX) >= dp(SpaceDrag.SLOP_DP)) {
                        spaceDragging = true
                        spaceAnchorX = event.rawX
                    }
                } else {
                    val stepPx = dp(SpaceDrag.STEP_DP).toFloat()
                    val steps = SpaceDrag.steps(event.rawX - spaceAnchorX, stepPx)

                    if (steps != 0) {
                        spaceAnchorX += steps * stepPx
                        listener.onCursorMove(steps)
                    }
                }
            }

            MotionEvent.ACTION_UP -> {
                v.alpha = 1f

                if (spacePending && !spaceDragging) {
                    flushPendingSpace()
                }

                spacePending = false
                spaceDragging = false
            }

            MotionEvent.ACTION_CANCEL -> {
                v.alpha = 1f
                spacePending = false
                spaceDragging = false
            }
        }
    }

    /** يُدرج المسافة المعلّقة (إن وُجدت ولم يبدأ السحب) مرة واحدة فقط. */
    private fun flushPendingSpace() {
        val key = spaceKey

        if (spacePending && !spaceDragging && key != null) {
            spacePending = false
            listener.onKey(key)
        }
    }

    // ---------- قائمة البدائل والتشكيل ----------

    private fun schedulePopup(anchor: View, key: Key) {
        cancelPopupTask()

        val content = KeyAlternates.forKey(key) ?: return

        val task = Runnable {
            popupTask = null
            showPopup(anchor, content)
        }

        popupTask = task

        uiHandler.postDelayed(
            task,
            ViewConfiguration.getLongPressTimeout().toLong()
        )
    }

    private fun showPopup(anchor: View, content: KeyPopup) {
        dismissPopup()

        val column = LinearLayout(context)
        column.orientation = LinearLayout.VERTICAL
        column.layoutDirection = View.LAYOUT_DIRECTION_LTR
        column.setPadding(dp(4), dp(4), dp(4), dp(4))

        val background = GradientDrawable()
        background.setColor(theme.color(ThemeSlot.POPUP_BG))
        background.cornerRadius = dp(8).toFloat()
        column.background = background

        val items = ArrayList<PopupItem>()

        if (content.alternates.isNotEmpty()) {
            column.addView(
                buildPopupRow(
                    content.alternates.map { Pair(content.labels[it] ?: it, it) },
                    true,
                    items
                )
            )
        }

        if (content.marks.isNotEmpty()) {
            column.addView(
                buildPopupRow(
                    content.marks.map { Pair("\u0640" + it, it) },
                    false,
                    items
                )
            )
        }

        if (content.shortcuts.isNotEmpty()) {
            column.addView(buildPopupRow(content.shortcuts, false, items, true))
        }

        column.measure(
            View.MeasureSpec.UNSPECIFIED,
            View.MeasureSpec.UNSPECIFIED
        )

        val width = column.measuredWidth
        val height = column.measuredHeight

        val location = IntArray(2)
        anchor.getLocationOnScreen(location)

        val screenWidth = resources.displayMetrics.widthPixels

        var x = location[0] + anchor.width / 2 - width / 2
        x = maxOf(0, minOf(x, screenWidth - width))

        val y = maxOf(0, location[1] - height - dp(4))

        val window = PopupWindow(column, width, height, false)
        window.isTouchable = false
        window.showAtLocation(this, Gravity.NO_GRAVITY, x, y)

        popupWindow = window
        popupItems = items
        popupSelected = null
    }

    private fun buildPopupRow(
        entries: List<Pair<String, String>>,
        replaceBase: Boolean,
        sink: MutableList<PopupItem>,
        shortcut: Boolean = false
    ): LinearLayout {
        val row = LinearLayout(context)
        row.orientation = LinearLayout.HORIZONTAL

        for (entry in entries) {
            val wide = shortcut || entry.first.length > 2

            val view = TextView(context)
            view.text = entry.first
            view.gravity = Gravity.CENTER
            view.textSize = if (wide) 14f else 22f
            view.setTextColor(theme.color(ThemeSlot.POPUP_TEXT))

            row.addView(
                view,
                LinearLayout.LayoutParams(
                    dp(if (wide) POPUP_WIDE_ITEM_WIDTH_DP else POPUP_ITEM_WIDTH_DP),
                    dp(POPUP_ITEM_HEIGHT_DP)
                )
            )

            sink.add(PopupItem(view, entry.second, replaceBase, shortcut))
        }

        return row
    }

    private fun updatePopupSelection(event: MotionEvent) {
        val x = event.rawX.toInt()
        val y = event.rawY.toInt()
        val location = IntArray(2)

        var found: PopupItem? = null

        for (item in popupItems) {
            item.view.getLocationOnScreen(location)

            if (
                x >= location[0] &&
                x < location[0] + item.view.width &&
                y >= location[1] &&
                y < location[1] + item.view.height
            ) {
                found = item
                break
            }
        }

        if (found !== popupSelected) {
            popupSelected?.view?.setBackgroundColor(0)
            found?.view?.setBackgroundColor(theme.color(ThemeSlot.POPUP_HIGHLIGHT))
            popupSelected = found
        }
    }

    private fun finishPopup(event: MotionEvent) {
        cancelPopupTask()

        if (popupWindow == null) return

        updatePopupSelection(event)

        val selected = popupSelected

        dismissPopup()

        if (selected != null) {
            if (selected.shortcut) {
                listener.onKey(
                    Key(selected.view.text.toString(), KeyAction.SHORTCUT, selected.output)
                )
            } else {
                listener.onAlternateSelected(selected.output, selected.replaceBase)
            }
        }
    }

    private fun cancelPopupTask() {
        popupTask?.let {
            uiHandler.removeCallbacks(it)
        }

        popupTask = null
    }

    private fun dismissPopup() {
        popupWindow?.dismiss()

        popupWindow = null
        popupItems = emptyList()
        popupSelected = null
    }

    // ---------- مفتاح الإدخال ----------

    /**
     * مفتاح الإدخال:
     * الضغطة القصيرة تُنفَّذ عند الرفع،
     * والمطوّلة تُنفَّذ مرة واحدة عند انقضاء مهلة النظام وتلغي القصيرة.
     */
    private fun handleEnterTouch(
        v: View,
        event: MotionEvent,
        key: Key
    ) {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                v.alpha = 0.6f
                tapFeedback(v)
                flushPendingSpace()

                longPressFired = false
                enterCancelled = false

                cancelEnterLongPress()

                val task = Runnable {
                    longPressFired = true
                    longPressTask = null

                    v.performHapticFeedback(
                        HapticFeedbackConstants.LONG_PRESS
                    )

                    listener.onEnterLongPress()
                }

                longPressTask = task

                uiHandler.postDelayed(
                    task,
                    ViewConfiguration.getLongPressTimeout().toLong()
                )
            }

            MotionEvent.ACTION_MOVE -> {
                val inside = isInside(v, event)

                if (!inside && !enterCancelled) {
                    enterCancelled = true
                    cancelEnterLongPress()
                }
            }

            MotionEvent.ACTION_UP -> {
                v.alpha = 1f

                val wasLong = longPressFired
                val cancelled = enterCancelled || !isInside(v, event)

                cancelEnterLongPress()

                if (!wasLong && !cancelled) {
                    listener.onKey(key)
                }
            }

            MotionEvent.ACTION_CANCEL -> {
                v.alpha = 1f
                enterCancelled = true
                cancelEnterLongPress()
            }
        }
    }

    private fun isInside(v: View, event: MotionEvent): Boolean {
        return event.x >= 0f &&
            event.x <= v.width.toFloat() &&
            event.y >= 0f &&
            event.y <= v.height.toFloat()
    }

    private fun cancelEnterLongPress() {
        longPressTask?.let {
            uiHandler.removeCallbacks(it)
        }

        longPressTask = null
    }

    /**
     * يبدأ تكرار الحذف بعد مهلة البداية.
     * مدة الإمساك تُقاس من ACTION_DOWN، لا من عدد الضغطات.
     */
    private fun startRepeat() {
        stopRepeat()

        backspaceCancelled = false
        backspaceDownTime = SystemClock.uptimeMillis()

        val task = object : Runnable {
            override fun run() {
                if (backspaceCancelled || backspaceDownTime == 0L) {
                    return
                }

                val heldDuration =
                    SystemClock.uptimeMillis() - backspaceDownTime

                val wordMode = BackspacePolicy.useWordDelete(heldDuration)

                listener.onBackspaceRepeat(wordMode)

                uiHandler.postDelayed(this, REPEAT_INTERVAL_MS)
            }
        }

        repeater = task
        uiHandler.postDelayed(task, REPEAT_DELAY_MS)
    }

    private fun stopRepeat() {
        repeater?.let {
            uiHandler.removeCallbacks(it)
        }

        repeater = null
        backspaceDownTime = 0L
    }

        /** اهتزاز خفيف اختياري، يُفعَّل من شاشة إعدادات التطبيق. */
    private fun tapFeedback(v: View) {
        val prefs = context.getSharedPreferences(
            com.arabicsmart.keyboard.ime.KeyboardPrefs.FILE,
            Context.MODE_PRIVATE
        )
        if (!prefs.getBoolean(com.arabicsmart.keyboard.ime.KeyboardPrefs.HAPTICS, false)) return

        v.performHapticFeedback(
            HapticFeedbackConstants.KEYBOARD_TAP,
            HapticFeedbackConstants.FLAG_IGNORE_GLOBAL_SETTING
        )
    }
    
    private fun dp(value: Int): Int {
        return (value * resources.displayMetrics.density).toInt()
    }

    private companion object {

        /** هامش وحد أدنى لارتفاع عارض الحافظة الكبير (لا يعالج D-001 للوضع الأفقي). */
        const val OVERLAY_MARGIN_DP = 16
        const val OVERLAY_MIN_DP = 160

        const val REPEAT_DELAY_MS = 400L
        const val REPEAT_INTERVAL_MS = 50L

        const val SIZE_HEIGHT_DOWN = "size_height_down"
        const val SIZE_HEIGHT_UP = "size_height_up"
        const val SIZE_TEXT_DOWN = "size_text_down"
        const val SIZE_TEXT_UP = "size_text_up"
        const val SIZE_RESET = "size_reset"

        const val POPUP_ITEM_WIDTH_DP = 38
        const val POPUP_WIDE_ITEM_WIDTH_DP = 56

        /** حد أقصى لارتفاع اللوحة من ارتفاع الشاشة، لمنع قصّ المفاتيح أو إخفاء الصف السفلي. */
        const val MAX_HEIGHT_FRACTION = 0.85f
        const val EMERGENCY_MIN_KEY_DP = 20
        const val POPUP_ITEM_HEIGHT_DP = 44
    }
}
