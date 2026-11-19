package com.arabicsmart.keyboard.ime

import android.text.InputType

/**
 * واجهة التحرير التي تحتاجها الأقواس التلقائية: InputConnection في الإنتاج
 * ومحرر وهمي في الاختبارات. لا توجد فيها أي دالة لقراءة النص المحيط بالمؤشر.
 */
interface PairEditor {
    /** النص المحدد حاليًا، أو null إن تعذر الحصول عليه. */
    fun selectedText(): CharSequence?

    fun commit(text: String, newCursorPosition: Int): Boolean

    fun deleteSurrounding(before: Int, after: Int): Boolean

    fun setSelection(start: Int, end: Int): Boolean

    fun batch(block: () -> Unit)
}

enum class ReplaceDecision {
    /** الحرف الأصلي ليس زوجًا أنشأته اللوحة: استبدال عادي. */
    NORMAL,

    /** حُذف الزوج الذي أنشأه الحرف الأصلي، ويمكن إدراج البديل. */
    PAIR_REMOVED,

    /** الحرف الأصلي أنشأ زوجًا لم يعد مؤكدًا: تُلغى العملية ويبقى النص كما هو. */
    CANCEL
}

/**
 * الإكمال التلقائي للأقواس وعلامات الاقتباس الثنائية.
 *
 * - لا تقرأ هذه الفئة النص المحيط بالمؤشر أبدًا. تعتمد فقط على مواضع المؤشر
 *   المطلقة التي تبلغ بها onUpdateSelection، وعلى ما تدرجه اللوحة نفسها.
 * - تتتبع الأزواج التي أنشأتها اللوحة (فتح وإغلاق بمواضعها)، وتميز بين
 *   تحديثات المؤشر المتوقعة الناتجة عن عمليات اللوحة وبين حركة المستخدم.
 * - عند فقدان اليقين تعود إلى السلوك العادي، ولا تخمّن.
 * - إن لم تصل تحديثات المؤشر خلال [CONFIRM_MS] بعد عملية، تعطّل نفسها لبقية الجلسة.
 */
class AutoPairing(
    private val editor: PairEditor,
    private val clock: () -> Long
) {

    private class Tracked(
        val closer: Char,
        val openerIdx: Int,
        var closerIdx: Int,
        var touched: Boolean = false
    )

    private class Expect(val cursor: Int, val at: Long)

    private var enabled = false
    private var disabledForSession = false

    /** في وضع المبرمج فقط تُزاوَج الفاصلة العليا \u0027 أيضًا. */
    private var codeMode = false

    private var selStart = UNKNOWN
    private var selEnd = UNKNOWN

    private val pairs = ArrayList<Tracked>()
    private val expected = ArrayList<Expect>()

    /** موضع المؤشر قبل حذف عادي ننتظر تحديثه، أو UNKNOWN. */
    private var deleteFrom = UNKNOWN

    /** هل كانت آخر عملية للوحة إنشاء زوج (لمعالجة البدائل المنبثقة)؟ */
    private var lastWasCreate = false

    // ------------------------------------------------------------------
    // الجلسة
    // ------------------------------------------------------------------

    /** تبدأ جلسة إدخال جديدة: تمسح كل حالة سابقة. */
    fun startSession(eligible: Boolean, initialStart: Int, initialEnd: Int) {
        enabled = eligible
        disabledForSession = false
        clearTracking()
        selStart = initialStart
        selEnd = initialEnd
    }

    /** تغيير أهلية الحقل أثناء الجلسة (مثل تبديل الميزة لتطبيق). */
    fun setEligible(eligible: Boolean) {
        enabled = eligible

        if (!eligible) {
            clearTracking()
        }
    }

    fun setCodeMode(on: Boolean) {
        codeMode = on
    }

    /** هل الميزة فعالة الآن؟ */
    fun isActive(): Boolean = enabled && !disabledForSession

    /** تُستدعى عند أي عملية للوحة تغيّر النص ولا نتتبعها (إدخال، تراجع، إصلاح...). */
    fun invalidate() {
        clearTracking()
        selStart = UNKNOWN
        selEnd = UNKNOWN
    }

    private fun clearTracking() {
        pairs.clear()
        expected.clear()
        deleteFrom = UNKNOWN
        lastWasCreate = false
    }

    private fun known(): Boolean = selStart >= 0 && selEnd >= 0

    // ------------------------------------------------------------------
    // تحديثات المؤشر من النظام
    // ------------------------------------------------------------------

    fun onSelectionUpdate(newStart: Int, newEnd: Int) {
        selStart = newStart
        selEnd = newEnd

        if (!isActive()) {
            return
        }

        if (expected.isNotEmpty()) {
            val index = expected.indexOfFirst { it.cursor == newStart }

            if (newStart == newEnd && index >= 0) {
                // تحديث ناتج عن عمليات اللوحة نفسها: لا يُبطل الأزواج.
                for (i in 0..index) {
                    expected.removeAt(0)
                }

                return
            }

            // تحديث لا تفسره عمليات اللوحة: حركة من المستخدم أو التطبيق.
            clearTracking()
            return
        }

        if (deleteFrom >= 0) {
            val delta = deleteFrom - newStart
            deleteFrom = UNKNOWN

            if (newStart == newEnd && delta in 1..MAX_DELETE) {
                applyDelete(newStart, delta)
            } else {
                pairs.clear()
            }

            return
        }

        pairs.removeAll {
            newStart != newEnd || newStart <= it.openerIdx || newStart > it.closerIdx
        }
    }

    private fun applyDelete(newStart: Int, delta: Int) {
        val iterator = pairs.iterator()

        while (iterator.hasNext()) {
            val p = iterator.next()

            if (newStart <= p.openerIdx) {
                iterator.remove()
            } else {
                p.closerIdx -= delta
                p.touched = true
            }
        }
    }

    // ------------------------------------------------------------------
    // الكتابة
    // ------------------------------------------------------------------

    /**
     * يعالج إدراج نص من مفتاح حرفي أو المسافة أو بديل منبثق.
     * يعيد false إذا كانت الميزة غير فعالة، فينفذ المستدعي الإدراج العادي.
     * وإذا أعاد true فقد نفّذ بنفسه كل ما يلزم.
     */
    fun onChar(output: String): Boolean {
        if (!isActive()) {
            return false
        }

        checkWatchdog()

        if (!isActive()) {
            return false
        }

        if (output.length == 1) {
            val c = output[0]

            if (trySkip(c)) {
                return true
            }

            val closer = OPENERS[c] ?: if (codeMode && c == '\'') '\'' else null

            if (closer != null) {
                insertOpener(c, closer)
                return true
            }
        }

        plainInsert(output)
        return true
    }

    private fun trySkip(c: Char): Boolean {
        if (expected.isNotEmpty() || !known() || selStart != selEnd) {
            return false
        }

        val cursor = selStart
        if (pairs.none { it.closerIdx == cursor && it.closer == c }) {
            return false
        }

        val target = cursor + 1

        if (!editor.setSelection(target, target)) {
            return false
        }

        pairs.removeAll { target > it.closerIdx || target <= it.openerIdx }
        moveCursorTo(target)
        lastWasCreate = false
        deleteFrom = UNKNOWN

        return true
    }

    private fun insertOpener(c: Char, closer: Char) {
        if (!known()) {
            // لا موضع معروفًا للمؤشر: لا نُنشئ زوجًا لا يمكن تتبعه.
            val selected = editor.selectedText()

            if (selected != null && selected.isNotEmpty()) {
                wrap(c, closer, selected)
            } else {
                plainInsert(c.toString())
            }

            return
        }

        if (selStart != selEnd) {
            val selected = editor.selectedText()

            if (selected == null || selected.isEmpty()) {
                // تعذر الحصول على التحديد: لا نستبدله ولا نفقده.
                return
            }

            wrap(c, closer, selected)
            return
        }

        if (expected.isNotEmpty()) {
            // تحديثات المؤشر السابقة لم تصل بعد: لا يقين بالموضع، فلا نضع
            // المؤشر بالتخمين ونُدرج رمز الفتح وحده.
            plainInsert(c.toString())
            return
        }

        val position = selStart
        var ok = false

        // لا نعتمد على موضع المؤشر المرتبط بـ commitText (بعض الحقول، ومنها
        // تيليجرام، تتجاهل القيمة 0 وتضع المؤشر بعد الزوج). نُدرج الزوج كاملًا
        // ثم نضع المؤشر بين الرمزين بموضع مطلق معروف.
        editor.batch {
            ok = editor.commit(c.toString() + closer.toString(), 1)

            if (ok) {
                ok = editor.setSelection(position + 1, position + 1)
            }
        }

        if (!ok) {
            invalidate()
            return
        }

        pairs.removeAll { position <= it.openerIdx || position > it.closerIdx }

        for (p in pairs) {
            p.closerIdx += 2
            p.touched = true
        }

        pairs.add(Tracked(closer, position, position + 1))

        // قد يصل التحديث مرة واحدة (بعد الدفعة) أو مرتين: بعد الإدراج (خلف الزوج)
        // ثم بعد وضع المؤشر بين الرمزين. كلاهما متوقع.
        expected.add(Expect(position + 2, clock()))
        moveCursorTo(position + 1)
        lastWasCreate = true
        deleteFrom = UNKNOWN
    }

    /** يحيط النص المحدد بالرمزين. النص يبقى في متغير محلي فقط. */
    private fun wrap(c: Char, closer: Char, selected: CharSequence) {
        val text = StringBuilder()
            .append(c)
            .append(selected)
            .append(closer)
            .toString()

        val start = if (known()) minOf(selStart, selEnd) else UNKNOWN

        if (!editor.commit(text, 1)) {
            invalidate()
            return
        }

        pairs.clear()
        expected.clear()
        deleteFrom = UNKNOWN
        lastWasCreate = false

        if (start >= 0) {
            moveCursorTo(start + text.length)
        } else {
            selStart = UNKNOWN
            selEnd = UNKNOWN
        }
    }

    private fun plainInsert(text: String) {
        if (!editor.commit(text, 1)) {
            invalidate()
            return
        }

        afterInsert(text.length)
    }

    private fun afterInsert(length: Int) {
        deleteFrom = UNKNOWN
        lastWasCreate = false

        if (!known() || selStart != selEnd) {
            pairs.clear()
            expected.clear()
            selStart = UNKNOWN
            selEnd = UNKNOWN
            return
        }

        val cursor = selStart

        pairs.removeAll { cursor <= it.openerIdx || cursor > it.closerIdx }

        for (p in pairs) {
            p.closerIdx += length
            p.touched = true
        }

        moveCursorTo(cursor + length)
    }

    /** تحدّث نموذج المؤشر بعد عملية للوحة وتنتظر تحديث النظام المطابق. */
    private fun moveCursorTo(position: Int) {
        selStart = position
        selEnd = position
        expected.add(Expect(position, clock()))
    }

    // ------------------------------------------------------------------
    // الحذف
    // ------------------------------------------------------------------

    /**
     * ضغطة الحذف الأولى. يعيد true إذا حذف زوجًا فارغًا أنشأته اللوحة للتو،
     * وإلا يعيد false فينفذ المستدعي الحذف العادي.
     */
    fun onBackspace(): Boolean {
        if (!isActive()) {
            return false
        }

        checkWatchdog()

        if (!isActive()) {
            return false
        }

        if (removeFreshEmptyPair()) {
            return true
        }

        lastWasCreate = false

        if (known() && selStart == selEnd && selStart > 0) {
            // الحذف العادي يغيّر النص بمقدار لا نعرفه؛ ننتظر تحديث النظام.
            deleteFrom = selStart
            selStart = UNKNOWN
            selEnd = UNKNOWN
        } else {
            pairs.clear()
            deleteFrom = UNKNOWN
        }

        return false
    }

    private fun removeFreshEmptyPair(): Boolean {
        if (expected.isNotEmpty() || !known() || selStart != selEnd) {
            return false
        }

        val pair = pairs.lastOrNull() ?: return false

        val fresh = !pair.touched &&
            selStart == pair.closerIdx &&
            pair.closerIdx == pair.openerIdx + 1

        if (!fresh || !editor.deleteSurrounding(1, 1)) {
            return false
        }

        pairs.remove(pair)

        for (p in pairs) {
            p.closerIdx -= 2
            p.touched = true
        }

        moveCursorTo(selStart - 1)
        lastWasCreate = false
        deleteFrom = UNKNOWN

        return true
    }

    // ------------------------------------------------------------------
    // البدائل المنبثقة
    // ------------------------------------------------------------------

    /**
     * يُستدعى قبل استبدال الحرف الأصلي ببديل منبثق.
     * إن كان الحرف الأصلي أنشأ زوجًا للتو يُحذف الزوج كله بشرط صلاحيته،
     * وإن لم يعد مؤكدًا تُلغى العملية فلا يبقى إغلاق شارد ولا يضيع شيء.
     */
    fun beforeReplaceBase(): ReplaceDecision {
        if (!isActive()) {
            return ReplaceDecision.NORMAL
        }

        checkWatchdog()

        if (!isActive() || !lastWasCreate) {
            return ReplaceDecision.NORMAL
        }

        return if (removeFreshEmptyPair()) {
            ReplaceDecision.PAIR_REMOVED
        } else {
            ReplaceDecision.CANCEL
        }
    }

    /**
     * يُبلَّغ بعد استبدال عادي نفّذه المستدعي بنفسه (حذف [deleted] ثم إدراج [inserted]).
     */
    fun noteReplaced(deleted: Int, inserted: Int) {
        if (!isActive()) {
            return
        }

        deleteFrom = UNKNOWN
        lastWasCreate = false

        if (!known() || selStart != selEnd || selStart < deleted) {
            pairs.clear()
            expected.clear()
            selStart = UNKNOWN
            selEnd = UNKNOWN
            return
        }

        val cursor = selStart
        val low = cursor - deleted

        pairs.removeAll { low <= it.openerIdx || cursor > it.closerIdx }

        for (p in pairs) {
            p.closerIdx += inserted - deleted
            p.touched = true
        }

        if (low != cursor) {
            expected.add(Expect(low, clock()))
        }

        moveCursorTo(low + inserted)
    }

    // ------------------------------------------------------------------
    // الحماية الذاتية
    // ------------------------------------------------------------------

    /** إن لم يصل تأكيد المؤشر في المهلة، فالتطبيق لا يبلّغ به: نعطل الميزة. */
    private fun checkWatchdog() {
        if (expected.isNotEmpty() && clock() - expected[0].at > CONFIRM_MS) {
            disabledForSession = true
            clearTracking()
        }
    }

    companion object {
        private const val UNKNOWN = -1
        private const val MAX_DELETE = 24

        const val CONFIRM_MS = 1500L

        /** رموز الفتح وما يقابلها. الفاصلة العليا ' ليست هنا عمدًا. */
        val OPENERS: Map<Char, Char> = mapOf(
            '(' to ')',
            '[' to ']',
            '{' to '}',
            '"' to '"',
            '`' to '`',
            '\u00AB' to '\u00BB',
            '\u201C' to '\u201D'
        )

        /** هل هذا الحقل مؤهل؟ يستثني كلمات المرور والأرقام والهاتف والبريد والروابط. */
        fun eligibleField(inputType: Int, isPassword: Boolean = false): Boolean {
            if (isPassword) {
                return false
            }

            val cls = inputType and InputType.TYPE_MASK_CLASS

            if (cls != InputType.TYPE_CLASS_TEXT) {
                return false
            }

            val variation = inputType and InputType.TYPE_MASK_VARIATION

            return when (variation) {
                InputType.TYPE_TEXT_VARIATION_PASSWORD,
                InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
                InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
                InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
                InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS,
                InputType.TYPE_TEXT_VARIATION_URI -> false

                else -> true
            }
        }
    }
}
