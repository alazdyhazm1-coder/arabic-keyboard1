package com.arabicsmart.keyboard.ime

/**
 * Owns the identity of the currently valid clipboard-open request.
 * Tokens carry no clipboard content or authentication material.
 */
class ClipboardAccessRequestGate {
    class Token internal constructor()

    private val lock = Any()
    private var currentToken: Token? = null

    fun begin(): Token = synchronized(lock) {
        Token().also { currentToken = it }
    }

    fun invalidate() {
        synchronized(lock) {
            currentToken = null
        }
    }

    fun isCurrent(token: Token): Boolean = synchronized(lock) {
        currentToken === token
    }
}
