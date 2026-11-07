package com.arabicsmart.keyboard.ime

import android.inputmethodservice.InputMethodService
import android.view.View
import android.view.inputmethod.EditorInfo
import com.arabicsmart.keyboard.keyboard.ArabicLayout
import com.arabicsmart.keyboard.keyboard.EnglishLayout
import com.arabicsmart.keyboard.keyboard.Key
import com.arabicsmart.keyboard.keyboard.KeyAction
import com.arabicsmart.keyboard.keyboard.KeyboardView
import com.arabicsmart.keyboard.keyboard.SymbolsLayout

class ArabicImeService : InputMethodService(), KeyboardView.Listener {

    private enum class Language { ARABIC, ENGLISH }

    private var keyboardView: KeyboardView? = null
    private lateinit var input: InputConnectionManager
    private var language = Language.ARABIC
    private var shifted = false
    private var symbols = false

    override fun onCreate() {
        super.onCreate()
        input = InputConnectionManager(
            { currentInputConnection },
            { currentInputEditorInfo }
        )
    }

    override fun onCreateInputView(): View {
        val view = KeyboardView(this, this)
        keyboardView = view
        render()
        return view
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        shifted = false
        symbols = false
        render()
    }

    override fun onKey(key: Key) {
        when (key.action) {
            KeyAction.CHAR -> {
                input.commit(key.output)
                if (language == Language.ENGLISH && shifted) {
                    shifted = false
                    renderLater()
                }
            }
            KeyAction.SPACE -> input.commit(" ")
            KeyAction.BACKSPACE -> input.deleteBackward()
            KeyAction.ENTER -> input.enter()
            KeyAction.SHIFT -> {
                shifted = !shifted
                renderLater()
            }
            KeyAction.SWITCH_LANGUAGE -> {
                language =
                    if (language == Language.ARABIC) Language.ENGLISH else Language.ARABIC
                shifted = false
                symbols = false
                renderLater()
            }
            KeyAction.SHOW_SYMBOLS -> {
                symbols = true
                renderLater()
            }
            KeyAction.SHOW_LETTERS -> {
                symbols = false
                renderLater()
            }
        }
    }

    private fun renderLater() {
        keyboardView?.post { render() }
    }

    private fun render() {
        val view = keyboardView ?: return
        val layout = when {
            symbols -> SymbolsLayout.layout(
                if (language == Language.ARABIC) "أب" else "ABC"
            )
            language == Language.ARABIC -> ArabicLayout.layout
            shifted -> EnglishLayout.upper
            else -> EnglishLayout.lower
        }
        view.show(layout)
    }
}
