package com.arabicsmart.keyboard.settings

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import com.arabicsmart.keyboard.ime.ThemeStore
import com.arabicsmart.keyboard.keyboard.Key
import com.arabicsmart.keyboard.keyboard.KeyAction
import com.arabicsmart.keyboard.keyboard.KeyboardLayout
import com.arabicsmart.keyboard.keyboard.KeyboardTheme
import com.arabicsmart.keyboard.keyboard.KeySizes
import com.arabicsmart.keyboard.keyboard.KeyboardView
import com.arabicsmart.keyboard.keyboard.ThemeSlot
import com.arabicsmart.keyboard.keyboard.ToolButtonOverride
import com.arabicsmart.keyboard.keyboard.ToolButtonStyle
import com.arabicsmart.keyboard.keyboard.ToolIds
import com.arabicsmart.keyboard.keyboard.ToolbarState
import com.arabicsmart.keyboard.keyboard.keysOf
import java.util.Locale
import kotlin.math.roundToInt

/**
 * شاشة تخصيص المظهر. كل التعديلات تجري على مسودة [draft] وتظهر في معاينة
 * مستقلة؛ ولا يُكتب شيء في ThemeStore إلا عند الضغط على «حفظ».
 * المعاينة نسخة منفصلة من KeyboardView بمستمع لا ينفذ شيئًا،
 * ولا علاقة لها بخدمة ArabicImeService ولا باللوحة النشطة.
 */
class ThemeSettingsActivity : Activity() {

    private class ColorField(
        val title: String,
        val current: () -> Int,
        val change: (Int) -> Unit,
        val custom: () -> Boolean,
        val reset: () -> Unit,
        val showsWarning: Boolean = false
    )

    private class NumField(
        val title: String,
        val min: Float,
        val max: Float,
        val step: Float,
        val decimals: Int,
        val unit: String,
        val current: () -> Float,
        val change: (Float) -> Unit,
        val custom: () -> Boolean,
        val reset: () -> Unit
    )

    private class ColorAttr(
        val title: String,
        val read: (ToolButtonStyle) -> Int,
        val write: (ToolButtonStyle, Int) -> ToolButtonStyle,
        val readOverride: (ToolButtonOverride) -> Int?,
        val writeOverride: (ToolButtonOverride, Int?) -> ToolButtonOverride
    )

    private class NumAttr(
        val title: String,
        val min: Float,
        val max: Float,
        val step: Float,
        val decimals: Int,
        val unit: String,
        val read: (ToolButtonStyle) -> Float,
        val write: (ToolButtonStyle, Float) -> ToolButtonStyle,
        val readOverride: (ToolButtonOverride) -> Float?,
        val writeOverride: (ToolButtonOverride, Float?) -> ToolButtonOverride
    )

    /** خصائص أزرار الأدوات اللونية؛ تُستخدم للتنسيق العام ولتخصيص كل زر. */
    private val colorAttrs = listOf(
        ColorAttr(
            "خلفية الزر",
            { it.background },
            { s, v -> s.copy(background = v) },
            { it.background },
            { o, v -> o.copy(background = v) }
        ),
        ColorAttr(
            "لون الأيقونة والنص",
            { it.icon },
            { s, v -> s.copy(icon = v) },
            { it.icon },
            { o, v -> o.copy(icon = v) }
        ),
        ColorAttr(
            "خلفية الزر المحدد",
            { it.selectedBackground },
            { s, v -> s.copy(selectedBackground = v) },
            { it.selectedBackground },
            { o, v -> o.copy(selectedBackground = v) }
        )
    )

    private val numAttrs = listOf(
        NumAttr(
            "ارتفاع الزر", 24f, 64f, 1f, 0, " dp",
            { it.heightDp.toFloat() },
            { s, v -> s.copy(heightDp = v.roundToInt()) },
            { it.heightDp?.toFloat() },
            { o, v -> o.copy(heightDp = v?.roundToInt()) }
        ),
        NumAttr(
            "استدارة الحواف", 0f, 24f, 1f, 0, " dp",
            { it.cornerDp.toFloat() },
            { s, v -> s.copy(cornerDp = v.roundToInt()) },
            { it.cornerDp?.toFloat() },
            { o, v -> o.copy(cornerDp = v?.roundToInt()) }
        ),
        NumAttr(
            "حجم النص", 8f, 20f, 1f, 0, " sp",
            { it.textSizeSp },
            { s, v -> s.copy(textSizeSp = v) },
            { it.textSizeSp },
            { o, v -> o.copy(textSizeSp = v) }
        ),
        NumAttr(
            "شفافية الزر المعطّل", 0.1f, 1f, 0.05f, 2, "",
            { it.disabledAlpha },
            { s, v -> s.copy(disabledAlpha = v) },
            { it.disabledAlpha },
            { o, v -> o.copy(disabledAlpha = v) }
        )
    )

    private val previewListener = object : KeyboardView.Listener {
        override fun onKey(key: Key) {}
        override fun onBackspaceRepeat(wordMode: Boolean) {}
        override fun onAlternateSelected(text: String, replaceBase: Boolean) {}
        override fun onEnterLongPress() {}
        override fun onUndoClick() {}
        override fun onModeClick() {}
        override fun onStrategyClick() {}
        override fun onSendToggleClick() {}
        override fun onDirectionClick() {}
        override fun onPairsClick() {}
        override fun onCodeClick() {}
        override fun onClipboardClick() {}
        override fun onStopPasteClick() {}
        override fun onCursorMove(steps: Int) {}
        override fun onKeySizesChanged(sizes: KeySizes) {}
    }

    private lateinit var store: ThemeStore
    private lateinit var preview: KeyboardView
    private lateinit var content: LinearLayout
    private lateinit var saveButton: Button
    private lateinit var resetAllButton: Button

    private var saved: KeyboardTheme = KeyboardTheme.DEFAULT
    private var draft: KeyboardTheme = KeyboardTheme.DEFAULT
    private var previewWarning = false
    private val refreshers = ArrayList<() -> Unit>()

    @Suppress("DEPRECATION")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        store = ThemeStore(this)
        saved = store.load()
        draft = saved

        val basePad = dp(12)

        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.layoutDirection = View.LAYOUT_DIRECTION_RTL
        root.setPadding(basePad, basePad, basePad, basePad)
        root.setOnApplyWindowInsetsListener { v, insets ->
            v.setPadding(
                basePad,
                basePad + insets.systemWindowInsetTop,
                basePad,
                basePad + insets.systemWindowInsetBottom
            )
            insets
        }

        preview = KeyboardView(this, previewListener)
        preview.applyTheme(draft)
        preview.show(previewLayout())
        refreshPreviewToolbar()

        root.addView(
            preview,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        val hint = TextView(this)
        hint.text = "معاينة حية، ولا يُحفظ شيء قبل الضغط على «حفظ». " +
            "اضغط مطوّلًا على حرف لمعاينة نافذة البدائل. " +
            "زر التراجع معروض معطّلًا وزر «عادي» محدّدًا لمعاينة حالتيهما."
        hint.textSize = 12f
        hint.setPadding(0, dp(6), 0, dp(6))
        root.addView(hint)

        content = LinearLayout(this)
        content.orientation = LinearLayout.VERTICAL

        val scroll = ScrollView(this)
        scroll.addView(
            content,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        buildContent()

        root.addView(
            scroll,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        )

        root.addView(buildBottomBar())

        setContentView(root)
        updateButtons()
    }

    // ------------------------------------------------------------------
    // المعاينة
    // ------------------------------------------------------------------

    private fun previewLayout(): KeyboardLayout = KeyboardLayout(
        id = "theme_preview",
        rtl = true,
        rows = listOf(
            keysOf("ضصثقفغعهاوي"),
            listOf(
                Key("123", KeyAction.SHOW_SYMBOLS, weight = 1.3f),
                Key("EN", KeyAction.SWITCH_LANGUAGE, weight = 1.3f),
                Key("،"),
                Key("مسافة", KeyAction.SPACE, weight = 4f),
                Key("."),
                Key("⌫", KeyAction.BACKSPACE, weight = 1.3f),
                Key("↵", KeyAction.ENTER, weight = 1.3f)
            )
        )
    )

    private fun refreshPreviewToolbar() {
        preview.setToolbar(
            ToolbarState(
                undoEnabled = false,
                modeLabel = "وضع 0",
                strategyLabel = "عادي",
                sendLabel = "إرسال ✗",
                status = if (previewWarning) "تحذير: مثال" else "معاينة المظهر",
                warning = previewWarning
            )
        )

        preview.setToolButtonState(ToolIds.STRATEGY, true, true)
    }

    private fun setPreviewWarning(on: Boolean) {
        previewWarning = on
        refreshPreviewToolbar()
    }

    private fun onDraftChanged() {
        preview.applyTheme(draft)

        for (refresh in refreshers) {
            refresh()
        }

        updateButtons()
    }

    private fun updateButtons() {
        saveButton.isEnabled = draft != saved
        resetAllButton.isEnabled = draft != KeyboardTheme.DEFAULT
    }

    // ------------------------------------------------------------------
    // تعديل المسودة
    // ------------------------------------------------------------------

    private fun setSlot(slot: ThemeSlot, value: Int) {
        draft = if (value == slot.default) {
            draft.copy(colors = draft.colors - slot)
        } else {
            draft.copy(colors = draft.colors + (slot to value))
        }
    }

    private fun resetSlot(slot: ThemeSlot) {
        draft = draft.copy(colors = draft.colors - slot)
    }

    private fun currentOverride(id: String): ToolButtonOverride =
        draft.toolOverrides[id] ?: ToolButtonOverride()

    private fun updateOverride(
        id: String,
        change: (ToolButtonOverride) -> ToolButtonOverride
    ) {
        val updated = change(currentOverride(id))

        draft = if (updated.isEmpty()) {
            draft.copy(toolOverrides = draft.toolOverrides - id)
        } else {
            draft.copy(toolOverrides = draft.toolOverrides + (id to updated))
        }
    }

    private fun restore(theme: KeyboardTheme) {
        draft = theme
        onDraftChanged()
    }

    // ------------------------------------------------------------------
    // بناء القوائم
    // ------------------------------------------------------------------

    private fun slotGroups(): List<Pair<String, List<ThemeSlot>>> = listOf(
        "اللوحة" to listOf(
            ThemeSlot.KEYBOARD_BG,
            ThemeSlot.KEY_TEXT
        ),
        "نصوص الأزرار" to listOf(
            ThemeSlot.SPACE_KEY_TEXT,
            ThemeSlot.FUNCTION_KEY_TEXT,
            ThemeSlot.PUNCTUATION_KEY_TEXT
        ),
        "الأزرار" to listOf(
            ThemeSlot.LETTER_KEY_BG,
            ThemeSlot.PUNCTUATION_KEY_BG,
            ThemeSlot.SPACE_KEY_BG,
            ThemeSlot.FUNCTION_KEY_BG,
            ThemeSlot.BACKSPACE_KEY_BG,
            ThemeSlot.ENTER_KEY_BG,
            ThemeSlot.BACKSPACE_ICON,
            ThemeSlot.ENTER_ICON
        ),
        "الشريط العلوي وسطر الحالة" to listOf(
            ThemeSlot.STATUS_TEXT,
            ThemeSlot.WARNING_TEXT
        ),
        "نافذة الضغط المطوّل" to listOf(
            ThemeSlot.POPUP_BG,
            ThemeSlot.POPUP_TEXT,
            ThemeSlot.POPUP_HIGHLIGHT
        )
    )

    private fun slotTitle(slot: ThemeSlot): String = when (slot) {
        ThemeSlot.KEYBOARD_BG -> "خلفية لوحة المفاتيح"
        ThemeSlot.KEY_TEXT -> "لون الحروف"
        ThemeSlot.LETTER_KEY_BG -> "خلفية أزرار الحروف"
        ThemeSlot.PUNCTUATION_KEY_BG -> "خلفية أزرار الترقيم والرموز"
        ThemeSlot.SPACE_KEY_BG -> "خلفية زر المسافة"
        ThemeSlot.FUNCTION_KEY_BG -> "خلفية أزرار الوظائف (123، اللغة...)"
        ThemeSlot.BACKSPACE_KEY_BG -> "خلفية زر الحذف"
        ThemeSlot.ENTER_KEY_BG -> "خلفية زر الإدخال"
        ThemeSlot.BACKSPACE_ICON -> "لون أيقونة الحذف"
        ThemeSlot.ENTER_ICON -> "لون أيقونة الإدخال"
        ThemeSlot.SPACE_KEY_TEXT -> "لون نص زر المسافة"
        ThemeSlot.FUNCTION_KEY_TEXT -> "لون نص أزرار الوظائف (123، EN...)"
        ThemeSlot.PUNCTUATION_KEY_TEXT -> "لون نص أزرار الترقيم والرموز"
        ThemeSlot.STATUS_TEXT -> "لون نص سطر الحالة"
        ThemeSlot.WARNING_TEXT -> "لون نص التحذير"
        ThemeSlot.POPUP_BG -> "خلفية نافذة الضغط المطوّل"
        ThemeSlot.POPUP_TEXT -> "لون نص نافذة الضغط المطوّل"
        ThemeSlot.POPUP_HIGHLIGHT -> "لون إبراز الخيار المحدد"
    }

    private fun toolTitle(id: String): String = when (id) {
        ToolIds.UNDO -> "زر التراجع"
        ToolIds.MODE -> "زر الوضع"
        ToolIds.STRATEGY -> "زر النمط"
        ToolIds.SEND -> "زر الإرسال"
        ToolIds.TOOLS -> "زر فتح شريط الأدوات"
        ToolIds.DIRECTION -> "زر اتجاه الألعاب"
        ToolIds.PAIRS -> "زر الأقواس"
        ToolIds.CODE -> "زر وضع المبرمج"
        ToolIds.CLIPBOARD -> "زر الحافظة"
        ToolIds.RESIZE -> "زر الحجم"
        else -> id
    }

    private fun slotField(slot: ThemeSlot): ColorField = ColorField(
        title = slotTitle(slot),
        current = { draft.color(slot) },
        change = { v -> setSlot(slot, v) },
        custom = { draft.colors.containsKey(slot) },
        reset = { resetSlot(slot) },
        showsWarning = slot == ThemeSlot.WARNING_TEXT
    )

    private fun baseColorField(a: ColorAttr): ColorField {
        val default = a.read(ToolButtonStyle())

        return ColorField(
            title = a.title,
            current = { a.read(draft.toolBase) },
            change = { v ->
                draft = draft.copy(toolBase = a.write(draft.toolBase, v))
            },
            custom = { a.read(draft.toolBase) != default },
            reset = {
                draft = draft.copy(toolBase = a.write(draft.toolBase, default))
            }
        )
    }

    private fun baseNumField(a: NumAttr): NumField {
        val default = a.read(ToolButtonStyle())

        return NumField(
            title = a.title,
            min = a.min,
            max = a.max,
            step = a.step,
            decimals = a.decimals,
            unit = a.unit,
            current = { a.read(draft.toolBase) },
            change = { v ->
                draft = draft.copy(toolBase = a.write(draft.toolBase, v))
            },
            custom = { a.read(draft.toolBase) != default },
            reset = {
                draft = draft.copy(toolBase = a.write(draft.toolBase, default))
            }
        )
    }

    private fun overrideColorField(id: String, a: ColorAttr): ColorField =
        ColorField(
            title = a.title,
            current = {
                a.readOverride(currentOverride(id)) ?: a.read(draft.toolBase)
            },
            change = { v ->
                updateOverride(id) { a.writeOverride(it, v) }
            },
            custom = { a.readOverride(currentOverride(id)) != null },
            reset = {
                updateOverride(id) { a.writeOverride(it, null) }
            }
        )

    private fun overrideNumField(id: String, a: NumAttr): NumField =
        NumField(
            title = a.title,
            min = a.min,
            max = a.max,
            step = a.step,
            decimals = a.decimals,
            unit = a.unit,
            current = {
                a.readOverride(currentOverride(id)) ?: a.read(draft.toolBase)
            },
            change = { v ->
                updateOverride(id) { a.writeOverride(it, v) }
            },
            custom = { a.readOverride(currentOverride(id)) != null },
            reset = {
                updateOverride(id) { a.writeOverride(it, null) }
            }
        )

    private fun buildContent() {
        val listed = HashSet<ThemeSlot>()

        for ((header, slots) in slotGroups()) {
            addHeader(content, header)

            for (slot in slots) {
                listed.add(slot)
                addColorRow(content, slotField(slot))
            }
        }

        // أي موضع جديد يُضاف إلى ThemeSlot مستقبلًا يظهر هنا تلقائيًا.
        val rest = ThemeSlot.values().filter { it !in listed }

        if (rest.isNotEmpty()) {
            addHeader(content, "عناصر أخرى")

            for (slot in rest) {
                addColorRow(content, slotField(slot))
            }
        }

        addHeader(content, "أزرار الأدوات: التنسيق العام")

        for (a in colorAttrs) {
            addColorRow(content, baseColorField(a))
        }

        for (a in numAttrs) {
            addNumRow(content, baseNumField(a))
        }

        addHeader(content, "تخصيص كل زر على حدة")

        for (id in ToolIds.ALL) {
            addToolSection(id)
        }
    }

    private fun addToolSection(id: String) {
        val header = TextView(this)
        header.text = "◂  " + toolTitle(id)
        header.textSize = 15f
        header.setPadding(dp(8), dp(12), dp(8), dp(12))
        header.isClickable = true

        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.visibility = View.GONE

        for (a in colorAttrs) {
            addColorRow(box, overrideColorField(id, a))
        }

        for (a in numAttrs) {
            addNumRow(box, overrideNumField(id, a))
        }

        header.setOnClickListener {
            val open = box.visibility == View.GONE
            box.visibility = if (open) View.VISIBLE else View.GONE
            header.text = (if (open) "▾  " else "◂  ") + toolTitle(id)
        }

        content.addView(header)
        content.addView(box)
    }

    private fun buildBottomBar(): LinearLayout {
        val bar = LinearLayout(this)
        bar.orientation = LinearLayout.HORIZONTAL

        saveButton = Button(this)
        saveButton.text = "حفظ"
        saveButton.setOnClickListener {
            saveDraft()
        }

        resetAllButton = Button(this)
        resetAllButton.text = "استعادة الكل"
        resetAllButton.setOnClickListener {
            confirmResetAll()
        }

        bar.addView(
            saveButton,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        bar.addView(
            resetAllButton,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )

        return bar
    }

    // ------------------------------------------------------------------
    // الصفوف
    // ------------------------------------------------------------------

    private fun addHeader(parent: LinearLayout, text: String) {
        val view = TextView(this)
        view.text = text
        view.textSize = 14f
        view.setTypeface(view.typeface, android.graphics.Typeface.BOLD)
        view.setPadding(dp(8), dp(18), dp(8), dp(4))
        parent.addView(view)
    }

    private fun newRow(): LinearLayout {
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.setPadding(dp(8), dp(10), dp(8), dp(10))
        row.isClickable = true
        return row
    }

    private fun resetView(): TextView {
        val view = TextView(this)
        view.text = "استعادة"
        view.textSize = 12f
        view.setTextColor(0xFF1E88E5.toInt())
        view.setPadding(dp(10), dp(6), dp(10), dp(6))
        view.isClickable = true
        return view
    }

    private fun swatchDrawable(color: Int): GradientDrawable {
        val shape = GradientDrawable()
        shape.setColor(color)
        shape.cornerRadius = dp(6).toFloat()
        shape.setStroke(dp(1), 0x66888888)
        return shape
    }

    private fun hexOf(color: Int): String =
        String.format(Locale.US, "#%06X", color and 0xFFFFFF)

    private fun addColorRow(parent: LinearLayout, field: ColorField) {
        val row = newRow()

        val swatch = View(this)
        val title = TextView(this)
        val value = TextView(this)
        val reset = resetView()

        title.text = field.title
        title.textSize = 14f
        value.textSize = 12f
        value.layoutDirection = View.LAYOUT_DIRECTION_LTR

        val params = LinearLayout.LayoutParams(dp(28), dp(28))
        params.setMargins(0, 0, 0, 0)

        row.addView(swatch, params)

        val titleParams = LinearLayout.LayoutParams(
            0,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            1f
        )
        titleParams.setMargins(dp(10), 0, dp(10), 0)

        row.addView(title, titleParams)
        row.addView(value)
        row.addView(reset)

        val refresh: () -> Unit = {
            val color = field.current()
            swatch.background = swatchDrawable(color)
            value.text = hexOf(color)
            reset.visibility = if (field.custom()) View.VISIBLE else View.INVISIBLE
        }

        refresh()
        refreshers.add(refresh)

        row.setOnClickListener {
            showColorDialog(field)
        }

        reset.setOnClickListener {
            field.reset()
            onDraftChanged()
        }

        parent.addView(row)
    }

    private fun formatNumber(value: Float, decimals: Int, unit: String): String =
        String.format(Locale.US, "%." + decimals + "f", value) + unit

    private fun addNumRow(parent: LinearLayout, field: NumField) {
        val row = newRow()

        val spacer = View(this)
        spacer.visibility = View.INVISIBLE

        val title = TextView(this)
        val value = TextView(this)
        val reset = resetView()

        title.text = field.title
        title.textSize = 14f
        value.textSize = 12f
        value.layoutDirection = View.LAYOUT_DIRECTION_LTR

        row.addView(spacer, LinearLayout.LayoutParams(dp(28), dp(28)))

        val titleParams = LinearLayout.LayoutParams(
            0,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            1f
        )
        titleParams.setMargins(dp(10), 0, dp(10), 0)

        row.addView(title, titleParams)
        row.addView(value)
        row.addView(reset)

        val refresh: () -> Unit = {
            value.text = formatNumber(field.current(), field.decimals, field.unit)
            reset.visibility = if (field.custom()) View.VISIBLE else View.INVISIBLE
        }

        refresh()
        refreshers.add(refresh)

        row.setOnClickListener {
            showNumberDialog(field)
        }

        reset.setOnClickListener {
            field.reset()
            onDraftChanged()
        }

        parent.addView(row)
    }

    // ------------------------------------------------------------------
    // نوافذ التعديل (تعدّل المسودة فقط، والإلغاء يعيدها كما كانت)
    // ------------------------------------------------------------------

    private fun showColorDialog(field: ColorField) {
        val before = draft
        var updating = false

        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.layoutDirection = View.LAYOUT_DIRECTION_LTR
        box.setPadding(dp(16), dp(8), dp(16), dp(8))

        val swatch = View(this)
        val hex = EditText(this)
        val bars = ArrayList<SeekBar>()

        hex.inputType =
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
        hex.filters = arrayOf<InputFilter>(InputFilter.LengthFilter(6))
        hex.hint = "RRGGBB"
        hex.isSingleLine = true

        fun sync(color: Int) {
            updating = true

            bars[0].progress = Color.red(color)
            bars[1].progress = Color.green(color)
            bars[2].progress = Color.blue(color)

            val text = String.format(Locale.US, "%06X", color and 0xFFFFFF)

            if (hex.text.toString() != text) {
                hex.setText(text)
            }

            swatch.background = swatchDrawable(color)
            updating = false
        }

        fun applyColor(color: Int) {
            field.change(color or 0xFF000000.toInt())
            onDraftChanged()
        }

        val top = LinearLayout(this)
        top.orientation = LinearLayout.HORIZONTAL
        top.gravity = Gravity.CENTER_VERTICAL

        top.addView(swatch, LinearLayout.LayoutParams(dp(44), dp(44)))

        val hexParams = LinearLayout.LayoutParams(
            0,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            1f
        )
        hexParams.setMargins(dp(12), 0, 0, 0)

        top.addView(hex, hexParams)
        box.addView(top)

        val names = listOf("R", "G", "B")

        for (i in 0..2) {
            val line = LinearLayout(this)
            line.orientation = LinearLayout.HORIZONTAL
            line.gravity = Gravity.CENTER_VERTICAL

            val label = TextView(this)
            label.text = names[i]

            val bar = SeekBar(this)
            bar.max = 255

            bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(
                    seekBar: SeekBar?,
                    progress: Int,
                    fromUser: Boolean
                ) {
                    if (updating || !fromUser) {
                        return
                    }

                    val color = Color.rgb(
                        bars[0].progress,
                        bars[1].progress,
                        bars[2].progress
                    )

                    applyColor(color)
                    sync(color)
                }

                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {}
            })

            bars.add(bar)

            line.addView(label, LinearLayout.LayoutParams(dp(22), ViewGroup.LayoutParams.WRAP_CONTENT))
            line.addView(
                bar,
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            )

            box.addView(line)
        }

        hex.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}

            override fun afterTextChanged(s: Editable?) {
                if (updating) {
                    return
                }

                val text = s?.toString().orEmpty()

                if (text.length == 6) {
                    val parsed = text.toIntOrNull(16)

                    if (parsed != null) {
                        val color = parsed or 0xFF000000.toInt()
                        applyColor(color)
                        sync(color)
                    }
                }
            }
        })

        val palette = intArrayOf(
            0xFF000000.toInt(), 0xFF1E1E1E.toInt(), 0xFF3A3A3A.toInt(),
            0xFF505050.toInt(), 0xFF9E9E9E.toInt(), 0xFFFFFFFF.toInt(),
            0xFFE53935.toInt(), 0xFFFB8C00.toInt(), 0xFFFDD835.toInt(),
            0xFF43A047.toInt(), 0xFF00897B.toInt(), 0xFF1E88E5.toInt(),
            0xFF5E35B1.toInt(), 0xFFD81B60.toInt(), 0xFF6D4C41.toInt()
        )

        val strip = LinearLayout(this)
        strip.orientation = LinearLayout.HORIZONTAL

        for (color in palette) {
            val dot = View(this)
            dot.background = swatchDrawable(color)
            dot.setOnClickListener {
                applyColor(color)
                sync(color)
            }

            val p = LinearLayout.LayoutParams(dp(32), dp(32))
            p.setMargins(dp(3), dp(8), dp(3), dp(4))
            strip.addView(dot, p)
        }

        val scroller = HorizontalScrollView(this)
        scroller.addView(strip)
        box.addView(scroller)

        val dialog = AlertDialog.Builder(this)
            .setTitle(field.title)
            .setView(box)
            .setPositiveButton("تم", null)
            .setNegativeButton("إلغاء") { _, _ -> restore(before) }
            .create()

        dialog.setOnCancelListener { restore(before) }
        dialog.setOnDismissListener { setPreviewWarning(false) }

        setPreviewWarning(field.showsWarning)
        sync(field.current())

        dialog.show()

        dialog.window?.let {
            it.setGravity(Gravity.BOTTOM)
            it.setDimAmount(0.1f)
        }
    }

    private fun roundTo(value: Float, decimals: Int): Float {
        val factor = Math.pow(10.0, decimals.toDouble())
        return (Math.round(value * factor) / factor).toFloat()
    }

    private fun showNumberDialog(field: NumField) {
        val before = draft

        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.layoutDirection = View.LAYOUT_DIRECTION_LTR
        box.setPadding(dp(16), dp(8), dp(16), dp(8))

        val valueView = TextView(this)
        valueView.textSize = 18f
        valueView.gravity = Gravity.CENTER

        val bar = SeekBar(this)
        val steps = ((field.max - field.min) / field.step).roundToInt()
        bar.max = steps

        bar.progress = ((field.current() - field.min) / field.step)
            .roundToInt()
            .coerceIn(0, steps)

        valueView.text = formatNumber(field.current(), field.decimals, field.unit)

        bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(
                seekBar: SeekBar?,
                progress: Int,
                fromUser: Boolean
            ) {
                if (!fromUser) {
                    return
                }

                val value = roundTo(field.min + progress * field.step, field.decimals)

                field.change(value)
                onDraftChanged()

                valueView.text = formatNumber(value, field.decimals, field.unit)
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        box.addView(valueView)
        box.addView(bar)

        val dialog = AlertDialog.Builder(this)
            .setTitle(field.title)
            .setView(box)
            .setPositiveButton("تم", null)
            .setNegativeButton("إلغاء") { _, _ -> restore(before) }
            .create()

        dialog.setOnCancelListener { restore(before) }

        dialog.show()

        dialog.window?.let {
            it.setGravity(Gravity.BOTTOM)
            it.setDimAmount(0.1f)
        }
    }

    // ------------------------------------------------------------------
    // الحفظ والاستعادة والخروج
    // ------------------------------------------------------------------

    private fun saveDraft() {
        store.save(draft)
        saved = draft
        updateButtons()

        Toast.makeText(
            this,
            "تم الحفظ. تظهر التغييرات عند فتح لوحة المفاتيح من جديد.",
            Toast.LENGTH_LONG
        ).show()
    }

    private fun confirmResetAll() {
        AlertDialog.Builder(this)
            .setTitle("استعادة كل الألوان والتنسيقات؟")
            .setMessage(
                "ستعود كل العناصر إلى مظهر stable-2 في المعاينة، " +
                    "ولا يُحفظ ذلك إلا بزر «حفظ»."
            )
            .setPositiveButton("استعادة") { _, _ ->
                restore(KeyboardTheme.DEFAULT)
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (draft == saved) {
            super.onBackPressed()
            return
        }

        AlertDialog.Builder(this)
            .setTitle("تغييرات غير محفوظة")
            .setMessage("هل تريد حفظ التغييرات قبل الخروج؟")
            .setPositiveButton("حفظ") { _, _ ->
                saveDraft()
                finish()
            }
            .setNeutralButton("تجاهل") { _, _ -> finish() }
            .setNegativeButton("متابعة التعديل", null)
            .show()
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()
}
