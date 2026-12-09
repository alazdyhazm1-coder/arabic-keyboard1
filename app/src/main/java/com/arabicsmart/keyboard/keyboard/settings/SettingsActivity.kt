package com.arabicsmart.keyboard.settings

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.arabicsmart.keyboard.clip.ClipManager
import com.arabicsmart.keyboard.clip.ClipMessages
import com.arabicsmart.keyboard.clip.ClipPaths
import com.arabicsmart.keyboard.ime.KeyboardPrefs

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
        // 1) فتح إعدادات تفعيل اللوحة
        enable.text = "1) \u0641\u062A\u062D \u0625\u0639\u062F\u0627\u062F\u0627\u062A \u062A\u0641\u0639\u064A\u0644 \u0627\u0644\u0644\u0648\u062D\u0629"
        enable.setOnClickListener {
            startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
        }
        root.addView(enable)

        val pick = Button(this)
        // 2) اختيار اللوحة
        pick.text = "2) \u0627\u062E\u062A\u064A\u0627\u0631 \u0627\u0644\u0644\u0648\u062D\u0629"
        pick.setOnClickListener {
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            imm.showInputMethodPicker()
        }
        root.addView(pick)

        val prefs = getSharedPreferences(KeyboardPrefs.FILE, Context.MODE_PRIVATE)
        val haptics = CheckBox(this)
        // اهتزاز المفاتيح
        haptics.text = "\u0627\u0647\u062A\u0632\u0627\u0632 \u0627\u0644\u0645\u0641\u0627\u062A\u064A\u062D"
        haptics.isChecked = prefs.getBoolean(KeyboardPrefs.HAPTICS, false)
        haptics.setOnCheckedChangeListener { _, checked ->
            prefs.edit().putBoolean(KeyboardPrefs.HAPTICS, checked).apply()
        }
        root.addView(haptics)

        val spaceCursor = CheckBox(this)
        // تحريك المؤشر بالسحب على زر المسافة
        spaceCursor.text = "تحريك المؤشر بالسحب على زر المسافة"
        spaceCursor.isChecked = prefs.getBoolean(KeyboardPrefs.SPACE_CURSOR, true)
        spaceCursor.setOnCheckedChangeListener { _, checked ->
            prefs.edit().putBoolean(KeyboardPrefs.SPACE_CURSOR, checked).apply()
        }
        root.addView(spaceCursor)

        val themeEntry = Button(this)
        // تخصيص المظهر
        themeEntry.text = "تخصيص المظهر"
        themeEntry.setOnClickListener {
            startActivity(Intent(this, ThemeSettingsActivity::class.java))
        }
        root.addView(themeEntry)

        val protectionEntry = Button(this)
        // حماية الحافظة (الخزنة)
        protectionEntry.text = ProtectionMessages.TITLE
        protectionEntry.setOnClickListener {
            startActivity(Intent(this, ProtectionActivity::class.java))
        }
        root.addView(protectionEntry)

        // ---- الحافظة ----
        val clipManager = ClipManager.get(this)
        clipManager.start()

        val clipHeader = TextView(this)
        clipHeader.text = "الحافظة"
        clipHeader.textSize = 16f
        clipHeader.setPadding(0, 32, 0, 8)
        root.addView(clipHeader)

        val clipCapture = CheckBox(this)
        clipCapture.text = "حفظ مقاطع الحافظة (معطّل افتراضيًا)"
        clipCapture.isChecked = clipManager.settings.enabled
        clipCapture.setOnCheckedChangeListener { button, checked ->
            if (checked && !clipManager.settings.enabled) {
                // لا يُفعَّل الالتقاط قبل الموافقة على نص الإفصاح.
                button.isChecked = false

                AlertDialog.Builder(this)
                    .setTitle("تفعيل حفظ المقاطع؟")
                    .setMessage(ClipMessages.DISCLOSURE)
                    .setPositiveButton("تفعيل") { _, _ ->
                        clipManager.settings.enabled = true
                        button.isChecked = true
                    }
                    .setNegativeButton("إلغاء", null)
                    .show()
            } else if (!checked) {
                clipManager.settings.enabled = false
            }
        }
        root.addView(clipCapture)

        val clipDiagnostics = TextView(this)
        clipDiagnostics.textSize = 11f

        val clearClip = Button(this)
        clearClip.text = "مسح كل محتوى الحافظة"
        clearClip.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("مسح كل محتوى الحافظة؟")
                .setMessage(
                    "تُحذف كل المقاطع (بما فيها المثبتة) والمسودات والملفات المؤقتة، " +
                        "ولا يمكن التراجع."
                )
                .setPositiveButton("مسح") { _, _ ->
                    clipManager.run({ it.clearAll() }) {
                        Toast.makeText(this, "تم مسح محتوى الحافظة.", Toast.LENGTH_SHORT).show()
                        clipDiagnostics.text = ClipPaths.diagnostics(this)
                    }
                }
                .setNegativeButton("إلغاء", null)
                .show()
        }
        root.addView(clearClip)

        // تقرير مسارات فقط (بلا محتوى) لتأكيد أن القاعدة داخل مجلد no_backup.
        root.addView(clipDiagnostics)
        clipManager.run({ it.snapshot() }) {
            clipDiagnostics.text = ClipPaths.diagnostics(this)
        }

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
        // الإصدار / التفعيل: مفعّلة أو غير مفعّلة / الاختيار: هي لوحتك الحالية أو غير مختارة
        val enabledText =
            if (enabled) "\u0645\u0641\u0639\u0651\u0644\u0629" else "\u063A\u064A\u0631 \u0645\u0641\u0639\u0651\u0644\u0629"
        val selectedText =
            if (selected) "\u0647\u064A \u0644\u0648\u062D\u062A\u0643 \u0627\u0644\u062D\u0627\u0644\u064A\u0629" else "\u063A\u064A\u0631 \u0645\u062E\u062A\u0627\u0631\u0629"
        statusView.text = "\u0627\u0644\u0625\u0635\u062F\u0627\u0631: $version\n" +
            "\u0627\u0644\u062A\u0641\u0639\u064A\u0644: $enabledText\n" +
            "\u0627\u0644\u0627\u062E\u062A\u064A\u0627\u0631: $selectedText"
    }
}
