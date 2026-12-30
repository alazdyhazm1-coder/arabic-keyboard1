package com.arabicsmart.keyboard.ime

import android.app.Activity
import android.os.Bundle
import android.view.ViewGroup
import android.widget.FrameLayout

/**
 * تكامل واجهة PIN الفعلية مع ClipManager/Router وSQLite والتشفير.
 * لا يشغّل ArabicImeService ولا يدّعي اختبار دورة حياة InputMethodService.
 */
class PinIntegrationHostActivity : Activity() {
    lateinit var inputRoot: FrameLayout
        private set

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        inputRoot = FrameLayout(this).apply {
            clipChildren = false
            clipToPadding = false
        }
        setContentView(
            inputRoot,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
    }
}
