package com.arabicsmart.keyboard.display

/** مجموعات المحارف: الحرف مع علاماته، والرمز التعبيري المركّب، وأزواج الأعلام. */
object GraphemeClusters {
    private const val ZWJ = 0x200D

    fun split(text: String): List<String> {
        val out = ArrayList<String>()
        val current = StringBuilder()
        var glue = false
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            val attaches = glue || isExtender(cp) || completesFlag(current, cp)
            if (!attaches && current.isNotEmpty()) {
                out.add(current.toString())
                current.setLength(0)
            }
            current.appendCodePoint(cp)
            glue = cp == ZWJ
            i += Character.charCount(cp)
        }
        if (current.isNotEmpty()) out.add(current.toString())
        return out
    }

    private fun isRegional(cp: Int): Boolean = cp in 0x1F1E6..0x1F1FF

    private fun completesFlag(current: StringBuilder, cp: Int): Boolean {
        if (!isRegional(cp) || current.isEmpty()) return false
        val first = current.codePointAt(0)
        return isRegional(first) && current.codePointCount(0, current.length) == 1
    }

    private fun isExtender(cp: Int): Boolean {
        if (cp == ZWJ || cp in 0xFE00..0xFE0F || cp in 0x1F3FB..0x1F3FF) return true
        val type = Character.getType(cp)
        return type == Character.NON_SPACING_MARK.toInt() ||
            type == Character.ENCLOSING_MARK.toInt() ||
            type == Character.COMBINING_SPACING_MARK.toInt()
    }
}
