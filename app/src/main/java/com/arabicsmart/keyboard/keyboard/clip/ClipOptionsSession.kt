package com.arabicsmart.keyboard.clip

/**
 * Tracks the active clipboard-options window and the generation that owns it.
 *
 * UI-thread confined: callers must use it from the same thread that owns the panel.
 */
class ClipOptionsSession {

    private var generation = 0L
    private var activeClipId: Long? = null
    private var activeToken: Long? = null

    /** Opens a new generation, invalidating any previously active options window. */
    fun open(clipId: Long): Long {
        activeClipId = null
        activeToken = null

        val token = nextGeneration()
        activeClipId = clipId
        activeToken = token
        return token
    }

    /** Invalidates the active token. Repeated closes do not consume generations. */
    fun close() {
        if (activeToken == null) return

        activeClipId = null
        activeToken = null
        if (generation < Long.MAX_VALUE) {
            generation += 1L
        }
    }

    fun tokenFor(clipId: Long): Long? =
        if (activeClipId == clipId) activeToken else null

    fun isCurrent(clipId: Long, token: Long): Boolean =
        activeClipId == clipId && activeToken == token

    private fun nextGeneration(): Long {
        check(generation < Long.MAX_VALUE) {
            "Clip options session generation exhausted"
        }
        generation += 1L
        return generation
    }
}
