package com.arabicsmart.keyboard.clip


/** ترتيب المقاطع والتثبيت (منطق نقي). المثبتة أولًا بترتيبها اليدوي، ثم الأحدث فالأقدم. */
object ClipOrdering {

    /** مثبتة: آخر إجراء تنازليًا، ثم pin_pos تصاعديًا (فاصل عند التعادل فقط)، ثم id. */
    /**
     * ختم الترتيب داخل مجموعة المثبتة: ختم تثبيت PIN لا يُحتسب (يُحتسب فقط في اختيار سطر الحداثة)،
     * فيبقى ترتيب المثبتات وفق السياسة القائمة (آخر استخدام ثم pin_pos).
     */
    private fun pinnedGroupStamp(m: ClipMeta): Long = if (m.lastAction == ClipAction.PIN) 0L else m.lastActionAt

    private val pinnedComparator = Comparator<ClipMeta> { a, b ->
        val byAction = pinnedGroupStamp(b).compareTo(pinnedGroupStamp(a))

        if (byAction != 0) {
            byAction
        } else {
            val byPos = a.pinPos.compareTo(b.pinPos)
            if (byPos != 0) byPos else a.id.compareTo(b.id)
        }
    }

    /** غير مثبتة: آخر إجراء تنازليًا، ثم updated_at تنازليًا (سلوك R11 للقديم)، ثم id تنازليًا. */
    private val unpinnedComparator = Comparator<ClipMeta> { a, b ->
        val byAction = b.lastActionAt.compareTo(a.lastActionAt)

        if (byAction != 0) {
            byAction
        } else {
            val byUpdated = b.updatedAt.compareTo(a.updatedAt)
            if (byUpdated != 0) byUpdated else b.id.compareTo(a.id)
        }
    }

    private val comparator = Comparator<ClipMeta> { a, b ->
        when {
            a.pinned != b.pinned -> if (a.pinned) -1 else 1
            a.pinned -> pinnedComparator.compare(a, b)
            else -> unpinnedComparator.compare(a, b)
        }
    }

    /** ترتيب المجموعات فقط: المثبتة ثم غير المثبتة (دون سطر الحداثة). */
    fun sorted(items: List<ClipMeta>): List<ClipMeta> = items.sortedWith(comparator)

    /**
     * معرّف مقطع سطر الحداثة: صاحب أكبر last_action_at بين من لهم إجراء صالح للحداثة ([ClipAction.isRecencyEligible])،
     * مثبتًا كان أو لا؛ null إن لم يوجد. محسوب من الحقول المخزنة فقط (لا مؤشر منفصل).
     */
    fun recentId(items: List<ClipMeta>): Long? =
        items
            .filter { ClipAction.isRecencyEligible(it.lastAction) }
            .maxWithOrNull(compareBy<ClipMeta> { it.lastActionAt }.thenBy { it.id })
            ?.id

    /**
     * ترتيب العرض (8.1 §6.1): سطر الحداثة، ثم بقية المثبتة، ثم بقية غير المثبتة. المقطع في سطر
     * الحداثة يُستثنى من مجموعته فلا يظهر مرتين.
     */
    fun display(items: List<ClipMeta>): List<ClipMeta> {
        val recent = recentId(items) ?: return sorted(items)
        val head = items.first { it.id == recent }

        return listOf(head) + sorted(items.filter { it.id != recent })
    }

    /** ختم إجراء رتيب: max(now, أكبر ختم حالي + 1) فلا يتعادل إجراءان حتى لو رجعت الساعة. */
    fun nextActionStamp(maxActionAt: Long, now: Long): Long = maxOf(now, maxActionAt + 1L)

    /**
     * مواضع التثبيت بعد رفع المقطع المثبّت [id] إلى أول المثبتة (إعادة ترقيم من 0 مع بقاء ترتيب
     * البقية)، أو null إن لم يكن مثبتًا. لا يغيّر حالة التثبيت.
     */
    fun pinnedToFront(items: List<ClipMeta>, id: Long): List<Pair<Long, Int>>? {
        val pinned = sorted(items).filter { it.pinned }
        val target = pinned.firstOrNull { it.id == id } ?: return null
        val ordered = listOf(target) + pinned.filter { it.id != id }

        return ordered.mapIndexed { index, meta -> Pair(meta.id, index) }
    }

    /**
     * تاريخ تحديث يضع المقطع غير المثبّت [id] أول قائمة غير المثبتة: ليس أقل من [now] وأكبر
     * من تاريخ أي مقطع غير مثبت آخر (كي لا يتعادل ترتيبه).
     */
    fun frontUpdatedAt(items: List<ClipMeta>, id: Long, now: Long): Long {
        val newestOther = items
            .filter { !it.pinned && it.id != id }
            .maxOfOrNull { it.updatedAt }

        return if (newestOther == null) now else maxOf(now, newestOther + 1L)
    }

    /** موضع تثبيت جديد: بعد آخر مثبت. */
    fun nextPinPos(items: List<ClipMeta>): Int =
        (items.filter { it.pinned }.maxOfOrNull { it.pinPos } ?: -1) + 1
}
