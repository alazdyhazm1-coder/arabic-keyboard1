package com.arabicsmart.keyboard.settings

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

class SettingsActivity : Activity() {

    private lateinit var statusView: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.gravity = Gravity.CENTER
        val pad = (24 * resources.displayMetrics.density).toInt()
        root.setPadding(pad, pad, pad, pad)

        statusView = TextView(this)
        statusView.textSize = 16f
        statusView.gravity = Gravity.CENTER
        root.addView(statusView)

        val enable = Button(this)
        enable.text = "1) فتح إعدادات تفعيل اللوحة"
        enable.setOnClickListener {
            startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
        }
        root.addView(enable)

        val pick = Button(this)
        pick.text = "2) اختيار اللوحة"
        pick.setOnClickListener {
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            imm.showInputMethodPicker()
        }
        root.addView(pick)

        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
    }

    private fun refreshStatus() {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        val enabled = imm.enabledInputMethodList.any { it.packageName == packageName }
        val current =
            Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
                .orEmpty()
        val selected = current.startsWith("$packageName/")
        val version = try {
            packageManager.getPackageInfo(packageName, 0).versionName
        } catch (e: Exception) {
            "?"
        }
        statusView.text = "الإصدار: $version\n" +
            "التفعيل: " + (if (enabled) "مفعّلة" else "غير مفعّلة") + "\n" +
            "الاختيار: " + (if (selected) "هي لوحتك الحالية" else "غير مختارة")
    }
}
