package com.arabicsmart.keyboard.clip

import java.util.Collections

/** ترتيب المقاطع والتثبيت (منطق نقي). المثبتة أولًا بترتيبها اليدوي، ثم الأحدث فالأقدم. */
object ClipOrdering {

    private val comparator = Comparator<ClipMeta> { a, b ->
        when {
            a.pinned != b.pinned -> if (a.pinned) -1 else 1

            a.pinned -> {
                val c = a.pinPos.compareTo(b.pinPos)
                if (c != 0) c else a.id.compareTo(b.id)
            }

            else -> {
                val c = b.updatedAt.compareTo(a.updatedAt)
                if (c != 0) c else b.id.compareTo(a.id)
            }
        }
    }

    fun sorted(items: List<ClipMeta>): List<ClipMeta> = items.sortedWith(comparator)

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

    /**
     * يحرّك مقطعًا مثبتًا خطوة واحدة للأعلى أو الأسفل.
     * يعيد (المعرّف، الموضع الجديد) لكل المثبتة بعد إعادة ترقيمها من 0،
     * أو null إن لم يكن المقطع مثبتًا أو كان في الطرف.
     */
    fun movePinned(items: List<ClipMeta>, id: Long, up: Boolean): List<Pair<Long, Int>>? {
        val pinned = sorted(items).filter { it.pinned }.toMutableList()
        val index = pinned.indexOfFirst { it.id == id }

        if (index < 0) {
            return null
        }

        val target = if (up) index - 1 else index + 1

        if (target < 0 || target >= pinned.size) {
            return null
        }

        Collections.swap(pinned, index, target)

        return pinned.mapIndexed { i, meta -> meta.id to i }
    }
}
